package com.example.mobile_embedded_system.security;

import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Ключи сетей по паре (networkId, keyId). Сырой ключ хранится только обёрнутым через {@link KeyBackend};
 * на время одной операции он разворачивается в память и сразу затирается. Допустимы только профили AES-GCM:
 * ChaCha20 в AndroidKeyStore не живёт, а enrollment выдаёт только AES.
 *
 * <p>Формат шифротекста совпадает с телом конверта v1 после keyId: [длина IV (1 байт)][IV][шифротекст + тег].
 */
public class NetworkKeyStore {

    private static final byte ALGO_AES_128_GCM = 1;
    private static final byte ALGO_AES_256_GCM = 2;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final byte[] NO_AAD = new byte[0];

    private final KeyBackend backend;
    private final KeyBlobStore blobStore;
    private final SecureRandom secureRandom = new SecureRandom();

    public NetworkKeyStore(KeyBackend backend, KeyBlobStore blobStore) {
        this.backend = backend;
        this.blobStore = blobStore;
    }

    /**
     * Оборачивает и сохраняет ключ. Массив {@code raw} принадлежит вызывающему и не меняется:
     * затирать его после вызова — забота вызывающего.
     */
    public synchronized void importKey(String networkId, long keyId, CryptoAlgorithm algorithm, byte[] raw) throws CryptoException {
        if (networkId == null || networkId.isEmpty()) {
            throw new CryptoException(CryptoErrorCode.UNKNOWN_KEY, "Не указан networkId");
        }
        if (algorithm == null) {
            throw new CryptoException(CryptoErrorCode.UNSUPPORTED_CRYPTO, "Алгоритм не указан");
        }
        byte algoId = algoId(algorithm);
        if (raw == null || raw.length != algorithm.getKeySizeBits() / Byte.SIZE) {
            throw new CryptoException(CryptoErrorCode.UNSUPPORTED_CRYPTO,
                    "Длина ключа не соответствует профилю " + algorithm.getName());
        }

        byte[] material = new byte[1 + raw.length];
        try {
            material[0] = algoId;
            System.arraycopy(raw, 0, material, 1, raw.length);
            if (!blobStore.put(networkId, keyId, backend.wrap(material))) {
                throw new CryptoException(CryptoErrorCode.UNSUPPORTED_CRYPTO,
                        "Не удалось сохранить ключ (networkId=" + networkId + ", keyId=" + keyId + ")");
            }
        } finally {
            Arrays.fill(material, (byte) 0);
        }
    }

    public synchronized boolean hasKey(String networkId, long keyId) {
        return blobStore.get(networkId, keyId) != null;
    }

    public synchronized void removeKey(String networkId, long keyId) {
        blobStore.remove(networkId, keyId);
    }

    /** Удаляет все ключи всех сетей и ключ-обёртку: оставшиеся копии blob больше не расшифровать. */
    public synchronized void clear() throws CryptoException {
        blobStore.clear();
        backend.destroy();
    }

    /**
     * Отдаёт сырой ключ сети. Нужен одному сценарию: командир выписывает код подключения (MES2) с ключом своей
     * сети. Остальной код ключ не получает: шифрование идёт через {@link #encrypt}/{@link #decrypt}.
     * Вызывающий обязан затереть результат сразу после использования.
     *
     * @throws CryptoException ключа нет или запись повреждена
     */
    public byte[] exportKey(String networkId, long keyId) throws CryptoException {
        byte[] material = loadMaterial(networkId, keyId);
        try {
            algorithmOf(material);
            return Arrays.copyOfRange(material, 1, material.length);
        } finally {
            Arrays.fill(material, (byte) 0);
        }
    }

    public byte[] encrypt(String networkId, long keyId, byte[] plaintext, byte[] aad) throws CryptoException {
        byte[] material = loadMaterial(networkId, keyId);
        try {
            CryptoAlgorithm algo = algorithmOf(material);
            byte[] iv = new byte[algo.getIvSizeBytes()];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(material, 1, material.length - 1, "AES"),
                    new GCMParameterSpec(algo.getTagSizeBits(), iv));
            updateAad(cipher, aad);
            byte[] cipherText = cipher.doFinal(plaintext == null ? new byte[0] : plaintext);

            byte[] result = new byte[1 + iv.length + cipherText.length];
            result[0] = (byte) iv.length;
            System.arraycopy(iv, 0, result, 1, iv.length);
            System.arraycopy(cipherText, 0, result, 1 + iv.length, cipherText.length);
            return result;
        } catch (CryptoException e) {
            throw e;
        } catch (Exception e) {
            throw new CryptoException(CryptoErrorCode.DECRYPTION_FAILED, "Ошибка зашифрования: " + e.getMessage(), e);
        } finally {
            Arrays.fill(material, (byte) 0);
        }
    }

    public byte[] decrypt(String networkId, long keyId, byte[] encryptedPayload, byte[] aad) throws CryptoException {
        byte[] material = loadMaterial(networkId, keyId);
        try {
            CryptoAlgorithm algo = algorithmOf(material);
            if (encryptedPayload == null || encryptedPayload.length <= 1) {
                throw new CryptoException(CryptoErrorCode.DECRYPTION_FAILED, "Короткий или пустой шифротекст");
            }
            int ivLength = encryptedPayload[0] & 0xFF;
            if (ivLength != algo.getIvSizeBytes()) {
                throw new CryptoException(CryptoErrorCode.DECRYPTION_FAILED, "Некорректная длина IV в пакете");
            }
            int cipherTextLen = encryptedPayload.length - 1 - ivLength;
            if (cipherTextLen < algo.getTagSizeBits() / Byte.SIZE) {
                throw new CryptoException(CryptoErrorCode.DECRYPTION_FAILED, "В пакете отсутствует полный тег AEAD");
            }

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(material, 1, material.length - 1, "AES"),
                    new GCMParameterSpec(algo.getTagSizeBits(), Arrays.copyOfRange(encryptedPayload, 1, 1 + ivLength)));
            updateAad(cipher, aad);
            return cipher.doFinal(encryptedPayload, 1 + ivLength, cipherTextLen);
        } catch (CryptoException e) {
            throw e;
        } catch (AEADBadTagException e) {
            throw new CryptoException(CryptoErrorCode.AUTHENTICATION_FAILED, "Ошибка проверки целостности AEAD (mismatch tag)", e);
        } catch (Exception e) {
            throw new CryptoException(CryptoErrorCode.DECRYPTION_FAILED, "Ошибка расшифрования пакета: " + e.getMessage(), e);
        } finally {
            Arrays.fill(material, (byte) 0);
        }
    }

    /** Разворачивает [algoId][ключ] из blob. Вызывающий обязан затереть результат. */
    private byte[] loadMaterial(String networkId, long keyId) throws CryptoException {
        byte[] blob;
        synchronized (this) {
            blob = blobStore.get(networkId, keyId);
        }
        if (blob == null) {
            throw new CryptoException(CryptoErrorCode.UNKNOWN_KEY,
                    "Ключ (networkId=" + networkId + ", keyId=" + keyId + ") не найден");
        }
        byte[] material = backend.unwrap(blob);
        if (material == null) {
            throw new CryptoException(CryptoErrorCode.DECRYPTION_FAILED, "Backend не вернул ключ");
        }
        return material;
    }

    private static CryptoAlgorithm algorithmOf(byte[] material) throws CryptoException {
        CryptoAlgorithm algo = null;
        if (material.length > 0) {
            if (material[0] == ALGO_AES_128_GCM) {
                algo = CryptoAlgorithm.AES_128_GCM;
            } else if (material[0] == ALGO_AES_256_GCM) {
                algo = CryptoAlgorithm.AES_256_GCM;
            }
        }
        if (algo == null || material.length != 1 + algo.getKeySizeBits() / Byte.SIZE) {
            throw new CryptoException(CryptoErrorCode.DECRYPTION_FAILED, "Повреждённая запись ключа");
        }
        return algo;
    }

    private static byte algoId(CryptoAlgorithm algorithm) throws CryptoException {
        switch (algorithm) {
            case AES_128_GCM:
                return ALGO_AES_128_GCM;
            case AES_256_GCM:
                return ALGO_AES_256_GCM;
            default:
                throw new CryptoException(CryptoErrorCode.UNSUPPORTED_CRYPTO,
                        "Профиль " + algorithm.getName() + " не поддерживается: в AndroidKeyStore допустим только AES-GCM");
        }
    }

    private static void updateAad(Cipher cipher, byte[] aad) {
        byte[] effective = aad == null ? NO_AAD : aad;
        if (effective.length > 0) {
            cipher.updateAAD(effective);
        }
    }
}
