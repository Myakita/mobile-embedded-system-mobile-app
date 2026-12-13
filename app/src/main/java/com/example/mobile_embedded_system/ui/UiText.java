package com.example.mobile_embedded_system.ui;

import com.example.mobile_embedded_system.domain.PositionStatusEvaluator.PositionState;
import com.example.mobile_embedded_system.domain.TacticalStatusEvaluator;

import java.util.Locale;

/**
 * Чистые (без Android-зависимостей) функции форматирования подписей экрана.
 * Все видимые пользователю слова здесь русские; намеренно остаются латиницей только
 * технические термины (MQTT, Wi-Fi, mmHg).
 */
public final class UiText {

    /** Единица измерения пульса на экране. */
    public static final String PULSE_UNIT = "уд/мин";

    /** Подпись строки возраста для бойца без единого пакета телеметрии. */
    public static final String NO_DATA_AGE_TEXT = "-- / --  |  " + PositionState.UNKNOWN.getLabel();

    private UiText() {
    }

    /** «ИД: 1001  |  СЕРИЙНЫЙ №: 99881100». */
    public static String formatUserSubInfo(long userId, long serial) {
        return String.format(Locale.US, "ИД: %d  |  СЕРИЙНЫЙ №: %d", userId, serial);
    }

    /** «72 уд/мин  •  36.60 °C»: температура с точностью пакета (сотые), Р-06 ждёт 36.72. */
    public static String formatVitals(int pulseBpm, double temperatureCelsius) {
        return String.format(Locale.US, "%d %s  •  %.2f °C", pulseBpm, PULSE_UNIT, temperatureCelsius);
    }

    /** «72 уд/мин». */
    public static String formatPulse(int pulseBpm) {
        return pulseBpm + " " + PULSE_UNIT;
    }

    /** Давление и актуальность позиции: «120/80  |  (45 с) УСТАРЕЛО», «... | НЕДОСТУПНО», «... | 3 с назад». */
    public static String formatAgeAndPressure(String pressure, PositionState state, long ageSec) {
        switch (state) {
            case STALE:
                return String.format(Locale.US, "%s  |  (%d с) %s", pressure, ageSec, state.getLabel());
            case UNKNOWN:
                return String.format(Locale.US, "%s  |  %s", pressure, state.getLabel());
            default:
                return String.format(Locale.US, "%s  |  %d с назад", pressure, ageSec);
        }
    }

    /** «3/5 • КРИТИЧНО». */
    public static String formatNodeSummary(int online, int total, TacticalStatusEvaluator.Status worst) {
        return online + "/" + total + " • " + worst.getLabel();
    }

    /** Подпись состояния соединения для бейджа диагностики (сырые значения транспорта -> русский). */
    public static String connectionStateLabel(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "ОТКЛЮЧЕНО";
        }
        switch (raw) {
            case "DIRECT_WIFI":
                return "ПРЯМОЕ WI-FI";
            case "CONNECTED":
                return "ПОДКЛЮЧЕНО";
            case "DISCONNECTED":
                return "ОТКЛЮЧЕНО";
            case "CONNECTING":
                return "ПОДКЛЮЧЕНИЕ...";
            default:
                return raw;
        }
    }

    /** Русская подпись команды по её служебному имени (CHECK_IN/HOLD/RETURN/ASSIGN_TARGET). */
    public static String commandLabel(String command) {
        if (command == null) {
            return "";
        }
        switch (command) {
            case "CHECK_IN":
                return "ЗАПРОС КВИТАНЦИИ";
            case "HOLD":
                return "УДЕРЖАНИЕ ПОЗИЦИИ";
            case "RETURN":
                return "ВОЗВРАТ НА БАЗУ";
            case "ASSIGN_TARGET":
                return "НАЗНАЧЕНИЕ ЦЕЛИ";
            default:
                return command;
        }
    }
}
