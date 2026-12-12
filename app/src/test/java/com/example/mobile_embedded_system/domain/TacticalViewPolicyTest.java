package com.example.mobile_embedded_system.domain;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.data.local.TelemetryEntity;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Порог исчезновения молчащего бойца и скользящее окно трека.
 */
public class TacticalViewPolicyTest {

    private static final long NOW = 1_800_000_000_000L;

    private static TelemetryEntity frame(long receivedAtMs, double lat, double lon) {
        TelemetryEntity e = new TelemetryEntity();
        e.receivedAtMs = receivedAtMs;
        e.timestamp = receivedAtMs / 1000L;
        e.latitude = lat;
        e.longitude = lon;
        return e;
    }

    @Test
    public void removalThresholdIsFiveMinutes() {
        assertEquals(300L, TacticalViewPolicy.STALE_REMOVAL_SEC);
    }

    @Test
    public void fighterIsExpiredOnlyAfterTheThreshold() {
        assertFalse(TacticalViewPolicy.isExpired(frame(NOW - 299_000L, 55, 37), NOW));
        assertFalse(TacticalViewPolicy.isExpired(frame(NOW - 300_000L, 55, 37), NOW));
        assertTrue(TacticalViewPolicy.isExpired(frame(NOW - 300_001L, 55, 37), NOW));
    }

    @Test
    public void futureFrameIsNotExpired() {
        assertFalse(TacticalViewPolicy.isExpired(frame(NOW + 60_000L, 55, 37), NOW));
    }

    @Test
    public void nullIsNotExpired() {
        assertFalse(TacticalViewPolicy.isExpired(null, NOW));
    }

    @Test
    public void deviceClockDriftDoesNotHideFighterWhoseFramesKeepArriving() {
        TelemetryEntity e = frame(NOW - 1000L, 55, 37);
        e.timestamp = 12L; // часы устройства не выставлены, 1970 год
        assertFalse(TacticalViewPolicy.isExpired(e, NOW));
    }

    @Test
    public void legacyRowWithoutReceivedAtFallsBackToDeviceTimestamp() {
        TelemetryEntity e = new TelemetryEntity();
        e.receivedAtMs = 0L;
        e.timestamp = (NOW - 400_000L) / 1000L;
        assertTrue(TacticalViewPolicy.isExpired(e, NOW));
        e.timestamp = (NOW - 10_000L) / 1000L;
        assertFalse(TacticalViewPolicy.isExpired(e, NOW));
    }

    @Test
    public void trackKeepsOnlyThePointsInsideTheSlidingWindow() {
        List<TelemetryEntity> history = new ArrayList<>();
        history.add(frame(NOW - 31L * 60_000L, 55.0, 37.0));
        history.add(frame(NOW - 29L * 60_000L, 55.1, 37.1));
        history.add(frame(NOW - 1_000L, 55.2, 37.2));

        List<TelemetryEntity> window = TacticalViewPolicy.trimTrack(history, NOW);

        assertEquals(2, window.size());
        assertEquals(55.1, window.get(0).latitude, 0.0);
    }

    @Test
    public void windowSlidesAsTimePasses() {
        List<TelemetryEntity> history = Collections.singletonList(frame(NOW, 55.0, 37.0));
        assertEquals(1, TacticalViewPolicy.trimTrack(history, NOW + 29L * 60_000L).size());
        assertTrue("та же история через час даёт пустой трек", TacticalViewPolicy.trimTrack(history, NOW + 61L * 60_000L).isEmpty());
    }

    @Test
    public void trackSkipsZeroIslandPoints() {
        List<TelemetryEntity> history = new ArrayList<>();
        history.add(frame(NOW - 2000L, 0.0, 0.0));
        history.add(frame(NOW - 1000L, 55.0, 37.0));
        assertEquals(1, TacticalViewPolicy.trimTrack(history, NOW).size());
    }

    @Test
    public void trackIsCappedToLastPoints() {
        List<TelemetryEntity> history = new ArrayList<>();
        for (int i = 0; i < TacticalViewPolicy.MAX_TRACK_POINTS + 50; i++) {
            history.add(frame(NOW - 1_000_000L + i * 1000L, 55.0 + i * 1e-5, 37.0));
        }
        List<TelemetryEntity> window = TacticalViewPolicy.trimTrack(history, NOW);
        assertEquals(TacticalViewPolicy.MAX_TRACK_POINTS, window.size());
        assertSame("остаются последние точки", history.get(history.size() - 1), window.get(window.size() - 1));
    }

    @Test
    public void nullHistoryGivesEmptyTrack() {
        assertTrue(TacticalViewPolicy.trimTrack(null, NOW).isEmpty());
    }
}
