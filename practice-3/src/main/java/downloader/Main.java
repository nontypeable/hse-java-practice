package downloader;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Точка входа консольного загрузчика.
 *
 * <p>Связывает разбор параметров, чтение списка URL, менеджер загрузок, отрисовку прогресса,
 * чтение консольных команд и итоговый отчёт. Основная логика вынесена в {@link #run}, чтобы её
 * можно было проверить без завершения процесса.
 */
public final class Main {

    private static final Object REPORT_LOCK = new Object();

    private Main() {
    }

    /**
     * Запускает загрузчик и при необходимости завершает процесс с кодом ошибки.
     *
     * @param args аргументы командной строки
     */
    public static void main(String[] args) {
        int code = run(args, System.in, System.out, System.err);
        if (code != 0) {
            System.exit(code);
        }
    }

    /**
     * Выполняет загрузку и возвращает код выхода.
     *
     * @param args аргументы командной строки
     * @param in   поток команд пользователя
     * @param out  поток основного вывода
     * @param err  поток сообщений об ошибках
     * @return 0 при успехе, 1 при ошибке или отмене задач, 2 при ошибке параметров или ввода
     */
    public static int run(String[] args, InputStream in, PrintStream out, PrintStream err) {
        for (String arg : args) {
            if (arg.equals("--help") || arg.equals("-h")) {
                out.print(Options.usage());
                out.flush();
                return 0;
            }
        }

        Options options;
        try {
            options = Options.parse(args);
        } catch (IllegalArgumentException e) {
            err.println("Ошибка: " + e.getMessage());
            return 2;
        }

        List<String> urls;
        try {
            urls = UrlListReader.read(options.inputFile());
        } catch (IOException e) {
            err.println("Не удалось прочитать файл URL: " + e.getMessage());
            return 2;
        } catch (IllegalArgumentException e) {
            err.println("Ошибка: " + e.getMessage());
            return 2;
        }

        try {
            Files.createDirectories(options.outputDir());
        } catch (IOException e) {
            err.println("Не удалось создать каталог вывода: " + e.getMessage());
            return 2;
        }

        List<Path> outputPaths = FileNaming.assignOutputPaths(urls, options.outputDir());
        List<TaskSpec> tasks = new ArrayList<>();
        for (int i = 0; i < urls.size(); i++) {
            tasks.add(new TaskSpec(i + 1, urls.get(i), outputPaths.get(i)));
        }

        HttpTransfer transfer = new HttpTransfer(options.timeoutSeconds());
        RetryPolicy retryPolicy = new DefaultRetryPolicy();
        DownloadManager manager = new DownloadManager(tasks, options, transfer, retryPolicy);

        boolean tty = !options.plainOutput() && out == System.out && System.console() != null;
        ProgressRenderer renderer = new ProgressRenderer(out, tty);

        BlockingQueue<Command> commands = new LinkedBlockingQueue<>();
        new CommandReader(in, commands).start();

        long startNanos = System.nanoTime();
        AtomicBoolean reportWritten = new AtomicBoolean(false);

        Thread hook = new Thread(() -> {
            manager.cancelAll();
            try {
                manager.awaitCompletion();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            writeFinalReport(manager, options, renderer, out, err, startNanos, reportWritten);
        }, "shutdown-hook");
        Runtime.getRuntime().addShutdownHook(hook);

        try {
            manager.start();
            boolean quitRequested = false;
            while (true) {
                renderer.render(manager.snapshot());
                Command command;
                while ((command = commands.poll()) != null) {
                    if (handleCommand(command, manager, renderer, out)) {
                        quitRequested = true;
                    }
                }
                if (quitRequested || manager.isFinished()) {
                    break;
                }
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    manager.cancelAll();
                    awaitCompletionQuietly(manager);
                    writeFinalReport(manager, options, renderer, out, err, startNanos, reportWritten);
                    return 1;
                }
            }

            List<TaskSnapshot> finalSnapshots = manager.awaitCompletion();
            boolean reportOk = writeFinalReport(manager, options, renderer, out, err, startNanos, reportWritten);
            return allSuccessful(finalSnapshots) && reportOk ? 0 : 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            manager.cancelAll();
            awaitCompletionQuietly(manager);
            writeFinalReport(manager, options, renderer, out, err, startNanos, reportWritten);
            return 1;
        } finally {
            try {
                Runtime.getRuntime().removeShutdownHook(hook);
            } catch (IllegalStateException ignored) {
                // JVM уже завершается, hook выполняется сам
            }
            manager.shutdown();
        }
    }

    /**
     * Обрабатывает одну консольную команду.
     *
     * @return {@code true}, если команда просит завершить работу
     */
    private static boolean handleCommand(Command command, DownloadManager manager,
                                         ProgressRenderer renderer, PrintStream out) {
        switch (command.type()) {
            case CANCEL -> {
                boolean ok = manager.cancel(command.id());
                if (ok) {
                    out.println("Задача " + command.id() + " отменена");
                } else {
                    out.println("Задача " + command.id() + " не найдена или уже завершена");
                }
                out.flush();
                return false;
            }
            case CANCEL_ALL -> {
                manager.cancelAll();
                out.println("Все незавершённые загрузки отменены");
                out.flush();
                return false;
            }
            case STATUS -> {
                renderer.renderNow(manager.snapshot());
                out.flush();
                return false;
            }
            case QUIT -> {
                manager.cancelAll();
                out.println("Завершение работы...");
                out.flush();
                return true;
            }
            case INVALID -> {
                out.println("Неизвестная команда. Доступно: cancel <id>, cancel all, status, quit");
                out.flush();
                return false;
            }
            default -> {
                return false;
            }
        }
    }

    /**
     * Записывает итоговый отчёт ровно один раз, даже если его одновременно вызывают
     * основной поток и shutdown hook.
     *
     * @return {@code true}, если отчёт напечатан и JSON-файл (если задан) записан
     */
    private static boolean writeFinalReport(DownloadManager manager, Options options,
                                            ProgressRenderer renderer, PrintStream out, PrintStream err,
                                            long startNanos, AtomicBoolean reportWritten) {
        synchronized (REPORT_LOCK) {
            if (!reportWritten.compareAndSet(false, true)) {
                return true;
            }
            List<TaskSnapshot> snapshots = manager.snapshot();
            long elapsed = (System.nanoTime() - startNanos) / 1_000_000;
            renderer.finish();
            Report report = Report.from(snapshots, elapsed);
            out.print(report.formatText());
            out.flush();
            if (options.reportFile() == null) {
                return true;
            }
            try {
                report.writeJson(options.reportFile());
            } catch (IOException e) {
                err.println("Не удалось записать отчёт: " + e.getMessage());
                return false;
            }
            out.println("Отчёт сохранён: " + options.reportFile());
            out.flush();
            return true;
        }
    }

    private static void awaitCompletionQuietly(DownloadManager manager) {
        try {
            manager.awaitCompletion();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean allSuccessful(List<TaskSnapshot> snapshots) {
        for (TaskSnapshot snapshot : snapshots) {
            if (snapshot.status() != TaskStatus.SUCCESS) {
                return false;
            }
        }
        return true;
    }
}
