package com.example.mobile_embedded_system.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.eclipse.paho.client.mqttv3.MqttException;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * F-4: первое подключение к брокеру повторяется, пока брокер не поднимется; повтор не прячет отказ, который
 * он не исправит, и останавливается по отмене. Время и сеть подменены.
 */
public class ConnectRetryTest {

    private static MqttException brokerNotReady() {
        return new MqttException(MqttException.REASON_CODE_SERVER_CONNECT_ERROR);
    }

    @Test
    public void connectsOnFirstTryWithoutWaiting() throws Exception {
        List<Long> sleeps = new ArrayList<>();
        AtomicInteger tries = new AtomicInteger();

        boolean ok = ConnectRetry.run(tries::incrementAndGet, 5, 1000, 8000, () -> false, sleeps::add);

        assertTrue(ok);
        assertEquals(1, tries.get());
        assertTrue(sleeps.isEmpty());
    }

    @Test
    public void retriesUntilBrokerAnswersWithGrowingPauses() throws Exception {
        List<Long> sleeps = new ArrayList<>();
        AtomicInteger tries = new AtomicInteger();

        boolean ok = ConnectRetry.run(() -> {
            if (tries.incrementAndGet() < 4) throw brokerNotReady();
        }, 5, 1000, 8000, () -> false, sleeps::add);

        assertTrue(ok);
        assertEquals(4, tries.get());
        assertEquals(List.of(1000L, 2000L, 4000L), sleeps);
    }

    @Test
    public void pauseIsCappedAtMaxDelay() throws Exception {
        List<Long> sleeps = new ArrayList<>();

        try {
            ConnectRetry.run(() -> {
                throw brokerNotReady();
            }, 6, 1000, 3000, () -> false, sleeps::add);
            fail("после шести неудач ожидалось исключение");
        } catch (MqttException expected) {
            assertEquals(MqttException.REASON_CODE_SERVER_CONNECT_ERROR, expected.getReasonCode());
        }

        assertEquals(List.of(1000L, 2000L, 3000L, 3000L, 3000L), sleeps);
    }

    @Test
    public void givesUpAfterMaxAttemptsWithTheLastError() {
        AtomicInteger tries = new AtomicInteger();

        try {
            ConnectRetry.run(() -> {
                tries.incrementAndGet();
                throw brokerNotReady();
            }, 3, 1, 1, () -> false, ms -> { });
            fail("ожидалось исключение после последней попытки");
        } catch (MqttException expected) {
            assertEquals(MqttException.REASON_CODE_SERVER_CONNECT_ERROR, expected.getReasonCode());
        }

        assertEquals(3, tries.get());
    }

    @Test
    public void wrongCredentialsAreNotRetried() {
        for (int code : new int[] {
                MqttException.REASON_CODE_FAILED_AUTHENTICATION,
                MqttException.REASON_CODE_NOT_AUTHORIZED,
                MqttException.REASON_CODE_INVALID_CLIENT_ID,
                MqttException.REASON_CODE_INVALID_PROTOCOL_VERSION}) {
            AtomicInteger tries = new AtomicInteger();
            List<Long> sleeps = new ArrayList<>();

            try {
                ConnectRetry.run(() -> {
                    tries.incrementAndGet();
                    throw new MqttException(code);
                }, 5, 1000, 8000, () -> false, sleeps::add);
                fail("отказ с кодом " + code + " не должен повторяться молча");
            } catch (MqttException expected) {
                assertEquals(code, expected.getReasonCode());
            }

            assertEquals("код " + code, 1, tries.get());
            assertTrue(sleeps.isEmpty());
        }
    }

    @Test
    public void brokerUnavailableAndTimeoutAreRetried() {
        assertTrue(ConnectRetry.isRetryable(new MqttException(MqttException.REASON_CODE_BROKER_UNAVAILABLE)));
        assertTrue(ConnectRetry.isRetryable(new MqttException(MqttException.REASON_CODE_CLIENT_TIMEOUT)));
        assertTrue(ConnectRetry.isRetryable(new MqttException(MqttException.REASON_CODE_CONNECTION_LOST)));
        assertFalse(ConnectRetry.isRetryable(new MqttException(MqttException.REASON_CODE_NOT_AUTHORIZED)));
    }

    @Test
    public void cancelledBeforeTheFirstTryNeverConnects() throws Exception {
        AtomicInteger tries = new AtomicInteger();

        boolean ok = ConnectRetry.run(tries::incrementAndGet, 5, 1000, 8000, () -> true, ms -> { });

        assertFalse(ok);
        assertEquals(0, tries.get());
    }

    @Test
    public void cancelDuringThePauseStopsTheRetries() throws Exception {
        AtomicBoolean cancelled = new AtomicBoolean();
        AtomicInteger tries = new AtomicInteger();

        boolean ok = ConnectRetry.run(() -> {
            tries.incrementAndGet();
            throw brokerNotReady();
        }, 5, 1000, 8000, cancelled::get, ms -> cancelled.set(true));

        assertFalse(ok);
        assertEquals("после отмены новой попытки быть не должно", 1, tries.get());
    }

    @Test
    public void interruptedPauseStopsAndKeepsTheInterruptFlag() throws Exception {
        AtomicInteger tries = new AtomicInteger();

        boolean ok = ConnectRetry.run(() -> {
            tries.incrementAndGet();
            throw brokerNotReady();
        }, 5, 1000, 8000, () -> false, ms -> {
            throw new InterruptedException();
        });

        try {
            assertFalse(ok);
            assertEquals(1, tries.get());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted(); // не оставляем флаг соседним тестам
        }
    }
}
