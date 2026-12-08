package downloader;

/**
 * Результат одной попытки скачивания.
 *
 * @param outcome           итог попытки
 * @param httpStatus        HTTP-статус ответа или {@code null}
 * @param error             текст ошибки или {@code null}
 * @param retryAfterSeconds задержка из заголовка Retry-After в секундах или {@code null}
 */
public record TransferResult(Outcome outcome, Integer httpStatus, String error, Long retryAfterSeconds) {

    /**
     * Создаёт результат успешного скачивания.
     *
     * @param httpStatus HTTP-статус ответа
     */
    public static TransferResult success(int httpStatus) {
        return new TransferResult(Outcome.SUCCESS, httpStatus, null, null);
    }

    /**
     * Создаёт результат временной ошибки, которую можно повторить.
     *
     * @param httpStatus        HTTP-статус ответа или {@code null}
     * @param error             текст ошибки
     * @param retryAfterSeconds задержка из заголовка Retry-After в секундах или {@code null}
     */
    public static TransferResult transientError(Integer httpStatus, String error, Long retryAfterSeconds) {
        return new TransferResult(Outcome.TRANSIENT_ERROR, httpStatus, error, retryAfterSeconds);
    }

    /**
     * Создаёт результат постоянной ошибки, повторять которую нет смысла.
     *
     * @param httpStatus HTTP-статус ответа или {@code null}
     * @param error      текст ошибки
     */
    public static TransferResult permanentError(Integer httpStatus, String error) {
        return new TransferResult(Outcome.PERMANENT_ERROR, httpStatus, error, null);
    }

    /**
     * Создаёт результат отменённой попытки.
     */
    public static TransferResult cancelled() {
        return new TransferResult(Outcome.CANCELLED, null, null, null);
    }

    /**
     * Проверяет, завершилась ли попытка успешно.
     */
    public boolean isSuccess() {
        return outcome == Outcome.SUCCESS;
    }
}
