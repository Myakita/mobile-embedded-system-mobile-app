package com.example.mobile_embedded_system.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.example.mobile_embedded_system.data.TelemetryRepository;
import com.example.mobile_embedded_system.data.local.TelemetryDao;
import com.example.mobile_embedded_system.data.local.TelemetryEntity;
import com.example.mobile_embedded_system.data.model.LMashPayload;

import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Тестирование конвейера приёма бинарных пакетов из MQTT в Room (ТЗ §5.1, §14, §19).
 */
public class MqttTransportManagerTest {

    private MqttTransportManager transportManager;
    private MockDao mockDao;

    @Before
    public void setUp() {
        mockDao = new MockDao();

        // Синхронный прямой ExecutorService для мгновенного выполнения без race conditions в тестах
        ExecutorService directExecutor = new AbstractExecutorService() {
            private boolean isShutdown = false;

            @Override
            public void shutdown() {
                isShutdown = true;
            }

            @NonNull
            @Override
            public List<Runnable> shutdownNow() {
                isShutdown = true;
                return Collections.emptyList();
            }

            @Override
            public boolean isShutdown() {
                return isShutdown;
            }

            @Override
            public boolean isTerminated() {
                return isShutdown;
            }

            @Override
            public boolean awaitTermination(long timeout, @NonNull TimeUnit unit) {
                return true;
            }

            @Override
            public void execute(@NonNull Runnable command) {
                command.run();
            }
        };

        TelemetryRepository repository = new TelemetryRepository(mockDao, directExecutor);
        transportManager = new MqttTransportManager(repository);
    }

    @Test
    public void testProcessIncomingValidBinaryPacketInsertsToRepository() {
        LMashPayload payload = new LMashPayload();
        payload.setMessageType(LMashPayload.MSG_TELEMETRY);
        payload.setDeviceSerial(778899L);
        payload.setSequence(42L);
        payload.setUserId(1002L);
        payload.setDestinationId(0L);
        payload.setTimestamp(1700000000L);
        payload.setLatitudeE7((int)(55.753912 * 1e7));
        payload.setLongitudeE7((int)(37.620811 * 1e7));
        payload.setPulseBpm(98);
        payload.setTemperatureX100((short)(37.1 * 100));

        byte[] binaryPacket = payload.toBytes();
        assertEquals(LMashPayload.PAYLOAD_SIZE, binaryPacket.length);

        transportManager.processIncomingMessage("unit/telemetry/1002", binaryPacket);

        assertEquals(1, mockDao.inserted.size());
        TelemetryEntity saved = mockDao.inserted.get(0);
        assertEquals(778899L, saved.deviceSerial);
        assertEquals(42L, saved.sequence);
        assertEquals(1002L, saved.userId);
        assertEquals(55.753912, saved.latitude, 0.00001);
        assertEquals(37.620811, saved.longitude, 0.00001);
        assertEquals(98, saved.pulseBpm);
        assertEquals(37.1, saved.temperatureCelsius, 0.01);
    }

    @Test
    public void testCorruptedPayloadSizeIsDropped() {
        byte[] corruptedShortPayload = new byte[20];
        transportManager.processIncomingMessage("unit/telemetry/1002", corruptedShortPayload);

        assertEquals(0, mockDao.inserted.size());
    }

    @Test
    public void testTtlZeroPacketDropped() {
        LMashPayload payload = new LMashPayload();
        payload.setMessageType(LMashPayload.MSG_TELEMETRY);
        payload.setDeviceSerial(998811L);
        payload.setSequence(1L);
        payload.setTtl(0); // TTL expired

        byte[] binaryPacket = payload.toBytes();
        transportManager.processIncomingMessage("unit/telemetry/1002", binaryPacket);

        assertEquals(0, mockDao.inserted.size());
    }

    @Test
    public void testInMemoryDeduplication() {
        LMashPayload payload = new LMashPayload();
        payload.setMessageType(LMashPayload.MSG_TELEMETRY);
        payload.setDeviceSerial(555555L);
        payload.setSequence(10L);
        payload.setTtl(3);

        byte[] binaryPacket = payload.toBytes();

        // Первая доставка: успешно вставляется
        transportManager.processIncomingMessage("unit/telemetry/1002", binaryPacket);
        assertEquals(1, mockDao.inserted.size());

        // Вторая доставка того же пакета: отбрасывается LRU дедупликацией
        transportManager.processIncomingMessage("unit/telemetry/1002", binaryPacket);
        assertEquals(1, mockDao.inserted.size());
    }

    @Test
    public void wireErrorFrameIsCountedAndNotStoredButValidFrameIsStored() throws IOException {
        long malformedBefore = transportManager.getDiagnosticsModel().getMalformedPacketsCount();

        transportManager.processIncomingMessage("unit/telemetry/1001", wireOf("lmash-errors/unsupported-version.json"));

        assertEquals(0, mockDao.inserted.size());
        assertEquals(malformedBefore + 1, transportManager.getDiagnosticsModel().getMalformedPacketsCount());

        transportManager.processIncomingMessage("unit/telemetry/1001", wireOf("telemetry-v1.json"));

        assertEquals(1, mockDao.inserted.size());
    }

    @Test
    public void connectRefusesPlainTcpBrokerThroughTheErrorCallbackAndOpensNothing() {
        List<String> errors = new ArrayList<>();
        AtomicBoolean connected = new AtomicBoolean();

        transportManager.connect("tcp://broker.hivemq.com:1883", "client-1", new MqttTransportManager.ConnectionCallback() {
            @Override
            public void onConnected() {
                connected.set(true);
            }

            @Override
            public void onDisconnected(String reason) {
            }

            @Override
            public void onError(String error) {
                errors.add(error);
            }
        });

        assertEquals("ошибка сообщена сразу, без фонового потока", 1, errors.size());
        assertTrue(errors.get(0), errors.get(0).contains("ssl://"));
        assertFalse(connected.get());
        assertFalse(transportManager.isConnected());
    }

    @Test
    public void connectRefusesPlainTcpEvenWhenACustomCaIsSupplied() throws Exception {
        List<String> errors = new ArrayList<>();

        transportManager.connect("tcp://10.0.2.2:1883", "client-2", BrokerSecurity.of("app", "pw", null),
                new MqttTransportManager.ConnectionCallback() {
                    @Override
                    public void onConnected() {
                    }

                    @Override
                    public void onDisconnected(String reason) {
                    }

                    @Override
                    public void onError(String error) {
                        errors.add(error);
                    }
                });

        assertEquals(1, errors.size());
    }

    @Test
    public void connectOptionsAlwaysVerifyTheHostnameOverTls() throws Exception {
        MqttConnectOptions withoutSecurity = transportManager.buildConnectOptions(null);
        MqttConnectOptions withSecurity = transportManager.buildConnectOptions(BrokerSecurity.of("app", "pw", null));

        for (MqttConnectOptions options : Arrays.asList(withoutSecurity, withSecurity)) {
            assertTrue(options.isHttpsHostnameVerificationEnabled());
            assertNotNull("ssl-сокет задан всегда", options.getSocketFactory());
            assertNotNull(options.getSSLHostnameVerifier());
        }
        assertEquals("app", withSecurity.getUserName());
    }

    private static byte[] wireOf(String relativePath) throws IOException {
        String dir = System.getProperty("protocolVectors");
        assertNotNull("Не задано системное свойство protocolVectors", dir);
        String text = new String(Files.readAllBytes(new File(dir, relativePath).toPath()), StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("\"wireHex\"\\s*:\\s*\"([0-9a-fA-F]+)\"").matcher(text);
        assertTrue(relativePath + ": нет wireHex", matcher.find());
        String hex = matcher.group(1);
        byte[] bytes = new byte[hex.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return bytes;
    }

    private static class MockDao implements TelemetryDao {
        final List<TelemetryEntity> inserted = new ArrayList<>();

        @Override
        public long insert(TelemetryEntity entity) {
            inserted.add(entity);
            return 1L;
        }

        @Override
        public LiveData<TelemetryEntity> getLatestTelemetryForUser(long userId) {
            return new MutableLiveData<>();
        }

        @Override
        public LiveData<List<TelemetryEntity>> getHistoryForUser(long userId, long fromTimestamp) {
            return new MutableLiveData<>();
        }

        @Override
        public List<TelemetryEntity> getHistoryForUserSync(long userId, long fromTimestamp) {
            return new ArrayList<>();
        }

        @Override
        public LiveData<TelemetryEntity> getLatestTelemetryForUserInNetwork(long userId, String networkId) {
            return new MutableLiveData<>();
        }

        @Override
        public LiveData<List<TelemetryEntity>> getHistoryForUserInNetwork(long userId, String networkId, long fromTimestamp) {
            return new MutableLiveData<>();
        }

        @Override
        public List<TelemetryEntity> getHistoryForUserInNetworkSync(long userId, String networkId, long fromTimestamp) {
            return new ArrayList<>();
        }

        @Override
        public int deleteOlderThan(long timestampThreshold) {
            return 0;
        }
    }
}
