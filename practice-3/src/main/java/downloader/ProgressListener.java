package downloader;

/**
 * Слушатель прогресса скачивания.
 */
@FunctionalInterface
public interface ProgressListener {

    /**
     * Вызывается при изменении объёма скачанных данных.
     *
     * @param downloadedBytes уже скачано байт
     * @param totalBytes      полный размер в байтах; меньше нуля, если размер неизвестен
     */
    void onProgress(long downloadedBytes, long totalBytes);
}
