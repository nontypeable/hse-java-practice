package downloader;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Тестирование вывода прогресса: троттлинг plain-режима, проценты, скорость и tty-таблица.
 */
class ProgressRendererTest {

    private final AtomicLong clock = new AtomicLong();
    private ByteArrayOutputStream buffer;
    private PrintStream out;

    @BeforeEach
    void setUp() {
        buffer = new ByteArrayOutputStream();
        out = new PrintStream(buffer, true, StandardCharsets.UTF_8);
        clock.set(0);
    }

    private ProgressRenderer plainRenderer() {
        return new ProgressRenderer(out, false, clock::get);
    }

    private String output() {
        return buffer.toString(StandardCharsets.UTF_8);
    }

    private TaskSnapshot snapshot(int id, String name, TaskStatus status, long downloaded,
                                  long total, int attempt, int maxAttempts, String error) {
        return new TaskSnapshot(id, "http://example.com/" + name, Path.of("/tmp", name), status,
            downloaded, total, attempt, maxAttempts, null, error, 0);
    }

    /**
     * Проверка: первый вызов в plain-режиме печатает строку сразу, без ANSI и с процентами.
     */
    @DisplayName("Первая строка plain-режима выводится сразу")
    @Test
    void printsPlainLineImmediately() {
        ProgressRenderer renderer = plainRenderer();
        TaskSnapshot snapshot = snapshot(1, "file.zip", TaskStatus.RUNNING, 460_800, 1_024_000, 1, 4, null);

        renderer.render(List.of(snapshot));

        String text = output();
        assertTrue(text.contains("[1] file.zip: загрузка 45% (450.0 KB / 1000.0 KB)"));
        assertTrue(text.contains("попытка 1/4"));
        assertFalse(text.contains("\033"));
    }

    /**
     * Проверка: plain-режим не печатается чаще раза в секунду.
     */
    @DisplayName("Plain-режим пропускает вызовы чаще раза в секунду")
    @Test
    void throttlesPlainOutput() {
        ProgressRenderer renderer = plainRenderer();
        TaskSnapshot snapshot = snapshot(1, "file.zip", TaskStatus.RUNNING, 100, 1000, 1, 4, null);

        renderer.render(List.of(snapshot));
        assertFalse(output().isEmpty());
        buffer.reset();

        clock.set(100_000_000L);
        renderer.render(List.of(snapshot));
        assertEquals("", output());

        clock.set(1_100_000_000L);
        renderer.render(List.of(snapshot));
        assertTrue(output().contains("[1] file.zip: загрузка 10%"));
    }

    /**
     * Проверка: renderNow печатает состояние сразу, обходя троттлинг plain-режима.
     */
    @DisplayName("renderNow печатает статус немедленно в plain-режиме")
    @Test
    void renderNowBypassesPlainThrottling() {
        ProgressRenderer renderer = plainRenderer();
        TaskSnapshot snapshot = snapshot(1, "file.zip", TaskStatus.RUNNING, 100, 1000, 1, 4, null);

        renderer.render(List.of(snapshot));
        assertFalse(output().isEmpty());
        buffer.reset();

        clock.set(100_000_000L);
        renderer.render(List.of(snapshot));
        assertEquals("", output());

        clock.set(200_000_000L);
        renderer.renderNow(List.of(snapshot));
        assertTrue(output().contains("[1] file.zip"));

        buffer.reset();
        clock.set(300_000_000L);
        renderer.render(List.of(snapshot));
        assertEquals("", output());

        clock.set(1_200_000_000L);
        renderer.render(List.of(snapshot));
        assertTrue(output().contains("[1] file.zip"));
    }

    /**
     * Проверка: renderNow в tty-режиме сразу рисует таблицу с ANSI.
     */
    @DisplayName("renderNow работает в tty-режиме")
    @Test
    void renderNowWorksInTtyMode() {
        ProgressRenderer renderer = new ProgressRenderer(out, true, clock::get);

        renderer.renderNow(List.of(
            snapshot(2, "photo.jpg", TaskStatus.RUNNING, 45, 100, 2, 4, null)
        ));

        String text = output();
        assertTrue(text.contains("\033[H\033[2J"));
        assertTrue(text.contains("#2"));
        assertTrue(text.contains("photo.jpg"));
        assertTrue(text.contains("45%"));
        assertTrue(text.contains("попытка 2/4"));
    }

    /**
     * Проверка: при неизвестном размере нет процентов, показываются только байты.
     */
    @DisplayName("Неизвестный размер выводится без процентов")
    @Test
    void hidesPercentForUnknownSize() {
        ProgressRenderer renderer = plainRenderer();
        TaskSnapshot snapshot = snapshot(1, "data.bin", TaskStatus.RUNNING, 50_000, -1, 1, 4, null);

        renderer.render(List.of(snapshot));

        String text = output();
        assertTrue(text.contains("[1] data.bin: загрузка 48.8 KB"));
        assertFalse(text.contains("%"));
    }

    /**
     * Проверка: скорость считается по разнице байт и времени, нулевая не ломает вывод.
     */
    @DisplayName("Скорость считается по разнице байт и времени")
    @Test
    void calculatesSpeedBetweenRenders() {
        ProgressRenderer renderer = plainRenderer();
        long total = 10L * 1024 * 1024;

        renderer.render(List.of(snapshot(1, "big.bin", TaskStatus.RUNNING, 0, total, 1, 4, null)));
        buffer.reset();

        clock.set(1_000_000_000L);
        renderer.render(List.of(snapshot(1, "big.bin", TaskStatus.RUNNING, 300L * 1024, total, 1, 4, null)));
        String text = output();
        assertTrue(text.contains("2%"));
        assertTrue(text.contains("300.0 KB/s"));

        buffer.reset();
        clock.set(2_000_000_000L);
        renderer.render(List.of(snapshot(1, "big.bin", TaskStatus.RUNNING, 300L * 1024, total, 1, 4, null)));
        assertTrue(output().contains("0 B/s"));

        buffer.reset();
        clock.set(3_000_000_000L);
        renderer.render(List.of(snapshot(1, "big.bin", TaskStatus.RUNNING, 200L * 1024, total, 1, 4, null)));
        assertTrue(output().contains("0 B/s"));
    }

    /**
     * Проверка: все статусы выводятся по-русски, ошибка попадает в строку.
     */
    @DisplayName("Статусы задач выводятся по-русски")
    @Test
    void showsRussianStatuses() {
        ProgressRenderer renderer = plainRenderer();
        renderer.render(List.of(
            snapshot(1, "queued.bin", TaskStatus.QUEUED, 0, -1, 1, 4, null),
            snapshot(2, "retry.bin", TaskStatus.RETRYING, 50, 100, 2, 4, null),
            snapshot(3, "done.bin", TaskStatus.SUCCESS, 1024, 1024, 1, 4, null),
            snapshot(4, "fail.bin", TaskStatus.FAILED, 0, 1024, 3, 4, "HTTP 404"),
            snapshot(5, "cancel.bin", TaskStatus.CANCELLED, 100, 200, 2, 3, null)
        ));

        String text = output();
        assertTrue(text.contains("в очереди"));
        assertTrue(text.contains("ожидание повтора"));
        assertTrue(text.contains("готово"));
        assertTrue(text.contains("[4] fail.bin: ошибка"));
        assertTrue(text.contains("HTTP 404"));
        assertTrue(text.contains("[5] cancel.bin: отменено"));
        assertTrue(text.contains("попытка 2/3"));
    }

    /**
     * Проверка: завершение работы переводит строку.
     */
    @DisplayName("Завершение вывода добавляет перевод строки")
    @Test
    void finishEndsWithNewline() {
        ProgressRenderer renderer = plainRenderer();
        renderer.render(List.of(snapshot(1, "a.bin", TaskStatus.QUEUED, 0, -1, 1, 1, null)));
        buffer.reset();

        renderer.finish();

        assertEquals("\n", output());
    }

    /**
     * Проверка: tty-режим очищает экран, рисует полосу, процент, попытку и знак вопроса для неизвестного размера.
     */
    @DisplayName("Tty-режим рисует таблицу с ANSI и полосой прогресса")
    @Test
    void rendersTtyTableWithAnsi() {
        ProgressRenderer renderer = new ProgressRenderer(out, true, () -> 0);
        renderer.render(List.of(
            snapshot(2, "photo.jpg", TaskStatus.RUNNING, 45, 100, 2, 4, null)
        ));

        String text = output();
        assertTrue(text.contains("\033[H\033[2J"));
        assertTrue(text.contains("#2"));
        assertTrue(text.contains("photo.jpg"));
        assertTrue(text.contains("45%"));
        assertTrue(text.contains("#"));
        assertTrue(text.contains("скор."));
        assertTrue(text.contains("попытка 2/4"));

        buffer.reset();
        renderer.render(List.of(
            snapshot(3, "chunked.bin", TaskStatus.RUNNING, 2048, -1, 1, 3, null)
        ));
        String unknownLine = output().lines()
            .filter(line -> line.contains("chunked.bin"))
            .findFirst()
            .orElseThrow();
        assertTrue(unknownLine.contains("[?]"));
        assertTrue(unknownLine.contains("2.0 KB"));
        assertFalse(unknownLine.contains("%"));

        buffer.reset();
        renderer.render(List.of(
            snapshot(4, "wait.bin", TaskStatus.RETRYING, 50, 100, 2, 3, null)
        ));
        String waiting = output();
        assertTrue(waiting.contains("ожидание повтора"));
        assertTrue(waiting.contains("50%"));
        assertTrue(waiting.contains("попытка 2/3"));
    }
}
