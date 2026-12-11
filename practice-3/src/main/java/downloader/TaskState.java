package downloader;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;

/**
 * Внутреннее изменяемое состояние задачи. Все методы синхронизированы,
 * чтобы снимки и обновления из рабочих потоков не портили друг друга.
 */
final class TaskState {

    private final TaskSpec spec;
    private final int maxAttempts;
    private final CountDownLatch completionLatch;
    private final CancelToken token = new CancelToken();

    private TaskStatus status = TaskStatus.QUEUED;
    private long downloadedBytes;
    private long totalBytes = -1;
    private int attempt;
    private Integer httpStatus;
    private String error;
    private long startedAt;
    private long finishedAt;
    private Future<?> future;
    private ScheduledFuture<?> retryFuture;

    TaskState(TaskSpec spec, int maxAttempts, CountDownLatch completionLatch) {
        this.spec = spec;
        this.maxAttempts = maxAttempts;
        this.completionLatch = completionLatch;
    }

    TaskSpec spec() {
        return spec;
    }

    CancelToken token() {
        return token;
    }

    boolean isCancelled() {
        return token.isCancelled();
    }

    synchronized boolean isTerminal() {
        return status.isTerminal();
    }

    synchronized int attempt() {
        return attempt;
    }

    synchronized void setFuture(Future<?> future) {
        this.future = future;
    }

    synchronized boolean markRunning() {
        if (status.isTerminal() || token.isCancelled()) {
            return false;
        }
        attempt++;
        status = TaskStatus.RUNNING;
        if (startedAt == 0) {
            startedAt = System.currentTimeMillis();
        }
        return true;
    }

    synchronized void updateProgress(long downloaded, long total) {
        if (status.isTerminal()) {
            return;
        }
        downloadedBytes = downloaded;
        totalBytes = total < 0 ? -1 : total;
    }

    synchronized boolean canRetry() {
        return !status.isTerminal() && attempt < maxAttempts;
    }

    synchronized boolean markRetrying(Integer httpStatus, String error) {
        if (status.isTerminal()) {
            return false;
        }
        status = TaskStatus.RETRYING;
        this.httpStatus = httpStatus;
        this.error = error;
        return true;
    }

    synchronized boolean setRetryFuture(ScheduledFuture<?> retryFuture) {
        if (status.isTerminal()) {
            return false;
        }
        this.retryFuture = retryFuture;
        return true;
    }

    synchronized void markSuccess(Integer httpStatus) {
        if (status.isTerminal()) {
            return;
        }
        status = TaskStatus.SUCCESS;
        this.httpStatus = httpStatus;
        error = null;
        finish();
    }

    synchronized void markFailed(Integer httpStatus, String error) {
        if (status.isTerminal()) {
            return;
        }
        status = TaskStatus.FAILED;
        this.httpStatus = httpStatus;
        this.error = error;
        finish();
    }

    synchronized void markCancelled() {
        if (status.isTerminal()) {
            return;
        }
        status = TaskStatus.CANCELLED;
        finish();
    }

    synchronized void cancelFuture() {
        if (future != null) {
            future.cancel(true);
        }
    }

    synchronized void cancelRetry() {
        if (retryFuture != null) {
            retryFuture.cancel(false);
            retryFuture = null;
        }
    }

    synchronized TaskSnapshot snapshot() {
        long duration = 0;
        if (startedAt > 0) {
            long end = finishedAt > 0 ? finishedAt : System.currentTimeMillis();
            duration = end - startedAt;
        }
        return new TaskSnapshot(
                spec.id(),
                spec.url(),
                spec.outputFile(),
                status,
                downloadedBytes,
                totalBytes,
                attempt,
                maxAttempts,
                httpStatus,
                error,
                duration);
    }

    private void finish() {
        finishedAt = System.currentTimeMillis();
        completionLatch.countDown();
    }
}
