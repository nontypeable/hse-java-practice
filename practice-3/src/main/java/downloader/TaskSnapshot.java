package downloader;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Снимок состояния задачи на скачивание.
 *
 * @param id              идентификатор задачи
 * @param url             адрес файла
 * @param outputFile      файл для сохранения
 * @param status          текущий статус задачи
 * @param downloadedBytes уже скачано байт
 * @param totalBytes      полный размер в байтах или {@code -1}, если он неизвестен
 * @param attempt         номер текущей попытки
 * @param maxAttempts     максимальное число попыток
 * @param httpStatus      HTTP-статус ответа или {@code null}
 * @param error           текст ошибки или {@code null}
 * @param durationMillis  длительность выполнения в миллисекундах
 */
public record TaskSnapshot(
        int id,
        String url,
        Path outputFile,
        TaskStatus status,
        long downloadedBytes,
        long totalBytes,
        int attempt,
        int maxAttempts,
        Integer httpStatus,
        String error,
        long durationMillis) {

    public TaskSnapshot {
        if (id <= 0) {
            throw new IllegalArgumentException("Идентификатор задачи должен быть положительным: " + id);
        }
        Objects.requireNonNull(url, "Адрес задачи не может быть null");
        if (url.isBlank()) {
            throw new IllegalArgumentException("Адрес задачи не может быть пустым");
        }
        Objects.requireNonNull(outputFile, "Файл для сохранения не может быть null");
    }
}
