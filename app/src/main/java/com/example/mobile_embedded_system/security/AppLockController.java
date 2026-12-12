package com.example.mobile_embedded_system.security;

import com.example.mobile_embedded_system.security.AppLockPolicy.Decision;
import com.example.mobile_embedded_system.security.AppLockPolicy.LockState;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Замок приложения: хранит состояние «разблокировано / заблокировано» и решает, когда спросить
 * владельца устройства. Не зависит от Android: системный запрос приходит через
 * {@link LockAuthenticator}, время через {@link LongSupplier} (в приложении это
 * {@code SystemClock::elapsedRealtime}, часы стены для тайм-аута не годятся).
 *
 * <p>Жизненный цикл: Activity зовёт {@link #onAppStopped()} в {@code onStop} и
 * {@link #onAppStarted()} в {@code onStart}; если второй вернул {@code true}, показывает
 * {@link #requestUnlock(Listener)} и держит интерфейс закрытым до {@code onUnlocked}. Перед
 * отправкой приказа зовётся {@link #requireFreshAuth(Listener)}.
 *
 * <p>Стартовое состояние — заблокировано. Все методы вызываются из главного потока.
 */
public final class AppLockController {

    /** Исход запроса разблокировки или свежей аутентификации. */
    public interface Listener {
        /** Можно продолжать (аутентификация прошла, окно свежести действует или обход в debug). */
        void onUnlocked();

        /** Аутентификация не прошла; приложение осталось закрытым. */
        void onDenied(boolean canceled);

        /** Закрыто без возможности войти: нет экранной блокировки (release). Показать подсказку. */
        void onBlocked();
    }

    private final LockAuthenticator authenticator;
    private final LongSupplier clockMs;
    private final boolean bypassWhenNoScreenLock;

    private final List<Listener> pending = new ArrayList<>();
    private LockState state = LockState.LOCKED;
    private long lastBackgroundMs = AppLockPolicy.NEVER_UNLOCKED;
    private long lastAuthMs = AppLockPolicy.NEVER_UNLOCKED;

    /** Строгий вариант (как в release): без экранной блокировки приложение закрыто. */
    public AppLockController(LockAuthenticator authenticator, LongSupplier clockMs) {
        this(authenticator, clockMs, false);
    }

    /**
     * @param bypassWhenNoScreenLock {@code BuildLockPolicy.bypassWhenNoScreenLock()}; передаёт
     *                               вызывающий код, чтобы контроллер не зависел от типа сборки
     */
    public AppLockController(LockAuthenticator authenticator, LongSupplier clockMs,
                             boolean bypassWhenNoScreenLock) {
        this.authenticator = Objects.requireNonNull(authenticator, "authenticator");
        this.clockMs = Objects.requireNonNull(clockMs, "clockMs");
        this.bypassWhenNoScreenLock = bypassWhenNoScreenLock;
    }

    /** Приложение ушло в фон (Activity.onStop). Запоминает момент, если замок был открыт. */
    public void onAppStopped() {
        // Открытие в обход (lastAuthMs не выставлен) не считается входом: метку «не разблокировано»
        // не затираем, чтобы при появлении экранной блокировки потребовался вход.
        if (state == LockState.UNLOCKED && lastAuthMs != AppLockPolicy.NEVER_UNLOCKED) {
            // 0 и -1 в политике — метки, поэтому настоящий момент никогда не меньше 1.
            lastBackgroundMs = Math.max(1L, clockMs.getAsLong());
        }
    }

    /**
     * Приложение вернулось на передний план (Activity.onStart). Пересматривает замок: тайм-аут
     * фона, а также смену возможностей устройства (экранную блокировку могли снять).
     *
     * @return {@code true}, если интерфейс нужно закрыть и вызвать {@link #requestUnlock}
     */
    public boolean onAppStarted() {
        switch (decision()) {
            case BYPASS:
                unlockWithoutAuth();
                return false;
            case FAIL_CLOSED:
                lock();
                return true;
            default:
                break;
        }
        if (state == LockState.LOCKED) {
            return true;
        }
        if (AppLockPolicy.needsUnlock(clockMs.getAsLong(), lastBackgroundMs,
                AppLockPolicy.TIMEOUT_MS)) {
            lock();
            return true;
        }
        lastBackgroundMs = AppLockPolicy.NOT_BACKGROUNDED;
        return false;
    }

    /** Закрыто ли приложение сейчас. */
    public boolean isLocked() {
        return state == LockState.LOCKED;
    }

    /** Как устройство и сборка сейчас предписывают поступать с замком. */
    public Decision decision() {
        return AppLockPolicy.decide(authenticator.capability(), bypassWhenNoScreenLock);
    }

    /**
     * Просит разблокировать. Если уже открыто, отвечает сразу. Одновременные запросы делят один
     * системный запрос, ответ получают все.
     */
    public void requestUnlock(Listener listener) {
        Objects.requireNonNull(listener, "listener");
        switch (decision()) {
            case BYPASS:
                unlockWithoutAuth();
                listener.onUnlocked();
                return;
            case FAIL_CLOSED:
                lock();
                listener.onBlocked();
                return;
            default:
                break;
        }
        if (state == LockState.UNLOCKED) {
            listener.onUnlocked();
            return;
        }
        authenticate(listener);
    }

    /**
     * Ворота перед отправкой приказа: всегда спрашивает владельца заново, если последняя
     * успешная аутентификация была не в последние {@link AppLockPolicy#FRESH_AUTH_WINDOW_MS}.
     * Разблокировка при запуске тоже считается аутентификацией.
     */
    public void requireFreshAuth(Listener listener) {
        Objects.requireNonNull(listener, "listener");
        switch (decision()) {
            case BYPASS:
                unlockWithoutAuth();
                listener.onUnlocked();
                return;
            case FAIL_CLOSED:
                lock();
                listener.onBlocked();
                return;
            default:
                break;
        }
        if (state == LockState.UNLOCKED && AppLockPolicy.isFreshAuth(
                clockMs.getAsLong(), lastAuthMs, AppLockPolicy.FRESH_AUTH_WINDOW_MS)) {
            listener.onUnlocked();
            return;
        }
        authenticate(listener);
    }

    /** Закрывает приложение немедленно; следующий вход потребует аутентификации. */
    public void lockNow() {
        lock();
    }

    private void lock() {
        state = LockState.LOCKED;
        lastBackgroundMs = AppLockPolicy.NEVER_UNLOCKED;
        lastAuthMs = AppLockPolicy.NEVER_UNLOCKED;
    }

    /**
     * Открытие без проверки владельца (debug без экранной блокировки). Метка «не разблокировано»
     * сохраняется, чтобы при появлении блокировки первый же возврат в приложение потребовал вход.
     */
    private void unlockWithoutAuth() {
        state = LockState.UNLOCKED;
        lastBackgroundMs = AppLockPolicy.NEVER_UNLOCKED;
    }

    private void authenticate(Listener listener) {
        pending.add(listener);
        if (pending.size() > 1) {
            return;
        }
        authenticator.authenticate(new AuthCallback());
    }

    private void finish(boolean success, boolean canceled) {
        if (success) {
            state = LockState.UNLOCKED;
            lastBackgroundMs = AppLockPolicy.NOT_BACKGROUNDED;
            lastAuthMs = clockMs.getAsLong();
        }
        List<Listener> toNotify = new ArrayList<>(pending);
        pending.clear();
        for (Listener l : toNotify) {
            if (success) {
                l.onUnlocked();
            } else {
                l.onDenied(canceled);
            }
        }
    }

    /** Одноразовый приёмник результата: повторный или запоздалый вызов игнорируется. */
    private final class AuthCallback implements LockAuthenticator.Callback {
        private boolean done;

        @Override
        public void onSuccess() {
            if (done) {
                return;
            }
            done = true;
            finish(true, false);
        }

        @Override
        public void onFailure(boolean canceled) {
            if (done) {
                return;
            }
            done = true;
            finish(false, canceled);
        }
    }
}
