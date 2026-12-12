package com.example.mobile_embedded_system.enroll;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.data.DeviceOpResult;
import com.example.mobile_embedded_system.domain.HierarchyNode;
import com.example.mobile_embedded_system.domain.UnitHierarchyManager;

import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Применение состава из MES2: узлы встают под командира и под подкомандиров по пути, за каждым закрепляется
 * устройство, повтор безопасен, отказ одной записи не останавливает остальные.
 */
public class RosterApplierTest {

    private UnitHierarchyManager hierarchy;
    private Mes2TestKit.FakeDeviceRegistrar devices;
    private RosterApplier applier;
    private long ownNodeId;

    private static final RosterEntry SUB = new RosterEntry(200L, 1_000_001L, "21A0", Role.COMMANDER);
    private static final RosterEntry DEEP = new RosterEntry(201L, 1_000_002L, "21A0/3B00", Role.FIGHTER);
    private static final RosterEntry FLAT = new RosterEntry(202L, 1_000_003L, "55", Role.FIGHTER);
    private static final RosterEntry SAME_PATH = new RosterEntry(203L, 1_000_004L, "", Role.FIGHTER);

    @Before
    public void setUp() {
        hierarchy = UnitHierarchyManager.detached(null, null);
        hierarchy.attachSelf(42L, Mes2TestKit.NET);
        ownNodeId = hierarchy.findNodeByUserId(42L).getId();
        devices = new Mes2TestKit.FakeDeviceRegistrar();
        applier = new RosterApplier(hierarchy, devices);
    }

    private RosterApplier.Report apply(List<RosterEntry> roster) {
        AtomicReference<RosterApplier.Report> out = new AtomicReference<>();
        applier.apply(roster, out::set);
        assertNotNull("итог должен прийти", out.get());
        return out.get();
    }

    @Test
    public void everyEntryBecomesANodeWithABoundDevice() {
        RosterApplier.Report report = apply(Arrays.asList(SUB, FLAT, SAME_PATH));

        assertEquals(3, report.getAdded());
        assertTrue(report.isComplete());
        for (RosterEntry entry : Arrays.asList(SUB, FLAT, SAME_PATH)) {
            HierarchyNode node = hierarchy.findNodeByUserId(entry.getUserId());
            assertNotNull(node);
            assertEquals(HierarchyNode.NodeType.SOLDIER, node.getType());
            assertEquals(String.valueOf(node.getId()), devices.subjectBySerial.get(entry.getSerial()));
            assertTrue(hierarchy.isSubordinate(42L, entry.getUserId()));
        }
        assertEquals(Long.valueOf(ownNodeId), hierarchy.findNodeByUserId(200L).getParentId());
    }

    @Test
    public void subordinatesOfASubcommanderStandUnderHimWhateverTheOrder() {
        // потомок записан раньше родителя: порядок в составе не важен
        RosterApplier.Report report = apply(Arrays.asList(DEEP, FLAT, SUB));

        assertEquals(3, report.getAdded());
        assertEquals(Long.valueOf(hierarchy.findNodeByUserId(200L).getId()), hierarchy.findNodeByUserId(201L).getParentId());
        assertEquals("не подкомандир: под узлом командира", Long.valueOf(ownNodeId),
                hierarchy.findNodeByUserId(202L).getParentId());
        assertTrue(hierarchy.isSubordinate(200L, 201L));
        assertFalse(hierarchy.isSubordinate(200L, 202L));
    }

    @Test
    public void aFighterIsNeverAParent() {
        RosterEntry fighterAt21A0 = new RosterEntry(210L, 1_000_010L, "21A0", Role.FIGHTER);

        apply(Arrays.asList(fighterAt21A0, DEEP));

        assertEquals(Long.valueOf(ownNodeId), hierarchy.findNodeByUserId(201L).getParentId());
    }

    @Test
    public void applyingTwiceSkipsWhoIsAlreadyThere() {
        apply(Arrays.asList(SUB, DEEP));
        int calls = devices.networks.size();

        RosterApplier.Report again = apply(Arrays.asList(SUB, DEEP));

        assertEquals(0, again.getAdded());
        assertEquals(Arrays.asList(200L, 201L), again.getAlreadyPresent());
        assertTrue(again.isComplete());
        assertEquals("устройства второй раз не трогаются", calls, devices.networks.size());
    }

    @Test
    public void aRefusedDeviceFailsOnlyThatEntryAndLeavesNoNodeBehind() {
        devices.busySerials.add(DEEP.getSerial());

        RosterApplier.Report report = apply(Arrays.asList(SUB, DEEP, FLAT));

        assertEquals(2, report.getAdded());
        assertFalse(report.isComplete());
        assertEquals(1, report.getFailures().size());
        assertEquals(201L, report.getFailures().get(0).getUserId());
        assertEquals(SubordinateRegistrar.Status.DEVICE_REFUSED, report.getFailures().get(0).getOutcome().getStatus());
        assertNull(hierarchy.findNodeByUserId(201L));
        assertNotNull(hierarchy.findNodeByUserId(202L));
    }

    @Test
    public void withoutAnOwnerNodeEveryEntryFailsWithNoParent() {
        applier = new RosterApplier(UnitHierarchyManager.detached(null, null), devices);

        RosterApplier.Report report = apply(Arrays.asList(SUB, FLAT));

        assertEquals(0, report.getAdded());
        assertEquals(2, report.getFailures().size());
        assertEquals(SubordinateRegistrar.Status.NO_PARENT, report.getFailures().get(0).getOutcome().getStatus());
        assertTrue(devices.networks.isEmpty());
    }

    @Test
    public void withoutEditRightNothingIsAdded() {
        hierarchy.setEditPermission(() -> false);

        RosterApplier.Report report = apply(Arrays.asList(SUB));

        assertEquals(SubordinateRegistrar.Status.NOT_ALLOWED, report.getFailures().get(0).getOutcome().getStatus());
        assertNull(hierarchy.findNodeByUserId(200L));
    }

    @Test
    public void emptyRosterIsACompleteNoOp() {
        RosterApplier.Report report = apply(Arrays.<RosterEntry>asList());

        assertEquals(0, report.getAdded());
        assertTrue(report.isComplete());
    }

    // ---- отложенный состав в менеджере подключения ----

    @Test
    public void applyPendingClearsTheStoredRosterOnlyWhenEverythingWentIn() throws Exception {
        Mes2TestKit.Phone phone = new Mes2TestKit.Phone();
        phone.enroll(Mes2TestKit.payload(Role.COMMANDER, 42L, "430572065", "7F10")
                .roster(Arrays.asList(SUB, DEEP)).build());
        assertEquals(2, phone.manager.pendingRoster().size());
        devices.busySerials.add(DEEP.getSerial());

        AtomicReference<RosterApplier.Report> first = new AtomicReference<>();
        applier.applyPending(phone.manager, first::set);

        assertFalse(first.get().isComplete());
        assertEquals("при отказе состав остаётся", 2, phone.manager.pendingRoster().size());

        devices.busySerials.clear();
        AtomicReference<RosterApplier.Report> second = new AtomicReference<>();
        applier.applyPending(phone.manager, second::set);

        assertTrue(second.get().isComplete());
        assertEquals(1, second.get().getAdded());
        assertEquals(Arrays.asList(200L), second.get().getAlreadyPresent());
        assertTrue(phone.manager.pendingRoster().isEmpty());
    }

    @Test
    public void applyPendingWithNothingPendingReportsAnEmptyCompleteResult() {
        Mes2TestKit.Phone phone = new Mes2TestKit.Phone();
        AtomicReference<RosterApplier.Report> out = new AtomicReference<>();

        applier.applyPending(phone.manager, out::set);

        assertNotNull(out.get());
        assertTrue(out.get().isComplete());
        assertEquals(0, out.get().getAdded());
        assertTrue(devices.networks.isEmpty());
    }

    @Test
    public void deviceResultsOfAnyKindCountAsFailureNotCrash() {
        DeviceRegistrar failing = (net, serial, subject, done) -> done.accept(DeviceOpResult.of(DeviceOpResult.Status.ERROR));
        RosterApplier errorApplier = new RosterApplier(hierarchy, failing);
        AtomicReference<RosterApplier.Report> out = new AtomicReference<>();

        errorApplier.apply(Arrays.asList(FLAT), out::set);

        assertEquals(1, out.get().getFailures().size());
        assertNull(hierarchy.findNodeByUserId(202L));
    }
}
