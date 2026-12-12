package com.example.mobile_embedded_system.data;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.data.local.TelemetryEntity;
import com.example.mobile_embedded_system.domain.TacticalNavigationCalculator;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Имитатор группы: состав из активной сети, цели, достижение по единому порогу, HOLD/RETURN, sequence.
 */
public class MockSquadSimulatorTest {

    private static final long NOW = 1_800_000_000_000L;
    private static final double METERS_PER_DEG_LAT = 111194.9;

    private MockSquadSimulator sim;

    @Before
    public void setUp() {
        sim = new MockSquadSimulator(new Random(42));
    }

    private static List<MockSquadSimulator.Member> roster(long... userIds) {
        List<MockSquadSimulator.Member> list = new ArrayList<>();
        for (long id : userIds) {
            list.add(new MockSquadSimulator.Member(id, 5000L + id));
        }
        return list;
    }

    private static double distance(double[] a, double[] b) {
        return TacticalNavigationCalculator.calculateDistanceMeters(a[0], a[1], b[0], b[1]);
    }

    private static double[] northOf(double[] p, double meters) {
        return new double[]{p[0] + meters / METERS_PER_DEG_LAT, p[1]};
    }

    @Test
    public void framesFollowRosterNotHardcodedDemoSquad() {
        List<TelemetryEntity> frames = sim.step(NOW, "mesh-b", roster(2001L, 2002L, 2003L, 2004L));

        assertEquals(4, frames.size());
        Set<Long> users = new HashSet<>();
        for (TelemetryEntity f : frames) {
            users.add(f.userId);
            assertEquals("mesh-b", f.networkId);
            assertEquals(5000L + f.userId, f.deviceSerial);
            assertEquals(NOW / 1000L, f.timestamp);
            assertEquals(NOW, f.receivedAtMs);
        }
        assertEquals(new HashSet<>(Arrays.asList(2001L, 2002L, 2003L, 2004L)), users);
    }

    @Test
    public void fighterAddedToHierarchyMovesAndTakesTargets() {
        sim.step(NOW, "mesh-a", roster(1001L));
        sim.step(NOW + 1000, "mesh-a", roster(1001L, 4242L));

        double[] start = sim.getPosition(4242L);
        assertNotNull(start);
        sim.step(NOW + 2000, "mesh-a", roster(1001L, 4242L));
        assertNotEquals("патруль должен двигать нового бойца", start[0], sim.getPosition(4242L)[0], 0.0);

        double[] target = northOf(sim.getPosition(4242L), 300.0);
        sim.setTarget(4242L, target[0], target[1]);
        double before = distance(sim.getPosition(4242L), target);
        sim.step(NOW + 3000, "mesh-a", roster(1001L, 4242L));
        double after = distance(sim.getPosition(4242L), target);
        assertTrue("боец идёт к цели", after < before - 5.0);
    }

    @Test
    public void fighterRemovedFromRosterIsForgotten() {
        sim.step(NOW, "mesh-a", roster(1001L, 1002L));
        assertEquals(2, sim.unitCount());
        sim.step(NOW + 1000, "mesh-a", roster(1001L));
        assertEquals(1, sim.unitCount());
        assertNull(sim.getPosition(1002L));
    }

    @Test
    public void targetIsClearedWhenReachedAndFighterStays() {
        sim.step(NOW, "mesh-a", roster(1001L));
        double[] target = northOf(sim.getPosition(1001L), 100.0);
        sim.setTarget(1001L, target[0], target[1]);

        int steps = 0;
        while (sim.getTarget(1001L) != null && steps < 30) {
            sim.step(NOW + 1000L * (++steps), "mesh-a", roster(1001L));
        }

        assertNull("цель снята по достижении", sim.getTarget(1001L));
        assertTrue(steps <= 12);
        assertTrue(sim.isHolding(1001L));
        assertTrue(TacticalNavigationCalculator.hasReachedTarget(distance(sim.getPosition(1001L), target)));

        double[] stoppedAt = sim.getPosition(1001L);
        sim.step(NOW + 1000L * (steps + 1), "mesh-a", roster(1001L));
        sim.step(NOW + 1000L * (steps + 2), "mesh-a", roster(1001L));
        assertArrayEquals("после достижения боец стоит, а не уходит в патруль", stoppedAt, sim.getPosition(1001L), 0.0);
    }

    @Test
    public void reachedThresholdIsTheSharedConstant() {
        double threshold = TacticalNavigationCalculator.TARGET_REACHED_THRESHOLD_METERS;

        // Внутри порога: цель снимается сразу, без движения.
        sim.step(NOW, "mesh-a", roster(1002L));
        double[] inside = northOf(sim.getPosition(1002L), threshold - 0.5);
        sim.setTarget(1002L, inside[0], inside[1]);
        double[] before = sim.getPosition(1002L);
        sim.step(NOW + 1000, "mesh-a", roster(1002L));
        assertNull(sim.getTarget(1002L));
        assertArrayEquals(before, sim.getPosition(1002L), 0.0);

        // За порогом: боец идёт к цели, цель пока не снята.
        sim.reset();
        sim.step(NOW, "mesh-a", roster(1003L));
        double[] outside = northOf(sim.getPosition(1003L), 60.0);
        sim.setTarget(1003L, outside[0], outside[1]);
        sim.step(NOW + 1000, "mesh-a", roster(1003L));
        assertNotNull(sim.getTarget(1003L));
    }

    @Test
    public void holdClearsTargetAndStopsFighter() {
        sim.step(NOW, "mesh-a", roster(1001L));
        double[] target = northOf(sim.getPosition(1001L), 500.0);
        sim.setTarget(1001L, target[0], target[1]);
        sim.step(NOW + 1000, "mesh-a", roster(1001L));

        sim.hold(1001L);
        assertNull(sim.getTarget(1001L));
        double[] frozen = sim.getPosition(1001L);
        for (int i = 2; i < 6; i++) {
            sim.step(NOW + 1000L * i, "mesh-a", roster(1001L));
        }
        assertArrayEquals(frozen, sim.getPosition(1001L), 0.0);
    }

    @Test
    public void returnSendsFighterBackToBase() {
        sim.step(NOW, "mesh-a", roster(1001L));
        double[] home = sim.getHome(1001L);
        for (int i = 1; i <= 20; i++) {
            sim.step(NOW + 1000L * i, "mesh-a", roster(1001L));
        }
        assertTrue("патруль увёл бойца от базы", distance(sim.getPosition(1001L), home) > 100.0);

        sim.returnToBase(1001L);
        assertArrayEquals(home, sim.getTarget(1001L), 0.0);

        int i = 21;
        while (sim.getTarget(1001L) != null && i < 120) {
            sim.step(NOW + 1000L * (i++), "mesh-a", roster(1001L));
        }
        assertNull(sim.getTarget(1001L));
        assertTrue(TacticalNavigationCalculator.hasReachedTarget(distance(sim.getPosition(1001L), home)));
    }

    @Test
    public void newTargetAfterHoldReleasesFighter() {
        sim.step(NOW, "mesh-a", roster(1001L));
        sim.hold(1001L);
        double[] target = northOf(sim.getPosition(1001L), 200.0);
        sim.setTarget(1001L, target[0], target[1]);
        assertFalse(sim.isHolding(1001L));
        double before = distance(sim.getPosition(1001L), target);
        sim.step(NOW + 1000, "mesh-a", roster(1001L));
        assertTrue(distance(sim.getPosition(1001L), target) < before);
    }

    @Test
    public void commandBeforeFirstStepIsNotLost() {
        sim.setTarget(1002L, 55.76, 37.63);
        assertNotNull(sim.getTarget(1002L));
        sim.step(NOW, "mesh-a", roster(1001L, 1002L));
        assertNotNull(sim.getTarget(1002L));
    }

    @Test
    public void clearAllTargetsDropsEveryTarget() {
        sim.step(NOW, "mesh-a", roster(1001L, 1002L));
        sim.setTarget(1001L, 55.8, 37.7);
        sim.setTarget(1002L, 55.9, 37.8);
        sim.clearAllTargets();
        assertNull(sim.getTarget(1001L));
        assertNull(sim.getTarget(1002L));
    }

    @Test
    public void resetReturnsGroupToStartAndForgetsTargets() {
        sim.step(NOW, "mesh-a", roster(1001L));
        double[] start = sim.getHome(1001L);
        sim.setTarget(1001L, 56.0, 38.0);
        for (int i = 1; i <= 5; i++) {
            sim.step(NOW + 1000L * i, "mesh-a", roster(1001L));
        }
        sim.reset();

        assertEquals(0, sim.unitCount());
        assertNull(sim.getTarget(1001L));
        sim.step(NOW + 10_000, "mesh-a", roster(1001L));
        assertNull(sim.getTarget(1001L));
        assertTrue("после reset боец начинает с базы, а не с места остановки",
                distance(sim.getPosition(1001L), start) < 40.0);
    }

    @Test
    public void checkInGivesImmediateFrameWithoutMoving() {
        sim.step(NOW, "mesh-a", roster(1001L, 1002L));
        double[] before = sim.getPosition(1002L);

        TelemetryEntity frame = sim.checkIn(1002L, NOW + 500, "mesh-a", roster(1001L, 1002L));

        assertNotNull(frame);
        assertEquals(1002L, frame.userId);
        assertEquals(before[0], frame.latitude, 0.0);
        assertArrayEquals(before, sim.getPosition(1002L), 0.0);
        assertNull(sim.checkIn(9999L, NOW + 500, "mesh-a", roster(1001L)));
    }

    @Test
    public void sequenceIsStrictlyIncreasingEvenWithinTheSameMillisecond() {
        long first = sim.step(NOW, "mesh-a", roster(1001L)).get(0).sequence;
        long second = sim.step(NOW, "mesh-a", roster(1001L)).get(0).sequence;
        long third = sim.step(NOW - 5, "mesh-a", roster(1001L)).get(0).sequence;

        assertEquals(NOW, first);
        assertEquals(first + 1, second);
        assertEquals("часы пошли назад, sequence всё равно растёт", second + 1, third);
    }

    @Test
    public void sequenceSeedIsTimeBasedSoNewSessionDoesNotCollideWithStoredRows() {
        // Прежние сессии начинали с 100 и шли +1 в секунду: в БД лежат малые номера.
        long storedMax = 100L + 3600L;
        long sequence = new MockSquadSimulator(new Random(1)).step(NOW, "mesh-a", roster(1001L)).get(0).sequence;
        assertTrue(sequence > storedMax);

        assertEquals(101L, MockSquadSimulator.nextSequence(100L, 50L));
        assertEquals(NOW, MockSquadSimulator.nextSequence(100L, NOW));
        assertEquals(NOW + 1, MockSquadSimulator.nextSequence(NOW, NOW));
    }

    @Test
    public void primaryKeysAreUniqueAcrossStepsAndUnits() {
        Set<String> keys = new HashSet<>();
        int total = 0;
        for (int i = 0; i < 5; i++) {
            for (TelemetryEntity f : sim.step(NOW + 1000L * i, "mesh-a", roster(1001L, 1002L, 1003L))) {
                keys.add(TelemetryEntity.dedupKey(f.networkId, f.deviceSerial, f.sequence));
                total++;
            }
        }
        assertEquals(total, keys.size());
    }

    @Test
    public void sameSerialAndSequenceInTwoNetworksDoNotCollide() {
        MockSquadSimulator a = new MockSquadSimulator(new Random(1));
        MockSquadSimulator b = new MockSquadSimulator(new Random(1));
        TelemetryEntity inA = a.step(NOW, "mesh-a", roster(1001L)).get(0);
        TelemetryEntity inB = b.step(NOW, "mesh-b", roster(1001L)).get(0);

        assertEquals(inA.deviceSerial, inB.deviceSerial);
        assertEquals(inA.sequence, inB.sequence);
        assertNotEquals(
                TelemetryEntity.dedupKey(inA.networkId, inA.deviceSerial, inA.sequence),
                TelemetryEntity.dedupKey(inB.networkId, inB.deviceSerial, inB.sequence));
    }

    @Test
    public void tachycardiaProfileOfDemoShooterIsKept() {
        for (TelemetryEntity f : sim.step(NOW, "mesh-a", roster(1001L, 1002L))) {
            if (f.userId == 1002L) {
                assertTrue(f.pulseBpm > 120);
            } else {
                assertTrue(f.pulseBpm < 80);
            }
        }
    }

    @Test
    public void addedFightersStartAtDifferentPoints() {
        sim.step(NOW, "mesh-a", roster(3001L, 3002L, 3003L));
        double[] a = sim.getHome(3001L);
        double[] b = sim.getHome(3002L);
        double[] c = sim.getHome(3003L);
        assertTrue(distance(a, b) > 5.0);
        assertTrue(distance(b, c) > 5.0);
    }
}
