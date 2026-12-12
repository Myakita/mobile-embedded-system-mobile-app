package com.example.mobile_embedded_system.domain;

import com.example.mobile_embedded_system.data.local.TelemetryEntity;

import java.util.ArrayList;
import java.util.List;

/**
 * Правила, по которым карта решает, что ещё показывать: окно трека и порог исчезновения
 * молчащего бойца. Чистая логика без Android, чтобы её можно было проверить юнит-тестами.
 */
public final class TacticalViewPolicy {

    /** Скользящее окно трека, секунды. */
    public static final long TRACK_WINDOW_SEC = 30L * 60L;

    /** Предел точек одного трека (полилиния на карте не должна расти бесконечно). */
    public static final int MAX_TRACK_POINTS = 600;

    /**
     * Боец, от которого нет кадров дольше этого срока, пропадает с карты, из squadLatestData
     * и из центроида. До него он показывается серым «УСТАРЕЛО» (PositionStatusEvaluator).
     */
    public static final long STALE_REMOVAL_SEC = 5L * 60L;

    private TacticalViewPolicy() {
    }

    /**
     * Время кадра для решений «показывать ли»: момент получения приложением (устойчиво к уходу часов
     * самого устройства), а если его нет, то timestamp устройства.
     */
    static long eventTimeMs(TelemetryEntity entity) {
        return entity.receivedAtMs > 0L ? entity.receivedAtMs : entity.timestamp * 1000L;
    }

    /**
     * Кадр настолько стар, что бойца пора убрать с карты. Кадр из будущего устаревшим не считается.
     */
    public static boolean isExpired(TelemetryEntity entity, long nowMs) {
        return entity != null && nowMs - eventTimeMs(entity) > STALE_REMOVAL_SEC * 1000L;
    }

    /**
     * Скользящее окно трека: оставляет точки не старше {@link #TRACK_WINDOW_SEC} относительно nowMs,
     * без нулевых координат, не более {@link #MAX_TRACK_POINTS} последних. История ожидается
     * отсортированной по времени по возрастанию (как её отдаёт DAO).
     */
    public static List<TelemetryEntity> trimTrack(List<TelemetryEntity> history, long nowMs) {
        List<TelemetryEntity> result = new ArrayList<>();
        if (history == null) {
            return result;
        }
        long from = nowMs - TRACK_WINDOW_SEC * 1000L;
        for (TelemetryEntity item : history) {
            if (item == null || eventTimeMs(item) < from) {
                continue;
            }
            if (Math.abs(item.latitude) < 0.0001 && Math.abs(item.longitude) < 0.0001) {
                continue;
            }
            result.add(item);
        }
        int excess = result.size() - MAX_TRACK_POINTS;
        if (excess > 0) {
            return new ArrayList<>(result.subList(excess, result.size()));
        }
        return result;
    }
}
