package com.example.mobile_embedded_system.transport;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class TemperatureSampleCrypto {
    static final String TOPIC = "bench/temperature/sample-encrypted";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BYTES = 16;

    private TemperatureSampleCrypto() {}

    static byte[] decrypt(byte[] key, byte[] payload) throws GeneralSecurityException {
        if (key.length != 32 || payload.length <= NONCE_BYTES + TAG_BYTES || payload.length > 1024) {
            throw new GeneralSecurityException("Invalid thermometer sample");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(TAG_BYTES * Byte.SIZE, payload, 0, NONCE_BYTES));
        cipher.updateAAD(TOPIC.getBytes(StandardCharsets.US_ASCII));
        return cipher.doFinal(payload, NONCE_BYTES, payload.length - NONCE_BYTES);
    }
}
