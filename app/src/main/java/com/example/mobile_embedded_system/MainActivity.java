package com.example.mobile_embedded_system;

import android.os.Bundle;
import android.view.View;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.navigation.NavController;
import androidx.navigation.fragment.NavHostFragment;
import androidx.navigation.ui.NavigationUI;

import com.example.mobile_embedded_system.ui.ThemeManager;
import com.google.android.material.bottomnavigation.BottomNavigationView;

import org.maplibre.android.MapLibre;

public class MainActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // Стиль темы ставится до super.onCreate: все макеты и фрагменты создаются уже в цветах
        // выбранной темы (ДЕНЬ / ПРИБОР / МАСКИРОВКА). Night-режим уже выставил UnitMonitorApp.
        ThemeManager.applyBeforeCreate(this);
        super.onCreate(savedInstanceState);
        MapLibre.getInstance(this);

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);

        setContentView(R.layout.activity_main);
        ThemeManager.applySystemBars(this);

        View rootView = findViewById(R.id.main_root);
        if (rootView != null) {
            ViewCompat.setOnApplyWindowInsetsListener(rootView, (v, insets) -> {
                int statusBarHeight = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top;
                int navBarHeight = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom;
                v.setPadding(0, statusBarHeight, 0, navBarHeight);
                return insets;
            });
        }

        NavHostFragment navHostFragment = (NavHostFragment) getSupportFragmentManager()
                .findFragmentById(R.id.nav_host_fragment);
        if (navHostFragment != null) {
            NavController navController = navHostFragment.getNavController();
            BottomNavigationView bottomNav = findViewById(R.id.bottom_navigation);
            if (bottomNav != null) {
                NavigationUI.setupWithNavController(bottomNav, navController);
            }
        }
    }
}
