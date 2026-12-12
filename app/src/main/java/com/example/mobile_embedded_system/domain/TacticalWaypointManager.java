package com.example.mobile_embedded_system.domain;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Доменный менеджер тактических ориентиров и персонального целеуказания (ТЗ §4.2, §6.10, §6.13).
 */
public class TacticalWaypointManager {

    public static class NavInfo {
        public final double distanceMeters;
        public final double bearingDegrees;

        public NavInfo(double distanceMeters, double bearingDegrees) {
            this.distanceMeters = distanceMeters;
            this.bearingDegrees = bearingDegrees;
        }
    }

    private final List<Waypoint> waypoints = new ArrayList<>();
    private final Map<Long, Long> unitTargetAssignments = new HashMap<>(); // userId -> waypointId
    private long nextId = 1L;

    /**
     * Создание новой точки с автонумерацией "ОБУ-1", "ОБУ-2" и т.д.
     */
    public synchronized Waypoint addWaypoint(double latitude, double longitude) {
        String callsign = "ОБУ-" + nextId;
        Waypoint wp = new Waypoint(nextId, callsign, latitude, longitude, System.currentTimeMillis());
        nextId++;
        waypoints.add(wp);
        return wp;
    }

    /**
     * Персональное назначение боевой задачи бойцу. Прежняя цель бойца снимается, а её точка
     * удаляется, если больше ни за кем не закреплена (иначе метки копились бы на карте).
     *
     * @return удалённая прежняя точка бойца либо null, если бойцу ничего не было назначено
     */
    public synchronized Waypoint assignTargetToUnit(long userId, long waypointId) {
        Long previousId = unitTargetAssignments.put(userId, waypointId);
        if (previousId == null || previousId == waypointId) {
            return null;
        }
        if (unitTargetAssignments.containsValue(previousId)) {
            return null;
        }
        Waypoint previous = findById(previousId);
        if (previous != null) {
            waypoints.remove(previous);
        }
        return previous;
    }

    private Waypoint findById(long id) {
        for (Waypoint wp : waypoints) {
            if (wp.getId() == id) {
                return wp;
            }
        }
        return null;
    }

    /**
     * Получение назначенной цели конкретного бойца.
     */
    public synchronized Waypoint getAssignedWaypointForUnit(long userId) {
        Long wpId = unitTargetAssignments.get(userId);
        if (wpId == null) {
            return null;
        }
        return findById(wpId);
    }

    public synchronized void clearTargetForUnit(long userId) {
        unitTargetAssignments.remove(userId);
    }

    /**
     * Снимает цель бойца вместе с её точкой (HOLD, RETURN, отмена приказа).
     *
     * @return удалённая точка либо null, если у бойца цели не было
     */
    public synchronized Waypoint removeWaypointOfUnit(long userId) {
        Long wpId = unitTargetAssignments.remove(userId);
        if (wpId == null) {
            return null;
        }
        Waypoint wp = findById(wpId);
        if (wp != null && !unitTargetAssignments.containsValue(wpId)) {
            waypoints.remove(wp);
        }
        return wp;
    }

    /**
     * Проверка достижения цели бойцом по единому порогу
     * {@link TacticalNavigationCalculator#TARGET_REACHED_THRESHOLD_METERS}. Если цель достигнута,
     * назначение и точка снимаются.
     *
     * @param observedAtMs время получения кадра; кадр, пришедший раньше создания точки, достижение
     *                     не засчитывает (старый кадр рядом с новой целью не должен её гасить)
     * @return достигнутая и удалённая точка либо null
     */
    public synchronized Waypoint pollReachedTarget(long userId, double lat, double lon, long observedAtMs) {
        Waypoint target = getAssignedWaypointForUnit(userId);
        if (target == null || observedAtMs < target.getTimestampMs()) {
            return null;
        }
        double distance = TacticalNavigationCalculator.calculateDistanceMeters(
                lat, lon, target.getLatitude(), target.getLongitude());
        if (!TacticalNavigationCalculator.hasReachedTarget(distance)) {
            return null;
        }
        return removeWaypointOfUnit(userId);
    }

    /**
     * Ближайшая точка в радиусе maxMeters от координаты (для долгого нажатия по метке).
     */
    public synchronized Waypoint findNearest(double lat, double lon, double maxMeters) {
        Waypoint best = null;
        double bestDistance = maxMeters;
        for (Waypoint wp : waypoints) {
            double d = TacticalNavigationCalculator.calculateDistanceMeters(
                    lat, lon, wp.getLatitude(), wp.getLongitude());
            if (d <= bestDistance) {
                bestDistance = d;
                best = wp;
            }
        }
        return best;
    }

    /**
     * Полный сброс ориентиров и назначений (смена сети): ориентиры одной сети не переносятся в другую.
     */
    public synchronized void clear() {
        waypoints.clear();
        unitTargetAssignments.clear();
        nextId = 1L;
    }

    public synchronized List<Waypoint> getWaypoints() {
        return Collections.unmodifiableList(new ArrayList<>(waypoints));
    }

    public synchronized boolean removeWaypoint(long id) {
        unitTargetAssignments.values().removeIf(wpId -> wpId == id);
        return waypoints.removeIf(wp -> wp.getId() == id);
    }

    /**
     * Поиск бойца, за которым закреплена данная точка ОБУ.
     */
    public synchronized Long getUnitAssignedToWaypoint(long waypointId) {
        for (Map.Entry<Long, Long> entry : unitTargetAssignments.entrySet()) {
            if (entry.getValue() == waypointId) {
                return entry.getKey();
            }
        }
        return null;
    }

    /**
     * Навигационный расчёт параметров наведения бойца на цель.
     */
    public NavInfo calculateNav(double fromLat, double fromLon, Waypoint target) {
        if (target == null) {
            return null;
        }
        double dist = TacticalNavigationCalculator.calculateDistanceMeters(
                fromLat, fromLon,
                target.getLatitude(), target.getLongitude()
        );
        double bearing = TacticalNavigationCalculator.calculateBearingDegrees(
                fromLat, fromLon,
                target.getLatitude(), target.getLongitude()
        );
        return new NavInfo(dist, bearing);
    }
}