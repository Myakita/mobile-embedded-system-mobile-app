package com.example.mobile_embedded_system.enroll;

import java.util.regex.Pattern;

/**
 * Пути иерархии в коде подключения. Путь бойца в сети = путь командира + относительный путь внутри его поддерева;
 * относительный путь здесь проверяется, чтобы командир не мог выписать код с путём вне своего поддерева
 * ({@code ..}, абсолютный путь) и чтобы в MQTT-топик не попали служебные символы ({@code + # /} и пробелы).
 * Чистые функции без Android-зависимостей.
 */
public final class HierarchyPaths {

    /** Не больше восьми уровней: длиннее топики не нужны, а список в коде раздувается. */
    public static final int MAX_SEGMENTS = 8;
    public static final int MAX_SEGMENT_CHARS = 32;

    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_-]{1,32}");

    private HierarchyPaths() {
    }

    /**
     * Годится ли относительный путь: пустая строка (тот же узел) или до {@link #MAX_SEGMENTS} сегментов
     * {@code [A-Za-z0-9_-]{1,32}} через «/», без пустых сегментов, без начального и конечного «/».
     */
    public static boolean isValidRelative(String relPath) {
        if (relPath == null) {
            return false;
        }
        if (relPath.isEmpty()) {
            return true;
        }
        String[] segments = relPath.split("/", -1);
        if (segments.length > MAX_SEGMENTS) {
            return false;
        }
        for (String segment : segments) {
            if (!SEGMENT.matcher(segment).matches()) {
                return false;
            }
        }
        return true;
    }

    /** Попытка выйти из поддерева: абсолютный путь или сегмент «.» / «..». Нужна, чтобы назвать причину отказа. */
    public static boolean escapesSubtree(String relPath) {
        if (relPath == null) {
            return false;
        }
        if (relPath.startsWith("/")) {
            return true;
        }
        for (String segment : relPath.split("/", -1)) {
            if (segment.equals(".") || segment.equals("..")) {
                return true;
            }
        }
        return false;
    }

    /** Путь командира + относительный путь; пустые части опускаются, лишние «/» по краям базы срезаются. */
    public static String join(String basePath, String relPath) {
        String base = basePath == null ? "" : basePath.trim();
        while (base.startsWith("/")) {
            base = base.substring(1);
        }
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (relPath == null || relPath.isEmpty()) {
            return base;
        }
        return base.isEmpty() ? relPath : base + "/" + relPath;
    }

    /** Число сегментов относительного пути (0 для пустого). Путь должен быть уже проверен. */
    static int depth(String relPath) {
        return relPath.isEmpty() ? 0 : relPath.split("/", -1).length;
    }

    /** {@code prefix} строго выше {@code path}: путь начинается с prefix + «/» (пустой prefix выше любого непустого). */
    static boolean isProperPrefix(String prefix, String path) {
        if (prefix.equals(path)) {
            return false;
        }
        return prefix.isEmpty() || path.startsWith(prefix + "/");
    }
}
