package com.example.mobile_embedded_system;

import android.app.Application;

import androidx.appcompat.app.AppCompatDelegate;

import com.example.mobile_embedded_system.ui.ThemeManager;

/**
 * Выставляет night-режим по сохранённой теме до создания любой активности. Если делать это в
 * {@code MainActivity.onCreate}, AppCompatDelegate к этому моменту уже привязан к активности
 * с режимом FOLLOW_SYSTEM, и при расхождении с темой (ПРИБОР на светлой системе, ДЕНЬ на тёмной)
 * сам пересоздаёт активность: мигание и двойной onCreate на каждом холодном старте.
 */
public class UnitMonitorApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        AppCompatDelegate.setDefaultNightMode(ThemeManager.nightModeFor(ThemeManager.current(this)));
    }
}
