package com.example.mobile_embedded_system.security;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

@RunWith(AndroidJUnit4.class)
public class BenchEnvelopeTest {
    @Test
    public void decryptsSharedVectorsAndRejectsTampering() throws Exception {
        JSONArray vectors = new JSONArray(readAssetText("aead-v1.json"));
        assertTrue("Ожидалось не меньше 8 векторов AEAD", vectors.length() >= 8);
        KeyStoreManager manager = new KeyStoreManager();
        for (int i = 0; i < vectors.length(); i++) {
            JSONObject vector = vectors.getJSONObject(i);
            byte[] envelope = unhex(vector.getString("envelopeHex"));
            byte[] key = unhex(vector.getString("keyHex"));
            if (vector.has("error")) {
                assertRejected(manager, vector, i, envelope, key);
                continue;
            }
            String profile = vector.getString("profile");
            CryptoAlgorithm algorithm = CryptoAlgorithm.fromName(profile);
            assertNotNull(profile, algorithm);
            assertEquals(1, envelope[0]);
            long keyId = ByteBuffer.wrap(envelope, 1, Long.BYTES).order(ByteOrder.LITTLE_ENDIAN).getLong();
            byte[] body = Arrays.copyOfRange(envelope, 1 + Long.BYTES, envelope.length);
            String alias = "bench_vector_" + i;
            manager.registerProfile(new CryptoProfile(alias, keyId, algorithm, alias, 0));
            try {
                manager.importKeyToKeyStore(alias, algorithm, key);
                assertArrayEquals(profile, unhex(vector.getString("plaintextHex")), manager.decrypt(keyId, body));

                byte[] damaged = body.clone();
                damaged[damaged.length - 1] ^= 1;
                assertBadTag(manager, keyId, damaged);
                key[0] ^= 1;
                manager.importKeyToKeyStore(alias, algorithm, key);
                assertBadTag(manager, keyId, body);
            } finally {
                manager.unregisterProfile(keyId);
            }
        }
    }

    /**
     * Запись с error: профиль регистрируется под keyId записи, расшифровка идёт по keyId из конверта
     * (байты 1..8), тело — с байта 9. Ожидается CryptoException с кодом из поля error.
     */
    private static void assertRejected(KeyStoreManager manager, JSONObject vector, int index,
                                       byte[] envelope, byte[] key) throws Exception {
        long recordKeyId = vector.getLong("keyId");
        CryptoAlgorithm algorithm = CryptoAlgorithm.fromName(vector.getString("profile"));
        String alias = "bench_vector_" + index;
        manager.registerProfile(new CryptoProfile(alias, recordKeyId, algorithm, alias, 0));
        try {
            if (algorithm != null) {
                manager.importKeyToKeyStore(alias, algorithm, key);
            }
            long envelopeKeyId = ByteBuffer.wrap(envelope, 1, Long.BYTES).order(ByteOrder.LITTLE_ENDIAN).getLong();
            byte[] body = Arrays.copyOfRange(envelope, 1 + Long.BYTES, envelope.length);
            try {
                manager.decrypt(envelopeKeyId, body);
                fail("Запись с error принята: " + vector.getString("name"));
            } catch (CryptoException failure) {
                assertEquals(CryptoErrorCode.valueOf(vector.getString("error")), failure.getErrorCode());
            }
        } finally {
            manager.unregisterProfile(recordKeyId);
        }
    }

    private static void assertBadTag(KeyStoreManager manager, long keyId, byte[] body) throws Exception {
        try {
            manager.decrypt(keyId, body);
            fail("AEAD message was accepted");
        } catch (CryptoException failure) {
            assertEquals(CryptoErrorCode.AUTHENTICATION_FAILED, failure.getErrorCode());
        }
    }

    private static String readAssetText(String name) throws Exception {
        try (InputStream in = InstrumentationRegistry.getInstrumentation().getContext().getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int read;
            while ((read = in.read(chunk)) != -1) {
                out.write(chunk, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static byte[] unhex(String value) {
        byte[] bytes = new byte[value.length() / 2];
        for (int index = 0; index < bytes.length; index++) {
            bytes[index] = (byte) Integer.parseInt(value.substring(2 * index, 2 * index + 2), 16);
        }
        return bytes;
    }
}
