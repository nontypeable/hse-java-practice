package downloader;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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

    private static final class FakeTransfer implements Transfer {

        interface Action {
            TransferResult execute(TaskSpec task, CancelToken token, ProgressListener listener)
                    throws InterruptedException;
        }

        private final Action action;
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicInteger active = new AtomicInteger();
        private final AtomicInteger maxActive = new AtomicInteger();

        FakeTransfer(Action action) {
            this.action = action;
        }

        @Override
        public TransferResult transfer(TaskSpec task, CancelToken token, ProgressListener listener)
                throws InterruptedException {
            calls.incrementAndGet();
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

        int maxActive() {
            return maxActive.get();
        }
    }
}
