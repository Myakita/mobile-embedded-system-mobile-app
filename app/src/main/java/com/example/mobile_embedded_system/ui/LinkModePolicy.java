package com.example.mobile_embedded_system.ui;

import com.example.mobile_embedded_system.ui.TelemetryViewModel.ConnectionState;
import com.example.mobile_embedded_system.ui.TelemetryViewModel.LinkMode;

/**
 * Что делает нажатие на бейдж связи (чистая функция от выбранного режима и реального состояния).
 *
 * <ul>
 *   <li>Имитатор: включить MQTT.</li>
 *   <li>MQTT, соединение потеряно или не удалось (DISCONNECTED): повторить MQTT, а не уходить
 *       в имитатор, иначе после неудачного подключения оператор не может его повторить.</li>
 *   <li>MQTT в процессе подключения или подключён: вернуться в имитатор.</li>
 *   <li>Прямой Wi-Fi: вернуться в имитатор (хост и порт вводятся в диалоге по нажатию на бейдж).</li>
 * </ul>
 * Из состояния «ОТКЛЮЧЕНО» в имитатор переключает долгое нажатие на бейдж.
 */
public final class LinkModePolicy {

    public enum TapAction {
        START_MQTT,
        START_MOCK
    }

    private LinkModePolicy() {
    }

    /** Что запускается при первом показе карты: MQTT стенда, если его конфигурация лежит рядом, иначе имитатор. */
    public static TapAction initialLink(boolean standBrokerConfigured) {
        return standBrokerConfigured ? TapAction.START_MQTT : TapAction.START_MOCK;
    }

    public static TapAction onBadgeTap(LinkMode mode, ConnectionState state) {
        if (mode == null || mode == LinkMode.MOCK) {
            return TapAction.START_MQTT;
        }
        if (mode == LinkMode.MQTT && state == ConnectionState.DISCONNECTED) {
            return TapAction.START_MQTT;
        }
        return TapAction.START_MOCK;
    }
}
