package downloader;

/**
 * Политика повторных попыток.
 */
public interface RetryPolicy {

    /**
     * Определяет, нужно ли повторять скачивание после ошибки.
     *
     * @param result результат только что завершившейся попытки
     */
    boolean isRetryable(TransferResult result);

    /**
     * Вычисляет задержку перед следующей попыткой.
     *
     * @param failedAttempts    номер только что провалившейся попытки, начиная с 1
     * @param retryAfterSeconds задержка из заголовка Retry-After в секундах или {@code null}
     * @return задержка в миллисекундах
     */
    long delayMillis(int failedAttempts, Long retryAfterSeconds);
}
