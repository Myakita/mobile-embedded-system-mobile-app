package com.example.mobile_embedded_system.domain.orders;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.EnumSet;
import java.util.Set;

public class CommandStatusTest {

    private static Set<CommandStatus> allowedFrom(CommandStatus from) {
        Set<CommandStatus> result = EnumSet.noneOf(CommandStatus.class);
        for (CommandStatus to : CommandStatus.values()) {
            if (from.canTransitionTo(to)) {
                result.add(to);
            }
        }
        return result;
    }

    @Test
    public void transitionTableIsExactlyAsDocumented() {
        assertEquals(EnumSet.of(CommandStatus.DISPATCHED, CommandStatus.FAILED, CommandStatus.REJECTED),
                allowedFrom(CommandStatus.CREATED));
        assertEquals(EnumSet.of(CommandStatus.RECEIVED, CommandStatus.ACKNOWLEDGED, CommandStatus.FAILED,
                        CommandStatus.REJECTED),
                allowedFrom(CommandStatus.DISPATCHED));
        assertEquals(EnumSet.of(CommandStatus.ACKNOWLEDGED, CommandStatus.FAILED, CommandStatus.REJECTED),
                allowedFrom(CommandStatus.RECEIVED));
    }

    @Test
    public void terminalStatesAreNeverLeft() {
        for (CommandStatus terminal : new CommandStatus[]{
                CommandStatus.ACKNOWLEDGED, CommandStatus.FAILED, CommandStatus.REJECTED}) {
            assertTrue(terminal + " must be terminal", terminal.isTerminal());
            assertTrue(terminal + " must not move anywhere", allowedFrom(terminal).isEmpty());
        }
    }

    @Test
    public void nonTerminalStatesAreNotTerminal() {
        assertFalse(CommandStatus.CREATED.isTerminal());
        assertFalse(CommandStatus.DISPATCHED.isTerminal());
        assertFalse(CommandStatus.RECEIVED.isTerminal());
    }

    @Test
    public void cannotGoBackwards() {
        assertFalse(CommandStatus.DISPATCHED.canTransitionTo(CommandStatus.CREATED));
        assertFalse(CommandStatus.ACKNOWLEDGED.canTransitionTo(CommandStatus.DISPATCHED));
        assertFalse(CommandStatus.ACKNOWLEDGED.canTransitionTo(CommandStatus.RECEIVED));
    }

    @Test
    public void commanderAndFighterFlowsDoNotCross() {
        assertFalse(CommandStatus.CREATED.canTransitionTo(CommandStatus.RECEIVED));
        assertFalse(CommandStatus.RECEIVED.canTransitionTo(CommandStatus.DISPATCHED));
        assertFalse(CommandStatus.RECEIVED.canTransitionTo(CommandStatus.CREATED));
    }

    @Test
    public void dispatchedOrderBecomesReceivedOnDeliveryAckAndThenWaitsForTheHuman() {
        assertTrue(CommandStatus.DISPATCHED.canTransitionTo(CommandStatus.RECEIVED));
        assertTrue(CommandStatus.RECEIVED.canTransitionTo(CommandStatus.ACKNOWLEDGED));
        assertTrue(CommandStatus.RECEIVED.canTransitionTo(CommandStatus.REJECTED));
        assertTrue(CommandStatus.RECEIVED.canTransitionTo(CommandStatus.FAILED));
        assertFalse("RECEIVED не повторяется", CommandStatus.RECEIVED.canTransitionTo(CommandStatus.RECEIVED));
    }

    @Test
    public void commandIsNotAcknowledgedWithoutBeingDispatched() {
        assertFalse(CommandStatus.CREATED.canTransitionTo(CommandStatus.ACKNOWLEDGED));
    }

    @Test
    public void selfTransitionAndNullAreRejected() {
        for (CommandStatus status : CommandStatus.values()) {
            assertFalse(status + " -> itself", status.canTransitionTo(status));
            assertFalse(status + " -> null", status.canTransitionTo(null));
        }
    }
}
