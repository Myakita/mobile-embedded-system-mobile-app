package com.example.mobile_embedded_system.ui;

import static org.junit.Assert.assertEquals;

import com.example.mobile_embedded_system.ui.LinkModePolicy.TapAction;
import com.example.mobile_embedded_system.ui.TelemetryViewModel.ConnectionState;
import com.example.mobile_embedded_system.ui.TelemetryViewModel.LinkMode;

import org.junit.Test;

public class LinkModePolicyTest {

    @Test
    public void simulatorTapStartsMqtt() {
        assertEquals(TapAction.START_MQTT, LinkModePolicy.onBadgeTap(LinkMode.MOCK, ConnectionState.MOCK_MODE));
    }

    @Test
    public void failedMqttIsRetriedInsteadOfFallingBackToSimulator() {
        assertEquals(TapAction.START_MQTT, LinkModePolicy.onBadgeTap(LinkMode.MQTT, ConnectionState.DISCONNECTED));
    }

    @Test
    public void connectedOrConnectingMqttGoesBackToSimulator() {
        assertEquals(TapAction.START_MOCK, LinkModePolicy.onBadgeTap(LinkMode.MQTT, ConnectionState.CONNECTED));
        assertEquals(TapAction.START_MOCK, LinkModePolicy.onBadgeTap(LinkMode.MQTT, ConnectionState.CONNECTING));
    }

    @Test
    public void directWifiGoesBackToSimulatorInEveryState() {
        for (ConnectionState state : ConnectionState.values()) {
            assertEquals(state.name(), TapAction.START_MOCK, LinkModePolicy.onBadgeTap(LinkMode.DIRECT, state));
        }
    }

    @Test
    public void unknownModeIsTreatedAsSimulator() {
        assertEquals(TapAction.START_MQTT, LinkModePolicy.onBadgeTap(null, null));
    }

    @Test
    public void firstShowOfTheMapPicksStandMqttOrTheSimulator() {
        assertEquals(TapAction.START_MQTT, LinkModePolicy.initialLink(true));
        assertEquals(TapAction.START_MOCK, LinkModePolicy.initialLink(false));
    }
}
