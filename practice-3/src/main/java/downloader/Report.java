package downloader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Итоговый отчёт по результатам скачивания задач.
 */
public final class Report {

    private final List<TaskSnapshot> snapshots;
    private final int total;
    private final int success;
    private final int failed;
    private final int cancelled;
    private final long downloadedBytes;
    private final long durationMillis;

    private Report(List<TaskSnapshot> snapshots, long durationMillis) {
        this.snapshots = List.copyOf(snapshots);
        this.total = snapshots.size();
        int successCount = 0;
        int failedCount = 0;
        int cancelledCount = 0;
        long bytes = 0;
        for (TaskSnapshot snapshot : snapshots) {
            if (snapshot.status() == TaskStatus.SUCCESS) {
                successCount++;
            } else if (snapshot.status() == TaskStatus.FAILED) {
                failedCount++;
            } else if (snapshot.status() == TaskStatus.CANCELLED) {
                cancelledCount++;
            }
            bytes += Math.max(0, snapshot.downloadedBytes());
        }
        this.success = successCount;
        this.failed = failedCount;
        this.cancelled = cancelledCount;
        this.downloadedBytes = bytes;
        this.durationMillis = durationMillis;
    }

    /**
     * Создаёт отчёт по снимкам задач.
     *
     * @param snapshots           снимки задач
     * @param totalDurationMillis общее время выполнения в миллисекундах
     * @return отчёт
     */
    public static Report from(List<TaskSnapshot> snapshots, long totalDurationMillis) {
        Objects.requireNonNull(snapshots, "Список снимков не может быть null");
        return new Report(snapshots, totalDurationMillis);
    }

    /**
     * Возвращает общее количество задач.
     *
     * @return количество задач
     */
    public int total() {
        return total;
    }

    /**
     * Возвращает количество успешных задач.
     *
     * @return количество успешных задач
     */
    public int success() {
        return success;
    }

    /**
     * Возвращает количество задач с ошибкой.
     *
     * @return количество задач с ошибкой
     */
    public int failed() {
        return failed;
    }

    /**
     * Возвращает количество отменённых задач.
     *
     * @return количество отменённых задач
     */
    public int cancelled() {
        return cancelled;
    }

    /**
     * Возвращает суммарный объём скачанных данных в байтах.
     *
     * @return суммарный объём в байтах
     */
    public long downloadedBytes() {
        return downloadedBytes;
    }

    /**
     * Возвращает общее время выполнения в миллисекундах.
     *
     * @return время выполнения в миллисекундах
     */
    public long durationMillis() {
        return durationMillis;
    }

    /**
     * Формирует текстовую сводку на русском языке.
     *
     * @return текст отчёта
     */
    public String formatText() {
        StringBuilder sb = new StringBuilder();
        sb.append("Итог: всего ").append(total)
                .append(", успешно ").append(success)
                .append(", с ошибкой ").append(failed)
                .append(", отменено ").append(cancelled).append('\n');
        sb.append("Скачано: ").append(downloadedBytes).append(" байт (")
                .append(formatBytes(downloadedBytes)).append(")\n");
        sb.append("Время: ").append(durationMillis).append(" мс (")
                .append(formatDuration(durationMillis)).append(")\n");
        if (snapshots.isEmpty()) {
            sb.append("Задачи: нет\n");
            return sb.toString();
        }
        sb.append("Задачи:\n");
        for (TaskSnapshot snapshot : snapshots) {
            sb.append('#').append(snapshot.id())
                    .append(" | ").append(snapshot.status())
                    .append(" | HTTP ").append(snapshot.httpStatus() == null ? "-" : snapshot.httpStatus())
                    .append(" | попытки ").append(snapshot.attempt()).append('/').append(snapshot.maxAttempts())
                    .append(" | ").append(formatTaskBytes(snapshot))
                    .append(" | ").append(snapshot.durationMillis()).append(" мс")
                    .append(" | ").append(snapshot.outputFile());
            if (snapshot.error() != null && !snapshot.error().isBlank()) {
                sb.append(" | ошибка: ").append(snapshot.error());
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    /**
     * Формирует отчёт в формате JSON.
     *
     * @return JSON-строка отчёта
     */
    public String toJson() {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"total\": ").append(total).append(",\n");
        sb.append("  \"success\": ").append(success).append(",\n");
        sb.append("  \"failed\": ").append(failed).append(",\n");
        sb.append("  \"cancelled\": ").append(cancelled).append(",\n");
        sb.append("  \"downloadedBytes\": ").append(downloadedBytes).append(",\n");
        sb.append("  \"durationMillis\": ").append(durationMillis).append(",\n");
        sb.append("  \"tasks\": [");
        if (!snapshots.isEmpty()) {
            sb.append('\n');
            for (int i = 0; i < snapshots.size(); i++) {
                appendTaskJson(sb, snapshots.get(i));
                if (i < snapshots.size() - 1) {
                    sb.append(',');
                }
                sb.append('\n');
            }
            sb.append("  ");
        }
        sb.append("]\n");
        sb.append("}\n");
        return sb.toString();
    }

    /**
     * Записывает JSON-отчёт в файл в кодировке UTF-8.
     *
     * @param file путь к файлу отчёта
     * @throws IOException если не удалось записать файл
     */
    public void writeJson(Path file) throws IOException {
        Objects.requireNonNull(file, "Путь к файлу отчёта не может быть null");
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(file, toJson(), StandardCharsets.UTF_8);
    }

    private void appendTaskJson(StringBuilder sb, TaskSnapshot snapshot) {
        sb.append("    {\n");
        sb.append("      \"id\": ").append(snapshot.id()).append(",\n");
        sb.append("      \"url\": ").append(jsonString(snapshot.url())).append(",\n");
        sb.append("      \"file\": ").append(jsonString(snapshot.outputFile().toString())).append(",\n");
        sb.append("      \"status\": ")
                .append(snapshot.status() == null ? "null" : jsonString(snapshot.status().name()))
                .append(",\n");
        sb.append("      \"httpStatus\": ")
                .append(snapshot.httpStatus() == null ? "null" : snapshot.httpStatus())
                .append(",\n");
        sb.append("      \"bytes\": ").append(snapshot.downloadedBytes()).append(",\n");
        sb.append("      \"attempts\": ").append(snapshot.attempt()).append(",\n");
        sb.append("      \"durationMillis\": ").append(snapshot.durationMillis()).append(",\n");
        sb.append("      \"error\": ")
                .append(snapshot.error() == null ? "null" : jsonString(snapshot.error()))
                .append('\n');
        sb.append("    }");
    }

    private static String jsonString(String value) {
        StringBuilder sb = new StringBuilder();
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04X", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static String formatTaskBytes(TaskSnapshot snapshot) {
        if (snapshot.totalBytes() >= 0) {
            return snapshot.downloadedBytes() + "/" + snapshot.totalBytes() + " байт";
        }
        return snapshot.downloadedBytes() + "/? байт";
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " Б";
        }
        String[] units = {"КБ", "МБ", "ГБ", "ТБ"};
        double value = bytes;
        int unit = -1;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return String.format(Locale.ROOT, "%.1f %s", value, units[unit]);
    }

    private static String formatDuration(long millis) {
        if (millis < 1000) {
            return millis + " мс";
        }
        return String.format(Locale.ROOT, "%.1f с", millis / 1000.0);
    }
}
