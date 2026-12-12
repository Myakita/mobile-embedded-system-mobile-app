package com.example.mobile_embedded_system.ui;

import androidx.fragment.app.Fragment;

import com.example.mobile_embedded_system.R;

/**
 * Пустой стартовый экран: пока идут прогрев хранилища, разблокировка и подключение, ни один экран с
 * ViewModel не создаётся. Вход в приложение решает {@code MainActivity}.
 */
public class GateFragment extends Fragment {
    public GateFragment() {
        super(R.layout.fragment_gate);
    }
}
