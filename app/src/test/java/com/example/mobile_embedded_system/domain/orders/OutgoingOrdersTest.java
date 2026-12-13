package com.example.mobile_embedded_system.domain.orders;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.data.local.CommandEntity;
import com.example.mobile_embedded_system.data.local.FakeCommandDao;
import com.example.mobile_embedded_system.data.model.LMashPayload;
import com.example.mobile_embedded_system.domain.orders.OutgoingOrders.AckOutcome;
import com.example.mobile_embedded_system.domain.orders.OutgoingOrders.ResponseOutcome;
import com.example.mobile_embedded_system.transport.MqttTransportManager.IncomingAck;

import org.junit.Before;
import org.junit.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Командир: ACK меняет статус приказа по паре (serial, ackedSequence), чужие и неизвестные ACK игнорируются,
 * сроки 30 с и 10 минут дают FAILED с причиной.
 */
public class OutgoingOrdersTest {

    private static final String NET = "mesh-a";
    private static final long COMMANDER = 1001L;
    private static final long FIGHTER_A = 2000L;
    private static final long FIGHTER_B = 2001L;
    private static final long SERIAL_A = 0xA0L;
    private static final long SERIAL_B = 0xB0L;
    private static final long T0 = 1_700_000_000_000L;

    private FakeCommandDao dao;
    private OutgoingOrders orders;
    private long now;
    private final Map<Long, Long> serials = new HashMap<>();

    @Before
    public void setUp() {
        dao = new FakeCommandDao();
        now = T0;
        serials.clear();
        serials.put(FIGHTER_A, SERIAL_A);
        serials.put(FIGHTER_B, SERIAL_B);
        orders = new OutgoingOrders(dao, (net, userId) -> serials.get(userId), () -> now);
    }

    private static IncomingAck ack(long fromSerial, long fromUser, long destination, long acked, int result) {
        return new IncomingAck(NET, fromSerial, fromUser, destination, acked, result, T0 / 1000L);
    }

    private CommandEntity dispatched(String id, long to, long sequence) {
        return dao.addOutgoing(id, NET, to, LMashPayload.CMD_HOLD, sequence, T0, CommandStatus.DISPATCHED);
    }

    // ---- ACK ----

    @Test
    public void receivedAckMovesDispatchedToReceived() {
        dispatched("o1", FIGHTER_A, 10);

        assertEquals(AckOutcome.APPLIED, orders.onAck(ack(SERIAL_A, FIGHTER_A, COMMANDER, 10, LMashPayload.ACK_RECEIVED), COMMANDER, true));

        assertEquals(CommandStatus.RECEIVED, dao.rows.get("o1").statusValue());
        assertEquals(1, orders.getAppliedAckCount());
    }

    @Test
    public void acceptedAckAfterReceivedMakesAcknowledgedAndRejectedMakesRejected() {
        dispatched("o1", FIGHTER_A, 10);
        dispatched("o2", FIGHTER_B, 11);

        orders.onAck(ack(SERIAL_A, FIGHTER_A, COMMANDER, 10, LMashPayload.ACK_RECEIVED), COMMANDER, true);
        orders.onAck(ack(SERIAL_A, FIGHTER_A, COMMANDER, 10, LMashPayload.ACK_ACCEPTED), COMMANDER, true);
        orders.onAck(ack(SERIAL_B, FIGHTER_B, COMMANDER, 11, LMashPayload.ACK_REJECTED), COMMANDER, true);

        assertEquals(CommandStatus.ACKNOWLEDGED, dao.rows.get("o1").statusValue());
        assertEquals(CommandStatus.REJECTED, dao.rows.get("o2").statusValue());
    }

    @Test
    public void acceptedAckMayArriveStraightAfterDispatchedWhenReceivedWasLost() {
        dispatched("o1", FIGHTER_A, 10);

        assertEquals(AckOutcome.APPLIED, orders.onAck(ack(SERIAL_A, FIGHTER_A, COMMANDER, 10, LMashPayload.ACK_ACCEPTED), COMMANDER, true));

        assertEquals(CommandStatus.ACKNOWLEDGED, dao.rows.get("o1").statusValue());
    }

    @Test
    public void ackOfAnotherFightersSerialDoesNotTouchTheOrder() {
        dispatched("o1", FIGHTER_A, 10);

        AckOutcome outcome = orders.onAck(ack(SERIAL_B, FIGHTER_B, COMMANDER, 10, LMashPayload.ACK_ACCEPTED), COMMANDER, true);

        assertEquals("sequence тот же, но ответил не адресат", AckOutcome.UNKNOWN_ORDER, outcome);
        assertEquals(CommandStatus.DISPATCHED, dao.rows.get("o1").statusValue());
        assertEquals(1, orders.getIgnoredAckCount());
    }

    @Test
    public void ackForUnknownSequenceOrAnotherNetworkIsIgnoredAndCounted() {
        dispatched("o1", FIGHTER_A, 10);

        assertEquals(AckOutcome.UNKNOWN_ORDER,
                orders.onAck(ack(SERIAL_A, FIGHTER_A, COMMANDER, 999, LMashPayload.ACK_ACCEPTED), COMMANDER, true));
        assertEquals(AckOutcome.UNKNOWN_ORDER, orders.onAck(new IncomingAck("mesh-b", SERIAL_A, FIGHTER_A, COMMANDER, 10,
                LMashPayload.ACK_ACCEPTED, 0L), COMMANDER, true));

        assertEquals(CommandStatus.DISPATCHED, dao.rows.get("o1").statusValue());
        assertEquals(2, orders.getIgnoredAckCount());
        assertEquals(0, orders.getAppliedAckCount());
    }

    @Test
    public void ackAddressedToAnotherCommanderIsIgnored() {
        dispatched("o1", FIGHTER_A, 10);

        AckOutcome outcome = orders.onAck(ack(SERIAL_A, FIGHTER_A, 1002L, 10, LMashPayload.ACK_ACCEPTED), COMMANDER, true);

        assertEquals(AckOutcome.NOT_FOR_US, outcome);
        assertEquals(CommandStatus.DISPATCHED, dao.rows.get("o1").statusValue());
    }

    @Test
    public void onlyTheCommanderHandlesAcks() {
        dispatched("o1", FIGHTER_A, 10);

        AckOutcome outcome = orders.onAck(ack(SERIAL_A, FIGHTER_A, COMMANDER, 10, LMashPayload.ACK_ACCEPTED), COMMANDER, false);

        assertEquals(AckOutcome.NOT_COMMANDER, outcome);
        assertEquals(CommandStatus.DISPATCHED, dao.rows.get("o1").statusValue());
    }

    @Test
    public void unknownResultCodeAndInboundRowsAreIgnored() {
        dispatched("o1", FIGHTER_A, 10);
        dao.addIncoming("in1", NET, COMMANDER, LMashPayload.CMD_HOLD, 10, T0, CommandStatus.RECEIVED);

        assertEquals(AckOutcome.BAD_RESULT, orders.onAck(ack(SERIAL_A, FIGHTER_A, COMMANDER, 10, 7), COMMANDER, true));
        assertEquals(CommandStatus.DISPATCHED, dao.rows.get("o1").statusValue());
        assertEquals("входящая запись с тем же sequence не подходит", CommandStatus.RECEIVED, dao.rows.get("in1").statusValue());
    }

    @Test
    public void repeatedAndLateAcksDoNotMoveAnOrderBackwardsOrOutOfAFinalState() {
        dispatched("o1", FIGHTER_A, 10);
        orders.onAck(ack(SERIAL_A, FIGHTER_A, COMMANDER, 10, LMashPayload.ACK_ACCEPTED), COMMANDER, true);

        assertEquals("«получено» после «принято» опоздало", AckOutcome.NO_TRANSITION,
                orders.onAck(ack(SERIAL_A, FIGHTER_A, COMMANDER, 10, LMashPayload.ACK_RECEIVED), COMMANDER, true));
        assertEquals("«отклонено» после «принято» ничего не меняет", AckOutcome.NO_TRANSITION,
                orders.onAck(ack(SERIAL_A, FIGHTER_A, COMMANDER, 10, LMashPayload.ACK_REJECTED), COMMANDER, true));
        assertEquals(CommandStatus.ACKNOWLEDGED, dao.rows.get("o1").statusValue());
    }

    @Test
    public void deviceWithoutARegisteredSerialMatchesNothing() {
        dispatched("o1", 3000L, 10);

        assertEquals(AckOutcome.UNKNOWN_ORDER,
                orders.onAck(ack(SERIAL_A, 3000L, COMMANDER, 10, LMashPayload.ACK_ACCEPTED), COMMANDER, true));
    }

    @Test
    public void ackClearsAStaleFailReason() {
        CommandEntity o = dispatched("o1", FIGHTER_A, 10);
        o.failReason = "что-то";

        orders.onAck(ack(SERIAL_A, FIGHTER_A, COMMANDER, 10, LMashPayload.ACK_RECEIVED), COMMANDER, true);

        assertNull(dao.rows.get("o1").failReason);
    }

    // ---- сроки ----

    @Test
    public void dispatchedOrderWithoutAnyAckFailsAfterThirtySecondsWithTheReason() {
        dispatched("o1", FIGHTER_A, 10);

        now = T0 + OutgoingOrders.ACK_TIMEOUT_MS - 1;
        assertTrue(orders.sweep(NET).isEmpty());
        assertEquals(CommandStatus.DISPATCHED, dao.rows.get("o1").statusValue());

        now = T0 + OutgoingOrders.ACK_TIMEOUT_MS;
        assertEquals(Collections.singletonList("o1"), orders.sweep(NET));
        assertEquals(CommandStatus.FAILED, dao.rows.get("o1").statusValue());
        assertEquals(OutgoingOrders.REASON_NO_RESPONSE, dao.rows.get("o1").failReason);
        assertEquals("нет ответа", OutgoingOrders.REASON_NO_RESPONSE);
    }

    @Test
    public void receivedAckStopsThirtySecondFailureAndWaitsTenMinutesForTheHuman() {
        dispatched("o1", FIGHTER_A, 10);
        now = T0 + 5_000L;
        orders.onAck(ack(SERIAL_A, FIGHTER_A, COMMANDER, 10, LMashPayload.ACK_RECEIVED), COMMANDER, true);

        now = T0 + 60_000L;
        assertTrue("30 секунд прошло, но «получено» было: ждём человека", orders.sweep(NET).isEmpty());
        assertEquals(CommandStatus.RECEIVED, dao.rows.get("o1").statusValue());

        now = T0 + 5_000L + OutgoingOrders.DECISION_TIMEOUT_MS - 1;
        assertTrue(orders.sweep(NET).isEmpty());

        now = T0 + 5_000L + OutgoingOrders.DECISION_TIMEOUT_MS;
        assertEquals(Collections.singletonList("o1"), orders.sweep(NET));
        assertEquals(CommandStatus.FAILED, dao.rows.get("o1").statusValue());
        assertEquals(OutgoingOrders.REASON_NO_DECISION, dao.rows.get("o1").failReason);
        assertEquals(10L * 60L * 1000L, OutgoingOrders.DECISION_TIMEOUT_MS);
    }

    @Test
    public void decisionBeforeTheDeadlineKeepsTheOrderAlive() {
        dispatched("o1", FIGHTER_A, 10);
        orders.onAck(ack(SERIAL_A, FIGHTER_A, COMMANDER, 10, LMashPayload.ACK_RECEIVED), COMMANDER, true);
        now = T0 + 9 * 60_000L;
        orders.onAck(ack(SERIAL_A, FIGHTER_A, COMMANDER, 10, LMashPayload.ACK_ACCEPTED), COMMANDER, true);

        now = T0 + 20 * 60_000L;
        assertTrue(orders.sweep(NET).isEmpty());
        assertEquals(CommandStatus.ACKNOWLEDGED, dao.rows.get("o1").statusValue());
    }

    @Test
    public void afterARestartTheHumanWindowStartsAtTheFirstSweep() {
        dao.addOutgoing("o1", NET, FIGHTER_A, LMashPayload.CMD_HOLD, 10, T0 - 3_600_000L, CommandStatus.RECEIVED);

        now = T0;
        assertTrue("момент ACK неизвестен: человеку даётся полное окно", orders.sweep(NET).isEmpty());
        now = T0 + OutgoingOrders.DECISION_TIMEOUT_MS - 1;
        assertTrue(orders.sweep(NET).isEmpty());
        now = T0 + OutgoingOrders.DECISION_TIMEOUT_MS;
        assertEquals(Collections.singletonList("o1"), orders.sweep(NET));
    }

    @Test
    public void sweepTouchesOnlyOpenOutgoingOrdersOfTheNetwork() {
        dispatched("o1", FIGHTER_A, 10);
        dao.addOutgoing("o2", NET, FIGHTER_A, LMashPayload.CMD_HOLD, 11, T0, CommandStatus.ACKNOWLEDGED);
        dao.addOutgoing("o3", "mesh-b", FIGHTER_A, LMashPayload.CMD_HOLD, 12, T0, CommandStatus.DISPATCHED);
        dao.addIncoming("in1", NET, COMMANDER, LMashPayload.CMD_HOLD, 13, T0, CommandStatus.RECEIVED);

        now = T0 + 24 * 3_600_000L;
        List<String> failed = orders.sweep(NET);

        assertEquals(Collections.singletonList("o1"), failed);
        assertEquals(CommandStatus.ACKNOWLEDGED, dao.rows.get("o2").statusValue());
        assertEquals(CommandStatus.DISPATCHED, dao.rows.get("o3").statusValue());
        assertEquals(CommandStatus.RECEIVED, dao.rows.get("in1").statusValue());
    }

    @Test
    public void failedOrderIsNotSweptAgainAndAckCannotReviveIt() {
        dispatched("o1", FIGHTER_A, 10);
        now = T0 + OutgoingOrders.ACK_TIMEOUT_MS;
        orders.sweep(NET);

        assertTrue(orders.sweep(NET).isEmpty());
        assertEquals(AckOutcome.NO_TRANSITION,
                orders.onAck(ack(SERIAL_A, FIGHTER_A, COMMANDER, 10, LMashPayload.ACK_ACCEPTED), COMMANDER, true));
        assertEquals(CommandStatus.FAILED, dao.rows.get("o1").statusValue());
    }

    // ---- ответ устройства на CHECK_IN ----

    private CommandEntity checkIn(String id, long to, long sequence, long timestamp, CommandStatus status) {
        return dao.addOutgoing(id, NET, to, LMashPayload.CMD_CHECK_IN, sequence, timestamp, status);
    }

    @Test
    public void deviceResponseAcknowledgesTheOldestPendingCheckIn() {
        checkIn("c1", FIGHTER_A, 10, T0, CommandStatus.DISPATCHED);
        checkIn("c2", FIGHTER_A, 11, T0 + 1_000L, CommandStatus.DISPATCHED);

        assertEquals(ResponseOutcome.APPLIED, orders.onCheckInResponse(NET, SERIAL_A, true));

        assertEquals(CommandStatus.ACKNOWLEDGED, dao.rows.get("c1").statusValue());
        assertEquals(OutgoingOrders.REASON_DEVICE_RESPONSE, dao.rows.get("c1").failReason);
        assertEquals("младшая не тронута", CommandStatus.DISPATCHED, dao.rows.get("c2").statusValue());
        assertNull(dao.rows.get("c2").failReason);
    }

    @Test
    public void secondResponseTakesTheYoungerAndThirdFindsNothing() {
        checkIn("c1", FIGHTER_A, 10, T0, CommandStatus.DISPATCHED);
        checkIn("c2", FIGHTER_A, 11, T0 + 1_000L, CommandStatus.DISPATCHED);
        orders.onCheckInResponse(NET, SERIAL_A, true);

        assertEquals(ResponseOutcome.APPLIED, orders.onCheckInResponse(NET, SERIAL_A, true));
        assertEquals(CommandStatus.ACKNOWLEDGED, dao.rows.get("c2").statusValue());

        assertEquals(ResponseOutcome.NO_PENDING_CHECK_IN, orders.onCheckInResponse(NET, SERIAL_A, true));
        assertEquals(CommandStatus.ACKNOWLEDGED, dao.rows.get("c1").statusValue());
        assertEquals(CommandStatus.ACKNOWLEDGED, dao.rows.get("c2").statusValue());
    }

    @Test
    public void equalTimestampsPickTheSmallerSequence() {
        checkIn("c11", FIGHTER_A, 11, T0, CommandStatus.DISPATCHED);
        checkIn("c10", FIGHTER_A, 10, T0, CommandStatus.DISPATCHED);

        assertEquals(ResponseOutcome.APPLIED, orders.onCheckInResponse(NET, SERIAL_A, true));

        assertEquals(CommandStatus.ACKNOWLEDGED, dao.rows.get("c10").statusValue());
        assertEquals(CommandStatus.DISPATCHED, dao.rows.get("c11").statusValue());
    }

    @Test
    public void checkInToAnotherDeviceDoesNotCountForThisResponse() {
        checkIn("c1", FIGHTER_B, 10, T0, CommandStatus.DISPATCHED);

        assertEquals(ResponseOutcome.NO_PENDING_CHECK_IN, orders.onCheckInResponse(NET, SERIAL_A, true));
        assertEquals(CommandStatus.DISPATCHED, dao.rows.get("c1").statusValue());
    }

    @Test
    public void holdToTheSameDeviceDoesNotCountAsCheckIn() {
        dispatched("o1", FIGHTER_A, 10);

        assertEquals(ResponseOutcome.NO_PENDING_CHECK_IN, orders.onCheckInResponse(NET, SERIAL_A, true));
        assertEquals(CommandStatus.DISPATCHED, dao.rows.get("o1").statusValue());
    }

    @Test
    public void failedCheckInDoesNotCountForTheResponse() {
        checkIn("c1", FIGHTER_A, 10, T0, CommandStatus.FAILED);

        assertEquals(ResponseOutcome.NO_PENDING_CHECK_IN, orders.onCheckInResponse(NET, SERIAL_A, true));
        assertEquals(CommandStatus.FAILED, dao.rows.get("c1").statusValue());
    }

    @Test
    public void receivedCheckInCountsForTheResponse() {
        checkIn("c1", FIGHTER_A, 10, T0, CommandStatus.RECEIVED);

        assertEquals(ResponseOutcome.APPLIED, orders.onCheckInResponse(NET, SERIAL_A, true));
        assertEquals(CommandStatus.ACKNOWLEDGED, dao.rows.get("c1").statusValue());
    }

    @Test
    public void onlyTheCommanderCountsDeviceResponses() {
        checkIn("c1", FIGHTER_A, 10, T0, CommandStatus.DISPATCHED);

        assertEquals(ResponseOutcome.NOT_COMMANDER, orders.onCheckInResponse(NET, SERIAL_A, false));
        assertEquals(CommandStatus.DISPATCHED, dao.rows.get("c1").statusValue());
    }

    @Test
    public void olderCheckInInsertedLaterStillTakesTheResponseOverTheFirstInserted() {
        // sequence обратен времени: по одному sequence и по порядку вставки старшей была бы c2 - это неверно
        checkIn("c2", FIGHTER_A, 10, T0 + 1_000L, CommandStatus.DISPATCHED);
        checkIn("c1", FIGHTER_A, 11, T0, CommandStatus.DISPATCHED);

        assertEquals(ResponseOutcome.APPLIED, orders.onCheckInResponse(NET, SERIAL_A, true));

        assertEquals("старшая по времени, хоть и вставлена позже", CommandStatus.ACKNOWLEDGED, dao.rows.get("c1").statusValue());
        assertEquals(CommandStatus.DISPATCHED, dao.rows.get("c2").statusValue());
    }

    @Test
    public void olderFailedCheckInIsSkippedAndTheNewerPendingOneTakesTheResponse() {
        checkIn("c1", FIGHTER_A, 10, T0, CommandStatus.FAILED);
        checkIn("c2", FIGHTER_A, 11, T0 + 1_000L, CommandStatus.DISPATCHED);

        assertEquals(ResponseOutcome.APPLIED, orders.onCheckInResponse(NET, SERIAL_A, true));

        assertEquals(CommandStatus.ACKNOWLEDGED, dao.rows.get("c2").statusValue());
        assertEquals(OutgoingOrders.REASON_DEVICE_RESPONSE, dao.rows.get("c2").failReason);
        assertEquals("провал старшей не переписан", CommandStatus.FAILED, dao.rows.get("c1").statusValue());
    }

    @Test
    public void olderAcknowledgedCheckInIsSkippedAndTheNewerPendingOneTakesTheResponse() {
        checkIn("c1", FIGHTER_A, 10, T0, CommandStatus.ACKNOWLEDGED);
        checkIn("c2", FIGHTER_A, 11, T0 + 1_000L, CommandStatus.DISPATCHED);

        assertEquals(ResponseOutcome.APPLIED, orders.onCheckInResponse(NET, SERIAL_A, true));

        assertEquals(CommandStatus.ACKNOWLEDGED, dao.rows.get("c2").statusValue());
        assertEquals(OutgoingOrders.REASON_DEVICE_RESPONSE, dao.rows.get("c2").failReason);
        assertEquals("уже подтверждённая старшая не переписана", CommandStatus.ACKNOWLEDGED, dao.rows.get("c1").statusValue());
        assertNull(dao.rows.get("c1").failReason);
    }

    @Test
    public void olderCheckInOfAnotherDeviceDoesNotTakeTheResponseOfThisOne() {
        checkIn("c1", FIGHTER_B, 10, T0, CommandStatus.DISPATCHED);
        checkIn("c2", FIGHTER_A, 11, T0 + 1_000L, CommandStatus.DISPATCHED);

        assertEquals(ResponseOutcome.APPLIED, orders.onCheckInResponse(NET, SERIAL_A, true));

        assertEquals(CommandStatus.ACKNOWLEDGED, dao.rows.get("c2").statusValue());
        assertEquals("чужая CHECK_IN старше, но не засчитана", CommandStatus.DISPATCHED, dao.rows.get("c1").statusValue());
        assertNull(dao.rows.get("c1").failReason);
    }
}
