package com.example.mobile_embedded_system.domain;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.data.local.TelemetryEntity;

import org.junit.Test;

/**
 * Сброс состояния тревог при смене сети и при исчезновении бойца с карты.
 */
public class SquadAlertManagerResetTest {

    private static TelemetryEntity critical(long userId) {
        TelemetryEntity e = new TelemetryEntity();
        e.userId = userId;
        e.pulseBpm = 150;
        e.temperatureCelsius = 36.6;
        return e;
    }

    @Test
    public void clearingTheCriticalFighterReleasesTheBanner() {
        SquadAlertManager manager = new SquadAlertManager();
        assertNotNull(manager.processTelemetry(critical(1002L)));
        assertTrue(manager.hasActiveCriticalAlert());

        manager.clearUnit(1002L);

        assertFalse(manager.hasActiveCriticalAlert());
    }

    @Test
    public void clearingAnotherFighterKeepsTheAlert() {
        SquadAlertManager manager = new SquadAlertManager();
        manager.processTelemetry(critical(1002L));
        manager.clearUnit(1003L);
        assertTrue(manager.hasActiveCriticalAlert());
    }

    @Test
    public void resetForgetsEveryFighterSoNewNetworkStartsClean() {
        SquadAlertManager manager = new SquadAlertManager();
        manager.processTelemetry(critical(1002L));
        manager.processTelemetry(critical(1003L));

        manager.reset();

        assertFalse(manager.hasActiveCriticalAlert());
        // после сброса та же критика снова считается новой тревогой (вибрация, баннер)
        assertTrue(manager.processTelemetry(critical(1002L)).isNewAlert);
    }
}
