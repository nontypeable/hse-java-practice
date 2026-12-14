package downloader;

import java.io.PrintStream;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Отрисовка прогресса скачивания в консоли.
 *
 * <p>Алгоритм: в tty-режиме экран очищается ANSI-последовательностями и каждый вызов печатает
 * таблицу со строкой на задачу, полосой прогресса, размером, скоростью и номером попытки.
 * В обычном (plain) режиме выводятся простые строки без ANSI, но не чаще раза в секунду,
 * чтобы не засыпать лог. Скорость считается по разнице байт и показаний часов между вызовами;
 * для задач с неизвестным размером вместо процентов показывается {@code [?]}.
 */
public final class ProgressRenderer {

    private static final long PLAIN_INTERVAL_NANOS = 1_000_000_000L;
    private static final int BAR_WIDTH = 10;

    private final PrintStream out;
    private final boolean tty;
    private final LongSupplier clockNanos;
    private final Map<Integer, Sample> samples = new HashMap<>();
    private boolean plainRendered;
    private long lastPlainNanos;

    /**
     * Создаёт рендерер с системными часами.
     *
     * @param out поток вывода
     * @param tty признак интерактивного терминала
     */
    public ProgressRenderer(PrintStream out, boolean tty) {
        this(out, tty, System::nanoTime);
    }

    /**
     * Создаёт рендерер с подменяемыми часами — удобно для тестов.
     *
     * @param out        поток вывода
     * @param tty        признак интерактивного терминала
     * @param clockNanos источник времени в наносекундах
     */
    ProgressRenderer(PrintStream out, boolean tty, LongSupplier clockNanos) {
        this.out = out;
        this.tty = tty;
        this.clockNanos = clockNanos;
    }

    /**
     * Показывает текущее состояние задач. В plain-режиме вывод троттлится до раза в секунду.
     *
     * @param snapshots снимки задач в порядке вывода
     */
    public void render(List<TaskSnapshot> snapshots) {
        renderInternal(snapshots, false);
    }

    /**
     * Показывает состояние задач немедленно, обходя троттлинг plain-режима.
     * Следующий плановый вызов не станет дублировать кадр сразу после этого.
     *
     * @param snapshots снимки задач в порядке вывода
     */
    public void renderNow(List<TaskSnapshot> snapshots) {
        renderInternal(snapshots, true);
    }

    private void renderInternal(List<TaskSnapshot> snapshots, boolean force) {
        long now = clockNanos.getAsLong();
        if (tty) {
            renderTty(snapshots, now);
            return;
        }
        if (!force && plainRendered && now - lastPlainNanos < PLAIN_INTERVAL_NANOS) {
            return;
        }
        plainRendered = true;
        lastPlainNanos = now;
        renderPlain(snapshots, now);
    }

    /**
     * Завершает вывод: переводит строку и сбрасывает буфер.
     */
    public void finish() {
        out.println();
        out.flush();
    }

    private void renderTty(List<TaskSnapshot> snapshots, long now) {
        StringBuilder builder = new StringBuilder();
        builder.append("\033[H\033[2J");
        builder.append("Загрузки:\n");
        builder.append(String.format(Locale.ROOT, "%-4s %-24s %-18s %s%n", "#", "Имя", "Статус", "Прогресс"));
        for (TaskSnapshot snapshot : snapshots) {
            long speed = computeSpeed(snapshot, now);
            builder.append(ttyLine(snapshot, speed)).append('\n');
        }
        builder.append('\n').append("Команды: cancel <id>, cancel all, status, quit").append('\n');
        out.print(builder);
        out.flush();
    }

    private void renderPlain(List<TaskSnapshot> snapshots, long now) {
        StringBuilder builder = new StringBuilder();
        for (TaskSnapshot snapshot : snapshots) {
            long speed = computeSpeed(snapshot, now);
            builder.append(plainLine(snapshot, speed)).append('\n');
        }
        out.print(builder);
        out.flush();
    }

    private String ttyLine(TaskSnapshot snapshot, long speed) {
        StringBuilder line = new StringBuilder();
        line.append(String.format(Locale.ROOT, "#%-3d %-24s %-18s ",
            snapshot.id(), fileName(snapshot), statusText(snapshot.status())));
        appendTtyProgress(line, snapshot, speed);
        line.append(String.format(Locale.ROOT, "  попытка %d/%d", snapshot.attempt(), snapshot.maxAttempts()));
        appendError(line, snapshot);
        return line.toString();
    }

    private String plainLine(TaskSnapshot snapshot, long speed) {
        StringBuilder line = new StringBuilder();
        line.append('[').append(snapshot.id()).append("] ").append(fileName(snapshot)).append(": ");
        line.append(statusText(snapshot.status()));
        if (snapshot.status() == TaskStatus.QUEUED) {
            line.append(String.format(Locale.ROOT, ", попытка %d/%d",
                snapshot.attempt(), snapshot.maxAttempts()));
            return line.toString();
        }
        boolean active = snapshot.status() == TaskStatus.RUNNING || snapshot.status() == TaskStatus.RETRYING;
        if (active) {
            appendPlainProgress(line, snapshot, speed);
        } else {
            appendInlineResult(line, snapshot);
            appendError(line, snapshot);
        }
        line.append(String.format(Locale.ROOT, ", попытка %d/%d", snapshot.attempt(), snapshot.maxAttempts()));
        return line.toString();
    }

    /**
     * Дописывает прогресс для tty-таблицы: полосу, процент и размеры или {@code [?]}.
     */
    private void appendTtyProgress(StringBuilder line, TaskSnapshot snapshot, long speed) {
        long total = snapshot.totalBytes();
        if (total >= 0) {
            long percent = percent(snapshot);
            line.append('[').append(bar(percent)).append("] ");
            line.append(String.format(Locale.ROOT, "%3d%% %s / %s",
                percent, formatBytes(snapshot.downloadedBytes()), formatBytes(total)));
        } else {
            line.append("[?] ").append(formatBytes(snapshot.downloadedBytes()));
        }
        if (snapshot.status() == TaskStatus.RUNNING) {
            line.append("  скор. ").append(formatSpeed(speed));
        }
    }

    /**
     * Дописывает прогресс для plain-строки: процент в скобках и скорость через запятую.
     */
    private void appendPlainProgress(StringBuilder line, TaskSnapshot snapshot, long speed) {
        long total = snapshot.totalBytes();
        if (total >= 0) {
            line.append(' ').append(percent(snapshot)).append("% (")
                .append(formatBytes(snapshot.downloadedBytes())).append(" / ")
                .append(formatBytes(total)).append(')');
        } else {
            line.append(' ').append(formatBytes(snapshot.downloadedBytes()));
        }
        if (snapshot.status() == TaskStatus.RUNNING) {
            line.append(", ").append(formatSpeed(speed));
        }
    }

    private void appendInlineResult(StringBuilder line, TaskSnapshot snapshot) {
        long total = snapshot.totalBytes();
        if (total >= 0) {
            line.append(", ").append(formatBytes(snapshot.downloadedBytes()))
                .append(" / ").append(formatBytes(total));
        } else if (snapshot.downloadedBytes() > 0) {
            line.append(", ").append(formatBytes(snapshot.downloadedBytes()));
        }
    }

    private void appendError(StringBuilder line, TaskSnapshot snapshot) {
        String error = snapshot.error();
        if (snapshot.status() == TaskStatus.FAILED && error != null && !error.isBlank()) {
            line.append(" (").append(error).append(')');
        }
    }

    private long computeSpeed(TaskSnapshot snapshot, long now) {
        Sample previous = samples.get(snapshot.id());
        samples.put(snapshot.id(), new Sample(snapshot.downloadedBytes(), now));
        if (previous == null) {
            return 0;
        }
        long elapsed = now - previous.nanos();
        long delta = snapshot.downloadedBytes() - previous.bytes();
        if (elapsed <= 0 || delta <= 0) {
            return 0;
        }
        return Math.round(delta * 1_000_000_000.0 / elapsed);
    }

    private String fileName(TaskSnapshot snapshot) {
        return snapshot.outputFile().getFileName().toString();
    }

    private static String statusText(TaskStatus status) {
        return switch (status) {
            case QUEUED -> "в очереди";
            case RUNNING -> "загрузка";
            case RETRYING -> "ожидание повтора";
            case SUCCESS -> "готово";
            case FAILED -> "ошибка";
            case CANCELLED -> "отменено";
        };
    }

    private static long percent(TaskSnapshot snapshot) {
        long total = snapshot.totalBytes();
        if (total == 0) {
            return 100;
        }
        if (total < 0) {
            return 0;
        }
        double value = snapshot.downloadedBytes() * 100.0 / total;
        return (long) Math.max(0, Math.min(100, value));
    }

    private static String bar(long percent) {
        int filled = (int) (percent * BAR_WIDTH / 100);
        StringBuilder builder = new StringBuilder(BAR_WIDTH);
        for (int i = 0; i < BAR_WIDTH; i++) {
            builder.append(i < filled ? '#' : '-');
        }
        return builder.toString();
    }

    /**
     * Форматирует объём в байтах, килобайтах или мегабайтах.
     */
    static String formatBytes(long bytes) {
        long value = Math.max(0, bytes);
        if (value < 1024) {
            return value + " B";
        }
        if (value < 1024L * 1024) {
            return String.format(Locale.ROOT, "%.1f KB", value / 1024.0);
        }
        return String.format(Locale.ROOT, "%.1f MB", value / (1024.0 * 1024));
    }

    /**
     * Форматирует скорость в байтах в секунду.
     */
    static String formatSpeed(long bytesPerSecond) {
        return formatBytes(bytesPerSecond) + "/s";
    }

    private record Sample(long bytes, long nanos) {
    }
}
