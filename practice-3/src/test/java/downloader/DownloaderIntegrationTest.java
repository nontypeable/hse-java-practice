package downloader;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Сквозные тесты запуска {@link Main} на локальном тестовом http-сервере.
 *
 * <p>Проверяются полный путь от файла со списком URL до скачанных файлов, JSON-отчёта,
 * кодов возврата и обработки консольных команд отмены и выхода.
 */
class DownloaderIntegrationTest {

    @TempDir
    Path tempDir;

    private TestHttpServer server;
    private Path outputDir;
    private Path reportFile;

    @BeforeEach
    void setUp() {
        server = new TestHttpServer();
        outputDir = tempDir.resolve("downloads");
        reportFile = tempDir.resolve("report.json");
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    /**
     * Проверка: несколько разных файлов скачиваются, отчёт и сводка содержат успех по всем.
     */
    @DisplayName("Успешная загрузка нескольких файлов с отчётом")
    @Test
    @Timeout(15)
    void downloadsSeveralFiles() throws Exception {
        Path urlsFile = writeUrls(List.of(
            server.url("/ok"),
            server.url("/big"),
            server.url("/chunked"),
            server.url("/redirect")
        ));

        RunResult result = runMain("",
            "--input", urlsFile.toString(),
            "--output-dir", outputDir.toString(),
            "--plain",
            "--max-concurrent", "2",
            "--timeout", "10",
            "--report", reportFile.toString());

        assertEquals(0, result.code(), result.err());
        assertEquals(TestHttpServer.OK_BODY, Files.readString(outputDir.resolve("ok"), StandardCharsets.UTF_8));
        assertEquals(TestHttpServer.CHUNKED_BODY, Files.readString(outputDir.resolve("chunked"), StandardCharsets.UTF_8));
        assertEquals(TestHttpServer.OK_BODY, Files.readString(outputDir.resolve("redirect"), StandardCharsets.UTF_8));
        assertBigFile(outputDir.resolve("big"));
        assertNoPartFiles(outputDir);

        assertTrue(Files.exists(reportFile));
        String report = Files.readString(reportFile, StandardCharsets.UTF_8);
        assertTrue(report.contains("\"success\": 4"));
        assertTrue(report.contains("\"failed\": 0"));
        assertTrue(report.contains("\"cancelled\": 0"));
        assertEquals(4, count(report, "\"status\": \"SUCCESS\""));
        assertTrue(report.contains(server.url("/ok")));
        assertTrue(report.contains(server.url("/big")));
        assertTrue(report.contains(server.url("/chunked")));
        assertTrue(report.contains(server.url("/redirect")));
        assertTrue(report.contains("ok"));
        assertTrue(report.contains("big"));
        assertTrue(report.contains("chunked"));
        assertTrue(report.contains("redirect"));
        assertTrue(result.out().contains("Итог: всего 4, успешно 4"));
    }

    /**
     * Проверка: 404 и исчерпанные 503 дают код 1, по одной попытке и без лишних файлов.
     */
    @DisplayName("Постоянная ошибка и исчерпанные повторы завершаются кодом 1")
    @Test
    @Timeout(15)
    void failsOnPermanentErrorAndExhaustedRetries() throws Exception {
        Path urlsFile = writeUrls(List.of(
            server.url("/ok"),
            server.url("/notfound"),
            server.url("/always503")
        ));

        RunResult result = runMain("",
            "--input", urlsFile.toString(),
            "--output-dir", outputDir.toString(),
            "--plain",
            "--retries", "0",
            "--timeout", "10",
            "--report", reportFile.toString());

        assertEquals(1, result.code());
        assertEquals(TestHttpServer.OK_BODY, Files.readString(outputDir.resolve("ok"), StandardCharsets.UTF_8));
        assertFalse(Files.exists(outputDir.resolve("notfound")));
        assertFalse(Files.exists(outputDir.resolve("always503")));
        assertNoPartFiles(outputDir);

        String report = Files.readString(reportFile, StandardCharsets.UTF_8);
        assertTrue(report.contains("\"success\": 1"));
        assertTrue(report.contains("\"failed\": 2"));
        assertTrue(report.contains("\"cancelled\": 0"));
        assertTrue(report.contains("\"httpStatus\": 404"));
        assertTrue(report.contains("\"httpStatus\": 503"));
        assertEquals(3, count(report, "\"attempts\": 1"));
    }

    /**
     * Проверка: временная ошибка /flaky повторяется нужное число раз и в итоге скачивается.
     */
    @DisplayName("Повтор временной ошибки доводит загрузку до успеха")
    @Test
    @Timeout(15)
    void retriesFlakyEndpoint() throws Exception {
        Path urlsFile = writeUrls(List.of(server.url("/flaky?id=e2e&fail=2")));

        RunResult result = runMain("",
            "--input", urlsFile.toString(),
            "--output-dir", outputDir.toString(),
            "--plain",
            "--retries", "2",
            "--max-concurrent", "1",
            "--timeout", "10",
            "--report", reportFile.toString());

        assertEquals(0, result.code(), result.err());
        assertEquals("ok after retry", Files.readString(outputDir.resolve("flaky"), StandardCharsets.UTF_8));
        assertTrue(server.hits("/flaky") >= 3);
        String report = Files.readString(reportFile, StandardCharsets.UTF_8);
        assertTrue(report.contains("\"attempts\": 3"));
        assertTrue(report.contains("\"success\": 1"));
        assertEquals(1, count(report, "\"status\": \"SUCCESS\""));
        assertNoPartFiles(outputDir);
    }

    /**
     * Проверка: при --max-concurrent 2 загрузки идут параллельно, но лимит не превышается.
     */
    @DisplayName("Лимит параллельности соблюдается и реально используется")
    @Test
    @Timeout(15)
    void respectsConcurrencyLimit() throws Exception {
        Path urlsFile = writeUrls(List.of(
            server.url("/concurrency"),
            server.url("/concurrency"),
            server.url("/concurrency"),
            server.url("/concurrency"),
            server.url("/concurrency"),
            server.url("/concurrency")
        ));

        RunResult result = runMain("",
            "--input", urlsFile.toString(),
            "--output-dir", outputDir.toString(),
            "--plain",
            "--max-concurrent", "2",
            "--timeout", "10");

        assertEquals(0, result.code(), result.err());
        List<Path> files;
        try (Stream<Path> stream = Files.list(outputDir)) {
            files = stream.toList();
        }
        assertEquals(6, files.size());
        for (Path file : files) {
            assertEquals("ok", Files.readString(file, StandardCharsets.UTF_8));
        }
        assertTrue(server.maxConcurrent() <= 2);
        assertTrue(server.maxConcurrent() >= 2);
    }

    /**
     * Проверка: без аргументов, с плохим файлом URL и с пустым списком код 2, а --help выводит справку.
     */
    @DisplayName("Ошибки аргументов и входа дают код 2, справка — код 0")
    @Test
    void handlesArgumentAndInputErrors() throws Exception {
        RunResult noArgs = runMain("");
        assertEquals(2, noArgs.code());
        assertFalse(noArgs.err().isBlank());

        RunResult missingFile = runMain("", "--input", tempDir.resolve("nope.txt").toString());
        assertEquals(2, missingFile.code());
        assertFalse(missingFile.err().isBlank());

        Path commentsOnly = writeUrls(List.of("# только комментарий", "   "));
        RunResult emptyList = runMain("", "--input", commentsOnly.toString());
        assertEquals(2, emptyList.code());
        assertFalse(emptyList.err().isBlank());

        RunResult help = runMain("", "--help");
        assertEquals(0, help.code());
        assertTrue(help.out().contains("Использование"));
        assertTrue(help.out().contains("--input"));
    }

    /**
     * Проверка: команда cancel 2 отменяет ожидающую задачу, пока первая ещё качается.
     */
    @DisplayName("Команда cancel отменяет задачу по идентификатору")
    @Test
    @Timeout(15)
    void cancelsTaskByCommand() throws Exception {
        Path urlsFile = writeUrls(List.of(
            server.url("/slow?ms=1500"),
            server.url("/ok")
        ));

        RunResult result = runMain("cancel 2\n",
            "--input", urlsFile.toString(),
            "--output-dir", outputDir.toString(),
            "--plain",
            "--max-concurrent", "1",
            "--timeout", "10",
            "--report", reportFile.toString());

        assertEquals(1, result.code());
        assertTrue(result.out().contains("Задача 2 отменена"));
        assertEquals(TestHttpServer.SLOW_TOTAL, Files.size(outputDir.resolve("slow")));
        assertFalse(Files.exists(outputDir.resolve("ok")));
        assertNoPartFiles(outputDir);

        String report = Files.readString(reportFile, StandardCharsets.UTF_8);
        assertTrue(report.contains("\"success\": 1"));
        assertTrue(report.contains("\"cancelled\": 1"));
        assertTrue(report.contains("\"status\": \"SUCCESS\""));
        assertTrue(report.contains("\"status\": \"CANCELLED\""));
        assertTrue(report.contains(server.url("/ok")));
    }

    /**
     * Проверка: команда quit отменяет незавершённую загрузку, пишет отчёт и возвращает код 1.
     */
    @DisplayName("Команда quit отменяет загрузку и сохраняет отчёт")
    @Test
    @Timeout(15)
    void quitsAndWritesReport() throws Exception {
        Path urlsFile = writeUrls(List.of(server.url("/slow?ms=1500")));

        RunResult result = runMain("quit\n",
            "--input", urlsFile.toString(),
            "--output-dir", outputDir.toString(),
            "--plain",
            "--timeout", "10",
            "--report", reportFile.toString());

        assertEquals(1, result.code());
        assertTrue(result.out().contains("Завершение работы"));
        assertFalse(Files.exists(outputDir.resolve("slow")));
        assertNoPartFiles(outputDir);

        assertTrue(Files.exists(reportFile));
        String report = Files.readString(reportFile, StandardCharsets.UTF_8);
        assertTrue(report.contains("\"success\": 0"));
        assertTrue(report.contains("\"cancelled\": 1"));
        assertTrue(report.contains("\"failed\": 0"));
        assertTrue(report.contains("\"status\": \"CANCELLED\""));
        assertTrue(report.contains(server.url("/slow?ms=1500")));
    }

    /**
     * Проверка: --timeout обрывает медленное тело ответа и попадает в отчёт как FAILED.
     */
    @DisplayName("Таймаут CLI обрывает медленное тело и попадает в отчёт")
    @Test
    @Timeout(15)
    void timesOutSlowBodyByCliTimeout() throws Exception {
        Path urlsFile = writeUrls(List.of(server.url("/slow?ms=3000")));
        long start = System.nanoTime();

        RunResult result = runMain("",
            "--input", urlsFile.toString(),
            "--output-dir", outputDir.toString(),
            "--plain",
            "--timeout", "1",
            "--retries", "0",
            "--report", reportFile.toString());

        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;
        assertEquals(1, result.code());
        assertTrue(elapsedMillis < 2800);
        assertFalse(Files.exists(outputDir.resolve("slow")));
        assertNoPartFiles(outputDir);

        assertTrue(Files.exists(reportFile));
        String report = Files.readString(reportFile, StandardCharsets.UTF_8);
        assertTrue(report.contains("\"failed\": 1"));
        assertTrue(report.contains("\"success\": 0"));
        assertTrue(report.contains("\"status\": \"FAILED\""));
        assertTrue(report.contains("\"httpStatus\": null"));
        assertTrue(report.toLowerCase(Locale.ROOT).contains("таймаут"));
    }

    private Path writeUrls(List<String> urls) throws IOException {
        Path file = tempDir.resolve("urls-" + System.nanoTime() + ".txt");
        StringBuilder builder = new StringBuilder();
        for (String url : urls) {
            builder.append(url).append('\n');
        }
        Files.writeString(file, builder.toString(), StandardCharsets.UTF_8);
        return file;
    }

    private RunResult runMain(String stdin, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = Main.run(args,
            new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)),
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));
        return new RunResult(code,
            out.toString(StandardCharsets.UTF_8),
            err.toString(StandardCharsets.UTF_8));
    }

    private void assertBigFile(Path file) throws IOException {
        assertTrue(Files.exists(file));
        byte[] data = Files.readAllBytes(file);
        assertEquals(TestHttpServer.BIG_SIZE, data.length);
        boolean matches = true;
        for (int i = 0; i < data.length; i++) {
            if (data[i] != (byte) (i % 251)) {
                matches = false;
                break;
            }
        }
        assertTrue(matches);
    }

    private void assertNoPartFiles(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            assertTrue(stream.noneMatch(path -> path.getFileName().toString().endsWith(".part")));
        }
    }

    private int count(String text, String needle) {
        int result = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            result++;
            index += needle.length();
        }
        return result;
    }

    private record RunResult(int code, String out, String err) {
    }
}
