package downloader;

/**
 * Итог одной попытки скачивания.
 */
public enum Outcome {
    SUCCESS,
    TRANSIENT_ERROR,
    PERMANENT_ERROR,
    CANCELLED
}
