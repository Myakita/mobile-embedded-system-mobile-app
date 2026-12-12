package com.example.mobile_embedded_system.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.domain.orders.CommandStatus;
import com.example.mobile_embedded_system.domain.orders.IncomingOrder;
import com.example.mobile_embedded_system.domain.orders.OutgoingOrders;

import org.junit.Test;

/**
 * Подписи приказов: командир видит «отправлено», пока не пришёл ACK бойца, и «доставлено» после него; боец и
 * командир читают статусы по-разному.
 */
public class OrderUiTextTest {

    @Test
    public void dispatchedIsSentNotDelivered() {
        assertEquals("ОТПРАВЛЕНО", OrderUiText.statusLabel(CommandStatus.DISPATCHED, false));
    }

    @Test
    public void acknowledgedReadsDifferentlyForFighterAndCommander() {
        assertEquals("ПРИНЯТ", OrderUiText.statusLabel(CommandStatus.ACKNOWLEDGED, true));
        assertEquals("ПОДТВЕРЖДЁН", OrderUiText.statusLabel(CommandStatus.ACKNOWLEDGED, false));
    }

    @Test
    public void receivedIsDeliveredForCommanderAndReceivedForFighter() {
        assertEquals("ДОСТАВЛЕНО", OrderUiText.statusLabel(CommandStatus.RECEIVED, false));
        assertEquals("ПОЛУЧЕН", OrderUiText.statusLabel(CommandStatus.RECEIVED, true));
    }

    @Test
    public void rejectedAndFailedReadFromTheCommandersSide() {
        assertEquals("ОТКЛОНЁН БОЙЦОМ", OrderUiText.statusLabel(CommandStatus.REJECTED, false));
        assertEquals("ОТКЛОНЁН", OrderUiText.statusLabel(CommandStatus.REJECTED, true));
        assertEquals("НЕ ДОСТАВЛЕНО", OrderUiText.statusLabel(CommandStatus.FAILED, false));
        assertEquals("СБОЙ", OrderUiText.statusLabel(CommandStatus.FAILED, true));
    }

    @Test
    public void noDecisionIsNotReportedAsNotDelivered() {
        assertEquals("НЕ ДОСТАВЛЕНО",
                OrderUiText.journalStatusLabel(CommandStatus.FAILED, OutgoingOrders.REASON_NO_RESPONSE));
        assertEquals("БЕЗ ОТВЕТА БОЙЦА",
                OrderUiText.journalStatusLabel(CommandStatus.FAILED, OutgoingOrders.REASON_NO_DECISION));
        assertEquals("ДОСТАВЛЕНО", OrderUiText.journalStatusLabel(CommandStatus.RECEIVED, null));
        assertEquals("ПОДТВЕРЖДЁН", OrderUiText.journalStatusLabel(CommandStatus.ACKNOWLEDGED, null));
    }

    @Test
    public void failReasonsAreExplainedAndUnknownOnesPassThrough() {
        assertTrue(OrderUiText.failReasonText(OutgoingOrders.REASON_NO_RESPONSE).contains("вне вашей ветки"));
        assertTrue(OrderUiText.failReasonText(OutgoingOrders.REASON_NO_DECISION).contains("не ответил"));
        assertEquals("своя причина", OrderUiText.failReasonText("своя причина"));
        assertEquals("", OrderUiText.failReasonText(null));
        assertEquals("", OrderUiText.failReasonText("  "));
    }

    @Test
    public void everyStatusHasALabel() {
        for (CommandStatus status : CommandStatus.values()) {
            assertNotEquals(status.name(), "", OrderUiText.statusLabel(status, true));
            assertNotEquals(status.name(), "", OrderUiText.statusLabel(status, false));
        }
        assertEquals("", OrderUiText.statusLabel(null, true));
    }

    @Test
    public void everyKindHasARussianLabel() {
        for (IncomingOrder.Kind kind : IncomingOrder.Kind.values()) {
            String label = OrderUiText.kindLabel(kind);
            assertNotEquals(kind.name(), label);
        }
        assertEquals("ПРИКАЗ", OrderUiText.kindLabel(null));
    }
}
