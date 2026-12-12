package com.example.mobile_embedded_system.ui;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.VibrationEffect;
import android.os.Vibrator;

import com.example.mobile_embedded_system.R;
import com.example.mobile_embedded_system.domain.orders.IncomingOrder;

/**
 * Сигнал бойцу о принятом приказе: вибрация и уведомление. Текст уведомления общий, без содержания приказа и
 * координат: на заблокированном экране его не должно быть видно (VISIBILITY_SECRET). Без разрешения на
 * уведомления остаётся одна вибрация. Все сбои глушатся: приказ уже записан, сигнал вторичен.
 */
public final class OrderNotifier {

    static final String CHANNEL_ID = "mes_orders";
    static final int NOTIFICATION_ID = 4101;
    private static final long[] VIBRATION_PATTERN = {0L, 250L, 120L, 250L};

    private final Context context;

    public OrderNotifier(Context context) {
        Context app = context.getApplicationContext();
        this.context = app != null ? app : context;
    }

    public void notifyOrder(IncomingOrder order) {
        vibrate();
        postNotification(order);
    }

    private void vibrate() {
        try {
            Vibrator vibrator = context.getSystemService(Vibrator.class);
            if (vibrator != null && vibrator.hasVibrator()) {
                vibrator.vibrate(VibrationEffect.createWaveform(VIBRATION_PATTERN, -1));
            }
        } catch (RuntimeException ignored) {
            // сигнал вторичен
        }
    }

    private void postNotification(IncomingOrder order) {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        try {
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager == null) {
                return;
            }
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                    context.getString(R.string.orders_channel_name), NotificationManager.IMPORTANCE_HIGH);
            channel.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
            manager.createNotificationChannel(channel);
            Notification notification = new Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_tactical_marker)
                    .setContentTitle(context.getString(R.string.orders_notification_title))
                    .setContentText(context.getString(R.string.orders_notification_text))
                    .setVisibility(Notification.VISIBILITY_SECRET)
                    .setAutoCancel(true)
                    .setWhen(order.getReceivedAtMs())
                    .build();
            manager.notify(NOTIFICATION_ID, notification);
        } catch (RuntimeException ignored) {
            // сигнал вторичен
        }
    }

    /** Снимает уведомление о приказе (после «Принял»). */
    public void cancel() {
        try {
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.cancel(NOTIFICATION_ID);
            }
        } catch (RuntimeException ignored) {
            // нечего снимать
        }
    }
}
