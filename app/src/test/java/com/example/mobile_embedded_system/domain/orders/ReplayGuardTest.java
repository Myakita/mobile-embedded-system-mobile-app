package com.example.mobile_embedded_system.domain.orders;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public class ReplayGuardTest {

    private static final String NET = "mesh-a";
    private static final String SRC = "0000000019AA0221";
    private static final long NOW = 1_700_000_000_000L;
    private static final long WINDOW = 60_000L;

    /** Хранилище в памяти; «перезапуск» — новый ReplayGuard над тем же экземпляром. */
    private static final class MemoryStore implements SequenceStore {
        final Map<String, Long> highWater = new HashMap<>();
        final Map<String, Long> outbound = new HashMap<>();
        int highWaterWrites;

        @Override
        public long highWater(String networkId, String source) {
            return highWater.getOrDefault(networkId + "|" + source, 0L);
        }

        @Override
        public void setHighWater(String networkId, String source, long seq) {
            highWaterWrites++;
            highWater.put(networkId + "|" + source, seq);
        }

        @Override
        public long lastOutbound(String networkId) {
            return outbound.getOrDefault(networkId, 0L);
        }

        @Override
        public void setLastOutbound(String networkId, long seq) {
            outbound.put(networkId, seq);
        }

        @Override
        public void resetInbound(String networkId) {
            highWater.keySet().removeIf(key -> key.startsWith(networkId + "|"));
        }
    }

    private static ReplayGuard guard(MemoryStore store) {
        return new ReplayGuard(store, () -> NOW, WINDOW);
    }

    @Test
    public void freshCommandInsideWindowIsAccepted() {
        assertEquals(ReplayGuard.Verdict.ACCEPT, guard(new MemoryStore()).check(NET, SRC, 1, NOW));
    }

    @Test
    public void pastBoundaryIsExclusive() {
        ReplayGuard g = guard(new MemoryStore());
        assertEquals(ReplayGuard.Verdict.ACCEPT, g.check(NET, SRC, 1, NOW - WINDOW + 1));
        assertEquals(ReplayGuard.Verdict.STALE, g.check(NET, SRC, 1, NOW - WINDOW));
        assertEquals(ReplayGuard.Verdict.STALE, g.check(NET, SRC, 1, NOW - WINDOW - 1));
    }

    @Test
    public void futureBoundaryIsExclusive() {
        ReplayGuard g = guard(new MemoryStore());
        assertEquals(ReplayGuard.Verdict.ACCEPT, g.check(NET, SRC, 1, NOW + WINDOW - 1));
        assertEquals(ReplayGuard.Verdict.STALE, g.check(NET, SRC, 1, NOW + WINDOW));
        assertEquals(ReplayGuard.Verdict.STALE, g.check(NET, SRC, 1, NOW + WINDOW + 1));
    }

    @Test
    public void extremeTimestampsAreStaleNotAnOverflowCrash() {
        ReplayGuard g = guard(new MemoryStore());
        assertEquals(ReplayGuard.Verdict.STALE, g.check(NET, SRC, 1, Long.MIN_VALUE));
        assertEquals(ReplayGuard.Verdict.STALE, g.check(NET, SRC, 1, Long.MAX_VALUE));
    }

    @Test
    public void defaultWindowIsSixtySeconds() {
        ReplayGuard g = new ReplayGuard(new MemoryStore(), () -> NOW);
        assertEquals(ReplayGuard.Verdict.ACCEPT, g.check(NET, SRC, 1, NOW - 59_999L));
        assertEquals(ReplayGuard.Verdict.STALE, g.check(NET, SRC, 1, NOW - 60_000L));
    }

    @Test
    public void equalAndLowerSequenceAreReplay() {
        MemoryStore store = new MemoryStore();
        ReplayGuard g = guard(store);
        g.commit(NET, SRC, 100);
        assertEquals(ReplayGuard.Verdict.REPLAY, g.check(NET, SRC, 100, NOW));
        assertEquals(ReplayGuard.Verdict.REPLAY, g.check(NET, SRC, 99, NOW));
        assertEquals(ReplayGuard.Verdict.REPLAY, g.check(NET, SRC, 1, NOW));
        assertEquals(ReplayGuard.Verdict.ACCEPT, g.check(NET, SRC, 101, NOW));
    }

    @Test
    public void sequenceZeroIsNeverAccepted() {
        assertEquals(ReplayGuard.Verdict.REPLAY, guard(new MemoryStore()).check(NET, SRC, 0, NOW));
    }

    @Test
    public void highWaterIsPerSourceAndPerNetwork() {
        ReplayGuard g = guard(new MemoryStore());
        g.commit(NET, SRC, 500);
        assertEquals(ReplayGuard.Verdict.ACCEPT, g.check(NET, "0000000000000002", 1, NOW));
        assertEquals(ReplayGuard.Verdict.ACCEPT, g.check("mesh-b", SRC, 1, NOW));
        assertEquals(ReplayGuard.Verdict.REPLAY, g.check(NET, SRC, 500, NOW));
    }

    @Test
    public void highWaterSurvivesRestart() {
        MemoryStore store = new MemoryStore();
        guard(store).commit(NET, SRC, 42);
        ReplayGuard restarted = guard(store);
        assertEquals(ReplayGuard.Verdict.REPLAY, restarted.check(NET, SRC, 42, NOW));
        assertEquals(ReplayGuard.Verdict.ACCEPT, restarted.check(NET, SRC, 43, NOW));
    }

    @Test
    public void checkAloneNeverAdvancesState() {
        // кадр прошёл check, но вызывающий его отклонил (подпись, права): состояние не должно двигаться
        MemoryStore store = new MemoryStore();
        ReplayGuard g = guard(store);
        assertEquals(ReplayGuard.Verdict.ACCEPT, g.check(NET, SRC, 4_000_000_000L, NOW));
        assertEquals(0, store.highWaterWrites);
        assertEquals(ReplayGuard.Verdict.ACCEPT, g.check(NET, SRC, 4_000_000_000L, NOW));
        assertEquals(ReplayGuard.Verdict.ACCEPT, g.check(NET, SRC, 1, NOW));
    }

    @Test
    public void staleCheckDoesNotAdvanceState() {
        MemoryStore store = new MemoryStore();
        ReplayGuard g = guard(store);
        assertEquals(ReplayGuard.Verdict.STALE, g.check(NET, SRC, 900, NOW - WINDOW));
        assertEquals(0, store.highWaterWrites);
        assertEquals(ReplayGuard.Verdict.ACCEPT, g.check(NET, SRC, 1, NOW));
    }

    @Test
    public void commitNeverLowersHighWater() {
        ReplayGuard g = guard(new MemoryStore());
        g.commit(NET, SRC, 10);
        g.commit(NET, SRC, 5);
        assertEquals(ReplayGuard.Verdict.REPLAY, g.check(NET, SRC, 10, NOW));
    }

    @Test
    public void resetStartsSourceFromScratchOnlyForThatSource() {
        ReplayGuard g = guard(new MemoryStore());
        g.commit(NET, SRC, 100);
        g.commit(NET, "0000000000000002", 100);
        g.reset(NET, SRC);
        assertEquals(ReplayGuard.Verdict.ACCEPT, g.check(NET, SRC, 1, NOW));
        assertEquals(ReplayGuard.Verdict.REPLAY, g.check(NET, "0000000000000002", 100, NOW));
    }

    @Test
    public void resetInboundOfNetworkReopensEverySourceOfThatNetworkOnly() {
        MemoryStore store = new MemoryStore();
        ReplayGuard g = guard(store);
        g.commit(NET, SRC, 500);
        g.commit(NET, "0000000000000002", 300);
        g.commit("mesh-b", SRC, 500);
        store.setLastOutbound(NET, 12);

        store.resetInbound(NET);

        assertEquals(ReplayGuard.Verdict.ACCEPT, g.check(NET, SRC, 1, NOW));
        assertEquals(ReplayGuard.Verdict.ACCEPT, g.check(NET, "0000000000000002", 1, NOW));
        assertEquals(ReplayGuard.Verdict.REPLAY, g.check("mesh-b", SRC, 500, NOW));
        assertEquals(12L, store.lastOutbound(NET));
    }

    @Test
    public void nonPositiveWindowIsRejected() {
        try {
            new ReplayGuard(new MemoryStore(), () -> NOW, 0);
            fail("window 0 must be rejected");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }
}
