package com.example.mobile_embedded_system.domain.orders;

import static org.junit.Assert.assertEquals;

import com.example.mobile_embedded_system.data.model.LMashPayload;
import com.example.mobile_embedded_system.domain.orders.RemoteWipe.Outcome;
import com.example.mobile_embedded_system.enroll.WipeTokens;
import com.example.mobile_embedded_system.transport.MqttTransportManager.IncomingCommand;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** Боец исполняет WIPE только при верном токене; ACK уходит раньше стирания. */
public class RemoteWipeTest {

    private static final long TOKEN = 0x9904C5915E89A42FL;
    private static final long COMMANDER = 1001L;

    private final List<String> events = new ArrayList<>();

    private WipeTokens tokens(long stored) {
        return new WipeTokens() {
            @Override
            public boolean verify(long presented) {
                events.add("verify");
                return stored != 0L && presented == stored;
            }

            @Override
            public long tokenFor(long serial) {
                return 0L;
            }
        };
    }

    private RemoteWipe wipe(WipeTokens tokens, boolean ackDelivered) {
        return new RemoteWipe(tokens, (commander, acked, result) -> {
            events.add("ack:" + commander + ":" + acked + ":" + result);
            return ackDelivered;
        }, () -> events.add("wipe"));
    }

    private static IncomingCommand wipeCommand(long token, long sequence) {
        LMashPayload payload = LMashPayload.createWipe(sequence, 1_700_000_000L, COMMANDER, COMMANDER, 0x19AA0221L, token);
        return new IncomingCommand("mesh-a", COMMANDER, COMMANDER, 0x19AA0221L, LMashPayload.CMD_WIPE,
                payload.getLatitudeE7(), payload.getLongitudeE7(), sequence, 1_700_000_000L);
    }

    @Before
    public void setUp() {
        events.clear();
    }

    @Test
    public void matchingTokenSendsAcceptedAckAndThenWipes() {
        Outcome outcome = wipe(tokens(TOKEN), true).handle(wipeCommand(TOKEN, 104));

        assertEquals(Outcome.WIPED, outcome);
        assertEquals("ACK раньше стирания", "[verify, ack:1001:104:0, wipe]", events.toString());
    }

    @Test
    public void wrongTokenSendsRejectedAckAndWipesNothing() {
        Outcome outcome = wipe(tokens(TOKEN), true).handle(wipeCommand(TOKEN + 1, 105));

        assertEquals(Outcome.REFUSED, outcome);
        assertEquals("[verify, ack:1001:105:1]", events.toString());
    }

    @Test
    public void deviceWithoutAStoredTokenRefusesEvenTheZeroToken() {
        Outcome outcome = wipe(tokens(0L), true).handle(wipeCommand(0L, 106));

        assertEquals(Outcome.REFUSED, outcome);
        assertEquals("[verify, ack:1001:106:1]", events.toString());
    }

    @Test
    public void tokenIsReassembledFromBothHalvesOfTheTargetFields() {
        long onlyLow = 0x00000000_5E89A42FL;
        long onlyHigh = 0x9904C591_00000000L;

        assertEquals(Outcome.REFUSED, wipe(tokens(TOKEN), true).handle(wipeCommand(onlyLow, 1)));
        assertEquals(Outcome.REFUSED, wipe(tokens(TOKEN), true).handle(wipeCommand(onlyHigh, 2)));
        assertEquals(Outcome.WIPED, wipe(tokens(TOKEN), true).handle(wipeCommand(TOKEN, 3)));
    }

    @Test
    public void wipeStillHappensWhenTheAckCannotBeSent() {
        Outcome outcome = wipe(tokens(TOKEN), false).handle(wipeCommand(TOKEN, 107));

        assertEquals("команда подлинная, токен верный: стираем и без связи", Outcome.WIPED, outcome);
        assertEquals("[verify, ack:1001:107:0, wipe]", events.toString());
    }
}
