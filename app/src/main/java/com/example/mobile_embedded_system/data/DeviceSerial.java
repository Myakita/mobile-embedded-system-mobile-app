package com.example.mobile_embedded_system.data;

import java.util.regex.Pattern;

/**
 * Серийный номер устройства: беззнаковое 32-битное число (uint32, протокол LMash v1).
 * Чистые функции без Android-зависимостей, чтобы одно и то же правило применялось и в UI,
 * и в репозитории.
 */
public final class DeviceSerial {

    public static final long MAX = 0xFFFFFFFFL;

    private static final Pattern DIGITS = Pattern.compile("\\d{1,10}");

    private DeviceSerial() {
    }

    public static boolean isValid(long serial) {
        return serial >= 0L && serial <= MAX;
    }

    /**
     * Разбирает ввод пользователя. Допускает только десятичные цифры (без знака, пробелов внутри,
     * шестнадцатеричной записи) и значение в пределах uint32.
     *
     * @return серийный номер или null, если ввод не годится
     */
    public static Long parse(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        if (!DIGITS.matcher(trimmed).matches()) {
            return null;
        }
        long value = Long.parseLong(trimmed);
        return isValid(value) ? Long.valueOf(value) : null;
    }
}
