package downloader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UrlListReaderTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Пропуск пустых строк и комментариев, обрезка пробелов")
    void readSkipsCommentsAndBlankLines() throws IOException {
        Path file = writeFile("""
                # комментарий
                  https://example.com/a.zip  

                http://example.com/b.zip
                   # ещё комментарий
                """);

        List<String> urls = UrlListReader.read(file);

        assertEquals(List.of("https://example.com/a.zip", "http://example.com/b.zip"), urls);
    }

    @Test
    @DisplayName("Поддерживаются схемы http и https в любом регистре")
    void readAcceptsHttpAndHttps() throws IOException {
        Path file = writeFile("""
                HTTP://example.com/1
                https://example.com/2
                """);

        List<String> urls = UrlListReader.read(file);

        assertEquals(2, urls.size());
    }

    @Test
    @DisplayName("Возвращённый список нельзя изменить")
    void readReturnsImmutableList() throws IOException {
        Path file = writeFile("https://example.com/file\n");

        List<String> urls = UrlListReader.read(file);

        assertThrows(UnsupportedOperationException.class, () -> urls.add("https://example.com/other"));
    }

    @Test
    @DisplayName("Неверная схема URL")
    void readRejectsWrongScheme() throws IOException {
        Path file = writeFile("""
                https://example.com/ok
                ftp://example.com/file
                """);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> UrlListReader.read(file));
        assertTrue(error.getMessage().contains("Строка 2"));
    }

    @Test
    @DisplayName("Мусорная строка")
    void readRejectsGarbage() throws IOException {
        Path file = writeFile("""
                # заголовок
                просто текст
                """);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> UrlListReader.read(file));
        assertTrue(error.getMessage().contains("Строка 2"));
    }

    @Test
    @DisplayName("URL без хоста")
    void readRejectsMissingHost() throws IOException {
        Path file = writeFile("http:///file.zip\n");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> UrlListReader.read(file));
        assertTrue(error.getMessage().contains("Строка 1"));
    }

    @Test
    @DisplayName("Пустой файл")
    void readRejectsEmptyFile() throws IOException {
        Path file = writeFile("\n# только комментарий\n   \n");

        assertThrows(IllegalArgumentException.class, () -> UrlListReader.read(file));
    }

    private Path writeFile(String content) throws IOException {
        Path file = tempDir.resolve("urls.txt");
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }
}
