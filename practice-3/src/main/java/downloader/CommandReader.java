package downloader;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Чтение консольных команд из потока ввода в очередь.
 *
 * <p>Алгоритм: {@link #start()} поднимает daemon-поток {@code command-reader}, который построчно
 * читает UTF-8, отбрасывает пустые строки и складывает разобранные {@link Command} в очередь.
 * Команды не зависят от регистра, лишние пробелы между словами допускаются: {@code cancel all}
 * отменяет всё, {@code cancel <id>} отменяет задачу с положительным номером, {@code status}
 * показывает прогресс, {@code quit}/{@code exit} завершает работу. Непонятная строка даёт
 * {@link Command.Type#INVALID}. По концу потока поток чтения завершается, сам ввод не закрывается.
 */
public final class CommandReader {

    private final BufferedReader reader;
    private final BlockingQueue<Command> queue;
    private final AtomicBoolean started = new AtomicBoolean(false);

    /**
     * Создаёт читатель команд.
     *
     * @param input поток ввода (обычно {@code System.in}), не закрывается читателем
     * @param queue очередь, куда попадают разобранные команды
     */
    public CommandReader(InputStream input, BlockingQueue<Command> queue) {
        this.reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        this.queue = queue;
    }

    /**
     * Разбирает одну строку команды. Регистр не важен, ведущие и хвостовые пробелы игнорируются.
     *
     * @param line строка ввода
     * @return разобранная команда или {@link Command.Type#INVALID}
     */
    public static Command parse(String line) {
        if (line == null) {
            return Command.invalid();
        }
        String trimmed = line.trim();
        if (trimmed.isEmpty()) {
            return Command.invalid();
        }
        String[] parts = trimmed.toLowerCase(Locale.ROOT).split("\\s+");
        if (parts.length == 1) {
            return switch (parts[0]) {
                case "status" -> Command.status();
                case "quit", "exit" -> Command.quit();
                default -> Command.invalid();
            };
        }
        if (parts.length != 2 || !parts[0].equals("cancel")) {
            return Command.invalid();
        }
        if (parts[1].equals("all")) {
            return Command.cancelAll();
        }
        return parseCancelId(parts[1]);
    }

    /**
     * Запускает daemon-поток чтения команд. Повторный вызов ничего не делает.
     */
    public void start() {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        Thread thread = new Thread(this::run, "command-reader");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * Читает строки до конца потока и складывает команды в очередь.
     */
    public void run() {
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                queue.put(parse(trimmed));
            }
        } catch (IOException e) {
            // Поток ввода сломался — команды больше не поступят
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static Command parseCancelId(String token) {
        int id;
        try {
            id = Integer.parseInt(token);
        } catch (NumberFormatException e) {
            return Command.invalid();
        }
        return id > 0 ? Command.cancel(id) : Command.invalid();
    }
}
