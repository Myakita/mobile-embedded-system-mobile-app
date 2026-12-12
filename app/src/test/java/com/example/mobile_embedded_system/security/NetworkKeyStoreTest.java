package com.example.mobile_embedded_system.security;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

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
 * Ключи сети по паре (networkId, keyId): адресация, обёртка через backend, зануление, AAD, векторы конверта v1.
 */
public class NetworkKeyStoreTest {

    private static final String NET_A = "net-a";
    private static final String NET_B = "net-b";
    private static final byte[] NO_AAD = new byte[0];

    private FakeKeyBackend backend;
    private FakeKeyBackend.MemoryBlobStore blobs;
    private NetworkKeyStore store;

    @Before
    public void setUp() {
        backend = new FakeKeyBackend();
        blobs = new FakeKeyBackend.MemoryBlobStore();
        store = new NetworkKeyStore(backend, blobs);
    }

    private static byte[] key(int length, int seed) {
        byte[] key = new byte[length];
        for (int i = 0; i < length; i++) key[i] = (byte) (seed + i);
        return key;
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static void assertCode(CryptoErrorCode expected, CryptoException e) {
        assertEquals(expected, e.getErrorCode());
    }

    private static void assertAllZero(byte[] array) {
        assertNotNull(array);
        for (byte b : array) assertEquals(0, b);
    }

    @Test
    public void roundTripThroughBackendWrappedKey() throws Exception {
        store.importKey(NET_A, 7L, CryptoAlgorithm.AES_256_GCM, key(32, 1));
        byte[] plaintext = bytes("TELEMETRY_FRAME");

        byte[] first = store.encrypt(NET_A, 7L, plaintext, NO_AAD);
        byte[] second = store.encrypt(NET_A, 7L, plaintext, NO_AAD);

        assertArrayEquals(plaintext, store.decrypt(NET_A, 7L, first, NO_AAD));
        assertArrayEquals(plaintext, store.decrypt(NET_A, 7L, second, NO_AAD));
        assertFalse("IV должен быть случайным на каждое сообщение", Arrays.equals(first, second));
        // В хранилище лежит blob, а не открытый ключ.
        byte[] stored = blobs.get(NET_A, 7L);
        assertNotNull(stored);
        assertEquals("Сырой ключ не должен встречаться в blob ни в каком месте", -1, indexOf(stored, key(32, 1)));
    }

    @Test
    public void indexOfFindsSubArrayAnywhere() {
        // Страховка самого хелпера: иначе проверка "ключа нет в blob" прошла бы на любом входе.
        byte[] needle = {5, 6, 7};
        assertEquals(0, indexOf(new byte[]{5, 6, 7, 1}, needle));
        assertEquals(2, indexOf(new byte[]{1, 2, 5, 6, 7}, needle));
        assertEquals(-1, indexOf(new byte[]{5, 6, 1, 7}, needle));
        assertEquals(-1, indexOf(new byte[]{5, 6}, needle));
    }

    @Test
    public void importKeyFailsAndStoresNothingWhenBlobStoreRejectsWrite() {
        blobs.failPuts = true;
        try {
            store.importKey(NET_A, 1L, CryptoAlgorithm.AES_128_GCM, key(16, 1));
            fail("Если blob не записан, импорт не должен считаться успешным");
        } catch (CryptoException e) {
            assertCode(CryptoErrorCode.UNSUPPORTED_CRYPTO, e);
        }
        assertEquals(0, blobs.size());
        assertFalse(store.hasKey(NET_A, 1L));
        // Материал, ушедший в wrap, затёрт и на этом пути.
        assertEquals(1, backend.wrapCalls);
        assertAllZero(backend.lastWrapInput);
    }

    @Test
    public void unwrapAfterWrapperKeyDestroyedFailsWithUnknownKeyAndCreatesNoNewKey() throws Exception {
        store.importKey(NET_A, 1L, CryptoAlgorithm.AES_128_GCM, key(16, 1));
        byte[] ciphertext = store.encrypt(NET_A, 1L, bytes("order"), NO_AAD);
        assertEquals(1, backend.wrapCalls);

        // Ключ-обёртка уничтожен, а blob в хранилище остался (например, clear() прервался между шагами).
        backend.destroy();
        assertNotNull(blobs.get(NET_A, 1L));

        try {
            store.decrypt(NET_A, 1L, ciphertext, NO_AAD);
            fail("Без ключа-обёртки blob не разворачивается");
        } catch (CryptoException e) {
            assertCode(CryptoErrorCode.UNKNOWN_KEY, e);
        }
        assertEquals("unwrap не должен выпускать новый ключ-обёртку", 1, backend.wrapCalls);
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    @Test
    public void rightKeyIdInWrongNetworkFails() throws Exception {
        store.importKey(NET_A, 1L, CryptoAlgorithm.AES_128_GCM, key(16, 1));
        store.importKey(NET_B, 1L, CryptoAlgorithm.AES_128_GCM, key(16, 100));
        byte[] fromA = store.encrypt(NET_A, 1L, bytes("order"), NO_AAD);

        assertArrayEquals(bytes("order"), store.decrypt(NET_A, 1L, fromA, NO_AAD));
        try {
            store.decrypt(NET_B, 1L, fromA, NO_AAD);
            fail("Тот же keyId в другой сети с другим ключом не должен расшифровывать");
        } catch (CryptoException e) {
            assertCode(CryptoErrorCode.AUTHENTICATION_FAILED, e);
        }
        try {
            store.decrypt("net-c", 1L, fromA, NO_AAD);
            fail("В сети без ключа с таким keyId расшифровка невозможна");
        } catch (CryptoException e) {
            assertCode(CryptoErrorCode.UNKNOWN_KEY, e);
        }
    }

    @Test
    public void unknownKeyIdInKnownNetworkFails() throws Exception {
        store.importKey(NET_A, 1L, CryptoAlgorithm.AES_128_GCM, key(16, 1));
        try {
            store.encrypt(NET_A, 2L, bytes("x"), NO_AAD);
            fail("Ожидался UNKNOWN_KEY");
        } catch (CryptoException e) {
            assertCode(CryptoErrorCode.UNKNOWN_KEY, e);
        }
    }

    @Test
    public void tamperedStoredBlobFails() throws Exception {
        store.importKey(NET_A, 1L, CryptoAlgorithm.AES_128_GCM, key(16, 1));
        byte[] ciphertext = store.encrypt(NET_A, 1L, bytes("order"), NO_AAD);

        byte[] blob = blobs.get(NET_A, 1L);
        blob[blob.length - 1] ^= 1;
        blobs.put(NET_A, 1L, blob);

        try {
            store.decrypt(NET_A, 1L, ciphertext, NO_AAD);
            fail("Изменённый blob не должен разворачиваться");
        } catch (CryptoException e) {
            assertCode(CryptoErrorCode.AUTHENTICATION_FAILED, e);
        }
    }

    @Test
    public void chaCha20ImportIsRejectedAndNothingIsStored() {
        try {
            store.importKey(NET_A, 3L, CryptoAlgorithm.CHACHA20_POLY1305, key(32, 1));
            fail("ChaCha20 нельзя импортировать: в AndroidKeyStore он не живёт");
        } catch (CryptoException e) {
            assertCode(CryptoErrorCode.UNSUPPORTED_CRYPTO, e);
            assertTrue(e.getMessage().contains("ChaCha20"));
        }
        assertEquals(0, blobs.size());
        assertEquals(0, backend.wrapCalls);
    }

    @Test
    public void keyLengthNotMatchingProfileIsRejected() {
        try {
            store.importKey(NET_A, 1L, CryptoAlgorithm.AES_256_GCM, key(16, 1));
            fail("16 байт не подходят профилю AES-256");
        } catch (CryptoException e) {
            assertCode(CryptoErrorCode.UNSUPPORTED_CRYPTO, e);
        }
        assertEquals(0, blobs.size());
    }

    @Test
    public void rawKeyMaterialIsZeroedAfterEveryOperation() throws Exception {
        byte[] raw = key(16, 1);
        store.importKey(NET_A, 1L, CryptoAlgorithm.AES_128_GCM, raw);
        // Материал [algoId][ключ] — 17 байт; после импорта копия, ушедшая в wrap, занулена.
        assertEquals(17, backend.lastWrapInput.length);
        assertAllZero(backend.lastWrapInput);
        assertArrayEquals("массив вызывающего не трогаем", key(16, 1), raw);

        backend.lastUnwrapResult = null;
        byte[] ciphertext = store.encrypt(NET_A, 1L, bytes("order"), NO_AAD);
        assertEquals(17, backend.lastUnwrapResult.length);
        assertAllZero(backend.lastUnwrapResult);

        backend.lastUnwrapResult = null;
        store.decrypt(NET_A, 1L, ciphertext, NO_AAD);
        assertEquals(17, backend.lastUnwrapResult.length);
        assertAllZero(backend.lastUnwrapResult);

        // Ошибочный путь тоже затирает ключ.
        backend.lastUnwrapResult = null;
        try {
            store.decrypt(NET_A, 1L, new byte[]{12, 1, 2}, NO_AAD);
            fail("Короткий пакет должен быть отвергнут");
        } catch (CryptoException e) {
            assertCode(CryptoErrorCode.DECRYPTION_FAILED, e);
        }
        assertAllZero(backend.lastUnwrapResult);
    }

    @Test
    public void aadMismatchFailsAndMatchingAadPasses() throws Exception {
        store.importKey(NET_A, 1L, CryptoAlgorithm.AES_128_GCM, key(16, 1));
        byte[] header = bytes("header-1");
        byte[] ciphertext = store.encrypt(NET_A, 1L, bytes("order"), header);

        assertArrayEquals(bytes("order"), store.decrypt(NET_A, 1L, ciphertext, bytes("header-1")));
        for (byte[] wrong : new byte[][]{bytes("header-2"), NO_AAD, null}) {
            try {
                store.decrypt(NET_A, 1L, ciphertext, wrong);
                fail("Другой AAD не должен проходить проверку");
            } catch (CryptoException e) {
                assertCode(CryptoErrorCode.AUTHENTICATION_FAILED, e);
            }
        }
    }

    @Test
    public void nullAadMeansEmptyAad() throws Exception {
        store.importKey(NET_A, 1L, CryptoAlgorithm.AES_128_GCM, key(16, 1));
        byte[] ciphertext = store.encrypt(NET_A, 1L, bytes("order"), null);
        assertArrayEquals(bytes("order"), store.decrypt(NET_A, 1L, ciphertext, NO_AAD));
    }

    @Test
    public void clearDropsBlobsAndWrapperKey() throws Exception {
        store.importKey(NET_A, 1L, CryptoAlgorithm.AES_128_GCM, key(16, 1));
        byte[] ciphertext = store.encrypt(NET_A, 1L, bytes("order"), NO_AAD);

        store.clear();

        assertTrue(backend.destroyed);
        assertNull(blobs.get(NET_A, 1L));
        try {
            store.decrypt(NET_A, 1L, ciphertext, NO_AAD);
            fail("После clear ключей нет");
        } catch (CryptoException e) {
            assertCode(CryptoErrorCode.UNKNOWN_KEY, e);
        }
    }

    @Test
    public void androidBackendWithoutKeystoreFailsInsteadOfFallingBackToMemory() {
        // Обычная JVM: провайдера AndroidKeyStore нет, значит обёртка обязана упасть, а не уйти в память.
        NetworkKeyStore production = new NetworkKeyStore(new KeyBackend.AndroidKeyBackend(), blobs);
        try {
            production.importKey(NET_A, 1L, CryptoAlgorithm.AES_128_GCM, key(16, 1));
            fail("Без Keystore ключ нельзя сохранять");
        } catch (CryptoException e) {
            assertCode(CryptoErrorCode.UNSUPPORTED_CRYPTO, e);
        }
        assertEquals(0, blobs.size());
    }

    // ---- Общие векторы конверта v1 (protocol/vectors/envelope/aead-v1.json) ----

    @Test
    public void sharedEnvelopeVectorsPassThroughNetworkPath() throws Exception {
        String dir = System.getProperty("protocolVectors");
        assertNotNull("Не задано системное свойство protocolVectors", dir);
        String text = new String(Files.readAllBytes(new File(dir, "envelope/aead-v1.json").toPath()), StandardCharsets.UTF_8);
        Matcher records = Pattern.compile("\\{[^{}]*\\}").matcher(text);

        int seen = 0;
        boolean keyIdOneDecrypted = false;
        while (records.find()) {
            String record = records.group();
            seen++;
            String name = field(record, "name");
            CryptoAlgorithm algorithm = CryptoAlgorithm.fromName(field(record, "profile"));
            long recordKeyId = Long.parseLong(field(record, "keyId"));
            byte[] rawKey = unhex(field(record, "keyHex"));
            byte[] envelope = unhex(field(record, "envelopeHex"));
            long envelopeKeyId = ByteBuffer.wrap(envelope, 1, Long.BYTES).order(ByteOrder.LITTLE_ENDIAN).getLong();
            byte[] body = Arrays.copyOfRange(envelope, 1 + Long.BYTES, envelope.length);
            String expectedError = field(record, "error");
            String expectedPlaintext = field(record, "plaintextHex");

            NetworkKeyStore fresh = new NetworkKeyStore(new FakeKeyBackend(), new FakeKeyBackend.MemoryBlobStore());
            CryptoErrorCode actual = null;
            byte[] plaintext = null;
            try {
                fresh.importKey("vectors", recordKeyId, algorithm, rawKey);
                plaintext = fresh.decrypt("vectors", envelopeKeyId, body, NO_AAD);
            } catch (CryptoException e) {
                actual = e.getErrorCode();
            }

            if (algorithm == CryptoAlgorithm.CHACHA20_POLY1305) {
                // ChaCha20 по сознательному решению не принимается новым путём (нет в AndroidKeyStore).
                assertEquals(name, CryptoErrorCode.UNSUPPORTED_CRYPTO, actual);
            } else if (expectedError != null) {
                assertEquals(name, CryptoErrorCode.valueOf(expectedError), actual);
            } else {
                assertNull(name, actual);
                assertArrayEquals(name, unhex(expectedPlaintext), plaintext);
                if (recordKeyId == 1L) keyIdOneDecrypted = true;
            }
        }
        assertEquals("Ожидалось 8 записей в aead-v1.json", 8, seen);
        assertTrue("Вектор keyId=1 должен расшифроваться через (networkId, keyId)", keyIdOneDecrypted);
    }

    private static String field(String record, String name) {
        Matcher m = Pattern.compile("\"" + name + "\"\\s*:\\s*\"?([^\",}\\s]+)\"?").matcher(record);
        return m.find() ? m.group(1) : null;
    }

    private static byte[] unhex(String value) {
        byte[] out = new byte[value.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(value.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }
}
