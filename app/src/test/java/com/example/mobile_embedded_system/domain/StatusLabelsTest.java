package com.example.mobile_embedded_system.domain;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;

import com.example.mobile_embedded_system.domain.PositionStatusEvaluator.PositionState;
import com.example.mobile_embedded_system.domain.TacticalStatusEvaluator.Status;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/** Подписи статусов для UI: русские, уникальные, не совпадают со служебным name(). */
public class StatusLabelsTest {

    private static final Pattern LATIN = Pattern.compile("[A-Za-z]");

    @Test
    public void tacticalStatusLabels() {
        assertEquals("НОРМА", Status.OK.getLabel());
        assertEquals("ВНИМАНИЕ", Status.WARNING.getLabel());
        assertEquals("КРИТИЧНО", Status.CRITICAL.getLabel());
    }

    @Test
    public void allLabelsAreRussianAndDistinct() {
        Set<String> seen = new HashSet<>();
        for (Status s : Status.values()) {
            assertFalse(s.name(), LATIN.matcher(s.getLabel()).find());
            assertNotEquals(s.name(), s.getLabel());
            seen.add(s.getLabel());
        }
        for (PositionState s : PositionState.values()) {
            assertFalse(s.name(), LATIN.matcher(s.getLabel()).find());
            assertNotEquals(s.name(), s.getLabel());
            seen.add(s.getLabel());
        }
        assertEquals(Status.values().length + PositionState.values().length, seen.size());
    }

    @Test
    public void positionStateLabels() {
        assertEquals("УСТАРЕЛО", PositionState.STALE.getLabel());
        assertEquals("НЕДОСТУПНО", PositionState.UNKNOWN.getLabel());
    }
}
