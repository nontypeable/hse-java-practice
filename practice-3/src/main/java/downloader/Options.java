package downloader;

import java.nio.file.Path;

/**
 * Параметры командной строки.
 *
 * @param inputFile     файл со списком URL
 * @param outputDir     каталог для сохранения файлов
 * @param maxConcurrent максимальное число одновременных загрузок
 * @param retries       число повторных попыток
 * @param timeoutSeconds таймаут одной попытки в секундах
 * @param reportFile    файл для отчёта или {@code null}
 * @param plainOutput   печатать прогресс простым текстом без таблицы
 */
public record Options(
        Path inputFile,
        Path outputDir,
        int maxConcurrent,
        int retries,
        int timeoutSeconds,
        Path reportFile,
        boolean plainOutput) {

    private static final Path DEFAULT_OUTPUT_DIR = Path.of("downloads");
    private static final int DEFAULT_MAX_CONCURRENT = 4;
    private static final int DEFAULT_RETRIES = 3;
    private static final int DEFAULT_TIMEOUT_SECONDS = 30;

    /**
     * Разбирает аргументы командной строки.
     *
     * @param args аргументы программы
     * @return разобранные параметры
     * @throws IllegalArgumentException если аргументы некорректны
     */
    public static Options parse(String[] args) {
        Path inputFile = null;
        Path outputDir = DEFAULT_OUTPUT_DIR;
        int maxConcurrent = DEFAULT_MAX_CONCURRENT;
        int retries = DEFAULT_RETRIES;
        int timeoutSeconds = DEFAULT_TIMEOUT_SECONDS;
        Path reportFile = null;
        boolean plainOutput = false;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--input" -> {
                    inputFile = Path.of(requireValue(args, i, arg));
                    i++;
                }
                case "--output-dir" -> {
                    outputDir = Path.of(requireValue(args, i, arg));
                    i++;
                }
                case "--max-concurrent" -> {
                    maxConcurrent = parseInt(requireValue(args, i, arg), arg);
                    i++;
                }
                case "--retries" -> {
                    retries = parseInt(requireValue(args, i, arg), arg);
                    i++;
                }
                case "--timeout" -> {
                    timeoutSeconds = parseInt(requireValue(args, i, arg), arg);
                    i++;
                }
                case "--report" -> {
                    reportFile = Path.of(requireValue(args, i, arg));
                    i++;
                }
                case "--plain" -> plainOutput = true;
                default -> throw new IllegalArgumentException("Неизвестный параметр: " + arg);
            }
        }

        if (inputFile == null) {
            throw new IllegalArgumentException("Не указан обязательный параметр --input");
        }
        if (maxConcurrent < 1) {
            throw new IllegalArgumentException("--max-concurrent должен быть не меньше 1");
        }
        if (retries < 0) {
            throw new IllegalArgumentException("--retries не может быть отрицательным");
        }
        if (timeoutSeconds < 1) {
            throw new IllegalArgumentException("--timeout должен быть не меньше 1");
        }

        return new Options(inputFile, outputDir, maxConcurrent, retries, timeoutSeconds, reportFile, plainOutput);
    }

    /**
     * Возвращает многострочную справку по параметрам.
     */
    public static String usage() {
        return """
                Использование: java -jar downloader.jar --input <файл> [параметры]
                Параметры:
                  --input <файл>          файл со списком URL (обязательный)
                  --output-dir <каталог>  каталог для сохранения файлов (по умолчанию downloads)
                  --max-concurrent <N>    максимум одновременных загрузок (по умолчанию 4)
                  --retries <N>           число повторных попыток (по умолчанию 3)
                  --timeout <секунды>     таймаут одной попытки (по умолчанию 30)
                  --report <файл>         записать JSON-отчёт в файл (по умолчанию не пишется)
                  --plain                 выводить прогресс простым текстом
                  --help                  показать эту справку
                """;
    }

    private static String requireValue(String[] args, int index, String option) {
        if (index + 1 >= args.length || args[index + 1].startsWith("--")) {
            throw new IllegalArgumentException("Не указано значение для параметра " + option);
        }
        return args[index + 1];
    }

    private static int parseInt(String value, String option) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Параметр " + option + " ожидает целое число: " + value);
        }
    }
}
