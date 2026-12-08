package downloader;

/**
 * Статус задачи на скачивание.
 */
public enum TaskStatus {
    QUEUED,
    RUNNING,
    RETRYING,
    SUCCESS,
    FAILED,
    CANCELLED;

    /**
     * Проверяет, завершена ли задача.
     *
     * @return {@code true} для статусов {@code SUCCESS}, {@code FAILED} и {@code CANCELLED}
     */
    public boolean isTerminal() {
        return this == SUCCESS || this == FAILED || this == CANCELLED;
    }
}
