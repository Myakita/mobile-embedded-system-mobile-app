package com.example.mobile_embedded_system;

import com.example.mobile_embedded_system.domain.network.MqttTopicBuilder;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class MqttTopicBuilderTest {

    @Test
    public void testFormatHexId64BitPreservesHighBits() {
        long large64BitId = 0x123456789ABCDEF0L;
        String formatted = MqttTopicBuilder.formatHexId(large64BitId);
        assertEquals("123456789ABCDEF0", formatted);
    }

    @Test
    public void commandTopicCarriesTheDestinationSerialInSpecForm() {
        // protocol/spec/lmash-v1.md, «Команды вниз»: command/to/<серийный номер, 16 hex>/from/<источник, 16 hex>
        String topic = MqttTopicBuilder.buildCommandPublishTopic("mesh-a", "7F10/21A0", 0x19AA0221L, 1001L);

        assertEquals("mesh-a/7F10/21A0/command/to/0000000019AA0221/from/00000000000003E9", topic);
    }
}
