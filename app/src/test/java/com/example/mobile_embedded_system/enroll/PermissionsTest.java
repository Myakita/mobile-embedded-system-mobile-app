package com.example.mobile_embedded_system.enroll;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Матрица прав по ролям: боец не получает ничего привилегированного.
 */
public class PermissionsTest {

    @Test
    public void commanderHasOperationalRights() {
        assertTrue(Permissions.canDispatchOrders(Role.COMMANDER));
        assertTrue(Permissions.canManageDevices(Role.COMMANDER));
        assertTrue(Permissions.canEditHierarchy(Role.COMMANDER));
        assertTrue(Permissions.canSeeUsersAndHierarchy(Role.COMMANDER));
    }

    @Test
    public void fighterHasNoPrivilegedRights() {
        assertFalse(Permissions.canDispatchOrders(Role.FIGHTER));
        assertFalse(Permissions.canManageDevices(Role.FIGHTER));
        assertFalse(Permissions.canEditHierarchy(Role.FIGHTER));
        assertFalse(Permissions.canSeeUsersAndHierarchy(Role.FIGHTER));
    }

    @Test
    public void onlyCommanderCanWipeRemotelyAndIssueEnrollmentCodes() {
        assertTrue(Permissions.canWipeRemotely(Role.COMMANDER));
        assertTrue(Permissions.canIssueEnrollmentCodes(Role.COMMANDER));
        assertFalse(Permissions.canWipeRemotely(Role.FIGHTER));
        assertFalse(Permissions.canIssueEnrollmentCodes(Role.FIGHTER));
        assertFalse(Permissions.canWipeRemotely(null));
        assertFalse(Permissions.canIssueEnrollmentCodes(null));
    }

    @Test
    public void unknownRoleGetsNothing() {
        assertFalse(Permissions.canDispatchOrders(null));
        assertFalse(Permissions.canManageDevices(null));
        assertFalse(Permissions.canEditHierarchy(null));
        assertFalse(Permissions.canSeeUsersAndHierarchy(null));
    }
}
