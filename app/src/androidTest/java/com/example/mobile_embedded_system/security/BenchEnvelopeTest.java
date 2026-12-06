package com.example.mobile_embedded_system.security;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

import android.util.Base64;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

@RunWith(AndroidJUnit4.class)
public class BenchEnvelopeTest {
    @Test
    public void decryptsSharedVectorsAndRejectsTampering() throws Exception {
        String encoded = InstrumentationRegistry.getArguments().getString("benchVectors");
        assumeTrue("Pass the base64-encoded shared vector file as benchVectors", encoded != null);
        JSONArray vectors = new JSONArray(new String(Base64.decode(encoded, Base64.DEFAULT), StandardCharsets.UTF_8));
        assertEquals(3, vectors.length());
        KeyStoreManager manager = new KeyStoreManager();
        for (int i = 0; i < vectors.length(); i++) {
            JSONObject vector = vectors.getJSONObject(i);
            String profile = vector.getString("profile");
            CryptoAlgorithm algorithm = CryptoAlgorithm.valueOf(profile.toUpperCase(Locale.ROOT).replace('-', '_'));
            byte[] envelope = unhex(vector.getString("envelopeHex"));
            assertEquals(1, envelope[0]);
            long keyId = ByteBuffer.wrap(envelope, 1, Long.BYTES).order(ByteOrder.LITTLE_ENDIAN).getLong();
            byte[] body = Arrays.copyOfRange(envelope, 1 + Long.BYTES, envelope.length);
            byte[] key = unhex(vector.getString("keyHex"));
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

    private static void assertBadTag(KeyStoreManager manager, long keyId, byte[] body) throws Exception {
        try {
            manager.decrypt(keyId, body);
            fail("AEAD message was accepted");
        } catch (CryptoException failure) {
            assertEquals(CryptoErrorCode.AUTHENTICATION_FAILED, failure.getErrorCode());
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
