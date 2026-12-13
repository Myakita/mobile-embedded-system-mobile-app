package com.example.mobile_embedded_system.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.domain.PositionStatusEvaluator.PositionState;
import com.example.mobile_embedded_system.domain.TacticalStatusEvaluator.Status;

import org.junit.Test;

import java.util.regex.Pattern;

public class UiTextTest {

    private static final Pattern LATIN = Pattern.compile("[A-Za-z]");

    @Test
    public void staleAndUnknownAreRussianInAgeLine() {
        assertEquals("120/80  |  (45 с) УСТАРЕЛО", UiText.formatAgeAndPressure("120/80", PositionState.STALE, 45));
        assertEquals("120/80  |  НЕДОСТУПНО", UiText.formatAgeAndPressure("120/80", PositionState.UNKNOWN, 0));
        assertEquals("120/80  |  3 с назад", UiText.formatAgeAndPressure("120/80", PositionState.CURRENT, 3));
        assertEquals("-- / --  |  НЕДОСТУПНО", UiText.NO_DATA_AGE_TEXT);
    }

    @Test
    public void ageLineNeverShowsEnglishStatusWords() {
        for (PositionState state : PositionState.values()) {
            String text = UiText.formatAgeAndPressure("--/--", state, 10);
            assertFalse(text, text.contains("STALE"));
            assertFalse(text, text.contains("UNKNOWN"));
        }
    }

    @Test
    public void userRowTextsUseRussianUnits() {
        assertEquals("ИД: 1001  |  СЕРИЙНЫЙ №: 99881100", UiText.formatUserSubInfo(1001, 99881100L));
        assertEquals("72 уд/мин  •  36.60 °C", UiText.formatVitals(72, 36.6));
        // пакет несёт температуру в сотых (3672 = 36.72 °C), экран не округляет до десятых (Р-06, AC-04.1)
        assertEquals("84 уд/мин  •  36.72 °C", UiText.formatVitals(84, 3672 / 100.0));
        assertEquals("88 уд/мин", UiText.formatPulse(88));
        assertFalse(UiText.formatVitals(72, 36.6).contains("BPM"));
    }

    @Test
    public void hierarchySummaryUsesRussianStatusNotEnumName() {
        assertEquals("3/5 • КРИТИЧНО", UiText.formatNodeSummary(3, 5, Status.CRITICAL));
        assertEquals("2/2 • НОРМА", UiText.formatNodeSummary(2, 2, Status.OK));
        assertEquals("1/4 • ВНИМАНИЕ", UiText.formatNodeSummary(1, 4, Status.WARNING));
    }

    @Test
    public void connectionStateMapsRawTransportValues() {
        assertEquals("ПРЯМОЕ WI-FI", UiText.connectionStateLabel("DIRECT_WIFI"));
        assertEquals("ПОДКЛЮЧЕНО", UiText.connectionStateLabel("CONNECTED"));
        assertEquals("ОТКЛЮЧЕНО", UiText.connectionStateLabel("DISCONNECTED"));
        assertEquals("ПОДКЛЮЧЕНИЕ...", UiText.connectionStateLabel("CONNECTING"));
        assertEquals("ОТКЛЮЧЕНО", UiText.connectionStateLabel(null));
        assertEquals("ОТКЛЮЧЕНО", UiText.connectionStateLabel(""));
        // Уже русские значения транспорта проходят без изменений.
        assertEquals("ПОДКЛЮЧЕНО", UiText.connectionStateLabel("ПОДКЛЮЧЕНО"));
    }

    @Test
    public void commandLabelsAreRussian() {
        for (String cmd : new String[]{"CHECK_IN", "HOLD", "RETURN", "ASSIGN_TARGET"}) {
            String label = UiText.commandLabel(cmd);
            assertFalse(cmd, LATIN.matcher(label).find());
            assertTrue(cmd, !label.isEmpty());
        }
        assertEquals("УДЕРЖАНИЕ ПОЗИЦИИ", UiText.commandLabel("HOLD"));
    }
}
