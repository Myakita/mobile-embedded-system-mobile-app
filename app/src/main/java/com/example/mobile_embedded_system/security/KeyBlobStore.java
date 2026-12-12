package com.example.mobile_embedded_system.security;

/**
 * Хранилище обёрнутых ключей по паре (networkId, keyId). Хранит только blob из {@link KeyBackend#wrap}.
 */
public interface KeyBlobStore {

    /** @return true, если blob надёжно записан; false, если запись не удалась и сохранять нечего. */
    boolean put(String networkId, long keyId, byte[] blob);

    /** blob или null, если для этой пары (networkId, keyId) ключа нет. */
    byte[] get(String networkId, long keyId);

    void remove(String networkId, long keyId);

    void clear();
}
