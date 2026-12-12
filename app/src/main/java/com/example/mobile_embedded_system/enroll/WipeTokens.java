package com.example.mobile_embedded_system.enroll;

/**
 * Токены удалённого стирания (protocol/spec/lmash-v1.md, «Удалённое стирание»).
 *
 * <p>Боец хранит токен, выданный ему в коде подключения (MES2), командир вычисляет токен бойца из своего
 * {@code commanderWipeKey}: первые 8 байт {@code HMAC-SHA256(key, "MES-WIPE-v1" || serial uint64 LE)} как uint64 LE.
 */
public interface WipeTokens {

    /** Сторона бойца: совпал ли предъявленный токен с сохранённым при подключении. Токена нет -> false. */
    boolean verify(long presented);

    /** Сторона командира: токен для бойца с этим серийным номером; 0, если этот телефон токены выдавать не может. */
    long tokenFor(long serial);
}
