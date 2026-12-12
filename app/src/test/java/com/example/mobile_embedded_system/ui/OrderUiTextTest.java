package com.example.mobile_embedded_system.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import com.example.mobile_embedded_system.domain.orders.CommandStatus;
import com.example.mobile_embedded_system.domain.orders.IncomingOrder;

import org.junit.Test;

/** Подписи приказов: командир видит «отправлено», а не «доставлено»; боец и командир читают ACK по-разному. */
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
    public void everyStatusHasALabel() {
        for (CommandStatus status : CommandStatus.values()) {
            assertNotEquals(status.name(), "", OrderUiText.statusLabel(status, true));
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
