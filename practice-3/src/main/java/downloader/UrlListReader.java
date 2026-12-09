package downloader;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Читает список URL из текстового файла.
 */
public final class UrlListReader {

    private UrlListReader() {
    }

    /**
     * Читает файл в UTF-8, пропуская пустые строки и комментарии, начинающиеся с {@code #}.
     *
     * @param file путь к файлу со списком URL
     * @return неизменяемый список проверенных URL
     * @throws IOException              если файл не удалось прочитать
     * @throws IllegalArgumentException если URL некорректен или список пуст
     */
    public static List<String> read(Path file) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        List<String> urls = new ArrayList<>();

        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            checkUrl(line, i + 1);
            urls.add(line);
        }

        if (urls.isEmpty()) {
            throw new IllegalArgumentException("Файл не содержит ни одного URL");
        }
        return List.copyOf(urls);
    }

    private static void checkUrl(String line, int lineNumber) {
        URI uri;
        try {
            uri = URI.create(line);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Строка " + lineNumber + ": некорректный URL: " + line);
        }

        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            throw new IllegalArgumentException("Строка " + lineNumber + ": схема должна быть http или https: " + line);
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Строка " + lineNumber + ": не указан хост: " + line);
        }
    }
}
