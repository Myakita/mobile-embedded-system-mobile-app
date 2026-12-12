package com.example.mobile_embedded_system.ui;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.TypedValue;

import androidx.annotation.AttrRes;
import androidx.annotation.StyleRes;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.example.mobile_embedded_system.R;

/**
 * Единственное место, где выбирается и применяется тема приложения (ДЕНЬ / ПРИБОР / МАСКИРОВКА).
 *
 * <p>Тема применяется в {@code MainActivity.onCreate} ДО {@code super.onCreate}, поэтому каждый
 * экран, макет и диалог создаётся уже в правильных цветах (раньше тема ставилась из MapFragment
 * после inflate, и перекрашивались только то, что красилось из Java).
 *
 * <p>Соответствие тема -> (стиль, night-режим) вынесено в чистые функции {@link #styleResFor(int)}
 * и {@link #nightModeFor(int)}, чтобы его можно было проверить юнит-тестом.
 */
public final class ThemeManager {

    public static final String PREFS_NAME = "unit_monitor_prefs";
    public static final String KEY_THEME = "selected_theme";

    public static final int THEME_INSTRUMENT = 0;
    public static final int THEME_DAY = 1;
    public static final int THEME_BLACKOUT = 2;

    /** Тема по умолчанию (ТЗ §6.4: ночной графитовый режим). */
    public static final int DEFAULT_THEME = THEME_INSTRUMENT;

    private ThemeManager() {
    }

    // --- Чистая часть (проверяется на JVM) -------------------------------------------------

    /** Приводит произвольное значение из prefs к допустимому id темы. */
    public static int normalize(int theme) {
        if (theme == THEME_DAY || theme == THEME_INSTRUMENT || theme == THEME_BLACKOUT) {
            return theme;
        }
        return DEFAULT_THEME;
    }

    /** Ресурс стиля активности для темы. Блэкаут — отдельный стиль, остальные делят базовый. */
    @StyleRes
    public static int styleResFor(int theme) {
        return normalize(theme) == THEME_BLACKOUT
                ? R.style.Theme_UnitMonitor_Blackout
                : R.style.Theme_UnitMonitor;
    }

    /**
     * Режим {@link AppCompatDelegate}: ДЕНЬ — светлый, ПРИБОР и МАСКИРОВКА — тёмный
     * (Material-виджеты, диалоги и системные поля берут тёмные варианты).
     */
    public static int nightModeFor(int theme) {
        return normalize(theme) == THEME_DAY
                ? AppCompatDelegate.MODE_NIGHT_NO
                : AppCompatDelegate.MODE_NIGHT_YES;
    }

    /** Нужны ли тёмные иконки статус-бара (только на светлой теме ДЕНЬ). */
    public static boolean isLightStatusBar(int theme) {
        return normalize(theme) == THEME_DAY;
    }

    /**
     * Нужно ли звать {@code Activity.recreate()} самим. Если night-режим меняется, AppCompat
     * пересоздаёт активность сам в {@code setDefaultNightMode}; второй recreate дал бы двойное
     * пересоздание и мигание.
     */
    public static boolean needsManualRecreate(int oldTheme, int newTheme) {
        return nightModeFor(oldTheme) == nightModeFor(newTheme);
    }

    /** Параметры тонирования растровых тайлов карты (RasterLayer) для темы. */
    public static final class RasterTint {
        public final float opacity;
        public final float brightnessMax;
        public final float saturation;
        public final float contrast;

        RasterTint(float opacity, float brightnessMax, float saturation, float contrast) {
            this.opacity = opacity;
            this.brightnessMax = brightnessMax;
            this.saturation = saturation;
            this.contrast = contrast;
        }

        /** Условная яркость тайлов: чем меньше, тем темнее карта. */
        public float effectiveBrightness() {
            return opacity * brightnessMax;
        }
    }

    /**
     * Тайлы лежат поверх фонового слоя темы; пониженная непрозрачность даёт просвечивание
     * цвета фона (амбра в МАСКИРОВКЕ), яркость и насыщенность гасят светлую подложку.
     */
    public static RasterTint rasterTintFor(int theme) {
        switch (normalize(theme)) {
            case THEME_DAY:
                return new RasterTint(1.0f, 1.0f, 0.0f, 0.0f);
            case THEME_BLACKOUT:
                return new RasterTint(0.4f, 0.35f, -1.0f, 0.1f);
            case THEME_INSTRUMENT:
            default:
                return new RasterTint(0.75f, 0.55f, -0.3f, 0.0f);
        }
    }

    // --- Android-часть ---------------------------------------------------------------------

    /** Текущая сохранённая тема. */
    public static int current(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return normalize(prefs.getInt(KEY_THEME, DEFAULT_THEME));
    }

    /**
     * Вызывать в {@code Activity.onCreate} ДО {@code super.onCreate}: ставит стиль темы. Night-режим
     * основной путь выставляет {@code UnitMonitorApp.onCreate} (до привязки любой активности);
     * проверка здесь нужна как запасной путь и в обычном запуске ничего не меняет.
     */
    public static void applyBeforeCreate(Activity activity) {
        int theme = current(activity);
        activity.setTheme(styleResFor(theme));
        int night = nightModeFor(theme);
        if (AppCompatDelegate.getDefaultNightMode() != night) {
            AppCompatDelegate.setDefaultNightMode(night);
        }
    }

    /** Вызывать после {@code setContentView}: иконки статус-бара под тему. */
    public static void applySystemBars(Activity activity) {
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(
                activity.getWindow(), activity.getWindow().getDecorView());
        controller.setAppearanceLightStatusBars(isLightStatusBar(current(activity)));
    }

    /** Сохраняет тему и пересоздаёт активность ровно один раз. */
    public static void select(Activity activity, int theme) {
        int newTheme = normalize(theme);
        int oldTheme = current(activity);
        if (oldTheme == newTheme) {
            return;
        }
        activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_THEME, newTheme)
                .apply();
        boolean manualRecreate = needsManualRecreate(oldTheme, newTheme);
        // Смена night-режима пересоздаёт активность сама (AppCompat).
        AppCompatDelegate.setDefaultNightMode(nightModeFor(newTheme));
        if (manualRecreate) {
            activity.recreate();
        }
    }

    /** Цвет атрибута текущей темы контекста (?attr/appInk и т.п.). */
    public static int color(Context context, @AttrRes int attr) {
        TypedValue typedValue = new TypedValue();
        if (context.getTheme().resolveAttribute(attr, typedValue, true)) {
            return typedValue.data;
        }
        return 0xFF000000;
    }
}
