package com.example.mobile_embedded_system.domain.orders;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.data.local.CommandEntity;
import com.example.mobile_embedded_system.data.model.LMashPayload;
import com.example.mobile_embedded_system.transport.MqttTransportManager;

import org.junit.Test;

/** Приём приказа бойцом: вид приказа, запись журнала (IN/RECEIVED) и переход к «Принял». */
public class IncomingOrderTest {

    private static MqttTransportManager.IncomingCommand command(int type, int latE7, int lonE7) {
        return new MqttTransportManager.IncomingCommand("net-1", 1001L, 99881100L, 99881101L, type, latE7, lonE7, 7L, 1_700_000_000L);
    }

    @Test
    public void holdWithPointIsATargetAssignment() {
        assertEquals(IncomingOrder.Kind.ASSIGN_TARGET, IncomingOrder.kindOf(LMashPayload.CMD_HOLD, 555_000_000, 377_000_000));
        assertEquals(IncomingOrder.Kind.ASSIGN_TARGET, IncomingOrder.kindOf(LMashPayload.CMD_HOLD, 0, -1));
    }

    @Test
    public void holdAtZeroPointIsPlainHold() {
        assertEquals(IncomingOrder.Kind.HOLD, IncomingOrder.kindOf(LMashPayload.CMD_HOLD, 0, 0));
    }

    @Test
    public void otherTypesMapToTheirKind() {
        assertEquals(IncomingOrder.Kind.CHECK_IN, IncomingOrder.kindOf(LMashPayload.CMD_CHECK_IN, 0, 0));
        assertEquals(IncomingOrder.Kind.RETURN, IncomingOrder.kindOf(LMashPayload.CMD_RETURN, 0, 0));
        assertEquals(IncomingOrder.Kind.UNKNOWN, IncomingOrder.kindOf(99, 0, 0));
        assertEquals(IncomingOrder.Kind.UNKNOWN, IncomingOrder.kindOf(LMashPayload.CMD_NONE, 0, 0));
    }

    @Test
    public void entityIsInboundAndReceivedAddressedToSelf() {
        CommandEntity e = IncomingOrder.toEntity(command(LMashPayload.CMD_RETURN, 0, 0), 1002L, 123L);
        assertEquals(CommandEntity.DIRECTION_IN, e.direction);
        assertEquals(CommandStatus.RECEIVED, e.statusValue());
        assertEquals("net-1", e.networkId);
        assertEquals(1001L, e.sourceSubjectId);
        assertEquals(1002L, e.destinationSubjectId);
        assertEquals(7L, e.sequence);
        assertEquals(123L, e.timestampMs);
        assertEquals(LMashPayload.CMD_RETURN, e.commandType);
    }

    @Test
    public void everyReceivedOrderGetsItsOwnId() {
        MqttTransportManager.IncomingCommand c = command(LMashPayload.CMD_HOLD, 0, 0);
        assertNotEquals(IncomingOrder.toEntity(c, 1002L, 1L).id, IncomingOrder.toEntity(c, 1002L, 1L).id);
    }

    @Test
    public void freshOrderKeepsTargetPointButJournalCopyDoesNot() {
        MqttTransportManager.IncomingCommand c = command(LMashPayload.CMD_HOLD, 555_000_000, 377_000_000);
        CommandEntity e = IncomingOrder.toEntity(c, 1002L, 5L);

        IncomingOrder fresh = IncomingOrder.from(e, c);
        assertTrue(fresh.hasTarget());
        assertEquals(55.5, fresh.getLatitude(), 1e-9);
        assertEquals(37.7, fresh.getLongitude(), 1e-9);
        assertTrue(fresh.isPending());

        IncomingOrder restored = IncomingOrder.fromJournal(e);
        assertFalse("координат в журнале нет", restored.hasTarget());
        assertEquals(e.id, restored.getId());
        assertEquals(1001L, restored.getSourceUserId());
    }

    @Test
    public void acknowledgementChangesOnlyTheStatus() {
        MqttTransportManager.IncomingCommand c = command(LMashPayload.CMD_CHECK_IN, 0, 0);
        IncomingOrder order = IncomingOrder.from(IncomingOrder.toEntity(c, 1002L, 5L), c);
        IncomingOrder acked = order.withStatus(CommandStatus.ACKNOWLEDGED);
        assertTrue(order.isPending());
        assertFalse(acked.isPending());
        assertEquals(order.getId(), acked.getId());
        assertEquals(order.getKind(), acked.getKind());
        assertTrue(CommandStatus.RECEIVED.canTransitionTo(CommandStatus.ACKNOWLEDGED));
        assertFalse(CommandStatus.ACKNOWLEDGED.canTransitionTo(CommandStatus.RECEIVED));
    }
}
