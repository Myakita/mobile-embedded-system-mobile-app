package com.example.mobile_embedded_system.security;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Единственный in-memory {@link KeyBackend} в кодовой базе, только для тестов. Настоящее AES-GCM-шифрование
 * случайным ключом-обёрткой (подмена или порча blob даёт ошибку), плюс шпионские поля: ссылки на массивы,
 * которые backend получил и отдал, чтобы тест мог проверить зануление.
 */
public class FakeKeyBackend implements KeyBackend {

    private static final int IV_LENGTH = 12;

    private final SecureRandom random = new SecureRandom();
    private byte[] wrapperKey = new byte[32];

    /** Последний массив, переданный в wrap (ссылка, не копия). */
    public byte[] lastWrapInput;
    /** Последний массив, возвращённый из unwrap (ссылка, не копия). */
    public byte[] lastUnwrapResult;
    public int wrapCalls;
    public int unwrapCalls;
    public boolean destroyed;

    public FakeKeyBackend() {
        random.nextBytes(wrapperKey);
    }

    @Override
    public byte[] wrap(byte[] raw) throws CryptoException {
        wrapCalls++;
        lastWrapInput = raw;
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(wrapperKey, "AES"), new GCMParameterSpec(128, iv));
            byte[] cipherText = cipher.doFinal(raw);
            byte[] blob = new byte[IV_LENGTH + cipherText.length];
            System.arraycopy(iv, 0, blob, 0, IV_LENGTH);
            System.arraycopy(cipherText, 0, blob, IV_LENGTH, cipherText.length);
            return blob;
        } catch (Exception e) {
            throw new CryptoException(CryptoErrorCode.UNSUPPORTED_CRYPTO, "fake wrap: " + e.getMessage(), e);
        }
    }

    @Override
    public byte[] unwrap(byte[] blob) throws CryptoException {
        unwrapCalls++;
        if (destroyed || wrapperKey == null) {
            throw new CryptoException(CryptoErrorCode.UNKNOWN_KEY, "fake: ключ-обёртка уничтожен");
        }
        if (blob == null || blob.length < IV_LENGTH + 16) {
            throw new CryptoException(CryptoErrorCode.DECRYPTION_FAILED, "fake: короткий blob");
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(wrapperKey, "AES"),
                    new GCMParameterSpec(128, Arrays.copyOfRange(blob, 0, IV_LENGTH)));
            lastUnwrapResult = cipher.doFinal(blob, IV_LENGTH, blob.length - IV_LENGTH);
            return lastUnwrapResult;
        } catch (AEADBadTagException e) {
            throw new CryptoException(CryptoErrorCode.AUTHENTICATION_FAILED, "fake: blob изменён", e);
        } catch (Exception e) {
            throw new CryptoException(CryptoErrorCode.DECRYPTION_FAILED, "fake unwrap: " + e.getMessage(), e);
        }
    }

    @Override
    public void destroy() {
        destroyed = true;
        Arrays.fill(wrapperKey, (byte) 0);
        wrapperKey = null;
    }

    /** In-memory {@link KeyBlobStore} для тестов; отдаёт и принимает копии. */
    public static class MemoryBlobStore implements KeyBlobStore {

        private final Map<String, byte[]> blobs = new HashMap<>();

        private static String key(String networkId, long keyId) {
            return networkId + "\u0000" + keyId;
        }

        /** Если true, put ничего не пишет и возвращает false (имитация неудачного commit()). */
        public boolean failPuts;

        @Override
        public boolean put(String networkId, long keyId, byte[] blob) {
            if (failPuts) {
                return false;
            }
            blobs.put(key(networkId, keyId), blob.clone());
            return true;
        }

        @Override
        public byte[] get(String networkId, long keyId) {
            byte[] blob = blobs.get(key(networkId, keyId));
            return blob == null ? null : blob.clone();
        }

        @Override
        public void remove(String networkId, long keyId) {
            blobs.remove(key(networkId, keyId));
        }

        @Override
        public void clear() {
            blobs.clear();
        }

        public int size() {
            return blobs.size();
        }
    }
}
