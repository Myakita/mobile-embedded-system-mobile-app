package com.example.mobile_embedded_system.enroll;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.data.local.EnrollmentDao;
import com.example.mobile_embedded_system.data.local.EnrollmentEntity;
import com.example.mobile_embedded_system.domain.orders.ReplayGuard;
import com.example.mobile_embedded_system.domain.orders.SequenceStore;
import com.example.mobile_embedded_system.security.CryptoAlgorithm;
import com.example.mobile_embedded_system.security.FakeKeyBackend;
import com.example.mobile_embedded_system.security.NetworkKeyStore;

import org.junit.Before;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Подключение к сети: строка + ключ через NetworkKeyStore, правило одной сети, откат при сбое записи.
 */
public class EnrollmentManagerTest {

    private static final String NET_A = "net-a";
    private static final String NET_B = "net-b";
    private static final byte[] NO_AAD = new byte[0];

    /** Строка в памяти вместо Room; переиспользуется другими тестами пакета. */
    public static final class MemoryDao implements EnrollmentDao {
        public EnrollmentEntity row;
        /** Если true, save бросает исключение, как БД на переполненном диске. */
        public boolean failSave;

        @Override
        public void save(EnrollmentEntity enrollment) {
            if (failSave) {
                throw new IllegalStateException("disk full");
            }
            row = enrollment;
        }

        @Override
        public EnrollmentEntity get() {
            return row;
        }

        @Override
        public void clear() {
            row = null;
        }
    }

    /** Счётчики в памяти вместо Room. */
    public static final class MemorySequences implements SequenceStore {
        private final Map<String, Long> incoming = new HashMap<>();
        private final Map<String, Long> outgoing = new HashMap<>();

        @Override
        public long highWater(String networkId, String source) {
            return incoming.getOrDefault(networkId + "\u0000" + source, 0L);
        }

        @Override
        public void setHighWater(String networkId, String source, long seq) {
            incoming.put(networkId + "\u0000" + source, seq);
        }

        @Override
        public long lastOutbound(String networkId) {
            return outgoing.getOrDefault(networkId, 0L);
        }

        @Override
        public void setLastOutbound(String networkId, long seq) {
            outgoing.put(networkId, seq);
        }

        /** Если true, resetInbound бросает исключение, как БД, отказавшая после записи строки. */
        public boolean failReset;

        @Override
        public void resetInbound(String networkId) {
            if (failReset) {
                throw new IllegalStateException("db locked");
            }
            incoming.keySet().removeIf(key -> key.startsWith(networkId + "\u0000"));
        }
    }

    private MemoryDao dao;
    private MemorySequences sequences;
    private NetworkKeyStore keys;
    private EnrollmentManager manager;

    @Before
    public void setUp() {
        dao = new MemoryDao();
        sequences = new MemorySequences();
        keys = new NetworkKeyStore(new FakeKeyBackend(), new FakeKeyBackend.MemoryBlobStore());
        manager = new EnrollmentManager(dao, keys, sequences, () -> 123_456L);
    }

    private static byte[] key(int length, int seed) {
        byte[] key = new byte[length];
        for (int i = 0; i < length; i++) {
            key[i] = (byte) (seed + i);
        }
        return key;
    }

    private static EnrollmentRecord record(String networkId, Role role, long userId, long keyId, CryptoAlgorithm algorithm) {
        return EnrollmentRecord.from(EnrollmentPayload.builder()
                .networkId(networkId)
                .role(role)
                .userId(userId)
                .serial("430572065")
                .rootTopic("mesh-a")
                .hierarchyPath("7F10/21A0")
                .keyId(keyId)
                .keyAlgorithm(algorithm)
                .key(new byte[algorithm.getKeySizeBits() / 8])
                .brokerHost("10.0.2.2")
                .brokerPort(8883)
                .caPem("-----BEGIN CERTIFICATE-----".getBytes(StandardCharsets.US_ASCII))
                .notAfterEpochSec(1_900_000_000L)
                .nonce(new byte[16])
                .build());
    }

    private static EnrollmentRecord record(String networkId, long keyId) {
        return record(networkId, Role.COMMANDER, 42L, keyId, CryptoAlgorithm.AES_256_GCM);
    }

    private static void assertAllZero(byte[] array) {
        for (byte b : array) {
            assertEquals(0, b);
        }
    }

    /** Шифрует независимо от NetworkKeyStore: [длина IV][IV][шифртекст + тег], формат конверта v1. */
    private static byte[] encryptWith(byte[] rawKey, byte[] plaintext) throws Exception {
        byte[] iv = new byte[12];
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(rawKey, "AES"), new GCMParameterSpec(128, iv));
        byte[] cipherText = cipher.doFinal(plaintext);
        byte[] out = new byte[1 + iv.length + cipherText.length];
        out[0] = (byte) iv.length;
        System.arraycopy(iv, 0, out, 1, iv.length);
        System.arraycopy(cipherText, 0, out, 1 + iv.length, cipherText.length);
        return out;
    }

    private static EnrollmentManager.Failure failureOf(EnrollmentManager.EnrollmentException e) {
        return e.getFailure();
    }

    @Test
    public void notEnrolledByDefault() {
        assertFalse(manager.isEnrolled());
        assertNull(manager.current());
    }

    @Test
    public void enrollThenCurrentReturnsTheRecordWithoutKeyMaterial() throws Exception {
        manager.enroll(record(NET_A, 7L), key(32, 1));

        assertTrue(manager.isEnrolled());
        EnrollmentRecord current = manager.current();
        assertNotNull(current);
        assertEquals(NET_A, current.getNetworkId());
        assertEquals(Role.COMMANDER, current.getRole());
        assertEquals(42L, current.getUserId());
        assertEquals("430572065", current.getSerial());
        assertEquals("mesh-a", current.getRootTopic());
        assertEquals("7F10/21A0", current.getHierarchyPath());
        assertEquals(7L, current.getKeyId());
        assertEquals(CryptoAlgorithm.AES_256_GCM, current.getKeyAlgorithm());
        assertEquals("10.0.2.2", current.getBrokerHost());
        assertEquals(8883, current.getBrokerPort());
        assertEquals(1_900_000_000L, current.getNotAfterEpochSec());
        assertEquals(123_456L, dao.row.enrolledAtMs);
        // сырой ключ в строке и в записи не хранится
        assertAllZero(current.getKey());
    }

    @Test
    public void importedKeyIsTheRealKeyAndCallerArrayIsZeroed() throws Exception {
        byte[] raw = key(32, 5);
        byte[] copy = raw.clone();
        byte[] plaintext = "TELEMETRY_FRAME".getBytes(StandardCharsets.UTF_8);

        manager.enroll(record(NET_A, 7L), raw);

        assertAllZero(raw);
        assertTrue(keys.hasKey(NET_A, 7L));
        // зашифровано независимо ключом copy: расшифровать через хранилище можно, только если импортирован именно он
        assertArrayEquals(plaintext, keys.decrypt(NET_A, 7L, encryptWith(copy, plaintext), NO_AAD));
    }

    @Test
    public void unsupportedAlgorithmIsRefusedAndNothingIsStored() {
        EnrollmentRecord chacha = record(NET_A, Role.FIGHTER, 9L, 1L, CryptoAlgorithm.CHACHA20_POLY1305);

        EnrollmentManager.EnrollmentException e = assertThrows(EnrollmentManager.EnrollmentException.class,
                () -> manager.enroll(chacha, key(32, 1)));

        assertEquals(EnrollmentManager.Failure.KEY_REJECTED, failureOf(e));
        assertNull(dao.row);
        assertFalse(manager.isEnrolled());
        assertFalse(keys.hasKey(NET_A, 1L));
    }

    @Test
    public void keyOfWrongLengthIsRefusedAndNothingIsStored() {
        EnrollmentManager.EnrollmentException e = assertThrows(EnrollmentManager.EnrollmentException.class,
                () -> manager.enroll(record(NET_A, 1L), key(16, 1)));

        assertEquals(EnrollmentManager.Failure.KEY_REJECTED, failureOf(e));
        assertNull(dao.row);
        assertFalse(keys.hasKey(NET_A, 1L));
    }

    @Test
    public void missingRecordOrKeyIsInvalidInput() {
        assertEquals(EnrollmentManager.Failure.INVALID_INPUT, assertThrows(EnrollmentManager.EnrollmentException.class,
                () -> manager.enroll(null, key(32, 1))).getFailure());
        assertEquals(EnrollmentManager.Failure.INVALID_INPUT, assertThrows(EnrollmentManager.EnrollmentException.class,
                () -> manager.enroll(record(NET_A, 1L), null)).getFailure());
        assertFalse(manager.isEnrolled());
    }

    @Test
    public void reEnrollInTheSameNetworkReplacesRowAndDropsTheOldKey() throws Exception {
        manager.enroll(record(NET_A, 1L), key(32, 1));
        byte[] fresh = key(32, 90);
        byte[] freshCopy = fresh.clone();

        manager.enroll(record(NET_A, Role.FIGHTER, 77L, 2L, CryptoAlgorithm.AES_256_GCM), fresh);

        EnrollmentRecord current = manager.current();
        assertEquals(Role.FIGHTER, current.getRole());
        assertEquals(77L, current.getUserId());
        assertEquals(2L, current.getKeyId());
        assertFalse("прежний keyId не должен оставаться в хранилище", keys.hasKey(NET_A, 1L));
        byte[] plaintext = {1, 2, 3};
        assertArrayEquals(plaintext, keys.decrypt(NET_A, 2L, encryptWith(freshCopy, plaintext), NO_AAD));
    }

    @Test
    public void reEnrollWithTheSameKeyIdOverwritesTheKey() throws Exception {
        manager.enroll(record(NET_A, 1L), key(32, 1));
        byte[] fresh = key(32, 50);
        byte[] freshCopy = fresh.clone();

        manager.enroll(record(NET_A, 1L), fresh);

        byte[] plaintext = {9, 8, 7};
        assertArrayEquals(plaintext, keys.decrypt(NET_A, 1L, encryptWith(freshCopy, plaintext), NO_AAD));
    }

    @Test
    public void otherNetworkIsRefusedWithoutClearAndTheFirstEnrollmentSurvives() throws Exception {
        manager.enroll(record(NET_A, 1L), key(32, 1));

        EnrollmentManager.EnrollmentException e = assertThrows(EnrollmentManager.EnrollmentException.class,
                () -> manager.enroll(record(NET_B, 5L), key(32, 2)));

        assertEquals(EnrollmentManager.Failure.NETWORK_MISMATCH, failureOf(e));
        assertEquals(NET_A, manager.current().getNetworkId());
        assertTrue(keys.hasKey(NET_A, 1L));
        assertFalse("ключ отклонённой сети не должен попасть в хранилище", keys.hasKey(NET_B, 5L));
    }

    @Test
    public void afterClearAnotherNetworkCanBeEnrolled() throws Exception {
        manager.enroll(record(NET_A, 1L), key(32, 1));
        keys.importKey("unrelated", 9L, CryptoAlgorithm.AES_128_GCM, key(16, 3));

        manager.clear();

        assertFalse(manager.isEnrolled());
        assertNull(dao.row);
        assertFalse(keys.hasKey(NET_A, 1L));
        assertTrue("clear снимает подключение, а не стирает все ключи", keys.hasKey("unrelated", 9L));

        manager.enroll(record(NET_B, 5L), key(32, 2));
        assertEquals(NET_B, manager.current().getNetworkId());
        assertTrue(keys.hasKey(NET_B, 5L));
    }

    @Test
    public void clearWhenNotEnrolledIsHarmless() {
        manager.clear();
        manager.clear();

        assertFalse(manager.isEnrolled());
    }

    @Test
    public void failedRowWriteRollsBackTheNewKey() {
        dao.failSave = true;

        EnrollmentManager.EnrollmentException e = assertThrows(EnrollmentManager.EnrollmentException.class,
                () -> manager.enroll(record(NET_A, 1L), key(32, 1)));

        assertEquals(EnrollmentManager.Failure.STORAGE, failureOf(e));
        assertFalse(keys.hasKey(NET_A, 1L));
        assertFalse(manager.isEnrolled());
    }

    @Test
    public void unreadableRowCountsAsNotEnrolledAndDoesNotBlockEnrollment() throws Exception {
        EnrollmentEntity broken = EnrollmentEntity.fromRecord(record(NET_A, 1L), 1L);
        broken.role = "GENERAL";
        dao.row = broken;

        assertNull(manager.current());
        assertFalse(manager.isEnrolled());

        manager.enroll(record(NET_B, 5L), key(32, 2));
        assertEquals(NET_B, manager.current().getNetworkId());
    }

    @Test
    public void enrollClearsInboundMarksOfThatNetworkOnly() throws Exception {
        sequences.setHighWater(NET_A, "s1", 500L);
        sequences.setHighWater(NET_A, "s2", 7L);
        sequences.setHighWater(NET_B, "s1", 9L);
        sequences.setLastOutbound(NET_A, 33L);

        manager.enroll(record(NET_A, 1L), key(32, 1));

        assertEquals(0L, sequences.highWater(NET_A, "s1"));
        assertEquals(0L, sequences.highWater(NET_A, "s2"));
        assertEquals("другая сеть не затронута", 9L, sequences.highWater(NET_B, "s1"));
        assertEquals("исходящий счётчик монотонен между подключениями", 33L, sequences.lastOutbound(NET_A));
    }

    @Test
    public void reEnrollWithNewKeyLetsReinstalledPeerRestartFromSequenceOne() throws Exception {
        long now = 1_700_000_000_000L;
        ReplayGuard guard = new ReplayGuard(sequences, () -> now);
        manager.enroll(record(NET_A, 1L), key(32, 1));
        guard.commit(NET_A, "peer", 500L);
        assertEquals(ReplayGuard.Verdict.REPLAY, guard.check(NET_A, "peer", 1L, now));

        manager.enroll(record(NET_A, 2L), key(32, 2));

        assertEquals(ReplayGuard.Verdict.ACCEPT, guard.check(NET_A, "peer", 1L, now));
    }

    @Test
    public void refusedEnrollDoesNotResetInboundMarks() throws Exception {
        manager.enroll(record(NET_A, 1L), key(32, 1));
        sequences.setHighWater(NET_A, "s1", 500L);
        sequences.setHighWater(NET_B, "s1", 9L);

        // ключ отклонён
        assertThrows(EnrollmentManager.EnrollmentException.class,
                () -> manager.enroll(record(NET_A, 2L), key(16, 1)));
        // другая сеть без clear
        assertThrows(EnrollmentManager.EnrollmentException.class,
                () -> manager.enroll(record(NET_B, 5L), key(32, 2)));
        // пустой ввод
        assertThrows(EnrollmentManager.EnrollmentException.class,
                () -> manager.enroll(null, key(32, 1)));
        // строку записать не удалось
        dao.failSave = true;
        assertThrows(EnrollmentManager.EnrollmentException.class,
                () -> manager.enroll(record(NET_A, 3L), key(32, 3)));

        assertEquals(500L, sequences.highWater(NET_A, "s1"));
        assertEquals(9L, sequences.highWater(NET_B, "s1"));
    }

    @Test
    public void failedInboundResetAfterSaveIsReportedAsStorageAndKeepsTheNewEnrollment() {
        sequences.failReset = true;

        EnrollmentManager.EnrollmentException e = assertThrows(EnrollmentManager.EnrollmentException.class,
                () -> manager.enroll(record(NET_A, 1L), key(32, 1)));

        assertEquals(EnrollmentManager.Failure.STORAGE, failureOf(e));
        assertTrue("строка и ключ уже записаны, повтор enroll безопасен", manager.isEnrolled());
        assertTrue(keys.hasKey(NET_A, 1L));
    }

    @Test
    public void resetReplayMarksZeroesOnlyTheNamedSourcesOfThatNetwork() {
        sequences.setHighWater(NET_A, "s1", 50L);
        sequences.setHighWater(NET_A, "s2", 7L);
        sequences.setHighWater(NET_B, "s1", 9L);
        sequences.setLastOutbound(NET_A, 33L);

        manager.resetReplayMarks(NET_A, "s1");

        assertEquals(0L, sequences.highWater(NET_A, "s1"));
        assertEquals(7L, sequences.highWater(NET_A, "s2"));
        assertEquals(9L, sequences.highWater(NET_B, "s1"));
        assertEquals(33L, sequences.lastOutbound(NET_A));
    }
}
