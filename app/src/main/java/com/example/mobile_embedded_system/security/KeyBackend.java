package com.example.mobile_embedded_system.security;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Обёртка сырого ключа сети: ключ шифруется неэкспортируемым ключом-обёрткой и хранится только в виде blob.
 * Production-реализация — {@link AndroidKeyBackend}; в тестах подставляется FakeKeyBackend.
 */
public interface KeyBackend {

    /** Шифрует сырой ключ; результат безопасно хранить в SharedPreferences. */
    byte[] wrap(byte[] raw) throws CryptoException;

    /** Расшифровывает blob, полученный из {@link #wrap}. Повреждённый blob — CryptoException. */
    byte[] unwrap(byte[] blob) throws CryptoException;

    /** Удаляет ключ-обёртку: все ранее выданные blob становятся нечитаемыми. */
    void destroy() throws CryptoException;

    /**
     * Ключ-обёртка AES-256-GCM в AndroidKeyStore под фиксированным алиасом. IV генерирует сам Keystore
     * (setRandomizedEncryptionRequired), вызывающий IV не задаёт; blob = [длина IV (1 байт)][IV][шифротекст + тег].
     * Если Keystore недоступен, откатов в память нет: CryptoException.
     */
    final class AndroidKeyBackend implements KeyBackend {

        private static final String KEYSTORE_PROVIDER = "AndroidKeyStore";
        private static final String WRAPPER_ALIAS = "mes_network_key_wrapper";
        private static final String TRANSFORMATION = "AES/GCM/NoPadding";
        private static final int WRAPPER_KEY_BITS = 256;
        private static final int IV_LENGTH = 12;
        private static final int TAG_BITS = 128;

        @Override
        public synchronized byte[] wrap(byte[] raw) throws CryptoException {
            if (raw == null || raw.length == 0) {
                throw new CryptoException(CryptoErrorCode.UNSUPPORTED_CRYPTO, "Нечего оборачивать: ключ пуст");
            }
            try {
                Cipher cipher = Cipher.getInstance(TRANSFORMATION);
                cipher.init(Cipher.ENCRYPT_MODE, wrapperKey(true));
                byte[] iv = cipher.getIV();
                if (iv == null || iv.length != IV_LENGTH) {
                    throw new CryptoException(CryptoErrorCode.UNSUPPORTED_CRYPTO, "Keystore вернул IV неожиданной длины");
                }
                byte[] cipherText = cipher.doFinal(raw);
                byte[] blob = new byte[1 + iv.length + cipherText.length];
                blob[0] = (byte) iv.length;
                System.arraycopy(iv, 0, blob, 1, iv.length);
                System.arraycopy(cipherText, 0, blob, 1 + iv.length, cipherText.length);
                return blob;
            } catch (CryptoException e) {
                throw e;
            } catch (Exception e) {
                throw new CryptoException(CryptoErrorCode.UNSUPPORTED_CRYPTO, "AndroidKeyStore не смог обернуть ключ: " + e.getMessage(), e);
            }
        }

        @Override
        public synchronized byte[] unwrap(byte[] blob) throws CryptoException {
            if (blob == null || blob.length < 1 + IV_LENGTH + TAG_BITS / Byte.SIZE || (blob[0] & 0xFF) != IV_LENGTH) {
                throw new CryptoException(CryptoErrorCode.DECRYPTION_FAILED, "Некорректный blob ключа");
            }
            try {
                byte[] iv = Arrays.copyOfRange(blob, 1, 1 + IV_LENGTH);
                Cipher cipher = Cipher.getInstance(TRANSFORMATION);
                cipher.init(Cipher.DECRYPT_MODE, wrapperKey(false), new GCMParameterSpec(TAG_BITS, iv));
                return cipher.doFinal(blob, 1 + IV_LENGTH, blob.length - 1 - IV_LENGTH);
            } catch (CryptoException e) {
                throw e;
            } catch (AEADBadTagException e) {
                throw new CryptoException(CryptoErrorCode.AUTHENTICATION_FAILED, "Blob ключа изменён или принадлежит другому ключу-обёртке", e);
            } catch (Exception e) {
                throw new CryptoException(CryptoErrorCode.DECRYPTION_FAILED, "AndroidKeyStore не смог развернуть ключ: " + e.getMessage(), e);
            }
        }

        @Override
        public synchronized void destroy() throws CryptoException {
            try {
                KeyStore keyStore = loadKeyStore();
                if (keyStore.containsAlias(WRAPPER_ALIAS)) {
                    keyStore.deleteEntry(WRAPPER_ALIAS);
                }
            } catch (Exception e) {
                throw new CryptoException(CryptoErrorCode.UNSUPPORTED_CRYPTO, "Не удалось удалить ключ-обёртку: " + e.getMessage(), e);
            }
        }

        private static KeyStore loadKeyStore() throws Exception {
            KeyStore keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER);
            keyStore.load(null);
            return keyStore;
        }

        /**
         * Ключ-обёртка под фиксированным алиасом. Создаётся только при {@code createIfMissing} (то есть в wrap):
         * unwrap после destroy() не должен тихо выпускать новый ключ, а обязан сообщить, что ключа нет.
         */
        private static SecretKey wrapperKey(boolean createIfMissing) throws Exception {
            KeyStore keyStore = loadKeyStore();
            if (keyStore.containsAlias(WRAPPER_ALIAS)) {
                SecretKey existing = (SecretKey) keyStore.getKey(WRAPPER_ALIAS, null);
                if (existing != null) {
                    return existing;
                }
            }
            if (!createIfMissing) {
                throw new CryptoException(CryptoErrorCode.UNKNOWN_KEY, "Ключ-обёртка отсутствует: blob развернуть нечем");
            }
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER);
            generator.init(new KeyGenParameterSpec.Builder(
                    WRAPPER_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(WRAPPER_KEY_BITS)
                    .setRandomizedEncryptionRequired(true)
                    .build());
            return generator.generateKey();
        }
    }
}
