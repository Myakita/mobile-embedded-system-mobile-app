package com.example.mobile_embedded_system.domain.network;

import com.example.mobile_embedded_system.data.model.ConfigSyncState;
import com.example.mobile_embedded_system.data.model.DeviceConfigModel;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Обмен конфигурацией устройства (контракт K-4, {@code protocol/spec/config-v1.md}) без Android-зависимостей:
 * сборка запроса, разбор ответа, решение «что показать после ответа». Сеть, БД и экран живут снаружи.
 *
 * <p>Главное правило (AC-03.2/3.3): «Применено» ({@link ConfigSyncState#APPLIED}) возможно только как итог
 * {@link #decide}: ответ APPLIED на запрос, который приложение ещё ждёт (совпал {@code id}), с версией не меньше
 * ожидаемой. Ответ на неизвестный запрос ничего не меняет.
 */
public final class ConfigExchange {

    /** Предел тела сообщения в байтах (config-v1, «Область применения»). */
    public static final int MAX_BODY_BYTES = 1024;
    public static final long MIN_VERSION = 1L;
    public static final long MAX_VERSION = 4294967295L;

    public static final String OP_CONFIG = "config";
    public static final String STATUS_APPLIED = "APPLIED";
    public static final String STATUS_ERROR = "ERROR";

    public static final String ERR_VERSION_CONFLICT = "VERSION_CONFLICT";
    public static final String ERR_INVALID = "INVALID";
    public static final String ERR_DENIED = "DENIED";
    public static final String ERR_STORAGE = "STORAGE_ERROR";

    /** Ответы короче запросов, но запас оставлен: чужой мусор бóльшего размера даже не разбирается. */
    private static final int MAX_REPLY_BYTES = 4096;
    private static final Pattern UUID_TEXT = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private ConfigExchange() {
    }

    /** Разобранный ответ устройства. {@code error} заполнен только у ERROR и может быть любым текстом устройства. */
    public static final class Reply {
        public final String id;
        public final boolean applied;
        public final long version;
        public final String error;

        Reply(String id, boolean applied, long version, String error) {
            this.id = id;
            this.applied = applied;
            this.version = version;
            this.error = error;
        }
    }

    /** Что делать с ожидающей конфигурацией после ответа. */
    public static final class Decision {
        /** {@link ConfigSyncState#APPLIED} или {@link ConfigSyncState#ERROR}. */
        public final ConfigSyncState state;
        /** Версия, подтверждённая устройством (для APPLIED); для ERROR: применённая на устройстве версия из ответа. */
        public final long deviceVersion;
        /** Класс ошибки устройства (только ERROR). */
        public final String errorClass;
        /** Причина по-русски (только ERROR). */
        public final String errorText;

        Decision(ConfigSyncState state, long deviceVersion, String errorClass, String errorText) {
            this.state = state;
            this.deviceVersion = deviceVersion;
            this.errorClass = errorClass;
            this.errorText = errorText;
        }
    }

    /**
     * Тело запроса: {@code {"id","from","to","op":"config","version","config":{...}}}.
     *
     * @param requestId    UUID запроса
     * @param clientSerial серийный номер командира (поле {@code from})
     * @param deviceSerial серийный номер устройства (поле {@code to}); обязан совпасть с {@code config.deviceSerial}
     * @throws IllegalArgumentException запрос отправлять нельзя: сообщение с причиной по-русски (версия вне
     *                                  диапазона, значения вне диапазона протокола, тело больше 1024 байт)
     */
    public static String buildRequest(String requestId, long clientSerial, long deviceSerial, long version,
                                      DeviceConfigModel config) {
        if (config == null) {
            throw new IllegalArgumentException("Конфигурация не задана");
        }
        if (requestId == null || !UUID_TEXT.matcher(requestId).matches()) {
            throw new IllegalArgumentException("Идентификатор запроса должен быть UUID");
        }
        if (version < MIN_VERSION || version > MAX_VERSION) {
            throw new IllegalArgumentException("Версия конфигурации вне диапазона " + MIN_VERSION + ".." + MAX_VERSION);
        }
        if (config.getDeviceSerial() != deviceSerial) {
            throw new IllegalArgumentException("Серийный номер в конфигурации не совпадает с адресатом запроса");
        }
        String invalid = config.validationError();
        if (invalid != null) {
            throw new IllegalArgumentException(invalid);
        }
        String body = "{\"id\":\"" + requestId + "\""
                + ",\"from\":\"" + MqttTopicBuilder.formatHexId(clientSerial) + "\""
                + ",\"to\":\"" + MqttTopicBuilder.formatHexId(deviceSerial) + "\""
                + ",\"op\":\"" + OP_CONFIG + "\""
                + ",\"version\":" + version
                + ",\"config\":" + config.toJson() + "}";
        int size = body.getBytes(StandardCharsets.UTF_8).length;
        if (size > MAX_BODY_BYTES) {
            throw new IllegalArgumentException("Конфигурация не помещается в одно сообщение: " + size
                    + " байт при пределе " + MAX_BODY_BYTES);
        }
        return body;
    }

    /** То же, байтами UTF-8 для публикации. */
    public static byte[] buildRequestBytes(String requestId, long clientSerial, long deviceSerial, long version,
                                           DeviceConfigModel config) {
        return buildRequest(requestId, clientSerial, deviceSerial, version, config).getBytes(StandardCharsets.UTF_8);
    }

    /** Разбор тела ответа; null, если это не ответ конфигурации (в том числе наш собственный запрос с брокера). */
    public static Reply parseReply(byte[] body) {
        if (body == null || body.length == 0 || body.length > MAX_REPLY_BYTES) {
            return null;
        }
        return parseReply(new String(body, StandardCharsets.UTF_8));
    }

    /**
     * Разбор текста ответа {@code {id, status, version[, error]}}. Мусор, не JSON, JSON не объект, нет одного из
     * {@code id}/{@code status}/{@code version}, неизвестный {@code status}, нецелая или отрицательная версия: null.
     * Запрос ({@code op}, но нет {@code status}) тоже даёт null.
     */
    public static Reply parseReply(String text) {
        if (text == null || text.length() > MAX_REPLY_BYTES) {
            return null;
        }
        Object parsed;
        try {
            parsed = MiniJson.parse(text);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (!(parsed instanceof Map)) {
            return null;
        }
        Map<?, ?> map = (Map<?, ?>) parsed;
        Object id = map.get("id");
        Object status = map.get("status");
        Object version = map.get("version");
        if (!(id instanceof String) || ((String) id).isEmpty() || !(status instanceof String)
                || !(version instanceof Long) || (Long) version < 0L || (Long) version > MAX_VERSION) {
            return null;
        }
        boolean applied;
        if (STATUS_APPLIED.equals(status)) {
            applied = true;
        } else if (STATUS_ERROR.equals(status)) {
            applied = false;
        } else {
            return null;
        }
        Object error = map.get("error");
        return new Reply((String) id, applied, (Long) version,
                !applied && error instanceof String ? (String) error : null);
    }

    /**
     * Решение по ответу для ожидающего запроса.
     *
     * @param pendingId      id запроса, которого ждём; null или пусто: ждать нечего, ответ игнорируется
     * @param pendingVersion версия этого запроса
     * @return null, если ответ ничего не меняет (чужой id, нет ожидания, APPLIED с версией меньше нашей: это не
     * подтверждение нашей конфигурации); иначе APPLIED или ERROR
     */
    public static Decision decide(String pendingId, long pendingVersion, Reply reply) {
        if (reply == null || pendingId == null || pendingId.isEmpty() || !pendingId.equals(reply.id)) {
            return null;
        }
        if (reply.applied) {
            if (reply.version < pendingVersion) {
                return null;
            }
            return new Decision(ConfigSyncState.APPLIED, reply.version, null, null);
        }
        return new Decision(ConfigSyncState.ERROR, reply.version, reply.error, errorText(reply.error));
    }

    /** Класс ошибки устройства простым русским текстом. Неизвестный или пустой класс называется как есть. */
    public static String errorText(String errorClass) {
        if (errorClass == null || errorClass.isEmpty()) {
            return "Устройство отклонило конфигурацию без указания причины";
        }
        switch (errorClass) {
            case ERR_VERSION_CONFLICT:
                return "На устройстве уже применена более новая версия конфигурации";
            case ERR_INVALID:
                return "Устройство отклонило значения конфигурации как недопустимые";
            case ERR_DENIED:
                return "Устройство не признаёт вас администратором: изменять конфигурацию нельзя";
            case ERR_STORAGE:
                return "Устройство не смогло сохранить конфигурацию (сбой хранилища)";
            default:
                return "Устройство отклонило конфигурацию: " + errorClass;
        }
    }
}
