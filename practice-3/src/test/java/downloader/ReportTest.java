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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReportTest {

    @Test
    @DisplayName("Отчёт считает статусы, байты и длительность")
    void fromCountsStatusesBytesAndDuration() {
        List<TaskSnapshot> snapshots = List.of(
                snapshot(1, TaskStatus.SUCCESS, 100, 100, 200, null, 50),
                snapshot(2, TaskStatus.FAILED, 30, -1, 500, "Ошибка", 70),
                snapshot(3, TaskStatus.CANCELLED, 0, -1, null, null, 0),
                snapshot(4, TaskStatus.SUCCESS, 200, 200, 200, null, 80));

        Report report = Report.from(snapshots, 1200);

        assertEquals(4, report.total());
        assertEquals(2, report.success());
        assertEquals(1, report.failed());
        assertEquals(1, report.cancelled());
        assertEquals(330, report.downloadedBytes());
        assertEquals(1200, report.durationMillis());
    }

    @Test
    @DisplayName("Текстовая сводка содержит итоги, данные задач и обрабатывает null")
    void formatTextContainsSummaryAndHandlesNulls() {
        List<TaskSnapshot> snapshots = List.of(
                snapshot(1, TaskStatus.SUCCESS, 100, 100, 200, null, 50),
                snapshot(2, TaskStatus.FAILED, 20, -1, null, "Файл не найден", 70));

        Report report = Report.from(snapshots, 1500);
        String text = report.formatText();

        assertTrue(text.contains("всего 2"));
        assertTrue(text.contains("успешно 1"));
        assertTrue(text.contains("с ошибкой 1"));
        assertTrue(text.contains("отменено 0"));
        assertTrue(text.contains("120 байт"));
        assertTrue(text.contains("1500 мс"));
        assertTrue(text.contains("#1"));
        assertTrue(text.contains("SUCCESS"));
        assertTrue(text.contains("HTTP 200"));
        assertTrue(text.contains("попытки 1/3"));
        assertTrue(text.contains("100/100 байт"));
        assertTrue(text.contains("downloads/file1"));
        assertTrue(text.contains("#2"));
        assertTrue(text.contains("FAILED"));
        assertTrue(text.contains("HTTP -"));
        assertTrue(text.contains("20/? байт"));
        assertTrue(text.contains("ошибка: Файл не найден"));
        assertFalse(text.contains("ошибка: null"));
    }

    @Test
    @DisplayName("JSON содержит поля, null и экранирует специальные символы")
    void toJsonContainsFieldsNullsAndEscapesSpecialCharacters() {
        TaskSnapshot failed = new TaskSnapshot(
                2,
                "https://example.com/a\"b\\c\nd\te\u001F",
                Path.of("downloads/файл 2.txt"),
                TaskStatus.FAILED,
                20,
                -1,
                2,
                3,
                null,
                "Ошибка: \"нет\"\nподробности \\ путь\r\t",
                70);
        TaskSnapshot success = snapshot(1, TaskStatus.SUCCESS, 100, 100, 200, null, 50);

        Report report = Report.from(List.of(success, failed), 1500);
        String json = report.toJson();

        assertTrue(json.contains("\"total\": 2"));
        assertTrue(json.contains("\"success\": 1"));
        assertTrue(json.contains("\"failed\": 1"));
        assertTrue(json.contains("\"cancelled\": 0"));
        assertTrue(json.contains("\"downloadedBytes\": 120"));
        assertTrue(json.contains("\"durationMillis\": 1500"));
        assertTrue(json.contains("\"id\": 1"));
        assertTrue(json.contains("\"url\": \"https://example.com/file1\""));
        assertTrue(json.contains("\"file\": \"downloads/file1\""));
        assertTrue(json.contains("\"status\": \"SUCCESS\""));
        assertTrue(json.contains("\"httpStatus\": 200"));
        assertTrue(json.contains("\"bytes\": 100"));
        assertTrue(json.contains("\"attempts\": 1"));
        assertTrue(json.contains("\"error\": null"));
        assertTrue(json.contains("\"httpStatus\": null"));
        assertTrue(json.contains(
                "\"url\": \"https://example.com/a\\\"b\\\\c\\nd\\te\\u001F\""));
        assertTrue(json.contains("\"file\": \"downloads/файл 2.txt\""));
        assertTrue(json.contains(
                "\"error\": \"Ошибка: \\\"нет\\\"\\nподробности \\\\ путь\\r\\t\""));
    }

    @Test
    @DisplayName("writeJson создаёт каталоги и записывает то же содержимое, что toJson")
    void writeJsonCreatesDirectoriesAndWritesContent(@TempDir Path tempDir) throws IOException {
        TaskSnapshot snapshot = new TaskSnapshot(
                1,
                "https://example.com/файл",
                Path.of("downloads/файл.txt"),
                TaskStatus.FAILED,
                15,
                -1,
                1,
                2,
                404,
                "Не найдено",
                25);
        Report report = Report.from(List.of(snapshot), 300);
        Path file = tempDir.resolve("reports/nested/report.json");

        report.writeJson(file);

        assertTrue(Files.exists(file));
        String content = Files.readString(file, StandardCharsets.UTF_8);
        assertEquals(report.toJson(), content);
        assertTrue(content.contains("\"error\": \"Не найдено\""));
    }

    @Test
    @DisplayName("Пустой список задач даёт нулевые итоги и пустой массив tasks")
    void emptyReportHasZerosAndEmptyTasks() {
        Report report = Report.from(List.of(), 0);

        assertEquals(0, report.total());
        assertEquals(0, report.success());
        assertEquals(0, report.failed());
        assertEquals(0, report.cancelled());
        assertEquals(0, report.downloadedBytes());
        assertEquals(0, report.durationMillis());
        assertTrue(report.formatText().contains("всего 0"));
        String json = report.toJson();
        assertTrue(json.contains("\"total\": 0"));
        assertTrue(json.contains("\"tasks\": []"));
    }

    private static TaskSnapshot snapshot(
            int id,
            TaskStatus status,
            long downloadedBytes,
            long totalBytes,
            Integer httpStatus,
            String error,
            long durationMillis) {
        return new TaskSnapshot(
                id,
                "https://example.com/file" + id,
                Path.of("downloads/file" + id),
                status,
                downloadedBytes,
                totalBytes,
                1,
                3,
                httpStatus,
                error,
                durationMillis);
    }
}
