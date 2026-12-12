package com.example.mobile_embedded_system.domain.orders;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.data.local.FakeCommandDao;
import com.example.mobile_embedded_system.data.model.LMashPayload;
import com.example.mobile_embedded_system.transport.MqttTransportManager.IncomingCommand;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** Боец: ACK «получено» при приёме, «принято» и «отклонено» по решению; ACK уходит только при смене статуса. */
public class OrderRepliesTest {

    private static final String NET = "mesh-a";
    private static final long COMMANDER = 1001L;

    private FakeCommandDao dao;
    private final List<String> sent = new ArrayList<>();
    private OrderReplies replies;

    @Before
    public void setUp() {
        dao = new FakeCommandDao();
        sent.clear();
        replies = new OrderReplies(dao, (commander, acked, result) -> {
            sent.add(commander + ":" + acked + ":" + result);
            return true;
        });
    }

    @Test
    public void receivingAnOrderSendsTheReceivedAckToTheCommanderForThatSequence() {
        IncomingCommand command = new IncomingCommand(NET, COMMANDER, 77L, 0x19AA0221L, LMashPayload.CMD_HOLD,
                0, 0, 42L, 1_700_000_000L);

        assertTrue(replies.onReceived(command));

        assertEquals("[1001:42:2]", sent.toString());
        assertEquals(LMashPayload.ACK_RECEIVED, 2);
    }

    @Test
    public void acceptMovesReceivedToAcknowledgedAndSendsTheAcceptedAck() {
        dao.addIncoming("in1", NET, COMMANDER, LMashPayload.CMD_HOLD, 42L, 1L, CommandStatus.RECEIVED);

        assertTrue(replies.accept("in1"));

        assertEquals(CommandStatus.ACKNOWLEDGED, dao.rows.get("in1").statusValue());
        assertEquals("[1001:42:0]", sent.toString());
    }

    @Test
    public void rejectMovesReceivedToRejectedAndSendsTheRejectedAck() {
        dao.addIncoming("in1", NET, COMMANDER, LMashPayload.CMD_HOLD, 42L, 1L, CommandStatus.RECEIVED);

        assertTrue(replies.reject("in1"));

        assertEquals(CommandStatus.REJECTED, dao.rows.get("in1").statusValue());
        assertEquals("[1001:42:1]", sent.toString());
    }

    @Test
    public void secondPressAndFinalStatesSendNothing() {
        dao.addIncoming("in1", NET, COMMANDER, LMashPayload.CMD_HOLD, 42L, 1L, CommandStatus.RECEIVED);
        replies.accept("in1");
        sent.clear();

        assertFalse("повторное «Принял»", replies.accept("in1"));
        assertFalse("после принятия отклонить нельзя", replies.reject("in1"));

        assertTrue(sent.isEmpty());
        assertEquals(CommandStatus.ACKNOWLEDGED, dao.rows.get("in1").statusValue());
    }

    @Test
    public void unknownIdAndOutgoingRowsAreNotAnswered() {
        dao.addOutgoing("out1", NET, 2000L, LMashPayload.CMD_HOLD, 5L, 1L, CommandStatus.DISPATCHED);

        assertFalse(replies.accept("missing"));
        assertFalse("исходящий приказ не «принимают»", replies.accept("out1"));

        assertTrue(sent.isEmpty());
        assertEquals(CommandStatus.DISPATCHED, dao.rows.get("out1").statusValue());
    }

    @Test
    public void statusIsKeptEvenWhenTheAckCouldNotBeSent() {
        replies = new OrderReplies(dao, (commander, acked, result) -> false);
        dao.addIncoming("in1", NET, COMMANDER, LMashPayload.CMD_HOLD, 42L, 1L, CommandStatus.RECEIVED);

        assertTrue("решение человека записано, даже если связи нет", replies.accept("in1"));

        assertEquals(CommandStatus.ACKNOWLEDGED, dao.rows.get("in1").statusValue());
    }
}
