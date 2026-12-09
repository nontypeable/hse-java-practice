package downloader;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Локальный тестовый http-сервер на встроенном {@link HttpServer}.
 *
 * <p>Алгоритм: сервер поднимается на свободном порту (0) на петлевом интерфейсе, все запросы
 * обслуживаются одним диспетчером в daemon-пуле потоков, поэтому он не мешает завершению JVM.
 * Каждый эндпоинт отвечает предсказуемо и закрывает обмен, а {@link #close()} останавливает
 * сервер и пул потоков.
 *
 * <p>Эндпоинты:
 * <ul>
 *   <li>{@code /ok} — 200, текст {@code "hello from test server"};</li>
 *   <li>{@code /big} — 200, 1 МБ байт {@code (byte)(i % 251)};</li>
 *   <li>{@code /chunked} — 200 без Content-Length (chunked), тело {@link #CHUNKED_BODY};</li>
 *   <li>{@code /redirect} — 302 с {@code Location: /ok};</li>
 *   <li>{@code /flaky?id=NAME&fail=K} — первые K запросов с этим id дают 503, потом 200
 *       с телом {@code "ok after retry"};</li>
 *   <li>{@code /always503} — всегда 503;</li>
 *   <li>{@code /notfound} — всегда 404;</li>
 *   <li>{@code /slow?ms=N} — 200, 100 КБ десятью частями с задержкой N/10 мс на часть;</li>
 *   <li>{@code /slow-headers?ms=N} — спит N мс и только потом отправляет заголовки 200;</li>
 *   <li>{@code /retry-after} — всегда 429 с заголовком {@code Retry-After: 1};</li>
 *   <li>{@code /concurrency} — спит 150 мс, отвечает 200 {@code "ok"}, учитывает максимум
 *       одновременных запросов.</li>
 * </ul>
 */
public final class TestHttpServer implements AutoCloseable {

    public static final String OK_BODY = "hello from test server";
    public static final String CHUNKED_BODY = "chunked-body-0123456789";
    public static final int BIG_SIZE = 1024 * 1024;
    public static final int SLOW_TOTAL = 100 * 1024;
    public static final int SLOW_PARTS = 10;

    private final HttpServer server;
    private final ExecutorService executor;
    private final Map<String, AtomicInteger> hits = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> flakyCounters = new ConcurrentHashMap<>();
    private final AtomicInteger currentConcurrent = new AtomicInteger();
    private final AtomicInteger maxConcurrent = new AtomicInteger();

    /**
     * Поднимает сервер на случайном свободном порту.
     */
    public TestHttpServer() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException("Не удалось запустить тестовый сервер", e);
        }
        executor = Executors.newCachedThreadPool(new DaemonFactory());
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        server.start();
    }

    /**
     * Базовый адрес сервера вида {@code http://127.0.0.1:<порт>}.
     */
    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /**
     * Полный адрес для пути на этом сервере.
     *
     * @param path путь с query, начинающийся с {@code '/'}
     */
    public String url(String path) {
        return baseUrl() + path;
    }

    /**
     * Сколько раз запрашивали указанный путь (без учёта query).
     *
     * @param path путь запроса
     */
    public int hits(String path) {
        AtomicInteger counter = hits.get(path);
        return counter == null ? 0 : counter.get();
    }

    /**
     * Максимальное число одновременных запросов к {@code /concurrency}.
     */
    public int maxConcurrent() {
        return maxConcurrent.get();
    }

    /**
     * Сбрасывает счётчики запросов, максимум параллельности и счётчики {@code /flaky}.
     */
    public void resetStats() {
        hits.clear();
        flakyCounters.clear();
        maxConcurrent.set(0);
        currentConcurrent.set(0);
    }

    /**
     * Останавливает сервер и освобождает порт.
     */
    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
        try {
            executor.awaitTermination(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void handle(HttpExchange exchange) {
        String path = exchange.getRequestURI().getPath();
        hits.computeIfAbsent(path, key -> new AtomicInteger()).incrementAndGet();
        try {
            switch (path) {
                case "/ok" -> sendText(exchange, 200, OK_BODY);
                case "/big" -> sendBig(exchange);
                case "/chunked" -> sendChunked(exchange);
                case "/redirect" -> sendRedirect(exchange);
                case "/flaky" -> handleFlaky(exchange);
                case "/always503" -> sendText(exchange, 503, "service unavailable");
                case "/notfound" -> sendText(exchange, 404, "not found");
                case "/slow" -> handleSlow(exchange);
                case "/slow-headers" -> handleSlowHeaders(exchange);
                case "/retry-after" -> handleRetryAfter(exchange);
                case "/concurrency" -> handleConcurrency(exchange);
                default -> sendText(exchange, 404, "unknown endpoint");
            }
        } catch (IOException e) {
            // Клиент мог закрыть соединение раньше времени — это нормально для тестов
        } finally {
            exchange.close();
        }
    }

    private void sendText(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private void sendBig(HttpExchange exchange) throws IOException {
        byte[] data = new byte[BIG_SIZE];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i % 251);
        }
        exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
        exchange.sendResponseHeaders(200, data.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(data);
        }
    }

    private void sendChunked(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(200, 0);
        try (OutputStream out = exchange.getResponseBody()) {
            String body = CHUNKED_BODY;
            int step = 5;
            for (int start = 0; start < body.length(); start += step) {
                int end = Math.min(body.length(), start + step);
                out.write(body.substring(start, end).getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        }
    }

    private void sendRedirect(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Location", "/ok");
        exchange.sendResponseHeaders(302, -1);
    }

    private void handleFlaky(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String id = query.getOrDefault("id", "default");
        int fail = parseInt(query.get("fail"), 1);
        int count = flakyCounters.computeIfAbsent(id, key -> new AtomicInteger()).incrementAndGet();
        if (count <= fail) {
            sendText(exchange, 503, "temporarily unavailable");
        } else {
            sendText(exchange, 200, "ok after retry");
        }
    }

    private void handleSlow(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        int ms = Math.max(0, parseInt(query.get("ms"), 1000));
        long partDelay = ms / SLOW_PARTS;
        int partSize = SLOW_TOTAL / SLOW_PARTS;
        byte[] chunk = new byte[partSize];
        for (int i = 0; i < chunk.length; i++) {
            chunk[i] = (byte) (i % 251);
        }
        exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
        exchange.sendResponseHeaders(200, SLOW_TOTAL);
        try (OutputStream out = exchange.getResponseBody()) {
            for (int part = 0; part < SLOW_PARTS; part++) {
                if (part > 0 && !sleepMillis(partDelay)) {
                    return;
                }
                out.write(chunk);
                out.flush();
            }
        }
    }

    private void handleSlowHeaders(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        int ms = Math.max(0, parseInt(query.get("ms"), 1000));
        if (!sleepMillis(ms)) {
            return;
        }
        sendText(exchange, 200, "slow headers ok");
    }

    private void handleRetryAfter(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Retry-After", "1");
        sendText(exchange, 429, "too many requests");
    }

    private void handleConcurrency(HttpExchange exchange) throws IOException {
        int now = currentConcurrent.incrementAndGet();
        maxConcurrent.accumulateAndGet(now, Math::max);
        try {
            sleepMillis(150);
            sendText(exchange, 200, "ok");
        } finally {
            currentConcurrent.decrementAndGet();
        }
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> result = new HashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return result;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            String key = eq >= 0 ? pair.substring(0, eq) : pair;
            String value = eq >= 0 ? pair.substring(eq + 1) : "";
            result.put(URLDecoder.decode(key, StandardCharsets.UTF_8),
                URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return result;
    }

    private static int parseInt(String value, int fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static boolean sleepMillis(long millis) {
        if (millis <= 0) {
            return true;
        }
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static final class DaemonFactory implements ThreadFactory {
        private final AtomicInteger counter = new AtomicInteger();

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "test-http-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    }
}
