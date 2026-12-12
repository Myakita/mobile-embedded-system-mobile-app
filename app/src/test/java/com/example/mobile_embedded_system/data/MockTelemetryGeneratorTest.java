package com.example.mobile_embedded_system.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.data.local.TelemetryEntity;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Обвязка генератора: состав и сеть берутся у Host на каждом шаге, пока состав грузится, ничего не пишется.
 * Таймер (Handler) в JVM-тестах не тикает (isReturnDefaultValues), поэтому шаг вызывается вручную.
 */
public class MockTelemetryGeneratorTest {

    private static class FakeHost implements MockTelemetryGenerator.Host {
        String network = "mesh-a";
        List<MockSquadSimulator.Member> roster = null;
        final List<TelemetryEntity> received = new ArrayList<>();

        @Override
        public String getActiveNetworkId() {
            return network;
        }

        @Override
        public List<MockSquadSimulator.Member> getRoster() {
            return roster;
        }

        @Override
        public void onTelemetry(TelemetryEntity entity) {
            received.add(entity);
        }
    }

    @Test
    public void nothingIsWrittenWhileRosterIsLoading() {
        FakeHost host = new FakeHost();
        MockTelemetryGenerator generator = new MockTelemetryGenerator(host);

        generator.stepOnce();

        assertTrue("null-состав означает «грузится»: чужих бойцов в новую сеть не пишем", host.received.isEmpty());
    }

    @Test
    public void framesGoToHostStampedWithActiveNetwork() {
        FakeHost host = new FakeHost();
        host.network = "mesh-b";
        host.roster = Collections.singletonList(new MockSquadSimulator.Member(7001L, 123L));
        MockTelemetryGenerator generator = new MockTelemetryGenerator(host);

        generator.stepOnce();

        assertEquals(1, host.received.size());
        assertEquals("mesh-b", host.received.get(0).networkId);
        assertEquals(7001L, host.received.get(0).userId);
        assertEquals(123L, host.received.get(0).deviceSerial);
    }

    @Test
    public void networkSwitchChangesStampOnNextStep() {
        FakeHost host = new FakeHost();
        host.roster = Collections.singletonList(new MockSquadSimulator.Member(7001L, 123L));
        MockTelemetryGenerator generator = new MockTelemetryGenerator(host);

        generator.stepOnce();
        host.network = "mesh-b";
        generator.stepOnce();

        assertEquals("mesh-a", host.received.get(0).networkId);
        assertEquals("mesh-b", host.received.get(1).networkId);
    }

    @Test
    public void targetSetThroughGeneratorMovesFighterOfThatRoster() {
        FakeHost host = new FakeHost();
        host.roster = Collections.singletonList(new MockSquadSimulator.Member(7001L, 123L));
        MockTelemetryGenerator generator = new MockTelemetryGenerator(host);
        generator.stepOnce();
        TelemetryEntity first = host.received.get(0);

        generator.holdUnit(7001L);
        generator.stepOnce();
        generator.stepOnce();
        assertEquals("HOLD останавливает бойца", host.received.get(1).latitude, host.received.get(2).latitude, 0.0);

        generator.setUnitTarget(7001L, first.latitude + 0.01, first.longitude);
        generator.stepOnce();
        assertTrue("цель сдвигает бойца", host.received.get(3).latitude > host.received.get(2).latitude);
    }

    @Test
    public void checkInProducesExtraFrameImmediately() {
        FakeHost host = new FakeHost();
        host.roster = Collections.singletonList(new MockSquadSimulator.Member(7001L, 123L));
        MockTelemetryGenerator generator = new MockTelemetryGenerator(host);
        generator.stepOnce();

        generator.checkInUnit(7001L);

        assertEquals(2, host.received.size());
        assertEquals(host.received.get(0).latitude, host.received.get(1).latitude, 0.0);
    }

    @Test
    public void notRunningUntilStartedAndStopIsIdempotent() {
        MockTelemetryGenerator generator = new MockTelemetryGenerator(new FakeHost());
        assertFalse(generator.isRunning());
        generator.start();
        generator.start();
        assertTrue(generator.isRunning());
        generator.stop();
        generator.stop();
        assertFalse(generator.isRunning());
    }
}
