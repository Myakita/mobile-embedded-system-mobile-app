package com.example.mobile_embedded_system.enroll;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

import com.example.mobile_embedded_system.security.CryptoAlgorithm;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Запись о подключении строится только из валидного содержимого и не отдаёт наружу свои массивы.
 */
public class EnrollmentRecordTest {

    private static EnrollmentPayload.Builder base() {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 7);
        return EnrollmentPayload.builder()
                .networkId("net-alpha")
                .role(Role.COMMANDER)
                .userId(42L)
                .serial("430572065")
                .rootTopic("mesh-a")
                .hierarchyPath("7F10")
                .keyId(3L)
                .keyAlgorithm(CryptoAlgorithm.AES_256_GCM)
                .key(key)
                .brokerHost("broker.example.org")
                .brokerPort(8883)
                .caPem("-----BEGIN CERTIFICATE-----".getBytes(StandardCharsets.US_ASCII))
                .notAfterEpochSec(1_800_000_600L)
                .nonce(new byte[16]);
    }

    @Test
    public void recordCopiesPayloadFields() {
        EnrollmentPayload payload = base().build();

        EnrollmentRecord record = EnrollmentRecord.from(payload);

        assertEquals("net-alpha", record.getNetworkId());
        assertEquals(Role.COMMANDER, record.getRole());
        assertEquals(42L, record.getUserId());
        assertEquals("430572065", record.getSerial());
        assertEquals("mesh-a", record.getRootTopic());
        assertEquals("7F10", record.getHierarchyPath());
        assertEquals(3L, record.getKeyId());
        assertEquals(CryptoAlgorithm.AES_256_GCM, record.getKeyAlgorithm());
        assertArrayEquals(payload.getKey(), record.getKey());
        assertEquals("broker.example.org", record.getBrokerHost());
        assertEquals(8883, record.getBrokerPort());
        assertArrayEquals(payload.getCaPem(), record.getCaPem());
        assertEquals(1_800_000_600L, record.getNotAfterEpochSec());
        assertArrayEquals(payload.getNonce(), record.getNonce());
    }

    @Test
    public void invalidPayloadCannotBecomeRecord() {
        assertThrows(IllegalArgumentException.class, () -> EnrollmentRecord.from(base().userId(0L).build()));
        assertThrows(IllegalArgumentException.class, () -> EnrollmentRecord.from(base().serial("").build()));
        assertThrows(IllegalArgumentException.class, () -> EnrollmentRecord.from(
                base().keyAlgorithm(CryptoAlgorithm.AES_128_GCM).build()));
    }

    @Test
    public void mutatingReturnedKeyDoesNotChangeRecord() {
        EnrollmentRecord record = EnrollmentRecord.from(base().build());

        record.getKey()[0] = 0;
        record.getCaPem()[0] = 0;
        record.getNonce()[0] = 1;

        assertEquals(7, record.getKey()[0]);
        assertEquals('-', record.getCaPem()[0]);
        assertEquals(0, record.getNonce()[0]);
    }

    @Test
    public void recordIsIndependentOfBuilderArrays() {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 7);
        EnrollmentPayload payload = base().key(key).build();

        key[0] = 99;

        assertEquals(7, EnrollmentRecord.from(payload).getKey()[0]);
    }

    @Test
    public void toStringDoesNotLeakKeyMaterial() {
        EnrollmentRecord record = EnrollmentRecord.from(base().build());

        assertFalse(record.toString().contains("BEGIN"));
        assertFalse(record.toString().contains(Arrays.toString(record.getKey())));
    }
}
