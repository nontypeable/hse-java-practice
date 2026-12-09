package downloader;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Тестирование подбора имён файлов: очистка, декодирование и разрешение коллизий.
 */
class FileNamingTest {

    @TempDir
    Path tempDir;

    private Path outputDir;

    @BeforeEach
    void setUp() {
        outputDir = tempDir.resolve("downloads");
    }

    /**
     * Проверка: обычные URL сохраняют свои имена, query отбрасывается.
     */
    @DisplayName("Обычные URL сохраняют имена, query отбрасывается")
    @Test
    void keepsSimpleNamesAndDropsQuery() {
        List<Path> paths = FileNaming.assignOutputPaths(List.of(
            "https://example.com/files/report.pdf?token=123",
            "http://example.com/photo.jpg#top"
        ), outputDir);

        assertEquals(outputDir.resolve("report.pdf"), paths.get(0));
        assertEquals(outputDir.resolve("photo.jpg"), paths.get(1));
    }

    /**
     * Проверка: %-кодировка пробелов и кириллицы раскодируется в нормальное имя.
     */
    @DisplayName("Процентная кодировка раскодируется в читаемое имя")
    @Test
    void decodesPercentEncodedNames() {
        List<Path> paths = FileNaming.assignOutputPaths(List.of(
            "https://example.com/my%20file.txt",
            "https://example.com/%D0%BF%D1%80%D0%B8%D0%B2%D0%B5%D1%82.txt"
        ), outputDir);

        assertEquals(outputDir.resolve("my file.txt"), paths.get(0));
        assertEquals(outputDir.resolve("привет.txt"), paths.get(1));
    }

    /**
     * Проверка: пустой путь, корень и имя из точек заменяются на file_id.bin.
     */
    @DisplayName("Пустое имя или одни точки дают запасное имя")
    @Test
    void usesFallbackForEmptyNames() {
        List<Path> paths = FileNaming.assignOutputPaths(List.of(
            "https://example.com",
            "https://example.com/",
            "https://example.com/...",
            "https://example.com/a/.."
        ), outputDir);

        assertEquals(outputDir.resolve("file_1.bin"), paths.get(0));
        assertEquals(outputDir.resolve("file_2.bin"), paths.get(1));
        assertEquals(outputDir.resolve("file_3.bin"), paths.get(2));
        assertEquals(outputDir.resolve("file_4.bin"), paths.get(3));
    }

    /**
     * Проверка: одинаковые имена получают суффиксы _2, _3 перед расширением.
     */
    @DisplayName("Коллизии имён нумеруются перед расширением")
    @Test
    void numbersDuplicateNames() {
        List<Path> paths = FileNaming.assignOutputPaths(List.of(
            "https://a.example.com/photo.jpg",
            "https://b.example.com/photo.jpg",
            "https://c.example.com/photo.jpg",
            "https://d.example.com/readme",
            "https://e.example.com/readme"
        ), outputDir);

        assertEquals(outputDir.resolve("photo.jpg"), paths.get(0));
        assertEquals(outputDir.resolve("photo_2.jpg"), paths.get(1));
        assertEquals(outputDir.resolve("photo_3.jpg"), paths.get(2));
        assertEquals(outputDir.resolve("readme"), paths.get(3));
        assertEquals(outputDir.resolve("readme_2"), paths.get(4));
    }

    /**
     * Проверка: недопустимые символы заменяются на подчёркивания, края обрезаются.
     */
    @DisplayName("Недопустимые символы заменяются на подчёркивания")
    @Test
    void replacesInvalidCharacters() {
        assertEquals("a_b_c_d_e_f_g_h_.txt", FileNaming.sanitize("a<b>c:d\"e|f?g\\h*.txt", 1));
        assertEquals("name.txt", FileNaming.sanitize("  name.txt.. ", 1));
        assertEquals("ab_cd.txt", FileNaming.sanitize("ab\u0001cd.txt", 1));
    }

    /**
     * Проверка: слишком длинное имя подрезается до 100 символов с сохранением расширения.
     */
    @DisplayName("Длинное имя подрезается до ста символов")
    @Test
    void limitsLongNames() {
        String longName = "a".repeat(150) + ".tar";

        List<Path> paths = FileNaming.assignOutputPaths(
            List.of("https://example.com/" + longName), outputDir);

        String fileName = paths.get(0).getFileName().toString();
        assertTrue(fileName.length() <= 100);
        assertTrue(fileName.endsWith(".tar"));
        assertEquals("a".repeat(96) + ".tar", fileName);
    }

    /**
     * Проверка: partPath добавляет .part рядом с целевым файлом.
     */
    @DisplayName("Временный файл получается дописыванием .part")
    @Test
    void buildsPartPath() {
        Path target = outputDir.resolve("photo.jpg");

        assertEquals(outputDir.resolve("photo.jpg.part"), FileNaming.partPath(target));
        assertEquals(Path.of("photo.jpg.part"), FileNaming.partPath(Path.of("photo.jpg")));
    }
}
