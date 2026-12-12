package com.example.mobile_embedded_system.ui;

import android.content.Context;
import android.widget.Toast;

import com.example.mobile_embedded_system.R;
import com.example.mobile_embedded_system.security.AppLock;
import com.example.mobile_embedded_system.security.AppLockController;

/**
 * Ворота перед отправкой приказа: владельца устройства спрашивают заново, если последняя аутентификация
 * была давно ({@code AppLockPolicy.FRESH_AUTH_WINDOW_MS}). Без этого приказ уходил бы с разблокированного,
 * но оставленного без присмотра телефона. Приказ отправляется только из {@code onAllowed}.
 */
final class OrderAuth {

    private OrderAuth() {
    }

    /** Без {@code onRefused}: при отказе только сообщение. */
    static void confirm(Context context, Runnable onAllowed) {
        confirm(context, onAllowed, null);
    }

    /**
     * @param onAllowed вызывается на главном потоке, если владелец подтверждён (или окно свежести действует)
     * @param onRefused вызывается на главном потоке при отказе или невозможности подтвердить; может быть null
     */
    static void confirm(Context context, Runnable onAllowed, Runnable onRefused) {
        final Context app = context.getApplicationContext();
        AppLock.controller(app).requireFreshAuth(new AppLockController.Listener() {
            @Override
            public void onUnlocked() {
                onAllowed.run();
            }

            @Override
            public void onDenied(boolean canceled) {
                refuse(R.string.order_auth_denied);
            }

            @Override
            public void onBlocked() {
                refuse(R.string.order_auth_blocked);
            }

            private void refuse(int messageRes) {
                Toast.makeText(app, messageRes, Toast.LENGTH_LONG).show();
                if (onRefused != null) {
                    onRefused.run();
                }
            }
        });
    }
}
