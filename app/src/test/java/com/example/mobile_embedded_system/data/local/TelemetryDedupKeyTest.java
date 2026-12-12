package com.example.mobile_embedded_system.data.local;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import org.junit.Test;

/**
 * Ключ дедупликации в памяти транспортов совпадает по составу с первичным ключом таблицы
 * (network_id, device_serial, sequence).
 */
public class TelemetryDedupKeyTest {

    @Test
    public void sameFrameInSameNetworkIsADuplicate() {
        assertEquals(TelemetryEntity.dedupKey("mesh-a", 99L, 5L), TelemetryEntity.dedupKey("mesh-a", 99L, 5L));
    }

    @Test
    public void sameSerialAndSequenceInAnotherNetworkIsNotADuplicate() {
        assertNotEquals(TelemetryEntity.dedupKey("mesh-a", 99L, 5L), TelemetryEntity.dedupKey("mesh-b", 99L, 5L));
    }

    @Test
    public void serialAndSequenceCannotBeSwappedIntoOneKey() {
        assertNotEquals(TelemetryEntity.dedupKey("mesh-a", 1L, 23L), TelemetryEntity.dedupKey("mesh-a", 12L, 3L));
        assertNotEquals(TelemetryEntity.dedupKey("mesh-a", 99L, 5L), TelemetryEntity.dedupKey("mesh-a", 99L, 6L));
    }
}
