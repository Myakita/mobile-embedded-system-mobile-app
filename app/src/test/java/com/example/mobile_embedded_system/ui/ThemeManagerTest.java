package com.example.mobile_embedded_system.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import androidx.appcompat.app.AppCompatDelegate;

import com.example.mobile_embedded_system.R;

import org.junit.Test;

/**
 * Соответствие «тема -> стиль / night-режим / тонирование карты» и защита от двойного recreate.
 */
public class ThemeManagerTest {

    private static final int[] ALL = {
            ThemeManager.THEME_DAY, ThemeManager.THEME_INSTRUMENT, ThemeManager.THEME_BLACKOUT};

    @Test
    public void unknownValueFallsBackToInstrument() {
        assertEquals(ThemeManager.THEME_INSTRUMENT, ThemeManager.normalize(-1));
        assertEquals(ThemeManager.THEME_INSTRUMENT, ThemeManager.normalize(99));
        for (int theme : ALL) {
            assertEquals(theme, ThemeManager.normalize(theme));
        }
    }

    @Test
    public void blackoutUsesItsOwnStyleOthersShareBase() {
        assertEquals(R.style.Theme_UnitMonitor_Blackout, ThemeManager.styleResFor(ThemeManager.THEME_BLACKOUT));
        assertEquals(R.style.Theme_UnitMonitor, ThemeManager.styleResFor(ThemeManager.THEME_DAY));
        assertEquals(R.style.Theme_UnitMonitor, ThemeManager.styleResFor(ThemeManager.THEME_INSTRUMENT));
        assertNotEquals(ThemeManager.styleResFor(ThemeManager.THEME_DAY),
                ThemeManager.styleResFor(ThemeManager.THEME_BLACKOUT));
    }

    @Test
    public void onlyDayIsLightBlackoutIsForcedNight() {
        assertEquals(AppCompatDelegate.MODE_NIGHT_NO, ThemeManager.nightModeFor(ThemeManager.THEME_DAY));
        assertEquals(AppCompatDelegate.MODE_NIGHT_YES, ThemeManager.nightModeFor(ThemeManager.THEME_INSTRUMENT));
        assertEquals(AppCompatDelegate.MODE_NIGHT_YES, ThemeManager.nightModeFor(ThemeManager.THEME_BLACKOUT));
        assertTrue(ThemeManager.isLightStatusBar(ThemeManager.THEME_DAY));
        assertFalse(ThemeManager.isLightStatusBar(ThemeManager.THEME_INSTRUMENT));
        assertFalse(ThemeManager.isLightStatusBar(ThemeManager.THEME_BLACKOUT));
    }

    @Test
    public void manualRecreateOnlyWhenNightModeStaysTheSame() {
        // Смена night-режима пересоздаёт активность сама (AppCompat): второй recreate не нужен.
        assertFalse(ThemeManager.needsManualRecreate(ThemeManager.THEME_DAY, ThemeManager.THEME_INSTRUMENT));
        assertFalse(ThemeManager.needsManualRecreate(ThemeManager.THEME_DAY, ThemeManager.THEME_BLACKOUT));
        assertFalse(ThemeManager.needsManualRecreate(ThemeManager.THEME_BLACKOUT, ThemeManager.THEME_DAY));
        // ПРИБОР <-> МАСКИРОВКА: night-режим один и тот же, AppCompat ничего не пересоздаст.
        assertTrue(ThemeManager.needsManualRecreate(ThemeManager.THEME_INSTRUMENT, ThemeManager.THEME_BLACKOUT));
        assertTrue(ThemeManager.needsManualRecreate(ThemeManager.THEME_BLACKOUT, ThemeManager.THEME_INSTRUMENT));
    }

    @Test
    public void rasterTilesGetDarkerFromDayToBlackout() {
        float day = ThemeManager.rasterTintFor(ThemeManager.THEME_DAY).effectiveBrightness();
        float instrument = ThemeManager.rasterTintFor(ThemeManager.THEME_INSTRUMENT).effectiveBrightness();
        float blackout = ThemeManager.rasterTintFor(ThemeManager.THEME_BLACKOUT).effectiveBrightness();
        assertEquals(1.0f, day, 0f);
        assertTrue(instrument < day);
        assertTrue(blackout < instrument);
        // Блэкаут: серые тайлы без цвета, чтобы амбровый фон не перебивался картой.
        assertEquals(-1.0f, ThemeManager.rasterTintFor(ThemeManager.THEME_BLACKOUT).saturation, 0f);
    }

    @Test
    public void rasterTintStaysInMapLibreRanges() {
        for (int theme : ALL) {
            ThemeManager.RasterTint t = ThemeManager.rasterTintFor(theme);
            assertTrue(t.opacity >= 0f && t.opacity <= 1f);
            assertTrue(t.brightnessMax >= 0f && t.brightnessMax <= 1f);
            assertTrue(t.saturation >= -1f && t.saturation <= 1f);
            assertTrue(t.contrast >= -1f && t.contrast <= 1f);
        }
    }
}
