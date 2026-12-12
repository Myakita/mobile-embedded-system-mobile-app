package com.example.mobile_embedded_system.security;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.security.AppLockPolicy.Capability;
import com.example.mobile_embedded_system.security.AppLockPolicy.Decision;

import org.junit.Test;

/**
 * Модульные тесты чистых правил блокировки: границы тайм-аута, состояние «ещё не разблокировано»,
 * окно свежей аутентификации и решение по возможностям устройства для обеих политик сборки.
 */
public class AppLockPolicyTest {

    private static final long T = AppLockPolicy.TIMEOUT_MS;

    @Test
    public void timeoutIsFortyFiveSecondsAndFreshWindowThirty() {
        assertEquals(45_000L, AppLockPolicy.TIMEOUT_MS);
        assertEquals(30_000L, AppLockPolicy.FRESH_AUTH_WINDOW_MS);
    }

    @Test
    public void neverUnlockedAlwaysNeedsUnlock() {
        assertTrue(AppLockPolicy.needsUnlock(0L, AppLockPolicy.NEVER_UNLOCKED, T));
        assertTrue(AppLockPolicy.needsUnlock(1_000L, AppLockPolicy.NEVER_UNLOCKED, T));
        assertTrue(AppLockPolicy.needsUnlock(Long.MAX_VALUE, AppLockPolicy.NEVER_UNLOCKED, T));
    }

    @Test
    public void neverBackgroundedNeverNeedsUnlockHoweverLongInForeground() {
        assertFalse(AppLockPolicy.needsUnlock(0L, AppLockPolicy.NOT_BACKGROUNDED, T));
        assertFalse(AppLockPolicy.needsUnlock(10 * T, AppLockPolicy.NOT_BACKGROUNDED, T));
        assertFalse(AppLockPolicy.needsUnlock(Long.MAX_VALUE, AppLockPolicy.NOT_BACKGROUNDED, T));
    }

    @Test
    public void justUnderTimeoutStaysUnlocked() {
        long background = 100_000L;
        assertFalse(AppLockPolicy.needsUnlock(background, background, T));
        assertFalse(AppLockPolicy.needsUnlock(background + T - 1, background, T));
    }

    @Test
    public void exactlyTimeoutNeedsUnlock() {
        long background = 100_000L;
        assertTrue(AppLockPolicy.needsUnlock(background + T, background, T));
    }

    @Test
    public void overTimeoutNeedsUnlock() {
        long background = 100_000L;
        assertTrue(AppLockPolicy.needsUnlock(background + T + 1, background, T));
        assertTrue(AppLockPolicy.needsUnlock(background + 60 * T, background, T));
    }

    @Test
    public void clockGoingBackwardsNeedsUnlock() {
        assertTrue(AppLockPolicy.needsUnlock(99_999L, 100_000L, T));
    }

    @Test
    public void customTimeoutIsHonoured() {
        assertFalse(AppLockPolicy.needsUnlock(1_000L + 9_999L, 1_000L, 10_000L));
        assertTrue(AppLockPolicy.needsUnlock(1_000L + 10_000L, 1_000L, 10_000L));
    }

    @Test
    public void freshAuthWindowBoundaries() {
        long w = AppLockPolicy.FRESH_AUTH_WINDOW_MS;
        long auth = 5_000L;
        assertTrue(AppLockPolicy.isFreshAuth(auth, auth, w));
        assertTrue(AppLockPolicy.isFreshAuth(auth + w - 1, auth, w));
        assertFalse(AppLockPolicy.isFreshAuth(auth + w, auth, w));
        assertFalse(AppLockPolicy.isFreshAuth(auth + w + 1, auth, w));
    }

    @Test
    public void freshAuthNeverWhenNoAuthenticationYetOrClockWentBack() {
        long w = AppLockPolicy.FRESH_AUTH_WINDOW_MS;
        assertFalse(AppLockPolicy.isFreshAuth(0L, AppLockPolicy.NEVER_UNLOCKED, w));
        assertFalse(AppLockPolicy.isFreshAuth(10L, AppLockPolicy.NEVER_UNLOCKED, w));
        assertFalse(AppLockPolicy.isFreshAuth(4_999L, 5_000L, w));
    }

    @Test
    public void availableAlwaysAuthenticatesRegardlessOfBuild() {
        assertEquals(Decision.AUTHENTICATE, AppLockPolicy.decide(Capability.AVAILABLE, false));
        assertEquals(Decision.AUTHENTICATE, AppLockPolicy.decide(Capability.AVAILABLE, true));
    }

    @Test
    public void releaseWithoutScreenLockFailsClosed() {
        assertEquals(Decision.FAIL_CLOSED, AppLockPolicy.decide(Capability.NONE_ENROLLED, false));
        assertEquals(Decision.FAIL_CLOSED, AppLockPolicy.decide(Capability.UNAVAILABLE, false));
    }

    @Test
    public void debugWithoutScreenLockBypasses() {
        assertEquals(Decision.BYPASS, AppLockPolicy.decide(Capability.NONE_ENROLLED, true));
    }

    @Test
    public void unavailableFailsClosedEvenInDebug() {
        assertEquals(Decision.FAIL_CLOSED, AppLockPolicy.decide(Capability.UNAVAILABLE, true));
    }
}
