package com.example.mobile_embedded_system.domain.network;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import static org.junit.Assert.assertEquals;

import java.util.List;

import org.eclipse.paho.client.mqttv3.MqttTopic;
import org.junit.Test;

public class MqttTopicBuilderTest {

    @Test
    public void testTelemetryPublishTopic() {
        String topic = MqttTopicBuilder.buildTelemetryPublishTopic(
                "mesh-a",
                "7F10/21A0/0304",
                0x7A831204L,
                0x19AA0221L
        );
        assertEquals("mesh-a/7F10/21A0/0304/telemetry/to/000000007A831204/from/0000000019AA0221", topic);
    }

    @Test
    public void testCommandPublishTopic() {
        String topic = MqttTopicBuilder.buildCommandPublishTopic(
                "mesh-a",
                "7F10/21A0/0304",
                0x19AA0221L,
                0x7A831204L
        );
        assertEquals("mesh-a/7F10/21A0/0304/command/to/0000000019AA0221/from/000000007A831204", topic);
    }

    @Test
    public void testDeviceSubscriptionTopic() {
        String topic = MqttTopicBuilder.buildDeviceSubscriptionTopic(
                "mesh-a",
                "7F10/21A0/0304",
                MqttTopicBuilder.TYPE_COMMAND,
                0x19AA0221L
        );
        assertEquals("mesh-a/7F10/21A0/0304/command/to/0000000019AA0221/#", topic);
    }

    @Test
    public void testSubtreeSubscriptionTopic() {
        String topic = MqttTopicBuilder.buildSubtreeSubscriptionTopic(
                "mesh-a",
                "7F10/21A0"
        );
        assertEquals("mesh-a/7F10/21A0/#", topic);
    }

    @Test
    public void testFull64BitIdFormat() {
        long large64BitId = 0x123456789ABCDEF0L;
        String formatted = MqttTopicBuilder.formatHexId(large64BitId);
        assertEquals("123456789ABCDEF0", formatted);
    }

    @Test
    public void topicTypeConstants() {
        assertEquals("telemetry", MqttTopicBuilder.TYPE_TELEMETRY);
        assertEquals("command", MqttTopicBuilder.TYPE_COMMAND);
    }

    @Test
    public void slashesAndSpacesAroundComponentsAreTrimmed() {
        String topic = MqttTopicBuilder.buildTelemetryPublishTopic(" /mesh-a/ ", "//7F10/21A0//", 1L, 2L);
        assertEquals("mesh-a/7F10/21A0/telemetry/to/0000000000000001/from/0000000000000002", topic);
    }

    @Test
    public void nullNetworkRootIsRejected() {
        try {
            MqttTopicBuilder.buildTelemetryPublishTopic(null, "7F10", 1L, 2L);
            fail("ожидался NullPointerException");
        } catch (NullPointerException expected) {
            assertTrue(expected.getMessage().contains("Topic component"));
        }
    }

    @Test(expected = NullPointerException.class)
    public void nullHierarchyPathIsRejected() {
        MqttTopicBuilder.buildCommandPublishTopic("mesh-a", null, 1L, 2L);
    }

    @Test(expected = NullPointerException.class)
    public void nullPathInSubscriptionIsRejected() {
        MqttTopicBuilder.buildSubtreeSubscriptionTopic("mesh-a", null);
    }

    @Test
    public void hexIdIsFixed16UpperCaseDigits() {
        assertEquals("0000000000000000", MqttTopicBuilder.formatHexId(0L));
        assertEquals("00000000000000FF", MqttTopicBuilder.formatHexId(255L));
    }

    @Test
    public void hexIdOfNegativeLongIsUnsignedRepresentation() {
        assertEquals("FFFFFFFFFFFFFFFF", MqttTopicBuilder.formatHexId(-1L));
        assertEquals("8000000000000000", MqttTopicBuilder.formatHexId(Long.MIN_VALUE));
    }

    @Test
    public void telemetryTopicHasNineSegmentsForThreeLevelPath() {
        String topic = MqttTopicBuilder.buildTelemetryPublishTopic("mesh-a", "7F10/21A0/0304", 0x7A831204L, 0x19AA0221L);
        String[] seg = topic.split("/");
        assertEquals(9, seg.length);
        assertEquals("mesh-a", seg[0]);
        assertEquals("telemetry", seg[4]);
        assertEquals("to", seg[5]);
        assertEquals("from", seg[7]);
    }

    @Test
    public void deviceSubscriptionForTelemetryType() {
        assertEquals("mesh-b/AA/telemetry/to/0000000000000010/#",
                MqttTopicBuilder.buildDeviceSubscriptionTopic("mesh-b", "AA", MqttTopicBuilder.TYPE_TELEMETRY, 0x10L));
    }

    @Test
    public void subtreeSubscriptionTrimsSlashes() {
        assertEquals("mesh-a/7F10/#", MqttTopicBuilder.buildSubtreeSubscriptionTopic("/mesh-a/", "/7F10/"));
    }

    @Test
    public void commandPublishedToASerialIsDeliveredByThatDevicesOwnSubscriptionOnly() {
        long ownSerial = 0x19AA0221L;
        long otherSerial = 0x19AA0222L;
        String ownFilter = MqttTopicBuilder.buildDeviceSubscriptionTopic(
                "mesh-a", "7F10/21A0/0304", MqttTopicBuilder.TYPE_COMMAND, ownSerial);

        assertTrue(MqttTopic.isMatched(ownFilter,
                MqttTopicBuilder.buildCommandPublishTopic("mesh-a", "7F10/21A0/0304", ownSerial, 1001L)));
        assertFalse("команда на другой serial не попадает в чужую подписку", MqttTopic.isMatched(ownFilter,
                MqttTopicBuilder.buildCommandPublishTopic("mesh-a", "7F10/21A0/0304", otherSerial, 1001L)));
        assertFalse("userId бойца вместо serial не попадает в подписку устройства", MqttTopic.isMatched(ownFilter,
                MqttTopicBuilder.buildCommandPublishTopic("mesh-a", "7F10/21A0/0304", 1002L, 1001L)));
    }

    private static boolean deliveredByAny(List<String> filters, String topic) {
        for (String filter : filters) {
            if (MqttTopic.isMatched(filter, topic)) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void commandFromACommanderAboveTheFighterIsDeliveredEvenThoughFighterPathIsDeeper() {
        // Случай, который терялся молча: командир публикует в свой путь, боец живёт на два уровня глубже.
        long serial = 0x05F4108DL;
        String fighterPath = "BN1/CO2/PL3/SQ1/1001/1002";
        String commanderPath = "BN1/CO2/PL3/SQ1";
        String order = MqttTopicBuilder.buildCommandPublishTopic("mesh-a", commanderPath, serial, 1001L);

        assertFalse("подписка только на свой путь приказ не получает",
                MqttTopic.isMatched(MqttTopicBuilder.buildDeviceSubscriptionTopic(
                        "mesh-a", fighterPath, MqttTopicBuilder.TYPE_COMMAND, serial), order));
        List<String> filters = MqttTopicBuilder.buildCommandSubscriptionsAlongPath("mesh-a", fighterPath, serial);
        assertTrue(deliveredByAny(filters, order));
        // командир ровно на пути бойца и командир выше всех уровней тоже доходят
        assertTrue(deliveredByAny(filters, MqttTopicBuilder.buildCommandPublishTopic("mesh-a", fighterPath, serial, 1001L)));
        assertTrue(deliveredByAny(filters, MqttTopicBuilder.buildCommandPublishTopic("mesh-a", "BN1", serial, 1001L)));
    }

    @Test
    public void alongPathSubscriptionsStayAddressedToOneSerialAndOneBranch() {
        long serial = 0x05F4108DL;
        List<String> filters = MqttTopicBuilder.buildCommandSubscriptionsAlongPath(
                "mesh-a", "BN1/CO2/PL3/SQ1/1001/1002", serial);
        assertFalse("чужой serial", deliveredByAny(filters,
                MqttTopicBuilder.buildCommandPublishTopic("mesh-a", "BN1/CO2/PL3/SQ1", serial + 1, 1001L)));
        assertFalse("соседняя ветка", deliveredByAny(filters,
                MqttTopicBuilder.buildCommandPublishTopic("mesh-a", "BN1/CO2/PL4", serial, 1001L)));
        assertFalse("другая сеть", deliveredByAny(filters,
                MqttTopicBuilder.buildCommandPublishTopic("mesh-b", "BN1/CO2/PL3/SQ1", serial, 1001L)));
        // Граница, которую подписка не снимает: командир НИЖЕ пути бойца бойцу не адресуется.
        assertFalse("командир глубже бойца", deliveredByAny(filters,
                MqttTopicBuilder.buildCommandPublishTopic("mesh-a", "BN1/CO2/PL3/SQ1/1001/1002/extra", serial, 1001L)));
    }

    @Test
    public void alongPathSubscriptionsListEveryLevelFromTheRoot() {
        List<String> filters = MqttTopicBuilder.buildCommandSubscriptionsAlongPath("/mesh-a/", "/7F10/21A0/", 0x19AA0221L);
        assertEquals(java.util.Arrays.asList(
                "mesh-a/command/to/0000000019AA0221/#",
                "mesh-a/7F10/command/to/0000000019AA0221/#",
                "mesh-a/7F10/21A0/command/to/0000000019AA0221/#"), filters);
    }

    @Test
    public void topicMatchesReadmeExampleForVectorIds() {
        // Идентификаторы векторов протокола: deviceSerial 430572065 = 0x19AA0221, destination 2055410180 = 0x7A831204.
        assertEquals("mesh-a/7F10/21A0/0304/command/to/000000007A831204/from/0000000019AA0221",
                MqttTopicBuilder.buildCommandPublishTopic("mesh-a", "7F10/21A0/0304", 2055410180L, 430572065L));
    }
}
