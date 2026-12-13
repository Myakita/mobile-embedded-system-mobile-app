package com.example.mobile_embedded_system.domain.network;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Топики конфигурации (K-4, config-v1.md, «MQTT-топики»): запрос {@code config/to/<устройство>/from/<клиент>},
 * ответ с переставленными частями, обе части 16 hex в верхнем регистре.
 */
public class ConfigTopicsTest {

    private static final long CLIENT = 2055410180L;   // 000000007A831204 (стенд)
    private static final long DEVICE = 99881100L;     // 0000000005F4108C

    @Test
    public void requestTopicIsRootPathConfigToDeviceFromClient() {
        assertEquals("mesh-a/7F10/21A0/config/to/0000000005F4108C/from/000000007A831204",
                MqttTopicBuilder.buildConfigRequestTopic("mesh-a", "7F10/21A0", DEVICE, CLIENT));
    }

    @Test
    public void replyTopicSwapsTheParts() {
        assertEquals("mesh-a/7F10/21A0/config/to/000000007A831204/from/0000000005F4108C",
                MqttTopicBuilder.buildConfigReplyTopic("mesh-a", "7F10/21A0", CLIENT, DEVICE));
    }

    @Test
    public void hexIsSixteenUpperCaseDigitsWithLeadingZeros() {
        String topic = MqttTopicBuilder.buildConfigRequestTopic("mesh-a", "P", 0xABCDEFL, 0xFFFFFFFFL);

        assertEquals("mesh-a/P/config/to/0000000000ABCDEF/from/00000000FFFFFFFF", topic);
        String[] parts = topic.split("/");
        assertTrue(parts[3 + 1].matches("[0-9A-F]{16}"));
        assertTrue(parts[parts.length - 1].matches("[0-9A-F]{16}"));
    }

    @Test
    public void rootAndPathAreTrimmedLikeForCommandTopics() {
        assertEquals(MqttTopicBuilder.buildCommandPublishTopic("mesh-a", "7F10/21A0", DEVICE, CLIENT)
                        .replace("/command/", "/config/"),
                MqttTopicBuilder.buildConfigRequestTopic("/mesh-a/", "/7F10/21A0/", DEVICE, CLIENT));
    }

    @Test
    public void configTopicsAreRecognisedByTheMarker() {
        assertTrue(MqttTopicBuilder.isConfigTopic(
                MqttTopicBuilder.buildConfigReplyTopic("mesh-a", "7F10/21A0", CLIENT, DEVICE)));
        assertFalse(MqttTopicBuilder.isConfigTopic(
                MqttTopicBuilder.buildCommandPublishTopic("mesh-a", "7F10/21A0", DEVICE, CLIENT)));
        assertFalse(MqttTopicBuilder.isConfigTopic(
                MqttTopicBuilder.buildTelemetryPublishTopic("mesh-a", "7F10/21A0", 1001L, DEVICE)));
        assertFalse(MqttTopicBuilder.isConfigTopic(null));
        assertFalse(MqttTopicBuilder.isConfigTopic(""));
    }

    @Test
    public void parseReturnsToAndFromOfTheTail() {
        String[] parts = MqttTopicBuilder.parseConfigTopic(
                MqttTopicBuilder.buildConfigReplyTopic("mesh-a", "7F10/21A0", CLIENT, DEVICE));

        assertArrayEquals(new String[]{"000000007A831204", "0000000005F4108C"}, parts);
    }

    @Test
    public void parseRejectsAnythingButTheExactTail() {
        assertNull("строчный hex", MqttTopicBuilder.parseConfigTopic(
                "mesh-a/P/config/to/000000007a831204/from/0000000005F4108C"));
        assertNull("короткий hex", MqttTopicBuilder.parseConfigTopic("mesh-a/P/config/to/7A831204/from/05F4108C"));
        assertNull("не hex", MqttTopicBuilder.parseConfigTopic(
                "mesh-a/P/config/to/000000007A83120G/from/0000000005F4108C"));
        assertNull("нет from", MqttTopicBuilder.parseConfigTopic("mesh-a/P/config/to/000000007A831204/by/0000000005F4108C"));
        assertNull("config не там", MqttTopicBuilder.parseConfigTopic(
                "mesh-a/config/P/to/000000007A831204/from/0000000005F4108C"));
        assertNull("хвост после ответа", MqttTopicBuilder.parseConfigTopic(
                "mesh-a/P/config/to/000000007A831204/from/0000000005F4108C/extra"));
        assertNull("слишком коротко", MqttTopicBuilder.parseConfigTopic("config/to/000000007A831204/from"));
        assertNull(MqttTopicBuilder.parseConfigTopic(null));
    }
}
