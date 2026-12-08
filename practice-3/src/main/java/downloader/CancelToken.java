package downloader;

import java.io.Closeable;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Токен отмены задачи. Хранит флаг отмены и ресурсы, которые нужно закрыть при отмене.
 */
public final class CancelToken {

    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final List<Closeable> resources = new CopyOnWriteArrayList<>();

    /**
     * Проверяет, была ли задача отменена.
     */
    public boolean isCancelled() {
        return cancelled.get();
    }

    /**
     * Отменяет задачу и закрывает все зарегистрированные ресурсы.
     * Повторный вызов ничего не меняет. Ошибки закрытия игнорируются.
     */
    public void cancel() {
        if (!cancelled.compareAndSet(false, true)) {
            return;
        }
        synchronized (resources) {
            for (Closeable resource : resources) {
                closeQuietly(resource);
            }
            resources.clear();
        }
    }

    /**
     * Регистрирует ресурс, который нужно закрыть при отмене.
     * Если задача уже отменена, ресурс закрывается сразу.
     *
     * @param resource ресурс для закрытия
     */
    public void register(Closeable resource) {
        synchronized (resources) {
            if (!cancelled.get()) {
                resources.add(resource);
                return;
            }
        }
        closeQuietly(resource);
    }

    /**
     * Убирает ресурс из списка, чтобы он не закрывался при отмене.
     *
     * @param resource ранее зарегистрированный ресурс
     */
    public void unregister(Closeable resource) {
        synchronized (resources) {
            resources.remove(resource);
        }
    }

    private void closeQuietly(Closeable resource) {
        try {
            resource.close();
        } catch (IOException ignored) {
            // При отмене ошибки закрытия не важны
        }
    }
}
