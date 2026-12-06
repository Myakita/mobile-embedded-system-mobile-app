package com.example.mobile_embedded_system.transport;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.widget.*;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.eclipse.paho.client.mqttv3.*;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.json.JSONObject;

public class TemperatureBenchActivity extends Activity {
    private static final String ROOT = "bench/temperature/";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private MqttClient client;
    private TextView status;
    private TextView sample;
    private EditText seconds;
    private String pending;
    private long version = -1;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        ViewCompat.setOnApplyWindowInsetsListener(form, (view, windowInsets) -> {
            Insets insets = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom);
            return windowInsets;
        });
        setContentView(form);
        seconds = new EditText(this);
        seconds.setInputType(InputType.TYPE_CLASS_NUMBER);
        seconds.setHint("Период термометра, 5–300 с");
        form.addView(seconds);
        status = new TextView(this);
        form.addView(status);
        sample = new TextView(this);
        form.addView(sample);
        for (String op : new String[]{"status", "period", "RETURN"}) {
            Button button = new Button(this);
            button.setText(op.equals("period") ? "Применить период" : op.equals("status") ? "Прочитать состояние" : "RETURN");
            form.addView(button);
            button.setOnClickListener(v -> send(op));
        }
        send("status");
    }

    private void send(String op) {
        if (pending != null) return;
        String id = UUID.randomUUID().toString();
        JSONObject request = new JSONObject();
        try {
            request.put("op", op).put("from", "bench-app").put("to", "temperature").put("id", id);
            if (op.equals("period")) {
                if (version < 0) throw new IllegalArgumentException("Сначала прочитайте состояние");
                int sec = Integer.parseInt(seconds.getText().toString());
                if (sec < 5 || sec > 300) throw new IllegalArgumentException("Допустимый период 5–300 с");
                request.put("seconds", sec).put("version", version + 1);
            }
        } catch (Exception e) {
            status.setText(e.getMessage());
            return;
        }
        pending = id;
        status.setText("Ожидание ответа термометра");
        ui.postDelayed(() -> {
            if (id.equals(pending)) {
                version = -1;
                finishRequest(id, "Тайм-аут. Прочитайте состояние термометра.");
            }
        }, 12000);
        worker.execute(() -> {
            try {
                connect();
                client.publish(ROOT + "request", request.toString().getBytes(StandardCharsets.UTF_8), 1, false);
            } catch (Exception e) {
                closeFailedClient();
                ui.post(() -> {
                    if (!id.equals(pending)) return;
                    version = -1;
                    finishRequest(id, "Ошибка связи: " + e.getMessage());
                });
            }
        });
    }

    private void connect() throws Exception {
        if (client != null && client.isConnected()) return;
        if (client != null) client.close();
        StandBrokerConfig config = StandBrokerConfig.load(new File(getFilesDir(), StandBrokerConfig.DIR_NAME));
        File external = getExternalFilesDir(null);
        if (config == null && external != null) {
            config = StandBrokerConfig.load(new File(external, StandBrokerConfig.DIR_NAME));
        }
        if (config == null) throw new IllegalStateException("Отсутствует stand/broker.properties");
        File keyFile = new File(new File(getFilesDir(), StandBrokerConfig.DIR_NAME), "temperature.key");
        byte[] key = keyFile.isFile() ? Files.readAllBytes(keyFile.toPath()) : null;
        if (key != null && key.length != 32) {
            throw new IllegalArgumentException("Для стенда нужен ключ термометра из 32 байт");
        }
        client = new MqttClient(config.getBrokerUrl(), MqttClient.generateClientId(), new MemoryPersistence());
        MqttConnectOptions options = new MqttConnectOptions();
        options.setConnectionTimeout(4);
        config.getSecurity().applyTo(options);
        client.setTimeToWait(5000);
        client.connect(options);
        client.subscribe(ROOT + "reply", 1, this::receiveReply);
        if (key != null) {
            client.subscribe(TemperatureSampleCrypto.TOPIC, 0,
                    (topic, message) -> receiveSample(key, message));
        }
    }

    private void closeFailedClient() {
        MqttClient failed = client;
        client = null;
        if (failed == null) return;
        try {
            if (failed.isConnected()) failed.disconnectForcibly(0, 0, false);
        } catch (MqttException ignored) {
        } finally {
            try {
                failed.close(true);
            } catch (MqttException ignored) {
            }
        }
    }

    private void receiveSample(byte[] key, MqttMessage message) {
        try {
            byte[] plaintext = TemperatureSampleCrypto.decrypt(key, message.getPayload());
            double celsius = new JSONObject(new String(plaintext, StandardCharsets.UTF_8)).getDouble("celsius");
            if (!Double.isFinite(celsius)) throw new IllegalArgumentException("invalid temperature");
            ui.post(() -> sample.setText("Зашифрованный отсчёт: " + celsius + " °C"));
        } catch (Exception failure) {
            ui.post(() -> sample.setText("Зашифрованный отсчёт отклонён"));
        }
    }

    private void receiveReply(String topic, MqttMessage message) throws org.json.JSONException {
        JSONObject reply = new JSONObject(new String(message.getPayload(), StandardCharsets.UTF_8));
        ui.post(() -> {
            if (!reply.optString("id").equals(pending)) return;
            version = reply.optLong("version");
            seconds.setText(String.valueOf(reply.optInt("seconds")));
            finishRequest(pending, reply.optString("status") + " · версия " + version
                    + " · период " + reply.optInt("seconds") + " с · RETURN " + reply.optBoolean("returned"));
        });
    }

    private void finishRequest(String id, String text) {
        if (!id.equals(pending)) return;
        pending = null;
        status.setText(text);
    }

    @Override protected void onDestroy() {
        pending = null;
        ui.removeCallbacksAndMessages(null);
        worker.execute(() -> {
            try {
                if (client != null && client.isConnected()) client.disconnect();
                if (client != null) client.close();
            } catch (MqttException ignored) { }
        });
        worker.shutdown();
        super.onDestroy();
    }
}
