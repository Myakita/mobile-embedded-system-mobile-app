package com.example.mobile_embedded_system.security;

/**
 * Политика замка, зависящая от типа сборки. Одноимённый класс лежит в {@code src/release} и
 * отличается только значением ниже.
 */
public final class BuildLockPolicy {

    private BuildLockPolicy() {
    }

    /**
     * Пускать ли в приложение без экранной блокировки на устройстве. В debug — да (эмуляторы,
     * стенд), в release — нет, приложение закрыто.
     */
    public static boolean bypassWhenNoScreenLock() {
        return true;
    }
}
