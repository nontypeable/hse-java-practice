package downloader;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Управляет загрузкой задач в пуле потоков.
 */
public final class DownloadManager {

    private final Options options;
    private final Transfer transfer;
    private final RetryPolicy retryPolicy;
    private final List<TaskState> states;
    private final Map<Integer, TaskState> statesById;
    private final CountDownLatch completionLatch;
    private final AtomicBoolean started = new AtomicBoolean(false);
    private final ExecutorService executor;

    /**
     * Создаёт менеджер для списка задач.
     *
     * @param tasks       задачи для скачивания
     * @param options     параметры запуска
     * @param transfer    выполняет одну попытку скачивания
     * @param retryPolicy политика повторных попыток
     */
    public DownloadManager(List<TaskSpec> tasks, Options options, Transfer transfer, RetryPolicy retryPolicy) {
        this.options = options;
        this.transfer = transfer;
        this.retryPolicy = retryPolicy;
        this.states = new ArrayList<>();
        this.statesById = new LinkedHashMap<>();
        this.completionLatch = new CountDownLatch(tasks.size());
        this.executor = Executors.newFixedThreadPool(options.maxConcurrent(), daemonFactory("download-worker-"));

        int maxAttempts = options.retries() + 1;
        for (TaskSpec task : tasks) {
            if (statesById.containsKey(task.id())) {
                throw new IllegalArgumentException("Повторяющийся идентификатор задачи: " + task.id());
            }
            TaskState state = new TaskState(task, maxAttempts, completionLatch);
            states.add(state);
            statesById.put(task.id(), state);
        }
    }

    /**
     * Запускает все задачи. Повторный вызов ничего не делает.
     */
    public void start() {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        for (TaskState state : states) {
            if (state.isTerminal()) {
                continue;
            }
            try {
                Future<?> future = executor.submit(() -> runTask(state));
                state.setFuture(future);
            } catch (RejectedExecutionException ignored) {
                // Пул уже остановлен
            }
        }
    }

    /**
     * Отменяет задачу по идентификатору.
     *
     * @param id идентификатор задачи
     * @return {@code false}, если задачи нет или она уже завершена
     */
    public boolean cancel(int id) {
        TaskState state = statesById.get(id);
        if (state == null) {
            return false;
        }
        synchronized (state) {
            if (state.isTerminal()) {
                return false;
            }
            state.markCancelled();
            state.token().cancel();
            state.cancelFuture();
        }
        return true;
    }

    /**
     * Отменяет все незавершённые задачи.
     */
    public void cancelAll() {
        for (TaskState state : states) {
            if (!state.isTerminal()) {
                cancel(state.spec().id());
            }
        }
    }

    /**
     * Возвращает снимки задач в порядке их передачи в менеджер.
     */
    public List<TaskSnapshot> snapshot() {
        List<TaskSnapshot> result = new ArrayList<>(states.size());
        for (TaskState state : states) {
            result.add(state.snapshot());
        }
        return List.copyOf(result);
    }

    /**
     * Проверяет, все ли задачи завершены.
     */
    public boolean isFinished() {
        return completionLatch.getCount() == 0;
    }

    /**
     * Дожидается завершения всех задач, останавливает пулы и возвращает финальные снимки.
     *
     * @throws InterruptedException если ожидание было прервано
     */
    public List<TaskSnapshot> awaitCompletion() throws InterruptedException {
        completionLatch.await();
        stopPools();
        return snapshot();
    }

    /**
     * Отменяет все задачи и останавливает пулы. Повторный вызов безопасен.
     */
    public void shutdown() {
        started.set(true);
        cancelAll();
        stopPools();
    }

    private void runTask(TaskState state) {
        if (!state.markRunning()) {
            return;
        }
        try {
            TransferResult result = transfer.transfer(state.spec(), state.token(), state::updateProgress);
            if (state.isCancelled()) {
                state.markCancelled();
                return;
            }
            handleResult(state, result);
        } catch (InterruptedException e) {
            state.token().cancel();
            state.markCancelled();
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            state.markFailed(null, "Внутренняя ошибка: " + e.getMessage());
        }
    }

    private void handleResult(TaskState state, TransferResult result) {
        switch (result.outcome()) {
            case SUCCESS -> state.markSuccess(result.httpStatus());
            case CANCELLED -> state.markCancelled();
            default -> state.markFailed(result.httpStatus(), result.error());
        }
    }

    private void stopPools() {
        executor.shutdownNow();
        try {
            executor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static ThreadFactory daemonFactory(String prefix) {
        AtomicInteger counter = new AtomicInteger(1);
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + counter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
    }
}
