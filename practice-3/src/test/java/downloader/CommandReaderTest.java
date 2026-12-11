package downloader;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Тестирование разбора консольных команд и чтения их из потока ввода.
 */
class CommandReaderTest {

    private BlockingQueue<Command> queue;

    @BeforeEach
    void setUp() {
        queue = new LinkedBlockingQueue<>();
    }

    /**
     * Проверка: разбираются все виды команд, регистр и лишние пробелы не важны.
     */
    @DisplayName("Разбор всех вариантов команд")
    @Test
    void parsesAllCommandVariants() {
        assertEquals(Command.cancel(3), CommandReader.parse("cancel 3"));
        assertEquals(Command.cancel(7), CommandReader.parse("  CANCEL 7  "));
        assertEquals(Command.cancel(12), CommandReader.parse("CaNcEl \t 12"));
        assertEquals(Command.cancelAll(), CommandReader.parse("cancel all"));
        assertEquals(Command.cancelAll(), CommandReader.parse("CANCEL   ALL"));
        assertEquals(Command.status(), CommandReader.parse("status"));
        assertEquals(Command.status(), CommandReader.parse(" Status "));
        assertEquals(Command.quit(), CommandReader.parse("quit"));
        assertEquals(Command.quit(), CommandReader.parse("EXIT"));
        assertEquals(Command.quit(), CommandReader.parse("  Exit "));
    }

    /**
     * Проверка: непонятные строки и плохие номера дают INVALID.
     */
    @DisplayName("Некорректные строки дают INVALID")
    @Test
    void returnsInvalidForBadInput() {
        assertEquals(Command.invalid(), CommandReader.parse(""));
        assertEquals(Command.invalid(), CommandReader.parse("   "));
        assertEquals(Command.invalid(), CommandReader.parse(null));
        assertEquals(Command.invalid(), CommandReader.parse("help"));
        assertEquals(Command.invalid(), CommandReader.parse("cancel"));
        assertEquals(Command.invalid(), CommandReader.parse("cancel 0"));
        assertEquals(Command.invalid(), CommandReader.parse("cancel -5"));
        assertEquals(Command.invalid(), CommandReader.parse("cancel abc"));
        assertEquals(Command.invalid(), CommandReader.parse("cancel 1 2"));
        assertEquals(Command.invalid(), CommandReader.parse("cancelall"));
        assertEquals(Command.invalid(), CommandReader.parse("status extra"));
        assertEquals(Command.invalid(), CommandReader.parse("cancel 999999999999999"));
    }

    /**
     * Проверка: команды читаются по порядку в daemon-потоке, по EOF поток завершается.
     */
    @DisplayName("Чтение команд из потока в очередь с завершением по EOF")
    @Test
    void readsCommandsIntoQueueAndFinishesOnEof() throws Exception {
        PipedOutputStream output = new PipedOutputStream();
        PipedInputStream input = new PipedInputStream(output);
        output.write("""
            status
                        
            cancel 2
              CANCEL   all
            quit
            """.getBytes(StandardCharsets.UTF_8));
        output.flush();

        CommandReader reader = new CommandReader(input, queue);
        reader.start();
        List<Command> received = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Command command = queue.poll(2, TimeUnit.SECONDS);
            assertNotNull(command);
            received.add(command);
        }

        assertEquals(List.of(Command.status(), Command.cancel(2), Command.cancelAll(), Command.quit()), received);

        Thread thread = findCommandReader();
        assertNotNull(thread);
        assertTrue(thread.isDaemon());
        assertEquals("command-reader", thread.getName());

        output.close();
        thread.join(2000);
        assertFalse(thread.isAlive());
        assertTrue(queue.isEmpty());
    }

    /**
     * Проверка: пустой ввод завершает чтение без команд, поток ввода не закрывается.
     */
    @DisplayName("Пустой ввод не создаёт команд и не закрывает поток")
    @Test
    void handlesEmptyInputWithoutClosingStream() {
        AtomicBoolean closed = new AtomicBoolean(false);
        InputStream input = new ByteArrayInputStream(new byte[0]) {
            @Override
            public void close() throws IOException {
                closed.set(true);
                super.close();
            }
        };

        new CommandReader(input, queue).run();

        assertTrue(queue.isEmpty());
        assertFalse(closed.get());
    }

    private Thread findCommandReader() throws InterruptedException {
        for (int i = 0; i < 50; i++) {
            for (Thread thread : Thread.getAllStackTraces().keySet()) {
                if ("command-reader".equals(thread.getName()) && thread.isAlive()) {
                    return thread;
                }
            }
            Thread.sleep(20);
        }
        return null;
    }
}
