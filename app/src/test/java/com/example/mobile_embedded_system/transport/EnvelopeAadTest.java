package com.example.mobile_embedded_system.transport;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.security.CryptoAlgorithm;
import com.example.mobile_embedded_system.security.CryptoErrorCode;
import com.example.mobile_embedded_system.security.CryptoException;
import com.example.mobile_embedded_system.security.FakeKeyBackend;
import com.example.mobile_embedded_system.security.KeyStoreManager;
import com.example.mobile_embedded_system.security.NetworkKeyStore;

import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Конверт с привязкой к топику: хвост топика, сборка и разбор, общие векторы aead-aad-v1.json (все семь записей).
 */
public class EnvelopeAadTest {

    private static final String NET = "mesh-a";
    private static final long KEY_ID = 5L;
    private static final byte[] NO_AAD = new byte[0];
    private static final String TOPIC = "mesh-a/7F10/21A0/command/to/0000000019AA0221/from/00000000000003E9";

    private KeyStoreManager keys;

    @Before
    public void setUp() throws Exception {
        keys = new KeyStoreManager(new NetworkKeyStore(new FakeKeyBackend(), new FakeKeyBackend.MemoryBlobStore()));
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) key[i] = (byte) (i * 7 + 3);
        keys.importNetworkKey(NET, KEY_ID, CryptoAlgorithm.AES_256_GCM, key);
    }

    private static byte[] plain() {
        byte[] data = new byte[54];
        for (int i = 0; i < data.length; i++) data[i] = (byte) i;
        return data;
    }

    private static byte[] unhex(String hex) {
        byte[] bytes = new byte[hex.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return bytes;
    }

    private static CryptoErrorCode failureOf(KeyStoreManager keys, byte[] envelope, String topic) {
        try {
            EnvelopeAad.open(keys, NET, envelope, topic);
            return null;
        } catch (CryptoException e) {
            return e.getErrorCode();
        }
    }

    // ---- хвост топика ----

    @Test
    public void tailIsTheLastFiveLevelsWhateverTheHierarchyPath() {
        assertEquals("command/to/0000000019AA0221/from/00000000000003E9", EnvelopeAad.topicTail(TOPIC));
        assertEquals("тот же хвост при другом пути иерархии",
                EnvelopeAad.topicTail(TOPIC),
                EnvelopeAad.topicTail("mesh-a/command/to/0000000019AA0221/from/00000000000003E9"));
        assertEquals("ровно пять уровней", "telemetry/to/A/from/B", EnvelopeAad.topicTail("telemetry/to/A/from/B"));
    }

    @Test
    public void topicWithFewerThanFiveLevelsHasNoTail() {
        assertNull(EnvelopeAad.topicTail("to/A/from/B"));
        assertNull(EnvelopeAad.topicTail("c"));
        assertNull(EnvelopeAad.topicTail(""));
        assertNull(EnvelopeAad.topicTail(null));
    }

    // ---- сборка и разбор ----

    @Test
    public void sealedEnvelopeHasTheBoundFlagKeyIdAndTwelveByteIv() throws Exception {
        byte[] envelope = EnvelopeAad.seal(keys, NET, KEY_ID, plain(), TOPIC);

        assertEquals("1 + 8 + 1 + 12 + 54 + 16", 92, envelope.length);
        assertEquals(0x03, envelope[0]);
        assertEquals(KEY_ID, ByteBuffer.wrap(envelope, 1, 8).order(ByteOrder.LITTLE_ENDIAN).getLong());
        assertEquals(12, envelope[9]);
        assertArrayEquals(plain(), EnvelopeAad.open(keys, NET, envelope, TOPIC));
    }

    @Test
    public void envelopeOpensUnderAnotherHierarchyPathWithTheSameTail() throws Exception {
        byte[] envelope = EnvelopeAad.seal(keys, NET, KEY_ID, plain(), TOPIC);

        byte[] opened = EnvelopeAad.open(keys, NET, envelope,
                "mesh-a/BN1/CO2/PL3/command/to/0000000019AA0221/from/00000000000003E9");

        assertArrayEquals(plain(), opened);
    }

    @Test
    public void forwardedEnvelopeFailsAuthentication() throws Exception {
        byte[] envelope = EnvelopeAad.seal(keys, NET, KEY_ID, plain(), TOPIC);

        assertEquals("другой получатель", CryptoErrorCode.AUTHENTICATION_FAILED, failureOf(keys, envelope,
                "mesh-a/7F10/21A0/command/to/0000000019AA0222/from/00000000000003E9"));
        assertEquals("другой отправитель", CryptoErrorCode.AUTHENTICATION_FAILED, failureOf(keys, envelope,
                "mesh-a/7F10/21A0/command/to/0000000019AA0221/from/00000000000003EA"));
        assertEquals("telemetry вместо command", CryptoErrorCode.AUTHENTICATION_FAILED, failureOf(keys, envelope,
                "mesh-a/7F10/21A0/telemetry/to/0000000019AA0221/from/00000000000003E9"));
        assertEquals("топик без хвоста", CryptoErrorCode.AUTHENTICATION_FAILED, failureOf(keys, envelope, "c"));
    }

    @Test
    public void tamperedHeaderFailsAuthentication() throws Exception {
        byte[] downgraded = EnvelopeAad.seal(keys, NET, KEY_ID, plain(), TOPIC);
        downgraded[0] = EnvelopeAad.FLAG_PLAIN;
        assertEquals("флаг опущен до пустого AAD", CryptoErrorCode.AUTHENTICATION_FAILED,
                failureOf(keys, downgraded, TOPIC));

        byte[] cut = EnvelopeAad.seal(keys, NET, KEY_ID, plain(), TOPIC);
        cut[cut.length - 1] ^= 0x01;
        assertEquals("тег испорчен", CryptoErrorCode.AUTHENTICATION_FAILED, failureOf(keys, cut, TOPIC));
    }

    @Test
    public void envelopeWithEmptyAadStillOpensWhateverTheTopic() throws Exception {
        byte[] body = keys.encrypt(NET, KEY_ID, plain(), NO_AAD);
        ByteBuffer legacy = ByteBuffer.allocate(1 + 8 + body.length).order(ByteOrder.LITTLE_ENDIAN);
        legacy.put((byte) 0x01).putLong(KEY_ID).put(body);

        assertArrayEquals(plain(), EnvelopeAad.open(keys, NET, legacy.array(), "c"));
        assertArrayEquals(plain(), EnvelopeAad.open(keys, NET, legacy.array(), TOPIC));
    }

    @Test
    public void unknownFlagAndShortEnvelopeAreDecryptionErrors() throws Exception {
        byte[] envelope = EnvelopeAad.seal(keys, NET, KEY_ID, plain(), TOPIC);
        envelope[0] = 0x05;

        assertEquals(CryptoErrorCode.DECRYPTION_FAILED, failureOf(keys, envelope, TOPIC));
        assertEquals(CryptoErrorCode.DECRYPTION_FAILED, failureOf(keys, new byte[9], TOPIC));
        assertEquals(CryptoErrorCode.DECRYPTION_FAILED, failureOf(keys, null, TOPIC));
    }

    @Test
    public void envelopeForAKeyThatIsNotInTheStoreIsUnknownKey() throws Exception {
        byte[] envelope = EnvelopeAad.seal(keys, NET, KEY_ID, plain(), TOPIC);

        assertEquals(CryptoErrorCode.UNKNOWN_KEY, failureOf(
                new KeyStoreManager(new NetworkKeyStore(new FakeKeyBackend(), new FakeKeyBackend.MemoryBlobStore())),
                envelope, TOPIC));
    }

    @Test
    public void sealRefusesATopicWithoutTail() {
        assertThrows(IllegalArgumentException.class, () -> EnvelopeAad.seal(keys, NET, KEY_ID, plain(), "c"));
    }

    @Test
    public void sealWithoutAKeyFailsAsUnknownKey() {
        CryptoException e = assertThrows(CryptoException.class,
                () -> EnvelopeAad.seal(keys, NET, 99L, plain(), TOPIC));
        assertEquals(CryptoErrorCode.UNKNOWN_KEY, e.getErrorCode());
    }

    @Test
    public void aadIsHeaderFollowedByUtf8Tail() {
        byte[] header = new byte[EnvelopeAad.AAD_HEADER_SIZE];
        Arrays.fill(header, (byte) 0x11);

        byte[] aad = EnvelopeAad.boundAad(header, "command/to/A/from/B");

        assertEquals(10 + "command/to/A/from/B".length(), aad.length);
        assertArrayEquals(header, Arrays.copyOf(aad, 10));
        assertEquals("command/to/A/from/B", new String(aad, 10, aad.length - 10, StandardCharsets.UTF_8));
    }

    // ---- общие векторы ----

    private static String field(String record, String name) {
        Matcher m = Pattern.compile("\"" + name + "\"\\s*:\\s*\"?([^\",}\\s]+)\"?").matcher(record);
        return m.find() ? m.group(1) : null;
    }

    @Test
    public void sharedAadVectorsAllSevenRecords() throws Exception {
        String dir = System.getProperty("protocolVectors");
        assertNotNull("Не задано системное свойство protocolVectors", dir);
        String text = new String(Files.readAllBytes(new File(dir, "envelope/aead-aad-v1.json").toPath()),
                StandardCharsets.UTF_8);
        Matcher records = Pattern.compile("\\{[^{}]*\\}").matcher(text);

        int seen = 0;
        int opened = 0;
        while (records.find()) {
            String record = records.group();
            seen++;
            String name = field(record, "name");
            CryptoAlgorithm algorithm = CryptoAlgorithm.fromName(field(record, "profile"));
            String expectedError = field(record, "error");
            KeyStoreManager fresh = new KeyStoreManager(
                    new NetworkKeyStore(new FakeKeyBackend(), new FakeKeyBackend.MemoryBlobStore()));
            CryptoErrorCode actual = null;
            byte[] plaintext = null;
            try {
                fresh.importNetworkKey("vectors", Long.parseLong(field(record, "keyId")), algorithm,
                        unhex(field(record, "keyHex")));
                plaintext = EnvelopeAad.open(fresh, "vectors", unhex(field(record, "envelopeHex")),
                        field(record, "topicTail"));
            } catch (CryptoException e) {
                actual = e.getErrorCode();
            }

            if (algorithm == CryptoAlgorithm.CHACHA20_POLY1305) {
                // по сознательному решению сетевой путь принимает только AES-GCM (ChaCha нет в AndroidKeyStore)
                assertEquals(name, CryptoErrorCode.UNSUPPORTED_CRYPTO, actual);
            } else if (expectedError != null) {
                assertEquals(name, CryptoErrorCode.valueOf(expectedError), actual);
            } else {
                assertNull(name, actual);
                assertArrayEquals(name, unhex(field(record, "plaintextHex")), plaintext);
                opened++;
            }
        }
        assertEquals("Ожидалось 7 записей в aead-aad-v1.json", 7, seen);
        assertTrue("обе AES-записи с верным хвостом расшифровались", opened == 2);
    }
}
