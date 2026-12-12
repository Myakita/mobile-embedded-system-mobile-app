package com.example.mobile_embedded_system.security;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Локальное «Стереть всё»: выполняет шаги {@link WipeTargets} строго по порядку {@link Step}.
 * <ul>
 *   <li>Упавший шаг не прерывает стирание: ошибка записывается в {@link WipeReport}, остальные шаги выполняются.
 *       Недостирание хуже, чем неполный отчёт.</li>
 *   <li>Идемпотентность: повторный запуск, когда стирать нечего, безопасен и отчитывается OK.</li>
 *   <li>Одновременный второй вызов не запускает шаги повторно: он ждёт уже идущее стирание и получает тот же отчёт.</li>
 * </ul>
 * Вызывать не с главного потока: шаги обращаются к файловой системе и Keystore.
 *
 * <p>Стирание по приказу из сети (remote wipe) здесь НЕ реализовано: это новый {@code commandType}, то есть
 * правка спецификации протокола, и он отложен до волны 3. Когда он появится, обработчик команды должен лишь
 * вызвать {@link #wipe()}, добавлять шаги не нужно.
 */
public final class WipeManager {

    /** Шаги стирания в порядке выполнения. */
    public enum Step {
        STOP_TRANSPORTS {
            @Override
            void run(WipeTargets targets) throws Exception {
                targets.stopTransports();
            }
        },
        CLOSE_DATABASE {
            @Override
            void run(WipeTargets targets) throws Exception {
                targets.closeDatabase();
            }
        },
        DELETE_DATABASE {
            @Override
            void run(WipeTargets targets) throws Exception {
                targets.deleteDatabase();
            }
        },
        DELETE_KEYS {
            @Override
            void run(WipeTargets targets) throws Exception {
                targets.deleteKeys();
            }
        },
        CLEAR_PREFERENCES {
            @Override
            void run(WipeTargets targets) throws Exception {
                targets.clearPreferences();
            }
        },
        DELETE_EXTERNAL_FILES {
            @Override
            void run(WipeTargets targets) throws Exception {
                targets.deleteExternalFiles();
            }
        },
        CLEAR_CACHES {
            @Override
            void run(WipeTargets targets) throws Exception {
                targets.clearCaches();
            }
        },
        CANCEL_NOTIFICATIONS {
            @Override
            void run(WipeTargets targets) throws Exception {
                targets.cancelNotifications();
            }
        };

        abstract void run(WipeTargets targets) throws Exception;
    }

    /** Итог одного шага: {@code failure == null} означает OK. */
    public static final class StepResult {
        private final Step step;
        private final Throwable failure;

        StepResult(Step step, Throwable failure) {
            this.step = step;
            this.failure = failure;
        }

        public Step getStep() {
            return step;
        }

        public boolean isOk() {
            return failure == null;
        }

        /** Причина провала или null, если шаг прошёл. */
        public Throwable getFailure() {
            return failure;
        }
    }

    /** Отчёт о стирании: по одному результату на каждый шаг, в порядке выполнения. */
    public static final class WipeReport {
        private final List<StepResult> results;

        WipeReport(List<StepResult> results) {
            this.results = Collections.unmodifiableList(new ArrayList<>(results));
        }

        public List<StepResult> getResults() {
            return results;
        }

        public StepResult get(Step step) {
            for (StepResult result : results) {
                if (result.step == step) {
                    return result;
                }
            }
            throw new IllegalArgumentException("Нет результата для шага " + step);
        }

        public boolean isOk(Step step) {
            return get(step).isOk();
        }

        /** true, если все шаги прошли без ошибок. */
        public boolean allOk() {
            for (StepResult result : results) {
                if (!result.isOk()) {
                    return false;
                }
            }
            return true;
        }

        public List<Step> failedSteps() {
            List<Step> failed = new ArrayList<>();
            for (StepResult result : results) {
                if (!result.isOk()) {
                    failed.add(result.step);
                }
            }
            return failed;
        }
    }

    private final WipeTargets targets;
    private final Object lock = new Object();
    private CompletableFuture<WipeReport> inFlight;

    public WipeManager(WipeTargets targets) {
        if (targets == null) {
            throw new IllegalArgumentException("targets не указаны");
        }
        this.targets = targets;
    }

    /**
     * Выполняет все шаги по порядку. Если стирание уже идёт в другом потоке, не запускает его второй раз,
     * а дожидается и возвращает отчёт идущего. Никогда не бросает исключение из-за упавшего шага.
     */
    public WipeReport wipe() {
        CompletableFuture<WipeReport> mine = null;
        CompletableFuture<WipeReport> running;
        synchronized (lock) {
            running = inFlight;
            if (running == null) {
                mine = new CompletableFuture<>();
                inFlight = mine;
            }
        }
        if (mine == null) {
            return running.join();
        }
        try {
            WipeReport report = runAllSteps();
            mine.complete(report);
            return report;
        } catch (Throwable t) {
            mine.completeExceptionally(t);
            throw t;
        } finally {
            synchronized (lock) {
                inFlight = null;
            }
        }
    }

    private WipeReport runAllSteps() {
        List<StepResult> results = new ArrayList<>();
        for (Step step : Step.values()) {
            Throwable failure = null;
            try {
                step.run(targets);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                failure = e;
            } catch (Throwable t) {
                failure = t;
            }
            results.add(new StepResult(step, failure));
        }
        return new WipeReport(results);
    }
}
