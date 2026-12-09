package downloader;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Тестирование политики повторов: какие ошибки повторяются и как считается задержка.
 */
class DefaultRetryPolicyTest {

    private DefaultRetryPolicy zeroJitterPolicy;

    @BeforeEach
    void setUp() {
        zeroJitterPolicy = new DefaultRetryPolicy(new FixedRandom(0));
    }

    /**
     * Проверка: повторяются только временные ошибки, остальные исходы — нет.
     */
    @DisplayName("Повторяется только временная ошибка")
    @Test
    void retriesOnlyTransientErrors() {
        assertFalse(zeroJitterPolicy.isRetryable(TransferResult.success(200)));
        assertTrue(zeroJitterPolicy.isRetryable(TransferResult.transientError(503, "HTTP 503", null)));
        assertFalse(zeroJitterPolicy.isRetryable(TransferResult.permanentError(404, "HTTP 404")));
        assertFalse(zeroJitterPolicy.isRetryable(TransferResult.cancelled()));
    }

    /**
     * Проверка: задержка растёт вдвое и упирается в потолок 8 секунд.
     */
    @DisplayName("Задержка растёт вдвое и ограничена восемью секундами")
    @Test
    void growsExponentiallyUpToCap() {
        assertEquals(500, zeroJitterPolicy.delayMillis(1, null));
        assertEquals(1000, zeroJitterPolicy.delayMillis(2, null));
        assertEquals(2000, zeroJitterPolicy.delayMillis(3, null));
        assertEquals(4000, zeroJitterPolicy.delayMillis(4, null));
        assertEquals(8000, zeroJitterPolicy.delayMillis(5, null));
        assertEquals(8000, zeroJitterPolicy.delayMillis(6, null));
        assertEquals(8000, zeroJitterPolicy.delayMillis(50, null));
    }

    /**
     * Проверка: случайная добавка лежит в диапазоне 0..249 мс.
     */
    @DisplayName("Джиттер добавляет от нуля до 249 миллисекунд")
    @Test
    void addsJitterInRange() {
        DefaultRetryPolicy maxJitter = new DefaultRetryPolicy(new FixedRandom(249));

        assertEquals(749, maxJitter.delayMillis(1, null));
        assertEquals(8249, maxJitter.delayMillis(10, null));

        DefaultRetryPolicy seedPolicy = new DefaultRetryPolicy(new Random(42));
        for (int attempt = 1; attempt <= 5; attempt++) {
            long expectedBase = 500L << (attempt - 1);
            long delay = seedPolicy.delayMillis(attempt, null);
            assertTrue(delay >= expectedBase && delay < expectedBase + 250);
        }
    }

    /**
     * Проверка: Retry-After имеет приоритет и ограничен сверху 60 секундами.
     */
    @DisplayName("Retry-After перекрывает экспоненциальную задержку")
    @Test
    void prefersRetryAfterAndCapsIt() {
        assertEquals(1000, zeroJitterPolicy.delayMillis(1, 1L));
        assertEquals(5000, zeroJitterPolicy.delayMillis(4, 5L));
        assertEquals(60_000, zeroJitterPolicy.delayMillis(1, 120L));
        assertEquals(60_000, zeroJitterPolicy.delayMillis(1, Long.MAX_VALUE / 2));
    }

    /**
     * Проверка: нулевой и отрицательный номер попытки не ломают расчёт.
     */
    @DisplayName("Некорректный номер попытки считается как первая")
    @Test
    void handlesNonPositiveAttempts() {
        assertEquals(500, zeroJitterPolicy.delayMillis(0, null));
        assertEquals(500, zeroJitterPolicy.delayMillis(-5, null));

        DefaultRetryPolicy policy = new DefaultRetryPolicy(new Random(7));
        long delay = policy.delayMillis(0, null);
        assertTrue(delay >= 500 && delay < 750);
    }

    /**
     * Генератор, который всегда возвращает одно и то же число — удобно проверять границы.
     */
    private static final class FixedRandom extends Random {
        private final int value;

        private FixedRandom(int value) {
            this.value = value;
        }

        @Override
        public int nextInt(int bound) {
            return value;
        }
    }
}
