package com.example.mobile_embedded_system.enroll;

import com.example.mobile_embedded_system.domain.HierarchyNode;
import com.example.mobile_embedded_system.domain.UnitHierarchyManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Вносит в иерархию состав, пришедший командиру в коде MES2: каждая запись становится узлом {@code SOLDIER} с
 * закреплённым устройством ({@link SubordinateRegistrar}). Родитель записи - подкомандир из того же состава с самым
 * длинным путём-префиксом, иначе узел самого командира: подчинённые подкомандира встают под него.
 *
 * <p>Записи идут последовательно (следующая после результата предыдущей), чтобы провал подкомандира не оставил под
 * собой уже закреплённых устройств. Повтор безопасен: боец, который уже есть в дереве, пропускается.
 *
 * <p>Запускать после того, как иерархия сети загружена ({@code UnitHierarchyManager.setOnNetworkLoaded}): пока
 * загрузка идёт, узла владельца ещё нет, и записи получат {@code NO_PARENT}. Не с главного потока.
 */
public final class RosterApplier {

    /** Не внесённая запись: кто и почему. */
    public static final class Failure {
        private final long userId;
        private final SubordinateRegistrar.Outcome outcome;

        Failure(long userId, SubordinateRegistrar.Outcome outcome) {
            this.userId = userId;
            this.outcome = outcome;
        }

        public long getUserId() {
            return userId;
        }

        public SubordinateRegistrar.Outcome getOutcome() {
            return outcome;
        }
    }

    /** Итог применения состава. */
    public static final class Report {
        private int added;
        private final List<Long> alreadyPresent = new ArrayList<>();
        private final List<Failure> failures = new ArrayList<>();

        /** Сколько узлов добавлено вместе с устройством. */
        public int getAdded() {
            return added;
        }

        /** userId бойцов, которые уже были в дереве и пропущены. */
        public List<Long> getAlreadyPresent() {
            return Collections.unmodifiableList(alreadyPresent);
        }

        public List<Failure> getFailures() {
            return Collections.unmodifiableList(failures);
        }

        /** Все записи внесены или уже были. */
        public boolean isComplete() {
            return failures.isEmpty();
        }
    }

    private final UnitHierarchyManager hierarchy;
    private final SubordinateRegistrar registrar;

    public RosterApplier(UnitHierarchyManager hierarchy, DeviceRegistrar devices) {
        this.hierarchy = Objects.requireNonNull(hierarchy, "hierarchy");
        this.registrar = new SubordinateRegistrar(hierarchy, devices);
    }

    /** @param done вызывается один раз с итогом, возможно с другого потока и возможно до возврата из метода */
    public void apply(List<RosterEntry> roster, Consumer<Report> done) {
        List<RosterEntry> sorted = new ArrayList<>(roster);
        // стабильная сортировка: родители (меньший путь) раньше потомков
        sorted.sort((a, b) -> Integer.compare(HierarchyPaths.depth(a.getRelPath()), HierarchyPaths.depth(b.getRelPath())));
        step(sorted, 0, new HashMap<>(), new Report(), done);
    }

    /**
     * Применяет состав, отложенный при подключении ({@link EnrollmentManager#pendingRoster}). Если все записи
     * внесены, отложенный состав сбрасывается; при отказах он остаётся, повтор пропустит уже внесённых.
     */
    public void applyPending(EnrollmentManager enrollment, Consumer<Report> done) {
        List<RosterEntry> pending = enrollment.pendingRoster();
        if (pending.isEmpty()) {
            done.accept(new Report());
            return;
        }
        apply(pending, report -> {
            if (report.isComplete()) {
                enrollment.clearPendingRoster();
            }
            done.accept(report);
        });
    }

    private void step(List<RosterEntry> sorted, int index, Map<String, Long> commanderNodes, Report report,
                      Consumer<Report> done) {
        if (index == sorted.size()) {
            done.accept(report);
            return;
        }
        RosterEntry entry = sorted.get(index);
        HierarchyNode existing = hierarchy.findNodeByUserId(entry.getUserId());
        if (existing != null) {
            report.alreadyPresent.add(entry.getUserId());
            rememberCommander(commanderNodes, entry, existing.getId());
            step(sorted, index + 1, commanderNodes, report, done);
            return;
        }
        registrar.register(entry.getUserId(), entry.getSerial(), parentFor(entry, commanderNodes), outcome -> {
            if (outcome.isOk()) {
                report.added++;
                rememberCommander(commanderNodes, entry, outcome.getNode().getId());
            } else {
                report.failures.add(new Failure(entry.getUserId(), outcome));
            }
            step(sorted, index + 1, commanderNodes, report, done);
        });
    }

    private static void rememberCommander(Map<String, Long> commanderNodes, RosterEntry entry, long nodeId) {
        if (entry.getRole() == Role.COMMANDER) {
            commanderNodes.put(entry.getRelPath(), nodeId);
        }
    }

    /** Узел подкомандира с самым длинным путём, строго выше записи; null - под узел владельца. */
    private static Long parentFor(RosterEntry entry, Map<String, Long> commanderNodes) {
        String bestPath = null;
        for (String candidate : commanderNodes.keySet()) {
            if (HierarchyPaths.isProperPrefix(candidate, entry.getRelPath())
                    && (bestPath == null || candidate.length() > bestPath.length())) {
                bestPath = candidate;
            }
        }
        return bestPath == null ? null : commanderNodes.get(bestPath);
    }
}
