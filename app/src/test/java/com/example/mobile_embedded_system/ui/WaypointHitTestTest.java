package com.example.mobile_embedded_system.ui;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * Долгое нажатие рядом с существующим ориентиром, но вне его иконки, ставит новую цель
 * (сценарий R-07: цели нескольким бойцам). Радиус считается в пикселях экрана.
 */
public class WaypointHitTestTest {

    private static final float HALF = WaypointHitTest.ICON_PX / 2f;

    @Test
    public void radiusIsHalfOfTheIcon() {
        assertEquals(28f, WaypointHitTest.HIT_RADIUS_PX, 0f);
    }

    @Test
    public void tapOnTheIconCentreHits() {
        // Нижний центр иконки в (200, 400); видимый центр на HALF выше.
        assertEquals(0, WaypointHitTest.nearestHit(200f, 400f - HALF, new float[]{200f}, new float[]{400f}));
    }

    @Test
    public void tapInsideHalfIconHitsAndJustOutsideDoesNot() {
        float[] xs = {200f};
        float[] ys = {400f};
        assertEquals(0, WaypointHitTest.nearestHit(200f + 27f, 400f - HALF, xs, ys));
        assertEquals(-1, WaypointHitTest.nearestHit(200f + 29f, 400f - HALF, xs, ys));
    }

    @Test
    public void tapOneHundredPixelsAwayPlacesANewTarget() {
        // Раньше радиус накрывал около 77 px, а в метрах на zoom 14 порядка сотни метров.
        assertEquals(-1, WaypointHitTest.nearestHit(300f, 400f - HALF, new float[]{200f}, new float[]{400f}));
    }

    @Test
    public void iconIsAnchoredAtItsBottomSoTheCircleIsCentredHalfAnIconAboveTheAnchor() {
        // Точка привязки (низ иконки) на 28 px ниже видимого центра: ровно на границе круга; ниже уже мимо.
        assertEquals(0, WaypointHitTest.nearestHit(200f, 400f, new float[]{200f}, new float[]{400f}));
        assertEquals(-1, WaypointHitTest.nearestHit(200f, 400f + 1f, new float[]{200f}, new float[]{400f}));
    }

    @Test
    public void closestOfSeveralIsChosen() {
        float[] xs = {200f, 215f};
        float[] ys = {400f, 400f};
        assertEquals(1, WaypointHitTest.nearestHit(214f, 400f - HALF, xs, ys));
        assertEquals(0, WaypointHitTest.nearestHit(203f, 400f - HALF, xs, ys));
    }

    @Test
    public void noWaypointsMeansNoHit() {
        assertEquals(-1, WaypointHitTest.nearestHit(1f, 1f, new float[0], new float[0]));
    }
}
