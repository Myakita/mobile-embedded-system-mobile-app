package com.example.mobile_embedded_system.data;

import android.os.Handler;
import android.os.Looper;

import com.example.mobile_embedded_system.data.local.TelemetryEntity;

import java.util.List;

/**
 * Автономный генератор телеметрии с динамическим наведением группы на назначенные ориентиры
 * (ТЗ §4.2, §6.10). Тут только таймер на главном Looper; состояние и шаг имитации лежат в
 * {@link MockSquadSimulator}. Состав группы и сеть генератор спрашивает у {@link Host} на каждом
 * шаге, поэтому бойцы, добавленные в иерархию, начинают двигаться и принимать цели.
 */
public class MockTelemetryGenerator {

    /** Что генератору нужно от окружения (реализует TelemetryViewModel). */
    public interface Host {
        /** Активная сеть: ею помечаются сгенерированные строки. */
        String getActiveNetworkId();

        /**
         * Состав активной сети. null означает «состав ещё загружается»: шаг пропускается, чтобы
         * не писать в новую сеть чужих бойцов.
         */
        List<MockSquadSimulator.Member> getRoster();

        void onTelemetry(TelemetryEntity entity);
    }

    private static final long STEP_INTERVAL_MS = 1000L;

    private final Host host;
    private final MockSquadSimulator simulator = new MockSquadSimulator();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean isRunning = false;

    public MockTelemetryGenerator(Host host) {
        this.host = host;
    }

    private final Runnable stepRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isRunning) return;
            generateSquadStep();
            handler.postDelayed(this, STEP_INTERVAL_MS);
        }
    };

    public void start() {
        if (!isRunning) {
            isRunning = true;
            handler.post(stepRunnable);
        }
    }

    public void stop() {
        isRunning = false;
        handler.removeCallbacks(stepRunnable);
    }

    public boolean isRunning() {
        return isRunning;
    }

    /** Забывает позиции и цели: следующий старт начинает группу заново. */
    public void reset() {
        simulator.reset();
    }

    public void setUnitTarget(long userId, double targetLat, double targetLon) {
        simulator.setTarget(userId, targetLat, targetLon);
    }

    public void clearUnitTarget(long userId) {
        simulator.clearTarget(userId);
    }

    public void clearAllTargets() {
        simulator.clearAllTargets();
    }

    public void holdUnit(long userId) {
        simulator.hold(userId);
    }

    public void returnUnitToBase(long userId) {
        simulator.returnToBase(userId);
    }

    /** CHECK_IN: боец сразу отвечает внеочередным кадром. */
    public void checkInUnit(long userId) {
        List<MockSquadSimulator.Member> roster = host.getRoster();
        if (roster == null) return;
        TelemetryEntity frame = simulator.checkIn(userId, System.currentTimeMillis(), host.getActiveNetworkId(), roster);
        if (frame != null) {
            host.onTelemetry(frame);
        }
    }

    /** Один шаг вне таймера (юнит-тесты, ручной прогон). */
    void stepOnce() {
        generateSquadStep();
    }

    private void generateSquadStep() {
        List<MockSquadSimulator.Member> roster = host.getRoster();
        if (roster == null) return;
        List<TelemetryEntity> frames = simulator.step(System.currentTimeMillis(), host.getActiveNetworkId(), roster);
        for (TelemetryEntity frame : frames) {
            host.onTelemetry(frame);
        }
    }
}
