package com.example.mobile_embedded_system.data;

import com.example.mobile_embedded_system.data.local.TelemetryEntity;
import com.example.mobile_embedded_system.domain.TacticalNavigationCalculator;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Чистая (без Android) логика имитатора группы: состав берётся из активной сети, а не зашит,
 * цели снимаются по достижении и по HOLD, RETURN ведёт бойца в точку старта. Цикл по таймеру
 * и запись в БД живут в {@link MockTelemetryGenerator}; здесь только состояние и шаг, поэтому
 * всё проверяется юнит-тестами без Looper.
 */
public final class MockSquadSimulator {

    /** Участник состава активной сети: userId и серийный номер его устройства. */
    public static final class Member {
        public final long userId;
        public final long serial;

        public Member(long userId, long serial) {
            this.userId = userId;
            this.serial = serial;
        }
    }

    /** Демо-состав: используется, только если иерархия активной сети пуста. */
    public static final long[] DEMO_USER_IDS = {1001L, 1002L, 1003L};

    static final double BASE_LAT = 55.753912;
    static final double BASE_LON = 37.620811;
    static final double STEP_METERS = 12.0;
    private static final double METERS_PER_DEGREE_LAT = 111195.0;

    private static final class UnitState {
        final long userId;
        long serial;
        double lat;
        double lon;
        double heading;
        final double homeLat;
        final double homeLon;
        final double patrolDLat;
        final double patrolDLon;
        final double patrolDHead;
        boolean hasTarget;
        double targetLat;
        double targetLon;
        boolean holding;
        long lastSequence;

        UnitState(long userId, double lat, double lon, double heading,
                  double patrolDLat, double patrolDLon, double patrolDHead) {
            this.userId = userId;
            this.serial = userId;
            this.lat = lat;
            this.lon = lon;
            this.heading = heading;
            this.homeLat = lat;
            this.homeLon = lon;
            this.patrolDLat = patrolDLat;
            this.patrolDLon = patrolDLon;
            this.patrolDHead = patrolDHead;
        }
    }

    private final Map<Long, UnitState> units = new HashMap<>();
    private final Random random;

    public MockSquadSimulator() {
        this(new Random());
    }

    public MockSquadSimulator(Random random) {
        this.random = random;
    }

    /**
     * Следующий sequence бойца: строго больше предыдущего и не меньше текущего времени в мс.
     * Время в роли основания делает номера монотонными и между запусками приложения, поэтому
     * новые строки не сталкиваются по ключу (network_id, device_serial, sequence) со строками
     * прошлых сессий, хранящимися в БД.
     */
    public static long nextSequence(long lastSequence, long nowMs) {
        return Math.max(lastSequence + 1L, nowMs);
    }

    public synchronized void setTarget(long userId, double lat, double lon) {
        UnitState u = stateFor(userId);
        u.hasTarget = true;
        u.targetLat = lat;
        u.targetLon = lon;
        u.holding = false;
    }

    /** Снимает цель; боец продолжает то, что делал до неё (патруль либо стоянку). */
    public synchronized void clearTarget(long userId) {
        UnitState u = units.get(userId);
        if (u != null) {
            u.hasTarget = false;
        }
    }

    public synchronized void clearAllTargets() {
        for (UnitState u : units.values()) {
            u.hasTarget = false;
        }
    }

    /** HOLD: цель снимается, боец стоит на месте, пока не получит новую цель или RETURN. */
    public synchronized void hold(long userId) {
        UnitState u = stateFor(userId);
        u.hasTarget = false;
        u.holding = true;
    }

    /** RETURN: целью становится точка старта бойца (база). */
    public synchronized void returnToBase(long userId) {
        UnitState u = stateFor(userId);
        u.hasTarget = true;
        u.targetLat = u.homeLat;
        u.targetLon = u.homeLon;
        u.holding = false;
    }

    /** Забывает позиции, цели и номера: следующий шаг строит состав заново. */
    public synchronized void reset() {
        units.clear();
    }

    /** Текущая цель бойца как {lat, lon} либо null. */
    public synchronized double[] getTarget(long userId) {
        UnitState u = units.get(userId);
        return (u != null && u.hasTarget) ? new double[]{u.targetLat, u.targetLon} : null;
    }

    /** Текущая позиция бойца как {lat, lon} либо null, если бойца ещё нет. */
    public synchronized double[] getPosition(long userId) {
        UnitState u = units.get(userId);
        return u != null ? new double[]{u.lat, u.lon} : null;
    }

    public synchronized boolean isHolding(long userId) {
        UnitState u = units.get(userId);
        return u != null && u.holding;
    }

    /** Точка старта (база) бойца как {lat, lon} либо null. */
    public synchronized double[] getHome(long userId) {
        UnitState u = units.get(userId);
        return u != null ? new double[]{u.homeLat, u.homeLon} : null;
    }

    public synchronized int unitCount() {
        return units.size();
    }

    /**
     * Один шаг имитации: по кадру на каждого участника состава. Бойцов, которых в составе уже нет,
     * имитатор забывает.
     */
    public synchronized List<TelemetryEntity> step(long nowMs, String networkId, List<Member> roster) {
        syncRoster(roster);
        List<TelemetryEntity> frames = new ArrayList<>(roster.size());
        for (Member member : roster) {
            UnitState u = units.get(member.userId);
            move(u);
            frames.add(snapshot(u, nowMs, networkId));
        }
        return frames;
    }

    /**
     * Внеочередной кадр бойца без перемещения (ответ на CHECK_IN). null, если бойца нет в составе.
     */
    public synchronized TelemetryEntity checkIn(long userId, long nowMs, String networkId, List<Member> roster) {
        for (Member member : roster) {
            if (member.userId == userId) {
                syncRoster(roster);
                return snapshot(units.get(userId), nowMs, networkId);
            }
        }
        return null;
    }

    private void syncRoster(List<Member> roster) {
        Set<Long> present = new HashSet<>();
        for (Member member : roster) {
            present.add(member.userId);
            stateFor(member.userId).serial = member.serial;
        }
        units.keySet().retainAll(present);
    }

    private UnitState stateFor(long userId) {
        UnitState u = units.get(userId);
        if (u == null) {
            u = createState(userId);
            units.put(userId, u);
        }
        return u;
    }

    private static UnitState createState(long userId) {
        if (userId == 1001L) {
            return new UnitState(userId, 55.753912, 37.620811, 45.0, 0.00010, 0.00015, 5.0);
        } else if (userId == 1002L) {
            return new UnitState(userId, 55.753300, 37.621500, 30.0, 0.00018, 0.00012, 8.0);
        } else if (userId == 1003L) {
            return new UnitState(userId, 55.754400, 37.619800, 90.0, -0.00012, 0.00016, -6.0);
        }
        // Боец, добавленный в иерархию: детерминированная точка вокруг базы, чтобы не лежать
        // на других бойцах, и свой дрейф патруля.
        double bearing = (userId * 47L) % 360L;
        double distance = 30.0 + (userId % 5L) * 20.0;
        double lat = BASE_LAT + distance * Math.cos(Math.toRadians(bearing)) / METERS_PER_DEGREE_LAT;
        double lon = BASE_LON + distance * Math.sin(Math.toRadians(bearing))
                / (METERS_PER_DEGREE_LAT * Math.cos(Math.toRadians(BASE_LAT)));
        double dLat = (userId % 2L == 0L ? 1.0 : -1.0) * 0.00011;
        double dLon = ((userId / 2L) % 2L == 0L ? 1.0 : -1.0) * 0.00013;
        double dHead = 5.0 + (userId % 4L);
        return new UnitState(userId, lat, lon, bearing, dLat, dLon, dHead);
    }

    private void move(UnitState u) {
        if (u.hasTarget) {
            double distance = TacticalNavigationCalculator.calculateDistanceMeters(
                    u.lat, u.lon, u.targetLat, u.targetLon);
            if (TacticalNavigationCalculator.hasReachedTarget(distance)) {
                arrive(u);
                return;
            }
            double bearing = TacticalNavigationCalculator.calculateBearingDegrees(
                    u.lat, u.lon, u.targetLat, u.targetLon);
            double stepMeters = Math.min(distance, STEP_METERS);
            double dLat = (stepMeters * Math.cos(Math.toRadians(bearing))) / METERS_PER_DEGREE_LAT;
            double dLon = (stepMeters * Math.sin(Math.toRadians(bearing)))
                    / (METERS_PER_DEGREE_LAT * Math.cos(Math.toRadians(u.lat)));
            u.lat += dLat;
            u.lon += dLon;
            u.heading = bearing;
            double left = TacticalNavigationCalculator.calculateDistanceMeters(
                    u.lat, u.lon, u.targetLat, u.targetLon);
            if (TacticalNavigationCalculator.hasReachedTarget(left)) {
                arrive(u);
            }
        } else if (!u.holding) {
            u.lat += u.patrolDLat;
            u.lon += u.patrolDLon;
            u.heading = (u.heading + u.patrolDHead + 360.0) % 360.0;
        }
    }

    /** Цель достигнута: она снимается, боец остаётся на месте. */
    private static void arrive(UnitState u) {
        u.hasTarget = false;
        u.holding = true;
    }

    private TelemetryEntity snapshot(UnitState u, long nowMs, String networkId) {
        u.lastSequence = nextSequence(u.lastSequence, nowMs);

        int pulse;
        double temp;
        int sys;
        int dia;
        if (u.userId == 1002L) {
            // Тахикардия и жар: проверка тревог.
            pulse = 126 + random.nextInt(6);
            temp = 38.6 + random.nextDouble() * 0.2;
            sys = 145;
            dia = 95;
        } else if (u.userId == 1003L) {
            pulse = 68 + random.nextInt(5);
            temp = 36.5;
            sys = 118;
            dia = 78;
        } else {
            pulse = 72 + random.nextInt(4);
            temp = 36.6;
            sys = 120;
            dia = 80;
        }

        TelemetryEntity entity = new TelemetryEntity();
        entity.networkId = networkId != null ? networkId : "mesh-a";
        entity.deviceSerial = u.serial;
        entity.sequence = u.lastSequence;
        entity.userId = u.userId;
        entity.destinationId = 0L;
        entity.timestamp = nowMs / 1000L;
        entity.latitude = u.lat;
        entity.longitude = u.lon;
        entity.headingDegrees = u.heading;
        entity.pulseBpm = pulse;
        entity.temperatureCelsius = temp;
        entity.pressureSys = sys;
        entity.pressureDia = dia;
        entity.positionQuality = 3;
        entity.receivedAtMs = nowMs;
        return entity;
    }
}
