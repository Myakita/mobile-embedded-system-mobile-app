package com.example.mobile_embedded_system.enroll;

import java.util.Locale;
import java.util.function.Consumer;

/**
 * Откуда код подключения попадает в поле экрана: из буфера обмена, из QR или из ссылки
 * {@code mes://enroll?code=MES2.…}. Здесь только разбор текста и передача кода экрану; расшифровка и проверка
 * делаются в {@link EnrollmentCodec} по секрету, поэтому сам по себе принятый код ничего не открывает.
 *
 * <p>Ссылка нужна, чтобы подставить код с компьютера одной командой {@code adb shell am start -d …} там, где
 * вводить 1500 символов руками нечем. Принимается только на экране подключения: тот забирает код сам, а у
 * подключённого приложения {@link #clear()} выбрасывает его.
 */
public final class EnrollmentCodeInput {

    public static final String LINK_SCHEME = "mes";
    public static final String LINK_HOST = "enroll";

    private static final Object LOCK = new Object();
    private static String pending;
    private static Consumer<String> listener;

    private EnrollmentCodeInput() {
    }

    /**
     * Достаёт код из произвольного текста: сам код, код с переводами строк (мессенджеры и буфер их вставляют)
     * или ссылку подключения. Содержимое кода не проверяется, только его вид.
     *
     * @return код {@code MES1.…} / {@code MES2.…} без пробелов или null, если это не он
     */
    public static String extract(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        if (trimmed.toLowerCase(Locale.ROOT).startsWith(LINK_SCHEME + "://")) {
            trimmed = queryCode(trimmed);
            if (trimmed == null) {
                return null;
            }
        }
        String compact = trimmed.replaceAll("\\s+", "");
        if (compact.startsWith(EnrollmentCodec.PREFIX) || compact.startsWith(EnrollmentCodec.PREFIX_V2)) {
            return compact;
        }
        return null;
    }

    /** Значение параметра {@code code} ссылки {@code mes://enroll?code=…}; другой адрес или его нет: null. */
    private static String queryCode(String link) {
        int q = link.indexOf('?');
        String head = q < 0 ? link : link.substring(0, q);
        if (!head.toLowerCase(Locale.ROOT).startsWith(LINK_SCHEME + "://" + LINK_HOST)) {
            return null;
        }
        if (q < 0) {
            return null;
        }
        String query = link.substring(q + 1);
        int hash = query.indexOf('#');
        if (hash >= 0) {
            query = query.substring(0, hash);
        }
        for (String pair : query.split("&")) {
            if (pair.startsWith("code=")) {
                return pair.substring("code=".length());
            }
        }
        return null;
    }

    /** Ссылка для {@code adb shell am start -d}: код в base64url, экранировать в нём нечего. */
    public static String linkFor(String code) {
        return LINK_SCHEME + "://" + LINK_HOST + "?code=" + code;
    }

    /** Отдаёт код экрану подключения: сразу, если он открыт, иначе он дождётся его открытия. */
    public static void offer(String code) {
        Consumer<String> target;
        synchronized (LOCK) {
            target = listener;
            if (target == null) {
                pending = code;
                return;
            }
        }
        target.accept(code);
    }

    /** Экран подключения подписывается и сразу получает код, который пришёл до его открытия. */
    public static void attach(Consumer<String> consumer) {
        String waiting;
        synchronized (LOCK) {
            listener = consumer;
            waiting = pending;
            pending = null;
        }
        if (waiting != null) {
            consumer.accept(waiting);
        }
    }

    public static void detach() {
        synchronized (LOCK) {
            listener = null;
        }
    }

    /** Подключённому приложению код ни к чему: не оставляем его до следующего стирания и нового экрана. */
    public static void clear() {
        synchronized (LOCK) {
            pending = null;
        }
    }
}
