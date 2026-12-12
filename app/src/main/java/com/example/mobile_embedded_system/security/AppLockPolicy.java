package com.example.mobile_embedded_system.security;

/**
 * Чистые правила блокировки приложения: когда нужен повторный вход и что делать, если на
 * устройстве нет экранной блокировки. Без Android-зависимостей, проверяется на JVM.
 *
 * <p>Само приложение защищает ключи и очередь команд (ТЗ §14), поэтому при отсутствии экранной
 * блокировки в release-сборке оно закрыто целиком: лучше показать «включите блокировку экрана»,
 * чем открыть приложение без проверки владельца.
 */
public final class AppLockPolicy {

    /** Сколько приложение может пробыть в фоне, не требуя повторного входа. */
    public static final long TIMEOUT_MS = 45_000L;

    /** Окно «свежей» аутентификации для чувствительных действий (отправка приказа). */
    public static final long FRESH_AUTH_WINDOW_MS = 30_000L;

    /** Метка «в фон не уходило с момента последней разблокировки». */
    public static final long NOT_BACKGROUNDED = 0L;

    /** Метка «ещё ни разу не разблокировано» (также ставится после ручной блокировки). */
    public static final long NEVER_UNLOCKED = -1L;

    /** Состояние замка. */
    public enum LockState {
        UNLOCKED,
        LOCKED
    }

    /** Что умеет устройство по части экранной блокировки / биометрии. */
    public enum Capability {
        /** Есть биометрия или PIN/пароль/графический ключ, можно показывать запрос. */
        AVAILABLE,
        /** Экранная блокировка не настроена. */
        NONE_ENROLLED,
        /** Проверка владельца невозможна (нет оборудования, сервис недоступен). */
        UNAVAILABLE
    }

    /** Решение о том, как поступить с замком при данной возможности устройства. */
    public enum Decision {
        /** Показать системный запрос аутентификации. */
        AUTHENTICATE,
        /** Пропустить без запроса (только debug-сборка без экранной блокировки). */
        BYPASS,
        /** Закрыто: приложение непригодно, показать состояние «включите блокировку экрана». */
        FAIL_CLOSED
    }

    private AppLockPolicy() {
    }

    /**
     * Нужен ли вход после возвращения приложения на передний план.
     *
     * @param nowMs            текущее время монотонных часов
     * @param lastBackgroundMs момент ухода в фон; {@link #NOT_BACKGROUNDED} (0) — в фон не
     *                         уходило с последней разблокировки; {@link #NEVER_UNLOCKED} (-1) —
     *                         ещё не разблокировано
     * @param timeoutMs        допустимое время в фоне
     * @return {@code true}, если нужен вход. Граница включительная: ровно {@code timeoutMs} в
     *         фоне уже требует вход. Часы, ушедшие назад, тоже требуют вход (fail-closed).
     */
    public static boolean needsUnlock(long nowMs, long lastBackgroundMs, long timeoutMs) {
        if (lastBackgroundMs == NEVER_UNLOCKED) {
            return true;
        }
        if (lastBackgroundMs == NOT_BACKGROUNDED) {
            return false;
        }
        long elapsed = nowMs - lastBackgroundMs;
        return elapsed < 0 || elapsed >= timeoutMs;
    }

    /**
     * Была ли аутентификация достаточно недавно, чтобы не спрашивать снова.
     *
     * @param lastAuthMs момент последней успешной аутентификации или {@link #NEVER_UNLOCKED}
     * @return {@code true}, если с неё прошло строго меньше {@code windowMs}; ровно
     *         {@code windowMs} уже не «свежо», а часы, ушедшие назад, — тоже не «свежо»
     */
    public static boolean isFreshAuth(long nowMs, long lastAuthMs, long windowMs) {
        if (lastAuthMs < 0) {
            return false;
        }
        long elapsed = nowMs - lastAuthMs;
        return elapsed >= 0 && elapsed < windowMs;
    }

    /**
     * Что делать с замком при данной возможности устройства.
     *
     * @param bypassWhenNoScreenLock {@code BuildLockPolicy.bypassWhenNoScreenLock()}: true только
     *                               в debug-сборке
     * @return для {@link Capability#AVAILABLE} всегда {@link Decision#AUTHENTICATE}; без
     *         настроенной блокировки — {@link Decision#BYPASS} в debug и
     *         {@link Decision#FAIL_CLOSED} в release; {@link Capability#UNAVAILABLE} закрыто
     *         всегда: обход допускается только для «блокировка не настроена» (эмулятор), но не
     *         для «проверка невозможна»
     */
    public static Decision decide(Capability capability, boolean bypassWhenNoScreenLock) {
        if (capability == Capability.AVAILABLE) {
            return Decision.AUTHENTICATE;
        }
        if (capability == Capability.NONE_ENROLLED && bypassWhenNoScreenLock) {
            return Decision.BYPASS;
        }
        return Decision.FAIL_CLOSED;
    }
}
