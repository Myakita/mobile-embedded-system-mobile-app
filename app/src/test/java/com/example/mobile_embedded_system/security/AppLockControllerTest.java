package com.example.mobile_embedded_system.security;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.security.AppLockPolicy.Capability;
import com.example.mobile_embedded_system.security.AppLockPolicy.Decision;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * Модульные тесты замка приложения на подставных часах и аутентификаторе: тайм-аут фона,
 * состояние «ещё не разблокировано», отмена, успех, окно свежей аутентификации и политика
 * сборок (release закрыт без экранной блокировки, debug пропускает).
 */
public class AppLockControllerTest {

    private static final long T = AppLockPolicy.TIMEOUT_MS;
    private static final long W = AppLockPolicy.FRESH_AUTH_WINDOW_MS;

    private static final class FakeClock implements LongSupplier {
        long now;

        @Override
        public long getAsLong() {
            return now;
        }
    }

    /** Результат приходит тогда, когда тест решит; либо сразу, если задан {@code syncSuccess}. */
    private static final class FakeAuthenticator implements LockAuthenticator {
        Capability capability = Capability.AVAILABLE;
        int calls;
        Callback last;
        boolean syncSuccess;

        @Override
        public Capability capability() {
            return capability;
        }

        @Override
        public void authenticate(Callback callback) {
            calls++;
            last = callback;
            if (syncSuccess) {
                callback.onSuccess();
            }
        }
    }

    private static final class RecordingListener implements AppLockController.Listener {
        int unlocked;
        int blocked;
        final List<Boolean> denied = new ArrayList<>();

        @Override
        public void onUnlocked() {
            unlocked++;
        }

        @Override
        public void onDenied(boolean canceled) {
            denied.add(canceled);
        }

        @Override
        public void onBlocked() {
            blocked++;
        }
    }

    private final FakeClock clock = new FakeClock();
    private final FakeAuthenticator auth = new FakeAuthenticator();
    private final AppLockController release = new AppLockController(auth, clock, false);

    /** Разблокирует контроллер успешной аутентификацией в текущий момент часов. */
    private static void unlock(AppLockController c, FakeAuthenticator a) {
        RecordingListener l = new RecordingListener();
        c.requestUnlock(l);
        a.last.onSuccess();
        assertEquals(1, l.unlocked);
        assertFalse(c.isLocked());
    }

    // --- Холодный старт, успех, отмена -------------------------------------------------------

    @Test
    public void startsLockedAndRequiresAuthOnFirstStart() {
        assertTrue(release.isLocked());
        assertTrue(release.onAppStarted());
        assertTrue(release.isLocked());
    }

    @Test
    public void successfulAuthUnlocksAndNotifies() {
        RecordingListener l = new RecordingListener();
        release.requestUnlock(l);
        assertEquals(1, auth.calls);
        assertTrue(release.isLocked());

        auth.last.onSuccess();

        assertFalse(release.isLocked());
        assertEquals(1, l.unlocked);
        assertTrue(l.denied.isEmpty());
        assertFalse(release.onAppStarted());
    }

    @Test
    public void cancelKeepsLockedAndReportsCanceled() {
        RecordingListener l = new RecordingListener();
        release.requestUnlock(l);

        auth.last.onFailure(true);

        assertTrue(release.isLocked());
        assertEquals(0, l.unlocked);
        assertEquals(List.of(true), l.denied);
        assertTrue(release.onAppStarted());
    }

    @Test
    public void nonCancelFailureKeepsLockedAndIsNotMarkedCanceled() {
        RecordingListener l = new RecordingListener();
        release.requestUnlock(l);

        auth.last.onFailure(false);

        assertTrue(release.isLocked());
        assertEquals(List.of(false), l.denied);
    }

    @Test
    public void canRetryAfterCancel() {
        RecordingListener first = new RecordingListener();
        release.requestUnlock(first);
        auth.last.onFailure(true);

        RecordingListener second = new RecordingListener();
        release.requestUnlock(second);
        assertEquals(2, auth.calls);
        auth.last.onSuccess();

        assertEquals(1, second.unlocked);
        assertFalse(release.isLocked());
    }

    @Test
    public void requestUnlockWhenAlreadyUnlockedDoesNotPrompt() {
        unlock(release, auth);
        RecordingListener l = new RecordingListener();

        release.requestUnlock(l);

        assertEquals(1, auth.calls);
        assertEquals(1, l.unlocked);
    }

    @Test
    public void concurrentRequestsShareOnePromptAndAllGetTheResult() {
        RecordingListener a = new RecordingListener();
        RecordingListener b = new RecordingListener();
        release.requestUnlock(a);
        release.requestUnlock(b);
        assertEquals(1, auth.calls);

        auth.last.onSuccess();

        assertEquals(1, a.unlocked);
        assertEquals(1, b.unlocked);
    }

    @Test
    public void synchronousAuthenticatorCallbackWorks() {
        auth.syncSuccess = true;
        RecordingListener l = new RecordingListener();

        release.requestUnlock(l);

        assertEquals(1, l.unlocked);
        assertFalse(release.isLocked());
        assertEquals(1, auth.calls);
    }

    @Test
    public void duplicateOrLateCallbackIsIgnored() {
        RecordingListener l = new RecordingListener();
        release.requestUnlock(l);
        LockAuthenticator.Callback cb = auth.last;
        cb.onSuccess();
        release.lockNow();

        cb.onSuccess();
        cb.onFailure(false);

        assertEquals(1, l.unlocked);
        assertTrue(l.denied.isEmpty());
        assertTrue(release.isLocked());
    }

    // --- Тайм-аут фона ------------------------------------------------------------------------

    @Test
    public void backgroundUnderTimeoutKeepsUnlocked() {
        clock.now = 10_000;
        unlock(release, auth);
        release.onAppStopped();
        clock.now = 10_000 + T - 1;

        assertFalse(release.onAppStarted());

        assertFalse(release.isLocked());
        assertEquals(1, auth.calls);
    }

    @Test
    public void backgroundExactlyTimeoutLocks() {
        clock.now = 10_000;
        unlock(release, auth);
        release.onAppStopped();
        clock.now = 10_000 + T;

        assertTrue(release.onAppStarted());

        assertTrue(release.isLocked());
    }

    @Test
    public void relockedByTimeoutThenUnlocksAgain() {
        clock.now = 10_000;
        unlock(release, auth);
        release.onAppStopped();
        clock.now = 10_000 + T + 5_000;
        assertTrue(release.onAppStarted());

        unlock(release, auth);

        assertEquals(2, auth.calls);
        assertFalse(release.onAppStarted());
    }

    @Test
    public void timeoutIsMeasuredFromTheLastBackgroundNotFromUnlock() {
        clock.now = 0;
        unlock(release, auth);
        // Долго в переднем плане: тайм-аут не идёт.
        clock.now = 10 * T;
        release.onAppStopped();
        clock.now = 10 * T + T - 1;
        assertFalse(release.onAppStarted());
    }

    @Test
    public void returningToForegroundResetsBackgroundMarker() {
        clock.now = 1_000;
        unlock(release, auth);
        release.onAppStopped();
        clock.now = 2_000;
        assertFalse(release.onAppStarted());

        // Без нового ухода в фон повторный onStart (поворот, диалог) не должен ничего требовать,
        // даже если с первого ухода в фон прошло больше тайм-аута.
        clock.now = 2_000 + 10 * T;
        assertFalse(release.onAppStarted());
        assertFalse(release.isLocked());
    }

    @Test
    public void stoppedAtClockZeroIsStillMeasuredNotTreatedAsNeverBackgrounded() {
        clock.now = 0;
        unlock(release, auth);
        release.onAppStopped();

        clock.now = T - 1;
        assertFalse(release.onAppStarted());

        release.onAppStopped();
        clock.now = (T - 1) + T;
        assertTrue(release.onAppStarted());
    }

    @Test
    public void stoppedAtClockZeroLocksAfterLongBackground() {
        clock.now = 0;
        unlock(release, auth);
        release.onAppStopped();
        clock.now = 10 * T;

        assertTrue(release.onAppStarted());
    }

    @Test
    public void stoppingWhileLockedStaysLocked() {
        release.onAppStopped();
        clock.now = 1;
        assertTrue(release.onAppStarted());
        assertTrue(release.isLocked());
    }

    @Test
    public void lockNowLocksImmediatelyAndNextStartRequiresAuth() {
        unlock(release, auth);

        release.lockNow();

        assertTrue(release.isLocked());
        assertTrue(release.onAppStarted());
    }

    // --- Свежая аутентификация перед отправкой приказа -----------------------------------------

    @Test
    public void freshAuthWithinWindowDoesNotPrompt() {
        clock.now = 1_000;
        unlock(release, auth);
        clock.now = 1_000 + W - 1;
        RecordingListener l = new RecordingListener();

        release.requireFreshAuth(l);

        assertEquals(1, auth.calls);
        assertEquals(1, l.unlocked);
    }

    @Test
    public void freshAuthExactlyAtWindowPromptsAgain() {
        clock.now = 1_000;
        unlock(release, auth);
        clock.now = 1_000 + W;
        RecordingListener l = new RecordingListener();

        release.requireFreshAuth(l);

        assertEquals(2, auth.calls);
        assertEquals(0, l.unlocked);
        auth.last.onSuccess();
        assertEquals(1, l.unlocked);
    }

    @Test
    public void successfulFreshAuthStartsNewWindow() {
        clock.now = 0;
        unlock(release, auth);
        clock.now = W + 10_000;
        release.requireFreshAuth(new RecordingListener());
        auth.last.onSuccess();
        assertEquals(2, auth.calls);

        clock.now = W + 10_000 + W - 1;
        RecordingListener l = new RecordingListener();
        release.requireFreshAuth(l);

        assertEquals(2, auth.calls);
        assertEquals(1, l.unlocked);
    }

    @Test
    public void failedFreshAuthDoesNotExtendWindowAndReportsDenied() {
        clock.now = 0;
        unlock(release, auth);
        clock.now = W + 1;
        RecordingListener l = new RecordingListener();
        release.requireFreshAuth(l);

        auth.last.onFailure(true);

        assertEquals(List.of(true), l.denied);
        RecordingListener again = new RecordingListener();
        release.requireFreshAuth(again);
        assertEquals(3, auth.calls);
        assertEquals(0, again.unlocked);
    }

    @Test
    public void freshAuthAfterLockNowPromptsEvenInsideWindow() {
        clock.now = 1_000;
        unlock(release, auth);
        release.lockNow();
        clock.now = 1_001;

        release.requireFreshAuth(new RecordingListener());

        assertEquals(2, auth.calls);
    }

    @Test
    public void freshAuthWhenNeverAuthenticatedPrompts() {
        RecordingListener l = new RecordingListener();

        release.requireFreshAuth(l);

        assertEquals(1, auth.calls);
        auth.last.onSuccess();
        assertEquals(1, l.unlocked);
        assertFalse(release.isLocked());
    }

    // --- Политика сборок -----------------------------------------------------------------------

    @Test
    public void releaseWithoutScreenLockIsFailClosed() {
        auth.capability = Capability.NONE_ENROLLED;
        RecordingListener l = new RecordingListener();

        assertEquals(Decision.FAIL_CLOSED, release.decision());
        assertTrue(release.onAppStarted());
        release.requestUnlock(l);

        assertEquals(1, l.blocked);
        assertEquals(0, l.unlocked);
        assertTrue(release.isLocked());
        assertEquals(0, auth.calls);
    }

    @Test
    public void releaseWithUnavailableAuthIsFailClosed() {
        auth.capability = Capability.UNAVAILABLE;
        RecordingListener l = new RecordingListener();

        release.requestUnlock(l);

        assertEquals(1, l.blocked);
        assertTrue(release.isLocked());
        assertEquals(0, auth.calls);
    }

    @Test
    public void releaseOrderGateIsBlockedWithoutScreenLock() {
        auth.capability = Capability.NONE_ENROLLED;
        RecordingListener l = new RecordingListener();

        release.requireFreshAuth(l);

        assertEquals(1, l.blocked);
        assertEquals(0, l.unlocked);
        assertEquals(0, auth.calls);
    }

    @Test
    public void defaultConstructorIsStrictLikeRelease() {
        AppLockController c = new AppLockController(auth, clock);
        auth.capability = Capability.NONE_ENROLLED;

        assertTrue(c.onAppStarted());
        assertTrue(c.isLocked());
    }

    @Test
    public void releaseRelocksWhenScreenLockIsRemovedInBackground() {
        unlock(release, auth);
        release.onAppStopped();
        auth.capability = Capability.NONE_ENROLLED;
        clock.now = 1;

        assertTrue(release.onAppStarted());

        assertTrue(release.isLocked());
    }

    @Test
    public void debugWithoutScreenLockBypassesWithoutPrompt() {
        AppLockController debug = new AppLockController(auth, clock, true);
        auth.capability = Capability.NONE_ENROLLED;

        assertEquals(Decision.BYPASS, debug.decision());
        assertFalse(debug.onAppStarted());
        assertFalse(debug.isLocked());

        RecordingListener l = new RecordingListener();
        debug.requireFreshAuth(l);
        assertEquals(1, l.unlocked);
        assertEquals(0, auth.calls);
    }

    @Test
    public void debugWithScreenLockStillPrompts() {
        AppLockController debug = new AppLockController(auth, clock, true);
        RecordingListener l = new RecordingListener();

        assertTrue(debug.onAppStarted());
        debug.requestUnlock(l);

        assertEquals(1, auth.calls);
        assertTrue(debug.isLocked());
    }

    @Test
    public void debugBypassRequiresAuthOnceScreenLockAppears() {
        AppLockController debug = new AppLockController(auth, clock, true);
        auth.capability = Capability.NONE_ENROLLED;
        assertFalse(debug.onAppStarted());
        debug.onAppStopped();

        auth.capability = Capability.AVAILABLE;
        clock.now = 1;

        assertTrue(debug.onAppStarted());
        assertTrue(debug.isLocked());
    }

    @Test
    public void debugUnavailableAuthIsStillFailClosed() {
        AppLockController debug = new AppLockController(auth, clock, true);
        auth.capability = Capability.UNAVAILABLE;
        RecordingListener l = new RecordingListener();

        debug.requestUnlock(l);

        assertEquals(1, l.blocked);
        assertTrue(debug.isLocked());
    }
}
