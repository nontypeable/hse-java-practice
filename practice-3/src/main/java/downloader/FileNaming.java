package downloader;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Подбор имён файлов для скачанных задач.
 *
 * <p>Алгоритм: из каждого URL берётся последний сегмент пути (query и fragment отбрасываются,
 * %-кодировка уже раскодирована через {@link URI#getPath()}). Опасные для файловой системы символы
 * и управляющие коды заменяются на {@code '_'}, краевые пробелы и точки обрезаются. Пустое имя
 * или {@code "."}/{@code ".."} превращается в {@code file_<id>.bin}. Совпадающие имена получают
 * суффикс {@code _2}, {@code _3} перед расширением, а слишком длинные имена подрезаются до
 * 100 символов с сохранением расширения.
 */
public final class FileNaming {

    private static final int MAX_NAME_LENGTH = 100;
    private static final int MAX_EXTENSION_LENGTH = 20;

    private FileNaming() {
    }

    /**
     * Формирует пути для сохранения всех URL в каталоге вывода.
     *
     * @param urls      список адресов в порядке задач
     * @param outputDir каталог, куда будут сохраняться файлы
     * @return пути файлов в порядке URL
     */
    public static List<Path> assignOutputPaths(List<String> urls, Path outputDir) {
        List<Path> result = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (int i = 0; i < urls.size(); i++) {
            int id = i + 1;
            String raw = extractLastSegment(urls.get(i));
            String base = sanitize(raw, id);
            String unique = makeUnique(base, used);
            result.add(outputDir.resolve(unique));
        }
        return result;
    }

    /**
     * Возвращает путь временного файла для докачки рядом с целевым.
     *
     * @param target итоговый файл
     * @return путь вида {@code <имя>.part} в том же каталоге
     */
    public static Path partPath(Path target) {
        return target.resolveSibling(target.getFileName().toString() + ".part");
    }

    /**
     * Очищает имя файла от недопустимых символов и пустых значений.
     *
     * @param name исходное имя (уже без пути)
     * @param id   идентификатор задачи для запасного имени
     * @return безопасное непустое имя файла
     */
    public static String sanitize(String name, int id) {
        String cleaned = cleanInvalid(name == null ? "" : name);
        cleaned = trimSpacesAndDots(cleaned);
        if (cleaned.isEmpty() || cleaned.equals(".") || cleaned.equals("..")) {
            return "file_" + id + ".bin";
        }
        return limitLength(cleaned);
    }

    private static String extractLastSegment(String url) {
        if (url == null) {
            return "";
        }
        String path = null;
        try {
            URI uri = new URI(url);
            path = uri.getPath();
        } catch (URISyntaxException e) {
            path = fallbackPath(url);
        }
        if (path == null) {
            path = fallbackPath(url);
        }
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private static String fallbackPath(String url) {
        String path = url;
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        int fragment = path.indexOf('#');
        if (fragment >= 0) {
            path = path.substring(0, fragment);
        }
        int scheme = path.indexOf("://");
        if (scheme >= 0) {
            int hostEnd = path.indexOf('/', scheme + 3);
            path = hostEnd >= 0 ? path.substring(hostEnd) : "";
        }
        return path;
    }

    private static String cleanInvalid(String name) {
        StringBuilder builder = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean control = c < 0x20 || c == 0x7F;
            boolean forbidden = "<>:\"/\\|?*".indexOf(c) >= 0;
            builder.append(control || forbidden ? '_' : c);
        }
        return builder.toString();
    }

    private static String trimSpacesAndDots(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isSpaceOrDot(value.charAt(start))) {
            start++;
        }
        while (end > start && isSpaceOrDot(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean isSpaceOrDot(char c) {
        return c == '.' || Character.isWhitespace(c);
    }

    private static String limitLength(String name) {
        if (name.length() <= MAX_NAME_LENGTH) {
            return name;
        }
        String ext = extensionOf(name);
        String base = name.substring(0, name.length() - ext.length());
        int allowedBase = Math.max(1, MAX_NAME_LENGTH - ext.length());
        String cut = base.substring(0, Math.min(base.length(), allowedBase));
        cut = trimSpacesAndDots(cut);
        if (cut.isEmpty()) {
            cut = "file";
        }
        return cut + ext;
    }

    private static String extensionOf(String name) {
        int dot = name.lastIndexOf('.');
        if (dot <= 0) {
            return "";
        }
        String ext = name.substring(dot);
        if (ext.length() > MAX_EXTENSION_LENGTH || ext.indexOf(' ') >= 0) {
            return "";
        }
        return ext;
    }

    private static String makeUnique(String name, Set<String> used) {
        if (used.add(name.toLowerCase(Locale.ROOT))) {
            return name;
        }
        String ext = extensionOf(name);
        String base = name.substring(0, name.length() - ext.length());
        for (int suffix = 2; ; suffix++) {
            String tail = "_" + suffix + ext;
            int allowedBase = Math.max(1, MAX_NAME_LENGTH - tail.length());
            String cutBase = base.length() > allowedBase ? base.substring(0, allowedBase) : base;
            String candidate = cutBase + tail;
            if (used.add(candidate.toLowerCase(Locale.ROOT))) {
                return candidate;
            }
        }
    }
}
