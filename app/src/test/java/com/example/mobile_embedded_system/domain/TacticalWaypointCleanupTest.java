package com.example.mobile_embedded_system.domain;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

/**
 * Дефект «метки не удаляются»: новая цель, достижение, HOLD/RETURN, смена сети и удаление по метке.
 */
public class TacticalWaypointCleanupTest {

    private static final double METERS_PER_DEG_LAT = 111194.9;
    private static final long LATER = Long.MAX_VALUE / 2;

    private TacticalWaypointManager manager;

    @Before
    public void setUp() {
        manager = new TacticalWaypointManager();
    }

    @Test
    public void newTargetRemovesPreviousWaypointOfThatFighter() {
        Waypoint first = manager.addWaypoint(55.0, 37.0);
        assertNull(manager.assignTargetToUnit(1002L, first.getId()));

        Waypoint second = manager.addWaypoint(55.1, 37.1);
        Waypoint replaced = manager.assignTargetToUnit(1002L, second.getId());

        assertNotNull(replaced);
        assertEquals(first.getId(), replaced.getId());
        assertEquals(1, manager.getWaypoints().size());
        assertEquals(second.getId(), manager.getWaypoints().get(0).getId());
        assertEquals(second.getId(), manager.getAssignedWaypointForUnit(1002L).getId());
    }

    @Test
    public void tenReassignmentsLeaveExactlyOneWaypoint() {
        for (int i = 0; i < 10; i++) {
            Waypoint wp = manager.addWaypoint(55.0 + i * 0.001, 37.0);
            manager.assignTargetToUnit(1002L, wp.getId());
        }
        assertEquals("метки не копятся", 1, manager.getWaypoints().size());
    }

    @Test
    public void waypointSharedWithAnotherFighterSurvivesReassignment() {
        Waypoint shared = manager.addWaypoint(55.0, 37.0);
        manager.assignTargetToUnit(1002L, shared.getId());
        manager.assignTargetToUnit(1003L, shared.getId());

        Waypoint other = manager.addWaypoint(55.1, 37.1);
        assertNull(manager.assignTargetToUnit(1002L, other.getId()));

        assertEquals(2, manager.getWaypoints().size());
        assertEquals(shared.getId(), manager.getAssignedWaypointForUnit(1003L).getId());
    }

    @Test
    public void reassigningSameWaypointKeepsIt() {
        Waypoint wp = manager.addWaypoint(55.0, 37.0);
        manager.assignTargetToUnit(1002L, wp.getId());
        assertNull(manager.assignTargetToUnit(1002L, wp.getId()));
        assertEquals(1, manager.getWaypoints().size());
    }

    @Test
    public void removeWaypointOfUnitDropsAssignmentAndPoint() {
        Waypoint wp = manager.addWaypoint(55.0, 37.0);
        manager.assignTargetToUnit(1002L, wp.getId());

        Waypoint removed = manager.removeWaypointOfUnit(1002L);

        assertEquals(wp.getId(), removed.getId());
        assertTrue(manager.getWaypoints().isEmpty());
        assertNull(manager.getAssignedWaypointForUnit(1002L));
        assertNull(manager.removeWaypointOfUnit(1002L));
    }

    @Test
    public void reachedTargetIsRemovedByTheSharedThreshold() {
        Waypoint wp = manager.addWaypoint(55.0, 37.0);
        manager.assignTargetToUnit(1002L, wp.getId());
        double threshold = TacticalNavigationCalculator.TARGET_REACHED_THRESHOLD_METERS;

        double lat = 55.0 + (threshold + 1.0) / METERS_PER_DEG_LAT;
        assertNull("за порогом цель держится", manager.pollReachedTarget(1002L, lat, 37.0, LATER));
        assertEquals(1, manager.getWaypoints().size());

        lat = 55.0 + (threshold - 1.0) / METERS_PER_DEG_LAT;
        Waypoint reached = manager.pollReachedTarget(1002L, lat, 37.0, LATER);
        assertNotNull(reached);
        assertEquals(wp.getId(), reached.getId());
        assertTrue(manager.getWaypoints().isEmpty());
        assertNull(manager.getAssignedWaypointForUnit(1002L));
    }

    @Test
    public void staleFrameFromBeforeTheOrderDoesNotCancelIt() {
        Waypoint wp = manager.addWaypoint(55.0, 37.0);
        manager.assignTargetToUnit(1002L, wp.getId());

        assertNull(manager.pollReachedTarget(1002L, 55.0, 37.0, wp.getTimestampMs() - 1));
        assertNotNull(manager.getAssignedWaypointForUnit(1002L));
        assertNotNull(manager.pollReachedTarget(1002L, 55.0, 37.0, wp.getTimestampMs()));
    }

    @Test
    public void pollReachedForFighterWithoutTargetIsNull() {
        manager.addWaypoint(55.0, 37.0);
        assertNull(manager.pollReachedTarget(1002L, 55.0, 37.0, LATER));
    }

    @Test
    public void findNearestHonoursRadiusAndPicksClosest() {
        Waypoint far = manager.addWaypoint(55.0 + 40.0 / METERS_PER_DEG_LAT, 37.0);
        Waypoint near = manager.addWaypoint(55.0 + 10.0 / METERS_PER_DEG_LAT, 37.0);

        assertEquals(near.getId(), manager.findNearest(55.0, 37.0, 50.0).getId());
        assertEquals(near.getId(), manager.findNearest(55.0, 37.0, 15.0).getId());
        assertNull(manager.findNearest(55.0, 37.0, 5.0));
        assertFalse(manager.findNearest(55.0, 37.0, 50.0).getId() == far.getId());
    }

    @Test
    public void clearOnNetworkSwitchDropsWaypointsAssignmentsAndNumbering() {
        Waypoint wp = manager.addWaypoint(55.0, 37.0);
        manager.assignTargetToUnit(1002L, wp.getId());
        manager.addWaypoint(56.0, 38.0);

        manager.clear();

        assertTrue(manager.getWaypoints().isEmpty());
        assertNull(manager.getAssignedWaypointForUnit(1002L));
        assertEquals("ОБУ-1", manager.addWaypoint(1, 1).getCallsign());
    }

    @Test
    public void deletingWaypointByMarkerReleasesItsFighter() {
        Waypoint wp = manager.addWaypoint(55.0, 37.0);
        manager.assignTargetToUnit(1003L, wp.getId());

        assertEquals(Long.valueOf(1003L), manager.getUnitAssignedToWaypoint(wp.getId()));
        assertTrue(manager.removeWaypoint(wp.getId()));
        assertNull(manager.getAssignedWaypointForUnit(1003L));
    }
}
