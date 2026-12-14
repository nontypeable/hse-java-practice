package downloader;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Скачивание файла по HTTP с помощью {@link HttpClient}.
 *
 * <p>Алгоритм: файл качается во временный {@code <имя>.part}, чтобы при обрыве или отмене не
 * оставлять битый целевой файл. Поток ответа регистрируется в {@link CancelToken}, поэтому
 * отмена закрывает соединение и прерывает чтение. Таймаут попытки действует на всё скачивание:
 * на чтение тела ставится watchdog в общем daemon-планировщике, который по дедлайну закрывает
 * поток ответа и помечает попытку как просроченную. После успешного чтения временный файл
 * атомарно переименовывается в целевой; при любой ошибке или отмене {@code .part} удаляется.
 * Ответы 408, 425, 429, 500, 502, 503 и 504 считаются временными, остальные не-2xx —
 * постоянными. Заголовок {@code Retry-After} разбирается как число секунд или HTTP-дата.
 */
public final class HttpTransfer implements Transfer {

    private static final int BUFFER_SIZE = 16 * 1024;
    private static final Set<Integer> TRANSIENT_STATUSES = Set.of(408, 425, 429, 500, 502, 503, 504);
    private static final String TIMEOUT_MESSAGE = "Превышен таймаут чтения ответа";
    private static final ScheduledExecutorService TIMEOUT_SCHEDULER = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "http-timeout");
        thread.setDaemon(true);
        return thread;
    });

    private final HttpClient client;
    private final Duration timeout;

    /**
     * Создаёт загрузчик с указанным таймаутом соединения и запроса.
     *
     * @param timeoutSeconds таймаут в секундах, должен быть положительным
     */
    public HttpTransfer(int timeoutSeconds) {
        if (timeoutSeconds <= 0) {
            throw new IllegalArgumentException("Таймаут должен быть положительным: " + timeoutSeconds);
        }
        this.timeout = Duration.ofSeconds(timeoutSeconds);
        this.client = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(timeout)
            .build();
    }

    /**
     * Выполняет одну попытку скачивания.
     */
    @Override
    public TransferResult transfer(TaskSpec task, CancelToken token, ProgressListener listener) throws InterruptedException {
        Path target = task.outputFile();
        Path part = FileNaming.partPath(target);
        URI uri;
        try {
            uri = new URI(task.url());
        } catch (URISyntaxException e) {
            return TransferResult.permanentError(null, "Некорректный URL: " + describe(e));
        }

        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("User-Agent", "practice-3-downloader")
                .GET()
                .build();
        } catch (IllegalArgumentException e) {
            return TransferResult.permanentError(null, "Некорректный URL: " + describe(e));
        }

        try {
            preparePaths(target, part);
        } catch (IOException e) {
            return TransferResult.permanentError(null, "Не удалось подготовить файл: " + describe(e));
        }
        long deadlineNanos = System.nanoTime() + timeout.toNanos();

        HttpResponse<InputStream> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            deletePartQuietly(part);
            throw e;
        } catch (IOException e) {
            deletePartQuietly(part);
            if (token.isCancelled()) {
                return TransferResult.cancelled();
            }
            return TransferResult.transientError(null, describe(e), null);
        } catch (IllegalArgumentException e) {
            deletePartQuietly(part);
            return TransferResult.permanentError(null, "Некорректный URL: " + describe(e));
        }

        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            closeQuietly(response.body());
            deletePartQuietly(part);
            return statusResult(status, response.headers().firstValue("Retry-After").orElse(null));
        }
        return receiveBody(response, part, target, token, listener, status, deadlineNanos);
    }

    private void preparePaths(Path target, Path part) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.deleteIfExists(part);
    }

    private TransferResult statusResult(int status, String retryAfterHeader) {
        if (TRANSIENT_STATUSES.contains(status)) {
            return TransferResult.transientError(status, "HTTP " + status, parseRetryAfter(retryAfterHeader));
        }
        return TransferResult.permanentError(status, "HTTP " + status);
    }

    /**
     * Принимает тело ответа: ставит watchdog на остаток таймаута, пишет данные во временный
     * файл и при успехе переносит его на место целевого.
     */
    private TransferResult receiveBody(HttpResponse<InputStream> response, Path part, Path target,
                                       CancelToken token, ProgressListener listener, int status,
                                       long deadlineNanos) {
        long total = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
        listener.onProgress(0, total);
        AtomicBoolean timedOut = new AtomicBoolean(false);
        ScheduledFuture<?> watchdog = null;
        try (InputStream in = response.body()) {
            long remaining = deadlineNanos - System.nanoTime();
            if (remaining <= 0) {
                deletePartQuietly(part);
                if (token.isCancelled()) {
                    return TransferResult.cancelled();
                }
                return timeoutResult();
            }
            token.register(in);
            try {
                watchdog = TIMEOUT_SCHEDULER.schedule(() -> {
                    timedOut.set(true);
                    closeQuietly(in);
                }, remaining, TimeUnit.NANOSECONDS);
                OutputStream opened;
                try {
                    opened = Files.newOutputStream(part,
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
                } catch (IOException e) {
                    deletePartQuietly(part);
                    return TransferResult.permanentError(null, "Не удалось открыть временный файл: " + describe(e));
                }
                TransferResult copyResult;
                try (OutputStream out = opened) {
                    copyResult = copyBody(in, out, token, timedOut, deadlineNanos, listener, total);
                } catch (IOException e) {
                    deletePartQuietly(part);
                    return TransferResult.permanentError(null, "Ошибка записи файла: " + describe(e));
                }
                if (copyResult != null) {
                    deletePartQuietly(part);
                    return copyResult;
                }
            } finally {
                if (watchdog != null) {
                    watchdog.cancel(false);
                }
                token.unregister(in);
            }
        } catch (IOException e) {
            deletePartQuietly(part);
            if (token.isCancelled()) {
                return TransferResult.cancelled();
            }
            if (timedOut.get()) {
                return timeoutResult();
            }
            return TransferResult.transientError(null, describe(e), null);
        }
        if (token.isCancelled()) {
            deletePartQuietly(part);
            return TransferResult.cancelled();
        }
        if (timedOut.get()) {
            deletePartQuietly(part);
            return timeoutResult();
        }
        return finishMove(part, target, status);
    }

    /**
     * Переливает тело ответа в файл. Возвращает {@code null}, если чтение дошло до конца,
     * или готовый результат отмены/ошибки/таймаута.
     */
    private TransferResult copyBody(InputStream in, OutputStream out, CancelToken token,
                                    AtomicBoolean timedOut, long deadlineNanos,
                                    ProgressListener listener, long total) {
        byte[] buffer = new byte[BUFFER_SIZE];
        long downloaded = 0;
        while (true) {
            if (token.isCancelled()) {
                return TransferResult.cancelled();
            }
            if (isTimedOut(timedOut, deadlineNanos)) {
                return timeoutResult();
            }
            int read;
            try {
                read = in.read(buffer);
            } catch (IOException e) {
                if (token.isCancelled()) {
                    return TransferResult.cancelled();
                }
                if (isTimedOut(timedOut, deadlineNanos)) {
                    return timeoutResult();
                }
                return TransferResult.transientError(null, describe(e), null);
            }
            if (token.isCancelled()) {
                return TransferResult.cancelled();
            }
            if (read < 0) {
                return isTimedOut(timedOut, deadlineNanos) ? timeoutResult() : null;
            }
            if (isTimedOut(timedOut, deadlineNanos)) {
                return timeoutResult();
            }
            try {
                out.write(buffer, 0, read);
            } catch (IOException e) {
                return TransferResult.permanentError(null, "Ошибка записи файла: " + describe(e));
            }
            downloaded += read;
            listener.onProgress(downloaded, total);
        }
    }

    private static boolean isTimedOut(AtomicBoolean timedOut, long deadlineNanos) {
        return timedOut.get() || System.nanoTime() >= deadlineNanos;
    }

    private static TransferResult timeoutResult() {
        return TransferResult.transientError(null, TIMEOUT_MESSAGE, null);
    }

    private TransferResult finishMove(Path part, Path target, int status) {
        try {
            try {
                Files.move(part, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return TransferResult.success(status);
        } catch (IOException e) {
            deletePartQuietly(part);
            return TransferResult.permanentError(null, "Не удалось переместить файл: " + describe(e));
        }
    }

    /**
     * Разбирает заголовок Retry-After: число секунд или HTTP-дату в формате RFC 1123.
     *
     * @param header значение заголовка или {@code null}
     * @return задержка в секундах или {@code null}, если заголовок пустой, некорректный или в прошлом
     */
    static Long parseRetryAfter(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        String value = header.trim();
        try {
            long seconds = Long.parseLong(value);
            return seconds >= 0 ? seconds : null;
        } catch (NumberFormatException ignored) {
            // значит, это может быть дата
        }
        try {
            ZonedDateTime moment = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME);
            long seconds = Duration.between(Instant.now(), moment.toInstant()).toSeconds();
            return seconds >= 0 ? seconds : null;
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static void deletePartQuietly(Path part) {
        try {
            Files.deleteIfExists(part);
        } catch (IOException ignored) {
            // Уже нечего удалять или нет прав — всё равно возвращаем ошибку/отмену
        }
    }

    private static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (IOException ignored) {
            // Тело ошибки всё равно не нужно
        }
    }

    private static String describe(Throwable error) {
        String message = error.getMessage();
        if (message != null && !message.isBlank()) {
            return message;
        }
        Throwable cause = error.getCause();
        if (cause != null && cause != error) {
            String causeMessage = cause.getMessage();
            if (causeMessage != null && !causeMessage.isBlank()) {
                return causeMessage;
            }
        }
        return error.getClass().getSimpleName();
    }
}
