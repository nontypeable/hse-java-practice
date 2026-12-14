package downloader;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Тестирование HTTP-загрузчика на локальном тестовом сервере.
 */
class HttpTransferTest {

    @TempDir
    Path tempDir;

    private TestHttpServer server;
    private HttpTransfer transfer;

    @BeforeEach
    void setUp() {
        server = new TestHttpServer();
        transfer = new HttpTransfer(5);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    /**
     * Проверка: обычный файл скачивается целиком, временный .part исчезает.
     */
    @DisplayName("Успешная загрузка сохраняет файл и убирает .part")
    @Test
    void downloadsOkFile() throws Exception {
        Path target = tempDir.resolve("ok.txt");
        List<long[]> progress = new ArrayList<>();
        ProgressListener listener = (downloaded, total) -> progress.add(new long[]{downloaded, total});

        TransferResult result = transfer.transfer(
            new TaskSpec(1, server.url("/ok"), target), new CancelToken(), listener);

        assertEquals(Outcome.SUCCESS, result.outcome());
        assertEquals(200, result.httpStatus());
        assertEquals(TestHttpServer.OK_BODY, Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(Files.exists(FileNaming.partPath(target)));
        assertEquals(0, progress.getFirst()[0]);
        assertEquals(TestHttpServer.OK_BODY.length(), progress.getLast()[0]);
        assertEquals(TestHttpServer.OK_BODY.length(), progress.getLast()[1]);
    }

    /**
     * Проверка: большой файл приходит полностью, прогресс доходит до 1 МБ.
     */
    @DisplayName("Большой файл скачивается полностью с прогрессом до конца")
    @Test
    void downloadsBigFile() throws Exception {
        Path target = tempDir.resolve("sub").resolve("big.bin");
        AtomicLong lastDownloaded = new AtomicLong();
        AtomicLong lastTotal = new AtomicLong();
        ProgressListener listener = (downloaded, total) -> {
            lastDownloaded.set(downloaded);
            lastTotal.set(total);
        };

        TransferResult result = transfer.transfer(
            new TaskSpec(1, server.url("/big"), target), new CancelToken(), listener);

        assertEquals(Outcome.SUCCESS, result.outcome());
        byte[] data = Files.readAllBytes(target);
        assertEquals(TestHttpServer.BIG_SIZE, data.length);
        boolean matches = true;
        for (int i = 0; i < data.length; i++) {
            if (data[i] != (byte) (i % 251)) {
                matches = false;
                break;
            }
        }
        assertTrue(matches);
        assertEquals(TestHttpServer.BIG_SIZE, lastDownloaded.get());
        assertEquals(TestHttpServer.BIG_SIZE, lastTotal.get());
        assertFalse(Files.exists(FileNaming.partPath(target)));
    }

    /**
     * Проверка: ответ без Content-Length сохраняется, total в прогрессе равен -1.
     */
    @DisplayName("Chunked-ответ сохраняется с неизвестным размером")
    @Test
    void downloadsChunkedResponse() throws Exception {
        Path target = tempDir.resolve("chunked.txt");
        List<Long> totals = new ArrayList<>();
        List<Long> downloaded = new ArrayList<>();
        ProgressListener listener = (done, total) -> {
            downloaded.add(done);
            totals.add(total);
        };

        TransferResult result = transfer.transfer(
            new TaskSpec(1, server.url("/chunked"), target), new CancelToken(), listener);

        assertEquals(Outcome.SUCCESS, result.outcome());
        assertEquals(TestHttpServer.CHUNKED_BODY, Files.readString(target, StandardCharsets.UTF_8));
        assertTrue(totals.stream().allMatch(total -> total == -1L));
        assertEquals((long) TestHttpServer.CHUNKED_BODY.length(), downloaded.getLast());
    }

    /**
     * Проверка: редирект 302 прозрачно ведёт на /ok.
     */
    @DisplayName("Редирект перенаправляет на итоговый файл")
    @Test
    void followsRedirect() throws Exception {
        Path target = tempDir.resolve("redirect.txt");

        TransferResult result = transfer.transfer(
            new TaskSpec(1, server.url("/redirect"), target), new CancelToken(), (a, b) -> { });

        assertEquals(Outcome.SUCCESS, result.outcome());
        assertEquals(200, result.httpStatus());
        assertEquals(TestHttpServer.OK_BODY, Files.readString(target, StandardCharsets.UTF_8));
        assertEquals(1, server.hits("/ok"));
    }

    /**
     * Проверка: 404 — постоянная ошибка, файл и .part не создаются.
     */
    @DisplayName("Ответ 404 даёт постоянную ошибку без файлов")
    @Test
    void treatsNotFoundAsPermanentError() throws Exception {
        Path target = tempDir.resolve("missing.txt");

        TransferResult result = transfer.transfer(
            new TaskSpec(1, server.url("/notfound"), target), new CancelToken(), (a, b) -> { });

        assertEquals(Outcome.PERMANENT_ERROR, result.outcome());
        assertEquals(404, result.httpStatus());
        assertFalse(Files.exists(target));
        assertFalse(Files.exists(FileNaming.partPath(target)));
    }

    /**
     * Проверка: 503 — временная ошибка с шагом 503.
     */
    @DisplayName("Ответ 503 считается временной ошибкой")
    @Test
    void treats503AsTransientError() throws Exception {
        Path target = tempDir.resolve("busy.txt");

        TransferResult result = transfer.transfer(
            new TaskSpec(1, server.url("/always503"), target), new CancelToken(), (a, b) -> { });

        assertEquals(Outcome.TRANSIENT_ERROR, result.outcome());
        assertEquals(503, result.httpStatus());
        assertEquals(null, result.retryAfterSeconds());
        assertEquals(1, server.hits("/always503"));
    }

    /**
     * Проверка: 429 с Retry-After: 1 даёт временную ошибку и задержку 1 секунда.
     */
    @DisplayName("Заголовок Retry-After разбирается в секунды")
    @Test
    void parsesRetryAfterHeader() throws Exception {
        Path target = tempDir.resolve("limited.txt");

        TransferResult result = transfer.transfer(
            new TaskSpec(1, server.url("/retry-after"), target), new CancelToken(), (a, b) -> { });

        assertEquals(Outcome.TRANSIENT_ERROR, result.outcome());
        assertEquals(429, result.httpStatus());
        assertEquals(1L, result.retryAfterSeconds());
        assertFalse(Files.exists(target));
        assertFalse(Files.exists(FileNaming.partPath(target)));
    }

    /**
     * Проверка: медленные заголовки дольше таймаута дают временную сетевую ошибку.
     */
    @DisplayName("Таймаут ожидания заголовков даёт временную ошибку")
    @Test
    void timesOutOnSlowHeaders() throws Exception {
        Path target = tempDir.resolve("slow.txt");
        HttpTransfer fastTimeout = new HttpTransfer(1);

        TransferResult result = fastTimeout.transfer(
            new TaskSpec(1, server.url("/slow-headers?ms=1500"), target), new CancelToken(), (a, b) -> { });

        assertEquals(Outcome.TRANSIENT_ERROR, result.outcome());
        assertEquals(null, result.httpStatus());
        assertFalse(Files.exists(target));
        assertFalse(Files.exists(FileNaming.partPath(target)));
    }

    /**
     * Проверка: таймаут ограничивает чтение медленного тела, а не только ожидание заголовков.
     */
    @DisplayName("Таймаут прерывает медленное чтение тела ответа")
    @Test
    void timesOutOnSlowBody() throws Exception {
        Path target = tempDir.resolve("slow-body.bin");
        HttpTransfer fastTimeout = new HttpTransfer(1);
        long start = System.nanoTime();

        TransferResult result = fastTimeout.transfer(
            new TaskSpec(1, server.url("/slow?ms=3000"), target), new CancelToken(), (a, b) -> { });

        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;
        assertEquals(Outcome.TRANSIENT_ERROR, result.outcome());
        assertEquals(null, result.httpStatus());
        assertTrue(result.error() != null && result.error().toLowerCase(Locale.ROOT).contains("таймаут"));
        assertTrue(elapsedMillis < 2500);
        assertFalse(Files.exists(target));
        assertFalse(Files.exists(FileNaming.partPath(target)));
    }

    /**
     * Проверка: обычная загрузка успевает завершиться при таймауте в пару секунд.
     */
    @DisplayName("Обычная загрузка проходит с таймаутом две секунды")
    @Test
    void downloadsOkWithShortTimeout() throws Exception {
        Path target = tempDir.resolve("ok-short.txt");
        HttpTransfer shortTimeout = new HttpTransfer(2);

        TransferResult result = shortTimeout.transfer(
            new TaskSpec(1, server.url("/ok"), target), new CancelToken(), (a, b) -> { });

        assertEquals(Outcome.SUCCESS, result.outcome());
        assertEquals(200, result.httpStatus());
        assertEquals(TestHttpServer.OK_BODY, Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(Files.exists(FileNaming.partPath(target)));
    }

    /**
     * Проверка: отмена во время медленной загрузки возвращает CANCELLED и не оставляет файлов.
     */
    @DisplayName("Отмена во время загрузки удаляет временный и целевой файлы")
    @Test
    void cancelsSlowDownload() throws Exception {
        Path target = tempDir.resolve("slow.bin");
        CancelToken token = new CancelToken();
        AtomicBoolean started = new AtomicBoolean(false);
        AtomicInteger cancelThreadStarted = new AtomicInteger();
        ProgressListener listener = (downloaded, total) -> {
            if (downloaded > 0 && started.compareAndSet(false, true)) {
                Thread canceller = new Thread(token::cancel, "test-canceller");
                canceller.setDaemon(true);
                canceller.start();
                cancelThreadStarted.incrementAndGet();
            }
        };

        TransferResult result = transfer.transfer(
            new TaskSpec(1, server.url("/slow?ms=2000"), target), token, listener);

        assertEquals(Outcome.CANCELLED, result.outcome());
        assertEquals(1, cancelThreadStarted.get());
        assertTrue(token.isCancelled());
        assertFalse(Files.exists(target));
        assertFalse(Files.exists(FileNaming.partPath(target)));
    }

    /**
     * Проверка: битый URL сразу даёт постоянную ошибку.
     */
    @DisplayName("Некорректный URL даёт постоянную ошибку")
    @Test
    void rejectsInvalidUrl() throws Exception {
        Path target = tempDir.resolve("bad.txt");

        TransferResult result = transfer.transfer(
            new TaskSpec(1, "http://bad host/файл", target), new CancelToken(), (a, b) -> { });

        assertEquals(Outcome.PERMANENT_ERROR, result.outcome());
        assertEquals(null, result.httpStatus());
        assertFalse(Files.exists(target));
        assertFalse(Files.exists(FileNaming.partPath(target)));
    }

    /**
     * Проверка: Retry-After в виде HTTP-даты из будущего и из прошлого разбирается корректно.
     */
    @DisplayName("Retry-After поддерживает HTTP-дату")
    @Test
    void parsesRetryAfterDate() {
        String future = DateTimeFormatter.RFC_1123_DATE_TIME.format(
            ZonedDateTime.now(ZoneOffset.UTC).plusSeconds(10));
        String past = DateTimeFormatter.RFC_1123_DATE_TIME.format(
            ZonedDateTime.now(ZoneOffset.UTC).minusSeconds(30));

        Long futureSeconds = HttpTransfer.parseRetryAfter(future);
        assertTrue(futureSeconds != null && futureSeconds >= 8 && futureSeconds <= 10);
        assertEquals(null, HttpTransfer.parseRetryAfter(past));
        assertEquals(null, HttpTransfer.parseRetryAfter("не дата"));
        assertEquals(null, HttpTransfer.parseRetryAfter(null));
        assertEquals(120L, HttpTransfer.parseRetryAfter(" 120 "));
    }
}
