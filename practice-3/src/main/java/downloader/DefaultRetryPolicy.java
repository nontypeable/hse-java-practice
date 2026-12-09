package downloader;

import java.util.Random;

/**
 * Простая политика повторных попыток с экспоненциальной задержкой.
 *
 * <p>Алгоритм: повторять имеет смысл только временные ошибки ({@link Outcome#TRANSIENT_ERROR}).
 * Если сервер прислал {@code Retry-After}, берётся эта задержка в миллисекундах, но не больше
 * минуты. Иначе пауза растёт как {@code 500 * 2^(attempt-1)} мс с потолком 8 секунд, плюс
 * случайная добавка 0..249 мс, чтобы несколько задач не били по серверу одновременно.
 */
public final class DefaultRetryPolicy implements RetryPolicy {

    private static final long BASE_DELAY_MS = 500;
    private static final long MAX_BACKOFF_MS = 8_000;
    private static final long MAX_RETRY_AFTER_MS = 60_000;
    private static final int JITTER_BOUND_MS = 250;

    private final Random random;

    /**
     * Создаёт политику со случайным источником для джиттера.
     */
    public DefaultRetryPolicy() {
        this(new Random());
    }

    /**
     * Создаёт политику с заданным генератором случайных чисел (удобно для тестов).
     *
     * @param random генератор для добавки к задержке
     */
    public DefaultRetryPolicy(Random random) {
        this.random = random;
    }

    /**
     * Повторять можно только временные ошибки.
     */
    @Override
    public boolean isRetryable(TransferResult result) {
        if (result == null) {
            return false;
        }
        return result.outcome() == Outcome.TRANSIENT_ERROR;
    }

    /**
     * Считает задержку перед следующей попыткой.
     *
     * <p>Алгоритм: при положительном {@code retryAfterSeconds} возвращается он, ограниченный
     * 60 секундами. Иначе — экспоненциальная пауза от номера попытки с потолком 8 секунд
     * и случайной добавкой до 249 мс.
     */
    @Override
    public long delayMillis(int failedAttempts, Long retryAfterSeconds) {
        if (retryAfterSeconds != null && retryAfterSeconds > 0) {
            if (retryAfterSeconds >= MAX_RETRY_AFTER_MS / 1000) {
                return MAX_RETRY_AFTER_MS;
            }
            return retryAfterSeconds * 1000;
        }
        int attempt = Math.max(1, failedAttempts);
        long base = backoff(attempt);
        return base + random.nextInt(JITTER_BOUND_MS);
    }

    private long backoff(int attempt) {
        int shift = attempt - 1;
        if (shift >= 6) {
            return MAX_BACKOFF_MS;
        }
        long value = BASE_DELAY_MS << shift;
        return Math.min(value, MAX_BACKOFF_MS);
    }
}
