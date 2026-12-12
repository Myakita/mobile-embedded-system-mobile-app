package com.example.mobile_embedded_system.enroll;

import com.example.mobile_embedded_system.security.CryptoErrorCode;
import com.example.mobile_embedded_system.security.CryptoException;
import com.example.mobile_embedded_system.security.WipeSecretStore;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Objects;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Реализация {@link WipeTokens} поверх {@link WipeSecretStore} (protocol/spec/lmash-v1.md, «Удалённое стирание»).
 *
 * <p>Сторона бойца: токен пришёл в коде MES2 и лежит обёрнутым ключом Keystore. {@link #verify} сравнивает за
 * постоянное время и без токена отвечает false (в том числе при повреждённом хранилище: отказ безопаснее стирания).
 *
 * <p>Сторона командира: {@code commanderWipeKey} (32 случайных байта) создаётся при первом обращении и живёт только
 * в хранилище; {@link #tokenFor} = первые 8 байт {@code HMAC-SHA256(key, "MES-WIPE-v1" || serial uint64 LE)} как
 * uint64 LE. Ключ не уходит с телефона, наружу идут только токены.
 *
 * <p>Методы ходят в хранилище настроек и Keystore: не с главного потока.
 */
public final class EnrollmentWipeTokens implements WipeTokens {

    static final int KEY_BYTES = 32;
    static final int TOKEN_BYTES = 8;
    private static final byte[] INFO = "MES-WIPE-v1".getBytes(StandardCharsets.US_ASCII);

    private final WipeSecretStore store;
    private final SecureRandom random;

    public EnrollmentWipeTokens(WipeSecretStore store) {
        this(store, new SecureRandom());
    }

    EnrollmentWipeTokens(WipeSecretStore store, SecureRandom random) {
        this.store = Objects.requireNonNull(store, "store");
        this.random = Objects.requireNonNull(random, "random");
    }

    /**
     * Токен для серийного номера по ключу командира: первые 8 байт HMAC-SHA256 как uint64 LE. Чистая функция, на ней
     * сверяются векторы протокола.
     */
    public static long compute(byte[] commanderWipeKey, long serial) {
        byte[] input = new byte[INFO.length + 8];
        System.arraycopy(INFO, 0, input, 0, INFO.length);
        ByteBuffer.wrap(input, INFO.length, 8).order(ByteOrder.LITTLE_ENDIAN).putLong(serial);
        byte[] mac = null;
        try {
            Mac hmac = Mac.getInstance("HmacSHA256");
            hmac.init(new SecretKeySpec(commanderWipeKey, "HmacSHA256"));
            mac = hmac.doFinal(input);
            return ByteBuffer.wrap(mac, 0, TOKEN_BYTES).order(ByteOrder.LITTLE_ENDIAN).getLong();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 недоступен", e);
        } finally {
            if (mac != null) {
                Arrays.fill(mac, (byte) 0);
            }
        }
    }

    @Override
    public boolean verify(long presented) {
        byte[] stored = null;
        byte[] candidate = toBytes(presented);
        try {
            stored = store.get(WipeSecretStore.Slot.FIGHTER_TOKEN);
            // isEqual сравнивает за постоянное время; чужая длина (повреждённая запись) просто не равна
            return stored != null && stored.length == TOKEN_BYTES && MessageDigest.isEqual(stored, candidate);
        } catch (CryptoException e) {
            return false;
        } finally {
            Arrays.fill(candidate, (byte) 0);
            if (stored != null) {
                Arrays.fill(stored, (byte) 0);
            }
        }
    }

    /** 0, если токен выдать нельзя (ключ командира не читается или не создаётся). Настоящий токен 0 не бывает: см. выпуск. */
    @Override
    public long tokenFor(long serial) {
        byte[] key = null;
        try {
            key = commanderKey();
            return compute(key, serial);
        } catch (CryptoException e) {
            return 0L;
        } finally {
            if (key != null) {
                Arrays.fill(key, (byte) 0);
            }
        }
    }

    /**
     * Ключ командира; создаётся, только если ячейка пуста. Повреждённую запись молча не заменяем: новый ключ
     * обесценил бы все выданные токены, лучше честный отказ.
     */
    private synchronized byte[] commanderKey() throws CryptoException {
        byte[] key = store.get(WipeSecretStore.Slot.COMMANDER_KEY);
        if (key != null && key.length == KEY_BYTES) {
            return key;
        }
        if (key != null) {
            Arrays.fill(key, (byte) 0);
            throw new CryptoException(CryptoErrorCode.DECRYPTION_FAILED,
                    "Повреждённая запись commanderWipeKey");
        }
        byte[] fresh = new byte[KEY_BYTES];
        random.nextBytes(fresh);
        try {
            store.put(WipeSecretStore.Slot.COMMANDER_KEY, fresh);
        } catch (CryptoException e) {
            Arrays.fill(fresh, (byte) 0);
            throw e;
        }
        return fresh;
    }

    /** Запоминает токен, полученный при подключении; 0 убирает прежний (код без токена). */
    void saveFighterToken(long token) throws CryptoException {
        if (token == 0L) {
            store.remove(WipeSecretStore.Slot.FIGHTER_TOKEN);
            return;
        }
        byte[] bytes = toBytes(token);
        try {
            store.put(WipeSecretStore.Slot.FIGHTER_TOKEN, bytes);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    void clearFighterToken() {
        store.remove(WipeSecretStore.Slot.FIGHTER_TOKEN);
    }

    private static byte[] toBytes(long token) {
        return ByteBuffer.allocate(TOKEN_BYTES).order(ByteOrder.LITTLE_ENDIAN).putLong(token).array();
    }
}
