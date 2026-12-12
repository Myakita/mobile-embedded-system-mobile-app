package com.example.mobile_embedded_system.domain.network;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Построитель MQTT-топиков по спецификации архитектуры v3 (§9, §10).
 */
public final class MqttTopicBuilder {

    public static final String TYPE_TELEMETRY = "telemetry";
    public static final String TYPE_COMMAND   = "command";

    private MqttTopicBuilder() {
    }

    public static String buildTelemetryPublishTopic(
            String networkRoot,
            String hierarchyPath,
            long destinationId,
            long sourceId
    ) {
        return buildTopic(networkRoot, hierarchyPath, TYPE_TELEMETRY, formatHexId(destinationId), formatHexId(sourceId));
    }

    /**
     * Топик команды вниз: {@code <root>/<path>/command/to/<серийный номер устройства>/from/<источник>}
     * (protocol/spec/lmash-v1.md, «Команды вниз»). Адресат - серийный номер устройства, а не userId бойца:
     * по userId никто не подписан. Подпись метода не менялась, поменялся смысл второго числового аргумента.
     *
     * @param destinationSerial серийный номер устройства-получателя
     * @param sourceId          идентификатор источника (командира)
     */
    public static String buildCommandPublishTopic(
            String networkRoot,
            String hierarchyPath,
            long destinationSerial,
            long sourceId
    ) {
        return buildTopic(networkRoot, hierarchyPath, TYPE_COMMAND, formatHexId(destinationSerial), formatHexId(sourceId));
    }

    /**
     * Формирует топик подписки на входящие команды/сообщения для устройства с известным путем в дереве.
     * Пример: mesh-a/7F10/21A0/0304/command/to/19AA0221/#
     */
    public static String buildDeviceSubscriptionTopic(
            String networkRoot,
            String hierarchyPath,
            String messageType,
            long myId
    ) {
        String cleanRoot = sanitize(networkRoot);
        String cleanPath = sanitize(hierarchyPath);
        return cleanRoot + "/" + cleanPath + "/" + messageType + "/to/" + formatHexId(myId) + "/#";
    }

    /**
     * Подписки устройства на команды по всем уровням иерархии от корня сети до его собственного пути:
     * {@code <root>/command/to/<serial>/#}, {@code <root>/<p1>/command/to/<serial>/#},
     * {@code <root>/<p1>/<p2>/command/to/<serial>/#} и так до {@code <root>/<path>/command/to/<serial>/#}.
     *
     * <p>Командир публикует приказ в путь из своего кода, а боец живёт глубже него. Подписка только на свой путь
     * молча теряла такой приказ (брокер принимал публикацию, у бойца подписчика не было). Теперь приказ доходит
     * от любого командира, чей путь выше бойца или совпадает с ним. Адресат по-прежнему один серийный номер,
     * чужие приказы бойцу не приходят.
     */
    public static List<String> buildCommandSubscriptionsAlongPath(
            String networkRoot,
            String hierarchyPath,
            long myId
    ) {
        String cleanRoot = sanitize(networkRoot);
        String cleanPath = sanitize(hierarchyPath);
        String tail = "/" + TYPE_COMMAND + "/to/" + formatHexId(myId) + "/#";
        List<String> filters = new ArrayList<>();
        StringBuilder prefix = new StringBuilder(cleanRoot);
        filters.add(prefix + tail);
        if (!cleanPath.isEmpty()) {
            for (String segment : cleanPath.split("/")) {
                if (segment.isEmpty()) {
                    continue;
                }
                prefix.append('/').append(segment);
                filters.add(prefix + tail);
            }
        }
        return filters;
    }

    /**
     * Формирует подписку на всё поддерево подразделения (для командира/штаба).
     * Пример: mesh-a/7F10/21A0/#
     */
    public static String buildSubtreeSubscriptionTopic(
            String networkRoot,
            String hierarchyPath
    ) {
        String cleanRoot = sanitize(networkRoot);
        String cleanPath = sanitize(hierarchyPath);
        return cleanRoot + "/" + cleanPath + "/#";
    }

    private static String buildTopic(
            String networkRoot,
            String hierarchyPath,
            String messageType,
            String destination,
            String source
    ) {
        String cleanRoot = sanitize(networkRoot);
        String cleanPath = sanitize(hierarchyPath);
        return cleanRoot + "/" + cleanPath + "/" + messageType + "/to/" + destination + "/from/" + source;
    }

    public static String formatHexId(long id) {
        return String.format(Locale.US, "%016X", id);
    }

    private static String sanitize(String part) {
        Objects.requireNonNull(part, "Topic component must not be null");
        String trimmed = part.trim();
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1);
        }
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}