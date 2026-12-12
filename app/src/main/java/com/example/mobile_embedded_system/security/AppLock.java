package com.example.mobile_embedded_system.security;

import android.content.Context;
import android.os.SystemClock;

/**
 * Единый на процесс замок приложения: состояние «открыто/закрыто» переживает пересоздание Activity
 * (поворот, смена темы), поэтому живёт вне неё. Активность подставляет себя в
 * {@link BiometricAuthenticator#attach}.
 */
public final class AppLock {

    private static AppLockController controller;
    private static BiometricAuthenticator authenticator;

    private AppLock() {
    }

    public static synchronized BiometricAuthenticator authenticator(Context context) {
        if (authenticator == null) {
            authenticator = new BiometricAuthenticator(context);
        }
        return authenticator;
    }

    public static synchronized AppLockController controller(Context context) {
        if (controller == null) {
            controller = new AppLockController(authenticator(context), SystemClock::elapsedRealtime,
                    BuildLockPolicy.bypassWhenNoScreenLock());
        }
        return controller;
    }
}
