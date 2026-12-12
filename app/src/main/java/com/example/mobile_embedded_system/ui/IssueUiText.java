package com.example.mobile_embedded_system.ui;

import com.example.mobile_embedded_system.data.DeviceOpResult;
import com.example.mobile_embedded_system.enroll.EnrollmentCodec;
import com.example.mobile_embedded_system.enroll.SubordinateRegistrar;

import java.util.Locale;

/**
 * Чистые функции экрана выпуска кода подключения: разбор userId, вид секрета, срок действия, исход закрепления
 * бойца. Без Android-зависимостей, проверяются на JVM.
 */
public final class IssueUiText {

    private static final long MINUTE_MS = 60_000L;

    private IssueUiText() {
    }

    /**
     * userId из поля ввода: положительное десятичное число без знака и пробелов внутри.
     *
     * @return число или null, если ввод не годится
     */
    public static Long parseUserId(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty() || trimmed.length() > 18) {
            return null;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            if (trimmed.charAt(i) < '0' || trimmed.charAt(i) > '9') {
                return null;
            }
        }
        long value = Long.parseLong(trimmed);
        return value > 0L ? Long.valueOf(value) : null;
    }

    /** Секрет группами по 4 символа через дефис: «ABCD-EFGH-JKLM». Не секрет (не 12 символов Base32): как есть. */
    public static String groupSecret(String secret) {
        String normalized = EnrollmentCodec.normalizeSecret(secret);
        if (normalized == null) {
            return secret == null ? "" : secret;
        }
        StringBuilder out = new StringBuilder(normalized.length() + normalized.length() / 4);
        for (int i = 0; i < normalized.length(); i++) {
            if (i > 0 && i % 4 == 0) {
                out.append('-');
            }
            out.append(normalized.charAt(i));
        }
        return out.toString();
    }

    /** Сколько минут осталось до {@code expiresAtMs}, округляя вверх; 0, если срок вышел. */
    public static long minutesLeft(long expiresAtMs, long nowMs) {
        long left = expiresAtMs - nowMs;
        if (left <= 0L) {
            return 0L;
        }
        return (left + MINUTE_MS - 1L) / MINUTE_MS;
    }

    /** «Действует ещё 29 мин» или «Срок действия истёк: выпустите новый код». */
    public static String expiryLabel(long expiresAtMs, long nowMs) {
        long minutes = minutesLeft(expiresAtMs, nowMs);
        if (minutes == 0L) {
            return "Срок действия истёк: выпустите новый код.";
        }
        return String.format(Locale.US, "Действует ещё %d мин.", minutes);
    }

    /** Подпись исхода закрепления выпущенного бойца в дереве и за устройством. */
    public static String registerOutcomeText(SubordinateRegistrar.Outcome outcome, long userId, long serial) {
        if (outcome == null) {
            return "Боец [" + userId + "] не внесён в состав (нет прав или хранилище недоступно). Код выпущен; добавьте бойца на экранах «Иерархия» и «Устройства».";
        }
        switch (outcome.getStatus()) {
            case ADDED:
                return "Боец [" + userId + "] внесён в состав, за ним закреплено устройство № " + serial + ".";
            case USER_EXISTS:
                return "Боец [" + userId + "] уже есть в составе: код выпущен, повторно его вносить не нужно.";
            case NO_PARENT:
                return "Боец [" + userId + "] не внесён: ваш узел ещё не загружен в иерархии. Откройте «Иерархию» и добавьте бойца вручную.";
            case NOT_ALLOWED:
                return "Боец [" + userId + "] не внесён: ваша роль не позволяет править состав.";
            case DEVICE_REFUSED:
                return "Боец [" + userId + "] не внесён: " + deviceRefusalText(outcome.getDevice(), serial);
            default:
                return "Боец [" + userId + "] не внесён.";
        }
    }

    private static String deviceRefusalText(DeviceOpResult device, long serial) {
        if (device == null) {
            return "устройство № " + serial + " не закрепилось.";
        }
        switch (device.status) {
            case DUPLICATE_SERIAL:
                return "серийный № " + serial + " уже закреплён за другим бойцом.";
            case SUBJECT_ALREADY_HAS_DEVICE:
                return "у этого бойца уже есть устройство № " + device.conflictSerial + ".";
            case INVALID_SERIAL:
                return "серийный № вне диапазона.";
            case UNKNOWN_SUBJECT:
                return "боец не найден в иерархии.";
            default:
                return "ошибка хранилища, устройство № " + serial + " не закрепилось.";
        }
    }

    /** Итог применения отложенного состава после подключения командира с кодом MES2: одна строка для лога и тоста. */
    public static String rosterSummary(int added, int alreadyPresent, int failed) {
        StringBuilder out = new StringBuilder("состав применён: ").append(added);
        if (alreadyPresent > 0) {
            out.append(", уже были: ").append(alreadyPresent);
        }
        if (failed > 0) {
            out.append(", не внесены: ").append(failed);
        }
        return out.toString();
    }
}
