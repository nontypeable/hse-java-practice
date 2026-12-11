package downloader;

import java.util.Objects;

/**
 * Консольная команда пользователя во время загрузки.
 *
 * <p>Алгоритм: команда — это пара «тип + идентификатор задачи». Идентификатор нужен только
 * для {@link Type#CANCEL}, у остальных типов он равен нулю. Разбор строки и создание команд
 * вынесены в {@link CommandReader}.
 *
 * @param type тип команды
 * @param id   идентификатор задачи для отмены (иначе 0)
 */
public record Command(Type type, int id) {

    public Command {
        Objects.requireNonNull(type, "Тип команды не может быть null");
    }

    /**
     * Типы консольных команд.
     */
    public enum Type {
        CANCEL,
        CANCEL_ALL,
        STATUS,
        QUIT,
        INVALID
    }

    /**
     * Отменяет задачу с указанным идентификатором.
     */
    public static Command cancel(int id) {
        return new Command(Type.CANCEL, id);
    }

    /**
     * Отменяет все задачи.
     */
    public static Command cancelAll() {
        return new Command(Type.CANCEL_ALL, 0);
    }

    /**
     * Запрашивает текущее состояние задач.
     */
    public static Command status() {
        return new Command(Type.STATUS, 0);
    }

    /**
     * Завершает работу загрузчика.
     */
    public static Command quit() {
        return new Command(Type.QUIT, 0);
    }

    /**
     * Помечает строку как непонятную команду.
     */
    public static Command invalid() {
        return new Command(Type.INVALID, 0);
    }
}
