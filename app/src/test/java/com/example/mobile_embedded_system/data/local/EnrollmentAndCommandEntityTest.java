package com.example.mobile_embedded_system.data.local;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import com.example.mobile_embedded_system.domain.orders.CommandStatus;
import com.example.mobile_embedded_system.enroll.EnrollmentPayload;
import com.example.mobile_embedded_system.enroll.EnrollmentRecord;
import com.example.mobile_embedded_system.enroll.Role;
import com.example.mobile_embedded_system.security.CryptoAlgorithm;

import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public class EnrollmentAndCommandEntityTest {

    private static EnrollmentRecord record() {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 7);
        return EnrollmentRecord.from(EnrollmentPayload.builder()
                .networkId("net-alpha")
                .role(Role.FIGHTER)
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
                .nonce(new byte[16])
                .build());
    }

    @Test
    public void fromRecordCopiesEveryFieldAndUsesEnumNames() {
        EnrollmentRecord record = record();

        EnrollmentEntity e = EnrollmentEntity.fromRecord(record, 1_700_000_000_000L);

        assertEquals(EnrollmentEntity.SINGLE_ROW_ID, e.id);
        assertEquals("net-alpha", e.networkId);
        assertEquals("FIGHTER", e.role);
        assertEquals(42L, e.userId);
        assertEquals("430572065", e.serial);
        assertEquals("mesh-a", e.root);
        assertEquals("7F10", e.hierarchyPath);
        assertEquals(3L, e.keyId);
        assertEquals("AES_256_GCM", e.algorithm);
        assertEquals("имя enum, а не отображаемое «AES-256-GCM»: по нему читается обратно через valueOf",
                CryptoAlgorithm.AES_256_GCM, CryptoAlgorithm.valueOf(e.algorithm));
        assertEquals(Role.FIGHTER, Role.valueOf(e.role));
        assertEquals("broker.example.org", e.brokerHost);
        assertEquals(8883, e.brokerPort);
        assertArrayEquals(record.getCaPem(), e.caPem);
        assertEquals(1_800_000_600L, e.notAfterEpochSec);
        assertEquals(1_700_000_000_000L, e.enrolledAtMs);
    }

    @Test
    public void entityHoldsNoNetworkKeyMaterial() {
        EnrollmentEntity e = EnrollmentEntity.fromRecord(record(), 1L);
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 7);
        for (Field f : EnrollmentEntity.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            try {
                Object value = f.get(e);
                if (value instanceof byte[]) {
                    assertEquals("единственный массив байт в сущности: CA, не ключ (поле " + f.getName() + ")",
                            "caPem", f.getName());
                    assertEquals(false, Arrays.equals(key, (byte[]) value));
                }
            } catch (IllegalAccessException ex) {
                throw new AssertionError(ex);
            }
        }
    }

    @Test
    public void caPemInEntityIsACopy() {
        EnrollmentRecord record = record();
        EnrollmentEntity e = EnrollmentEntity.fromRecord(record, 1L);

        e.caPem[0] = 0;

        assertEquals('-', record.getCaPem()[0]);
    }

    @Test
    public void newCommandDefaultsToCreatedOutbound() {
        CommandEntity c = new CommandEntity("cmd-1", "mesh-a", 1, 2, 3, 4, 5);

        assertEquals("CREATED", c.status);
        assertEquals(CommandStatus.CREATED, c.statusValue());
        assertEquals(CommandEntity.DIRECTION_OUT, c.direction);
        assertEquals("OUT", c.direction);
    }

    @Test
    public void statusRoundTripsThroughItsName() {
        CommandEntity c = new CommandEntity("cmd-1", "mesh-a", 1, 2, 3, 4, 5);

        for (CommandStatus s : CommandStatus.values()) {
            c.setStatusValue(s);
            assertEquals(s.name(), c.status);
            assertEquals(s, c.statusValue());
        }
    }

    @Test
    public void unknownOrBrokenStatusReadsAsFailedInsteadOfThrowing() {
        CommandEntity c = new CommandEntity("cmd-1", "mesh-a", 1, 2, 3, 4, 5);

        c.status = "SOMETHING_FROM_THE_FUTURE";
        assertEquals(CommandStatus.FAILED, c.statusValue());

        c.status = null;
        assertNotNull(c.statusValue());
        assertEquals(CommandStatus.FAILED, c.statusValue());
    }
}
