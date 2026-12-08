package downloader;

/**
 * Выполняет одну попытку скачивания файла.
 */
public interface Transfer {

    /**
     * Скачивает файл по описанию задачи.
     *
     * @param task     описание задачи
     * @param token    токен отмены
     * @param listener слушатель прогресса
     * @return результат попытки
     * @throws InterruptedException если поток был прерван во время ожидания
     */
    TransferResult transfer(TaskSpec task, CancelToken token, ProgressListener listener) throws InterruptedException;
}
