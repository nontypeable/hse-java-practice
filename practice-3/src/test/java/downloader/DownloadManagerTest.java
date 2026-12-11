package downloader;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadManagerTest {

    @Test
    @DisplayName("Одновременно выполняется не больше maxConcurrent потоков и лимит достигается")
    void startRespectsMaxConcurrent() throws InterruptedException {
        CountDownLatch entered = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        FakeTransfer transfer = new FakeTransfer((task, token, listener) -> {
            entered.countDown();
            release.await();
            listener.onProgress(10, 10);
            return TransferResult.success(200);
        });
        DownloadManager manager = new DownloadManager(tasks(4), options(2, 3), transfer, noRetryPolicy());

        manager.start();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertEquals(2, transfer.maxActive());
        } finally {
            release.countDown();
        }

        List<TaskSnapshot> snapshots = manager.awaitCompletion();

        assertEquals(2, transfer.maxActive());
        assertEquals(4, transfer.calls());
        assertEquals(4, snapshots.size());
        for (TaskSnapshot snapshot : snapshots) {
            assertEquals(TaskStatus.SUCCESS, snapshot.status());
        }
    }

    @Test
    @DisplayName("Успешные задачи сохраняют httpStatus, байты и параметры задачи")
    void successfulTasksKeepProgress() throws InterruptedException {
        FakeTransfer transfer = new FakeTransfer((task, token, listener) -> {
            listener.onProgress(40, 100);
            listener.onProgress(100, 100);
            return TransferResult.success(200 + task.id());
        });
        DownloadManager manager = new DownloadManager(tasks(3), options(2, 2), transfer, noRetryPolicy());

        List<TaskSnapshot> beforeStart = manager.snapshot();
        assertEquals(3, beforeStart.size());
        assertEquals(TaskStatus.QUEUED, beforeStart.getFirst().status());
        assertEquals(0, beforeStart.getFirst().attempt());
        assertEquals(-1, beforeStart.getFirst().totalBytes());
        assertEquals(0, beforeStart.getFirst().durationMillis());
        assertFalse(manager.isFinished());

        manager.start();
        List<TaskSnapshot> snapshots = manager.awaitCompletion();

        assertTrue(manager.isFinished());
        for (int i = 0; i < snapshots.size(); i++) {
            TaskSnapshot snapshot = snapshots.get(i);
            assertEquals(i + 1, snapshot.id());
            assertEquals("https://example.com/file" + (i + 1), snapshot.url());
            assertEquals(Path.of("downloads/file" + (i + 1)), snapshot.outputFile());
            assertEquals(TaskStatus.SUCCESS, snapshot.status());
            assertEquals(201 + i, snapshot.httpStatus());
            assertEquals(100, snapshot.downloadedBytes());
            assertEquals(100, snapshot.totalBytes());
            assertEquals(1, snapshot.attempt());
            assertEquals(3, snapshot.maxAttempts());
            assertNull(snapshot.error());
            assertTrue(snapshot.durationMillis() >= 0);
        }
    }

    @Test
    @DisplayName("Постоянная ошибка переводит задачу в FAILED")
    void permanentErrorMarksTaskFailed() throws InterruptedException {
        FakeTransfer transfer = new FakeTransfer((task, token, listener) ->
                TransferResult.permanentError(404, "Файл не найден"));
        DownloadManager manager = new DownloadManager(tasks(1), options(1, 0), transfer, noRetryPolicy());

        manager.start();
        List<TaskSnapshot> snapshots = manager.awaitCompletion();

        TaskSnapshot snapshot = snapshots.getFirst();
        assertEquals(TaskStatus.FAILED, snapshot.status());
        assertEquals(404, snapshot.httpStatus());
        assertEquals("Файл не найден", snapshot.error());
        assertEquals(1, snapshot.attempt());
        assertEquals(1, snapshot.maxAttempts());
    }

    @Test
    @DisplayName("Снимки идут в порядке переданных задач")
    void snapshotKeepsTaskOrder() throws InterruptedException {
        List<TaskSpec> tasks = List.of(
                new TaskSpec(3, "https://example.com/c", Path.of("c")),
                new TaskSpec(1, "https://example.com/a", Path.of("a")),
                new TaskSpec(2, "https://example.com/b", Path.of("b")));
        FakeTransfer transfer = new FakeTransfer((task, token, listener) -> TransferResult.success(200));
        DownloadManager manager = new DownloadManager(tasks, options(2, 1), transfer, noRetryPolicy());

        manager.start();
        List<TaskSnapshot> snapshots = manager.awaitCompletion();

        assertEquals(List.of(3, 1, 2), ids(snapshots));
        assertEquals(List.of("https://example.com/c", "https://example.com/a", "https://example.com/b"),
                urls(snapshots));
    }

    @Test
    @DisplayName("Повторный start не запускает задачи заново")
    void repeatedStartIsSafe() throws InterruptedException {
        FakeTransfer transfer = new FakeTransfer((task, token, listener) -> {
            listener.onProgress(5, 5);
            return TransferResult.success(200);
        });
        DownloadManager manager = new DownloadManager(tasks(3), options(2, 1), transfer, noRetryPolicy());

        manager.start();
        manager.start();
        manager.start();
        List<TaskSnapshot> snapshots = manager.awaitCompletion();

        assertEquals(3, transfer.calls());
        for (TaskSnapshot snapshot : snapshots) {
            assertEquals(1, snapshot.attempt());
            assertEquals(TaskStatus.SUCCESS, snapshot.status());
        }
        assertEquals(3, manager.awaitCompletion().size());
    }

    @Test
    @DisplayName("Временная ошибка повторяется и задача завершается успешно")
    void transientErrorIsRetried() throws InterruptedException {
        AtomicInteger attempts = new AtomicInteger();
        AtomicReference<DownloadManager> managerRef = new AtomicReference<>();
        AtomicReference<TaskStatus> statusInDelay = new AtomicReference<>();
        TestRetryPolicy policy = new TestRetryPolicy(true, 20,
                () -> statusInDelay.set(managerRef.get().snapshot().getFirst().status()));
        FakeTransfer transfer = new FakeTransfer((task, token, listener) -> {
            if (attempts.incrementAndGet() == 1) {
                return TransferResult.transientError(503, "Сервер занят", null);
            }
            listener.onProgress(30, 30);
            return TransferResult.success(200);
        });
        DownloadManager manager = new DownloadManager(tasks(1), options(1, 2), transfer, policy);
        managerRef.set(manager);

        manager.start();
        List<TaskSnapshot> snapshots = manager.awaitCompletion();

        TaskSnapshot snapshot = snapshots.getFirst();
        assertEquals(TaskStatus.SUCCESS, snapshot.status());
        assertEquals(2, snapshot.attempt());
        assertEquals(200, snapshot.httpStatus());
        assertNull(snapshot.error());
        assertEquals(2, attempts.get());
        assertEquals(TaskStatus.RETRYING, statusInDelay.get());
        assertEquals(1, policy.delayCalls());
        assertEquals(1, policy.lastFailedAttempts().get().intValue());
    }

    @Test
    @DisplayName("Постоянная ошибка не повторяется, даже если политика разрешает повторы")
    void permanentErrorIsNotRetried() throws InterruptedException {
        TestRetryPolicy policy = new TestRetryPolicy(true, 10);
        FakeTransfer transfer = new FakeTransfer((task, token, listener) ->
                TransferResult.permanentError(400, "Некорректный запрос"));
        DownloadManager manager = new DownloadManager(tasks(1), options(1, 3), transfer, policy);

        manager.start();
        List<TaskSnapshot> snapshots = manager.awaitCompletion();

        TaskSnapshot snapshot = snapshots.getFirst();
        assertEquals(TaskStatus.FAILED, snapshot.status());
        assertEquals(1, snapshot.attempt());
        assertEquals(1, transfer.calls());
        assertEquals(0, policy.delayCalls());
    }

    @Test
    @DisplayName("Временная ошибка не повторяется, если политика запрещает повторы")
    void nonRetryableTransientErrorIsNotRetried() throws InterruptedException {
        TestRetryPolicy policy = new TestRetryPolicy(false, 10);
        FakeTransfer transfer = new FakeTransfer((task, token, listener) ->
                TransferResult.transientError(503, "Сервер занят", null));
        DownloadManager manager = new DownloadManager(tasks(1), options(1, 3), transfer, policy);

        manager.start();
        List<TaskSnapshot> snapshots = manager.awaitCompletion();

        TaskSnapshot snapshot = snapshots.getFirst();
        assertEquals(TaskStatus.FAILED, snapshot.status());
        assertEquals(503, snapshot.httpStatus());
        assertEquals("Сервер занят", snapshot.error());
        assertEquals(1, snapshot.attempt());
        assertEquals(1, transfer.calls());
        assertEquals(0, policy.delayCalls());
    }

    @Test
    @DisplayName("Исчерпание попыток переводит задачу в FAILED")
    void exhaustedRetriesMarkTaskFailed() throws InterruptedException {
        TestRetryPolicy policy = new TestRetryPolicy(true, 10);
        FakeTransfer transfer = new FakeTransfer((task, token, listener) ->
                TransferResult.transientError(502, "Плохой шлюз", null));
        DownloadManager manager = new DownloadManager(tasks(1), options(1, 2), transfer, policy);

        manager.start();
        List<TaskSnapshot> snapshots = manager.awaitCompletion();

        TaskSnapshot snapshot = snapshots.getFirst();
        assertEquals(TaskStatus.FAILED, snapshot.status());
        assertEquals(3, snapshot.attempt());
        assertEquals(3, snapshot.maxAttempts());
        assertEquals(502, snapshot.httpStatus());
        assertEquals("Плохой шлюз", snapshot.error());
        assertEquals(3, transfer.calls());
        assertEquals(2, policy.delayCalls());
    }

    @Test
    @DisplayName("Retry-After передаётся в политику повторов")
    void retryAfterIsPassedToPolicy() throws InterruptedException {
        AtomicInteger attempts = new AtomicInteger();
        TestRetryPolicy policy = new TestRetryPolicy(true, 10);
        FakeTransfer transfer = new FakeTransfer((task, token, listener) -> {
            if (attempts.incrementAndGet() == 1) {
                return TransferResult.transientError(429, "Слишком много запросов", 7L);
            }
            return TransferResult.success(200);
        });
        DownloadManager manager = new DownloadManager(tasks(1), options(1, 2), transfer, policy);

        manager.start();
        List<TaskSnapshot> snapshots = manager.awaitCompletion();

        assertEquals(TaskStatus.SUCCESS, snapshots.getFirst().status());
        assertEquals(2, snapshots.getFirst().attempt());
        assertEquals(1, policy.lastFailedAttempts().get().intValue());
        assertEquals(7L, policy.lastRetryAfter().get().longValue());
    }

    @Test
    @DisplayName("Отмена задачи в очереди не запускает её загрузку")
    void cancelQueuedTask() throws InterruptedException {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FakeTransfer transfer = new FakeTransfer((task, token, listener) -> {
            if (task.id() == 1) {
                entered.countDown();
                release.await();
            }
            return TransferResult.success(200);
        });
        DownloadManager manager = new DownloadManager(tasks(2), options(1, 0), transfer, noRetryPolicy());

        manager.start();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(manager.cancel(2));
        } finally {
            release.countDown();
        }
        List<TaskSnapshot> snapshots = manager.awaitCompletion();

        assertEquals(TaskStatus.SUCCESS, snapshots.get(0).status());
        assertEquals(TaskStatus.CANCELLED, snapshots.get(1).status());
        assertEquals(0, snapshots.get(1).attempt());
        assertEquals(1, transfer.calls(1));
        assertEquals(0, transfer.calls(2));
    }

    @Test
    @DisplayName("Отмена активной задачи отменяет токен и освобождает поток для следующей задачи")
    void cancelActiveTask() throws InterruptedException {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<CancelToken> firstToken = new AtomicReference<>();
        FakeTransfer transfer = new FakeTransfer((task, token, listener) -> {
            if (task.id() == 1) {
                firstToken.set(token);
                entered.countDown();
                release.await();
            }
            listener.onProgress(10, 10);
            return TransferResult.success(200);
        });
        DownloadManager manager = new DownloadManager(tasks(2), options(1, 0), transfer, noRetryPolicy());

        manager.start();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(manager.cancel(1));
        } finally {
            release.countDown();
        }
        List<TaskSnapshot> snapshots = manager.awaitCompletion();

        assertEquals(TaskStatus.CANCELLED, snapshots.get(0).status());
        assertEquals(1, snapshots.get(0).attempt());
        assertTrue(firstToken.get().isCancelled());
        assertEquals(TaskStatus.SUCCESS, snapshots.get(1).status());
        assertEquals(1, transfer.calls(1));
        assertEquals(1, transfer.calls(2));
    }

    @Test
    @DisplayName("Отмена во время паузы перед повтором не запускает повтор")
    void cancelDuringRetryDelay() throws InterruptedException {
        CountDownLatch delayCalled = new CountDownLatch(1);
        TestRetryPolicy policy = new TestRetryPolicy(true, 10_000, delayCalled::countDown);
        FakeTransfer transfer = new FakeTransfer((task, token, listener) ->
                TransferResult.transientError(503, "Сервер занят", null));
        DownloadManager manager = new DownloadManager(tasks(1), options(1, 3), transfer, policy);

        manager.start();
        assertTrue(delayCalled.await(5, TimeUnit.SECONDS));
        assertEquals(TaskStatus.RETRYING, manager.snapshot().getFirst().status());
        assertTrue(manager.cancel(1));
        List<TaskSnapshot> snapshots = manager.awaitCompletion();

        TaskSnapshot snapshot = snapshots.getFirst();
        assertEquals(TaskStatus.CANCELLED, snapshot.status());
        assertEquals(1, snapshot.attempt());
        assertEquals(1, transfer.calls());
        assertTrue(manager.isFinished());
    }

    @Test
    @DisplayName("cancelAll отменяет активные и ожидающие задачи")
    void cancelAllCancelsEverything() throws InterruptedException {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<CancelToken> firstToken = new AtomicReference<>();
        FakeTransfer transfer = new FakeTransfer((task, token, listener) -> {
            if (task.id() == 1) {
                firstToken.set(token);
                entered.countDown();
                release.await();
            }
            return TransferResult.success(200);
        });
        DownloadManager manager = new DownloadManager(tasks(2), options(1, 0), transfer, noRetryPolicy());

        manager.start();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            manager.cancelAll();
        } finally {
            release.countDown();
        }
        List<TaskSnapshot> snapshots = manager.awaitCompletion();

        assertEquals(TaskStatus.CANCELLED, snapshots.get(0).status());
        assertEquals(TaskStatus.CANCELLED, snapshots.get(1).status());
        assertTrue(firstToken.get().isCancelled());
        assertEquals(1, transfer.calls(1));
        assertEquals(0, transfer.calls(2));
    }

    @Test
    @DisplayName("Отмена неизвестной и завершённой задачи возвращает false")
    void cancelUnknownOrFinishedReturnsFalse() throws InterruptedException {
        FakeTransfer transfer = new FakeTransfer((task, token, listener) -> TransferResult.success(200));
        DownloadManager manager = new DownloadManager(tasks(1), options(1, 0), transfer, noRetryPolicy());

        assertFalse(manager.cancel(999));
        manager.start();
        manager.awaitCompletion();

        assertFalse(manager.cancel(1));
    }

    @Test
    @DisplayName("Отмена задачи до старта не даёт ей запуститься")
    void cancelBeforeStart() throws InterruptedException {
        FakeTransfer transfer = new FakeTransfer((task, token, listener) -> TransferResult.success(200));
        DownloadManager manager = new DownloadManager(tasks(1), options(1, 0), transfer, noRetryPolicy());

        assertTrue(manager.cancel(1));
        manager.start();
        List<TaskSnapshot> snapshots = manager.awaitCompletion();

        assertEquals(TaskStatus.CANCELLED, snapshots.getFirst().status());
        assertEquals(0, snapshots.getFirst().attempt());
        assertEquals(0, transfer.calls());
    }

    @Test
    @DisplayName("Поздний прогресс после отмены не меняет снимок")
    void lateProgressAfterCancelIsIgnored() throws InterruptedException {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<ProgressListener> listenerRef = new AtomicReference<>();
        FakeTransfer transfer = new FakeTransfer((task, token, listener) -> {
            listenerRef.set(listener);
            entered.countDown();
            release.await();
            return TransferResult.success(200);
        });
        DownloadManager manager = new DownloadManager(tasks(1), options(1, 0), transfer, noRetryPolicy());

        manager.start();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(manager.cancel(1));
            listenerRef.get().onProgress(999, 999);

            TaskSnapshot afterCancel = manager.snapshot().getFirst();
            assertEquals(TaskStatus.CANCELLED, afterCancel.status());
            assertEquals(0, afterCancel.downloadedBytes());
            assertEquals(-1, afterCancel.totalBytes());

            List<TaskSnapshot> snapshots = manager.awaitCompletion();
            assertEquals(TaskStatus.CANCELLED, snapshots.getFirst().status());
            assertEquals(0, snapshots.getFirst().downloadedBytes());
            assertEquals(-1, snapshots.getFirst().totalBytes());
        } finally {
            release.countDown();
        }
    }

    private static List<TaskSpec> tasks(int count) {
        List<TaskSpec> tasks = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            tasks.add(new TaskSpec(i, "https://example.com/file" + i, Path.of("downloads/file" + i)));
        }
        return tasks;
    }

    private static Options options(int maxConcurrent, int retries) {
        return new Options(Path.of("urls.txt"), Path.of("downloads"), maxConcurrent, retries, 30, null, false);
    }

    private static RetryPolicy noRetryPolicy() {
        return new RetryPolicy() {
            @Override
            public boolean isRetryable(TransferResult result) {
                return false;
            }

            @Override
            public long delayMillis(int failedAttempts, Long retryAfterSeconds) {
                return 0;
            }
        };
    }

    private static List<Integer> ids(List<TaskSnapshot> snapshots) {
        List<Integer> ids = new ArrayList<>();
        for (TaskSnapshot snapshot : snapshots) {
            ids.add(snapshot.id());
        }
        return ids;
    }

    private static List<String> urls(List<TaskSnapshot> snapshots) {
        List<String> urls = new ArrayList<>();
        for (TaskSnapshot snapshot : snapshots) {
            urls.add(snapshot.url());
        }
        return urls;
    }

    private static final class TestRetryPolicy implements RetryPolicy {

        private final boolean retryable;
        private final long delayMillis;
        private final Runnable onDelay;
        private final AtomicInteger delayCalls = new AtomicInteger();
        private final AtomicReference<Integer> lastFailedAttempts = new AtomicReference<>();
        private final AtomicReference<Long> lastRetryAfter = new AtomicReference<>();

        TestRetryPolicy(boolean retryable, long delayMillis) {
            this(retryable, delayMillis, () -> { });
        }

        TestRetryPolicy(boolean retryable, long delayMillis, Runnable onDelay) {
            this.retryable = retryable;
            this.delayMillis = delayMillis;
            this.onDelay = onDelay;
        }

        @Override
        public boolean isRetryable(TransferResult result) {
            return retryable;
        }

        @Override
        public long delayMillis(int failedAttempts, Long retryAfterSeconds) {
            delayCalls.incrementAndGet();
            lastFailedAttempts.set(failedAttempts);
            lastRetryAfter.set(retryAfterSeconds);
            onDelay.run();
            return delayMillis;
        }

        int delayCalls() {
            return delayCalls.get();
        }

        AtomicReference<Integer> lastFailedAttempts() {
            return lastFailedAttempts;
        }

        AtomicReference<Long> lastRetryAfter() {
            return lastRetryAfter;
        }
    }

    private static final class FakeTransfer implements Transfer {

        interface Action {
            TransferResult execute(TaskSpec task, CancelToken token, ProgressListener listener)
                    throws InterruptedException;
        }

        private final Action action;
        private final AtomicInteger calls = new AtomicInteger();
        private final ConcurrentHashMap<Integer, AtomicInteger> callsByTask = new ConcurrentHashMap<>();
        private final AtomicInteger active = new AtomicInteger();
        private final AtomicInteger maxActive = new AtomicInteger();

        FakeTransfer(Action action) {
            this.action = action;
        }

        @Override
        public TransferResult transfer(TaskSpec task, CancelToken token, ProgressListener listener)
                throws InterruptedException {
            calls.incrementAndGet();
            callsByTask.computeIfAbsent(task.id(), id -> new AtomicInteger()).incrementAndGet();
            int current = active.incrementAndGet();
            maxActive.accumulateAndGet(current, Math::max);
            try {
                return action.execute(task, token, listener);
            } finally {
                active.decrementAndGet();
            }
        }

        int calls() {
            return calls.get();
        }

        int calls(int taskId) {
            AtomicInteger count = callsByTask.get(taskId);
            return count == null ? 0 : count.get();
        }

        int maxActive() {
            return maxActive.get();
        }
    }
}
