package com.example.mobile_embedded_system.transport;

import org.eclipse.paho.client.mqttv3.MqttException;

import java.util.function.BooleanSupplier;

/**
 * Повтор первого подключения к брокеру (F-4).
 *
 * <p>{@code setAutomaticReconnect(true)} в Paho включается только после первого успешного соединения: если брокер
 * ещё не принимает подключения (стенд, мобильная сеть при старте), первая неудача была окончательной, и
 * приложение оставалось отключённым без повторов. Здесь неудача повторяется с растущей паузой, пока не кончатся
 * попытки, не придёт отказ, который повтор не исправит (неверный логин, чужой клиент), или подключение не
 * отменят.
 *
 * <p>Класс не знает про Android и сокеты: попытка и ожидание передаются снаружи, поэтому он проверяется
 * юнит-тестом без сети и без реального времени.
 */
final class ConnectRetry {

    static final int MAX_ATTEMPTS = 5;
    static final long FIRST_DELAY_MS = 1000L;
    static final long MAX_DELAY_MS = 8000L;

    interface Attempt {
        void run() throws MqttException;
    }

    interface Sleeper {
        void sleep(long ms) throws InterruptedException;
    }

    private ConnectRetry() {
    }

    /**
     * Отказы, которые повтор не исправит: версия протокола, идентификатор клиента, логин/пароль, права. Всё
     * остальное (брокер недоступен, обрыв, таймаут, ошибка сокета) повторяется.
     */
    static boolean isRetryable(MqttException e) {
        switch (e.getReasonCode()) {
            case MqttException.REASON_CODE_INVALID_PROTOCOL_VERSION:
            case MqttException.REASON_CODE_INVALID_CLIENT_ID:
            case MqttException.REASON_CODE_FAILED_AUTHENTICATION:
            case MqttException.REASON_CODE_NOT_AUTHORIZED:
                return false;
            default:
                return true;
        }
    }

    /**
     * Делает попытки, пока одна не удастся.
     *
     * @param cancelled проверяется перед каждой попыткой и после каждой паузы
     * @return true, если подключились; false, если подключение отменили или поток прервали
     * @throws MqttException последняя ошибка, когда попытки кончились или отказ не подлежит повтору
     */
    static boolean run(Attempt attempt, int maxAttempts, long firstDelayMs, long maxDelayMs,
                       BooleanSupplier cancelled, Sleeper sleeper) throws MqttException {
        long delay = firstDelayMs;
        for (int n = 1; ; n++) {
            if (cancelled.getAsBoolean()) {
                return false;
            }
            try {
                attempt.run();
                return true;
            } catch (MqttException e) {
                if (n >= maxAttempts || !isRetryable(e)) {
                    throw e;
                }
            }
            try {
                sleeper.sleep(delay);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
            delay = Math.min(delay * 2, maxDelayMs);
        }
    }
}
