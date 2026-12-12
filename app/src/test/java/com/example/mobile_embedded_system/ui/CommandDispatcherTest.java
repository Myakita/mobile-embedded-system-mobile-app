package com.example.mobile_embedded_system.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.data.model.LMashPayload;
import com.example.mobile_embedded_system.domain.TacticalCommand;
import com.example.mobile_embedded_system.domain.orders.CommandStatus;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * Журнал приказов (AC-05.3) содержит только принятые приказы: без связи в реальном режиме приказ
 * отклоняется и в БД не попадает; в режиме имитатора он принят всегда. Статус: эфир — DISPATCHED («отправлено»), имитатор — ACKNOWLEDGED.
 */
public class CommandDispatcherTest {

    private static final String NO_LINK = "НЕТ СВЯЗИ: ПРИКАЗ НЕ ПЕРЕДАН";

    private final List<String> journal = new ArrayList<>();
    private final List<String> events = new ArrayList<>();

    private CommandDispatcher dispatcher(boolean linkSends) {
        return new CommandDispatcher(
                command -> {
                    events.add("transmit");
                    return linkSends;
                },
                (target, type, status, air) -> {
                    events.add("store");
                    journal.add(target + ":" + type + ":" + status + ":" + air);
                },
                NO_LINK);
    }

    private static TacticalCommand hold() {
        return TacticalCommand.createHold(1002L, 0.0, 0.0);
    }

    @Test
    public void realModeWithoutLinkIsRejectedAndNothingIsJournaled() {
        TelemetryViewModel.DispatchResult r = dispatcher(false)
                .dispatch(hold(), 1002L, LMashPayload.CMD_HOLD, false, () -> events.add("mock"));

        assertFalse(r.accepted);
        assertFalse(r.sentOverAir);
        assertEquals(NO_LINK, r.reason);
        assertTrue("в журнале не должно быть непринятого приказа", journal.isEmpty());
        assertEquals("генератор в реальном режиме не трогаем", java.util.Arrays.asList("transmit"), events);
    }

    @Test
    public void realModeWithLinkIsAcceptedOverAirAndJournaled() {
        TelemetryViewModel.DispatchResult r = dispatcher(true)
                .dispatch(hold(), 1002L, LMashPayload.CMD_HOLD, false, () -> events.add("mock"));

        assertTrue(r.accepted);
        assertTrue(r.sentOverAir);
        assertNull(r.reason);
        assertEquals(java.util.Arrays.asList("1002:" + LMashPayload.CMD_HOLD + ":" + CommandStatus.DISPATCHED + ":true"), journal);
    }

    @Test
    public void mockModeIsAcceptedWithoutAirAppliesToSimulatorFirstAndIsJournaled() {
        TelemetryViewModel.DispatchResult r = dispatcher(false)
                .dispatch(hold(), 1002L, LMashPayload.CMD_RETURN, true, () -> events.add("mock"));

        assertTrue(r.accepted);
        assertFalse("в эфир ничего не ушло", r.sentOverAir);
        assertEquals(java.util.Arrays.asList("mock", "transmit", "store"), events);
        assertEquals(java.util.Arrays.asList("1002:" + LMashPayload.CMD_RETURN + ":" + CommandStatus.ACKNOWLEDGED + ":false"), journal);
    }

    @Test
    public void mockEffectMayBeNull() {
        assertTrue(dispatcher(false).dispatch(hold(), 1002L, LMashPayload.CMD_HOLD, true, null).accepted);
    }
}
