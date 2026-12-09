package downloader;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OptionsTest {

    @Test
    @DisplayName("Значения по умолчанию при указании только --input")
    void parseUsesDefaults() {
        Options options = Options.parse(new String[]{"--input", "urls.txt"});

        assertEquals(Path.of("urls.txt"), options.inputFile());
        assertEquals(Path.of("downloads"), options.outputDir());
        assertEquals(4, options.maxConcurrent());
        assertEquals(3, options.retries());
        assertEquals(30, options.timeoutSeconds());
        assertNull(options.reportFile());
        assertFalse(options.plainOutput());
    }

    @Test
    @DisplayName("Разбор всех параметров")
    void parseAllOptions() {
        Options options = Options.parse(new String[]{
                "--input", "list.txt",
                "--output-dir", "out",
                "--max-concurrent", "8",
                "--retries", "0",
                "--timeout", "5",
                "--report", "report.json",
                "--plain"
        });

        assertEquals(Path.of("list.txt"), options.inputFile());
        assertEquals(Path.of("out"), options.outputDir());
        assertEquals(8, options.maxConcurrent());
        assertEquals(0, options.retries());
        assertEquals(5, options.timeoutSeconds());
        assertEquals(Path.of("report.json"), options.reportFile());
        assertTrue(options.plainOutput());
    }

    @Test
    @DisplayName("Нет обязательного параметра --input")
    void parseRequiresInput() {
        assertThrows(IllegalArgumentException.class, () -> Options.parse(new String[]{"--plain"}));
        assertThrows(IllegalArgumentException.class, () -> Options.parse(new String[0]));
    }

    @Test
    @DisplayName("Неизвестный параметр")
    void parseRejectsUnknownOption() {
        assertThrows(IllegalArgumentException.class,
                () -> Options.parse(new String[]{"--input", "urls.txt", "--unknown"}));
    }

    @Test
    @DisplayName("Отсутствует значение параметра")
    void parseRejectsMissingValue() {
        assertThrows(IllegalArgumentException.class, () -> Options.parse(new String[]{"--input"}));
        assertThrows(IllegalArgumentException.class,
                () -> Options.parse(new String[]{"--input", "urls.txt", "--output-dir"}));
        assertThrows(IllegalArgumentException.class,
                () -> Options.parse(new String[]{"--input", "urls.txt", "--timeout", "--plain"}));
    }

    @Test
    @DisplayName("Нечисловое значение числового параметра")
    void parseRejectsNonNumericValue() {
        assertThrows(IllegalArgumentException.class,
                () -> Options.parse(new String[]{"--input", "urls.txt", "--retries", "abc"}));
        assertThrows(IllegalArgumentException.class,
                () -> Options.parse(new String[]{"--input", "urls.txt", "--max-concurrent", "1.5"}));
        assertThrows(IllegalArgumentException.class,
                () -> Options.parse(new String[]{"--input", "urls.txt", "--timeout", ""}));
    }

    @Test
    @DisplayName("Недопустимые значения числовых параметров")
    void parseRejectsOutOfRangeValues() {
        assertThrows(IllegalArgumentException.class,
                () -> Options.parse(new String[]{"--input", "urls.txt", "--max-concurrent", "0"}));
        assertThrows(IllegalArgumentException.class,
                () -> Options.parse(new String[]{"--input", "urls.txt", "--retries", "-1"}));
        assertThrows(IllegalArgumentException.class,
                () -> Options.parse(new String[]{"--input", "urls.txt", "--timeout", "0"}));
    }

    @Test
    @DisplayName("Справка содержит все параметры")
    void usageListsOptions() {
        String usage = Options.usage();

        assertTrue(usage.contains("--input"));
        assertTrue(usage.contains("--output-dir"));
        assertTrue(usage.contains("--max-concurrent"));
        assertTrue(usage.contains("--retries"));
        assertTrue(usage.contains("--timeout"));
        assertTrue(usage.contains("--report"));
        assertTrue(usage.contains("--plain"));
        assertTrue(usage.contains("--help"));
    }
}
