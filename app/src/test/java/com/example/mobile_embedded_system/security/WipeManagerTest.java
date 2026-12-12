package com.example.mobile_embedded_system.security;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.example.mobile_embedded_system.security.WipeManager.Step;
import com.example.mobile_embedded_system.security.WipeManager.StepResult;
import com.example.mobile_embedded_system.security.WipeManager.WipeReport;

/**
 * Контракт {@link WipeManager}: порядок шагов, продолжение после сбоя, содержимое отчёта,
 * идемпотентность и защита от параллельного повторного запуска.
 */
public class WipeManagerTest {

    private static final List<Step> ALL_STEPS_IN_ORDER = Arrays.asList(
            Step.STOP_TRANSPORTS,
            Step.CLOSE_DATABASE,
            Step.DELETE_DATABASE,
            Step.DELETE_KEYS,
            Step.CLEAR_PREFERENCES,
            Step.DELETE_EXTERNAL_FILES,
            Step.CLEAR_CACHES,
            Step.CANCEL_NOTIFICATIONS);

    /** Пишет, какой шаг вызван; для выбранных шагов бросает заданное исключение. */
    private static class RecordingTargets implements WipeTargets {
        final List<Step> calls = Collections.synchronizedList(new ArrayList<>());
        final Map<Step, Exception> failures = new EnumMap<>(Step.class);

        private void hit(Step step) throws Exception {
            calls.add(step);
            Exception failure = failures.get(step);
            if (failure != null) {
                throw failure;
            }
        }

        @Override
        public void stopTransports() throws Exception {
            hit(Step.STOP_TRANSPORTS);
        }

        @Override
        public void closeDatabase() throws Exception {
            hit(Step.CLOSE_DATABASE);
        }

        @Override
        public void deleteDatabase() throws Exception {
            hit(Step.DELETE_DATABASE);
        }

        @Override
        public void deleteKeys() throws Exception {
            hit(Step.DELETE_KEYS);
        }

        @Override
        public void clearPreferences() throws Exception {
            hit(Step.CLEAR_PREFERENCES);
        }

        @Override
        public void deleteExternalFiles() throws Exception {
            hit(Step.DELETE_EXTERNAL_FILES);
        }

        @Override
        public void clearCaches() throws Exception {
            hit(Step.CLEAR_CACHES);
        }

        @Override
        public void cancelNotifications() throws Exception {
            hit(Step.CANCEL_NOTIFICATIONS);
        }
    }

    /** Первый шаг стоит, пока тест не отпустит: имитация долгого стирания. */
    private static class BlockingTargets extends RecordingTargets {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        @Override
        public void stopTransports() throws Exception {
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("тест не отпустил первый шаг");
            }
            super.stopTransports();
        }
    }

    @Test
    public void wipe_runsEveryStepInTheDeclaredOrder() {
        RecordingTargets targets = new RecordingTargets();

        new WipeManager(targets).wipe();

        assertEquals(ALL_STEPS_IN_ORDER, targets.calls);
    }

    @Test
    public void wipe_allStepsSucceed_reportIsOkForEachStepInOrder() {
        WipeReport report = new WipeManager(new RecordingTargets()).wipe();

        assertTrue(report.allOk());
        assertTrue(report.failedSteps().isEmpty());
        List<Step> reported = new ArrayList<>();
        for (StepResult result : report.getResults()) {
            assertTrue(result.getStep() + " должен быть OK", result.isOk());
            assertNull(result.getFailure());
            reported.add(result.getStep());
        }
        assertEquals(ALL_STEPS_IN_ORDER, reported);
    }

    @Test
    public void wipe_failedStepDoesNotStopTheRest_andIsReportedWithItsCause() {
        RecordingTargets targets = new RecordingTargets();
        IOException dbFailure = new IOException("файл БД занят");
        RuntimeException keyFailure = new IllegalStateException("Keystore недоступен");
        targets.failures.put(Step.DELETE_DATABASE, dbFailure);
        targets.failures.put(Step.DELETE_KEYS, keyFailure);

        WipeReport report = new WipeManager(targets).wipe();

        assertEquals("все шаги должны быть выполнены, несмотря на сбои", ALL_STEPS_IN_ORDER, targets.calls);
        assertFalse(report.allOk());
        assertEquals(Arrays.asList(Step.DELETE_DATABASE, Step.DELETE_KEYS), report.failedSteps());
        assertSame(dbFailure, report.get(Step.DELETE_DATABASE).getFailure());
        assertSame(keyFailure, report.get(Step.DELETE_KEYS).getFailure());
        assertFalse(report.isOk(Step.DELETE_DATABASE));
        assertTrue(report.isOk(Step.STOP_TRANSPORTS));
        assertTrue(report.isOk(Step.CLEAR_PREFERENCES));
        assertTrue(report.isOk(Step.CANCEL_NOTIFICATIONS));
    }

    @Test
    public void wipe_firstStepFailing_stillWipesEverythingElse() {
        RecordingTargets targets = new RecordingTargets();
        targets.failures.put(Step.STOP_TRANSPORTS, new IllegalStateException("транспорт завис"));

        WipeReport report = new WipeManager(targets).wipe();

        assertEquals(ALL_STEPS_IN_ORDER, targets.calls);
        assertEquals(Collections.singletonList(Step.STOP_TRANSPORTS), report.failedSteps());
    }

    @Test
    public void wipe_everyStepFailing_reportsAllEightAndDoesNotThrow() {
        RecordingTargets targets = new RecordingTargets();
        for (Step step : Step.values()) {
            targets.failures.put(step, new IOException(step.name()));
        }

        WipeReport report = new WipeManager(targets).wipe();

        assertEquals(ALL_STEPS_IN_ORDER, targets.calls);
        assertFalse(report.allOk());
        assertEquals(ALL_STEPS_IN_ORDER, report.failedSteps());
    }

    @Test
    public void wipe_stepThrowingError_isRecordedAndLaterStepsStillRun() {
        RecordingTargets targets = new RecordingTargets() {
            @Override
            public void closeDatabase() {
                calls.add(Step.CLOSE_DATABASE);
                throw new AssertionError("native crash");
            }
        };

        WipeReport report = new WipeManager(targets).wipe();

        assertEquals(ALL_STEPS_IN_ORDER, targets.calls);
        assertEquals(Collections.singletonList(Step.CLOSE_DATABASE), report.failedSteps());
        assertTrue(report.get(Step.CLOSE_DATABASE).getFailure() instanceof AssertionError);
    }

    @Test
    public void wipe_repeatedRunWhenNothingLeft_isSafeAndReportsOk() {
        RecordingTargets targets = new RecordingTargets();
        WipeManager manager = new WipeManager(targets);

        WipeReport first = manager.wipe();
        WipeReport second = manager.wipe();

        assertTrue(first.allOk());
        assertTrue(second.allOk());
        assertEquals("повторный запуск выполняет все шаги заново", 2 * ALL_STEPS_IN_ORDER.size(), targets.calls.size());
        assertEquals(ALL_STEPS_IN_ORDER, targets.calls.subList(ALL_STEPS_IN_ORDER.size(), targets.calls.size()));
    }

    @Test
    public void wipe_afterFailedRun_nextRunIsNotBlockedAndCanSucceed() {
        RecordingTargets targets = new RecordingTargets();
        targets.failures.put(Step.CLEAR_CACHES, new IOException("диск занят"));
        WipeManager manager = new WipeManager(targets);

        WipeReport failed = manager.wipe();
        targets.failures.clear();
        WipeReport retried = manager.wipe();

        assertFalse(failed.allOk());
        assertTrue(retried.allOk());
    }

    @Test(expected = IllegalArgumentException.class)
    public void constructor_rejectsNullTargets() {
        new WipeManager(null);
    }

    @Test
    public void wipe_concurrentSecondCallDoesNotRunStepsTwice_andGetsTheSameReport() throws Exception {
        BlockingTargets targets = new BlockingTargets();
        WipeManager manager = new WipeManager(targets);
        AtomicReference<WipeReport> reportA = new AtomicReference<>();
        AtomicReference<WipeReport> reportB = new AtomicReference<>();

        Thread a = new Thread(() -> reportA.set(manager.wipe()), "wipe-a");
        a.start();
        assertTrue("первое стирание не дошло до первого шага", targets.entered.await(10, TimeUnit.SECONDS));

        Thread b = new Thread(() -> reportB.set(manager.wipe()), "wipe-b");
        b.start();
        // Второй вызов должен встать в ожидание идущего стирания (park внутри join), а не побежать по шагам.
        waitUntilParked(b);

        targets.release.countDown();
        a.join(10_000);
        b.join(10_000);
        assertFalse(a.isAlive());
        assertFalse(b.isAlive());

        assertEquals("каждый шаг ровно один раз", ALL_STEPS_IN_ORDER, targets.calls);
        assertNotNull(reportA.get());
        assertSame("второй вызов получает отчёт идущего стирания", reportA.get(), reportB.get());
        assertTrue(reportA.get().allOk());
    }

    @Test
    public void wipe_concurrentCallsFromManyThreads_runStepsOnce() throws Exception {
        BlockingTargets targets = new BlockingTargets();
        WipeManager manager = new WipeManager(targets);
        int waiters = 4;
        List<Thread> threads = new ArrayList<>();
        List<AtomicReference<WipeReport>> reports = new ArrayList<>();

        Thread first = new Thread(() -> manager.wipe(), "wipe-first");
        first.start();
        assertTrue(targets.entered.await(10, TimeUnit.SECONDS));
        for (int i = 0; i < waiters; i++) {
            AtomicReference<WipeReport> ref = new AtomicReference<>();
            reports.add(ref);
            Thread t = new Thread(() -> ref.set(manager.wipe()), "wipe-waiter-" + i);
            threads.add(t);
            t.start();
        }
        for (Thread t : threads) {
            waitUntilParked(t);
        }

        targets.release.countDown();
        first.join(10_000);
        for (Thread t : threads) {
            t.join(10_000);
        }

        assertEquals(ALL_STEPS_IN_ORDER, targets.calls);
        for (AtomicReference<WipeReport> ref : reports) {
            assertNotNull(ref.get());
            assertTrue(ref.get().allOk());
        }
    }

    /** Ждёт, пока поток припаркуется (join на будущем отчёте), без sleep: крутимся по состоянию потока. */
    private static void waitUntilParked(Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (thread.getState() != Thread.State.WAITING) {
            if (!thread.isAlive()) {
                fail("поток " + thread.getName() + " завершился, не дождавшись идущего стирания");
            }
            if (System.nanoTime() > deadline) {
                fail("поток " + thread.getName() + " не встал в ожидание: состояние " + thread.getState());
            }
            Thread.yield();
        }
    }
}
