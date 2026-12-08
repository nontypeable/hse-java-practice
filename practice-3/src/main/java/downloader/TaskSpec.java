package downloader;

import java.nio.file.Path;

/**
 * Описание задачи на скачивание.
 *
 * @param id         идентификатор задачи
 * @param url        адрес файла
 * @param outputFile файл, в который сохраняется результат
 */
public record TaskSpec(int id, String url, Path outputFile) {
}
