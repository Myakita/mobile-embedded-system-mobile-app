package com.example.mobile_embedded_system.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;

import com.example.mobile_embedded_system.data.TelemetryRepository;
import com.example.mobile_embedded_system.data.local.TelemetryDao;
import com.example.mobile_embedded_system.data.local.TelemetryEntity;
import com.example.mobile_embedded_system.data.model.LMashPayload;
import com.example.mobile_embedded_system.security.FakeKeyBackend;
import com.example.mobile_embedded_system.security.KeyStoreManager;
import com.example.mobile_embedded_system.security.NetworkKeyStore;
import com.example.mobile_embedded_system.transport.MqttTransportManager.DropReason;

import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Ответ устройства на CHECK_IN (бит 0x80) у командира: получатель вызывается один раз, после записи кадра в БД;
 * повтор того же кадра и обычная телеметрия его не вызывают; кадр с 0x40 и 0x80 вместе не телеметрия и не ответ.
 * Кадры - из общих векторов protocol/vectors.
 */
public class MqttTransportManagerCheckInResponseTest {

    private static final String NET = "mesh-a";
    private static final String CHECK_IN_RESPONSE_VECTOR = "telemetry-check-in-response-v1.json";
    private static final String TELEMETRY_VECTOR = "telemetry-v1.json";
    private static final long DEVICE_SERIAL = 430572065L;
    private static final long SEQUENCE = 472L;

    private MockTelemetryDao rows;
    private MqttTransportManager commander;
    private final List<String> responses = new ArrayList<>();
    /** Сколько строк было в БД в момент вызова получателя: проверяет порядок «после записи». */
    private final List<Integer> rowsSeenByListener = new ArrayList<>();

    @Before
    public void setUp() throws Exception {
        KeyStoreManager keys = new KeyStoreManager(
                new NetworkKeyStore(new FakeKeyBackend(), new FakeKeyBackend.MemoryBlobStore()));
        rows = new MockTelemetryDao();
        commander = new MqttTransportManager(new TelemetryRepository(rows, new DirectExecutor()), keys);
        commander.setCheckInResponseListener((netId, serial, seq) -> {
            rowsSeenByListener.add(rows.rows.size());
            responses.add(netId + "|" + serial + "|" + seq);
        });
    }

    @Test
    public void checkInResponseIsStoredAndNotifiesTheListenerOnceWithItsSerialAndSequence() throws IOException {
        commander.processIncomingMessage("t", wireOf(CHECK_IN_RESPONSE_VECTOR));

        assertEquals("кадр записан в БД", 1, rows.rows.size());
        assertEquals(Collections.singletonList(NET + "|" + DEVICE_SERIAL + "|" + SEQUENCE), responses);
    }

    @Test
    public void listenerRunsAfterTheFrameIsWrittenToTheDb() throws IOException {
        commander.processIncomingMessage("t", wireOf(CHECK_IN_RESPONSE_VECTOR));

        assertEquals("получатель вызван, когда строка уже в БД", Collections.singletonList(1), rowsSeenByListener);
    }

    @Test
    public void failedInsertDoesNotNotifyTheListener() throws IOException {
        rows.failNextInsert = true;

        commander.processIncomingMessage("t", wireOf(CHECK_IN_RESPONSE_VECTOR));

        assertTrue("вставка не удалась: строки нет", rows.rows.isEmpty());
        assertTrue("и ответ на CHECK_IN не засчитан получателем", responses.isEmpty());
    }

    @Test
    public void repeatedCheckInResponseFrameDoesNotNotifyTheListenerAgain() throws IOException {
        byte[] frame = wireOf(CHECK_IN_RESPONSE_VECTOR);

        commander.processIncomingMessage("t", frame);
        commander.processIncomingMessage("t", frame);

        assertEquals("повтор отсечён дедупликацией", 1, rows.rows.size());
        assertEquals(1, responses.size());
    }

    @Test
    public void plainTelemetryDoesNotNotifyTheListener() throws IOException {
        commander.processIncomingMessage("t", wireOf(TELEMETRY_VECTOR));

        assertEquals("обычная телеметрия сохранена", 1, rows.rows.size());
        assertTrue(responses.isEmpty());
    }

    @Test
    public void frameWithAckAndCheckInResponseBitsTogetherIsNotNotifiedAsCheckInResponse() throws IOException {
        LMashPayload both = LMashPayload.fromBytes(wireOf(CHECK_IN_RESPONSE_VECTOR));
        both.setFlags(LMashPayload.FLAG_ACK | LMashPayload.FLAG_CHECK_IN_RESPONSE);

        commander.processIncomingMessage("t", both.toBytes());

        assertTrue("кадр с обоими битами не записан", rows.rows.isEmpty());
        assertTrue("и получатель не вызван", responses.isEmpty());
        assertEquals(1, commander.getDroppedCount(DropReason.MALFORMED_ACK));
    }

    private static byte[] wireOf(String fileName) throws IOException {
        String dir = System.getProperty("protocolVectors");
        assertNotNull("Не задано системное свойство protocolVectors", dir);
        String text = new String(Files.readAllBytes(new File(dir, fileName).toPath()), StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("\"wireHex\"\\s*:\\s*\"([0-9a-fA-F]+)\"").matcher(text);
        assertTrue(fileName + ": нет wireHex", matcher.find());
        String hex = matcher.group(1);
        byte[] bytes = new byte[hex.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return bytes;
    }

    private static final class DirectExecutor extends AbstractExecutorService {
        @Override
        public void shutdown() {}

        @NonNull
        @Override
        public List<Runnable> shutdownNow() { return Collections.emptyList(); }

        @Override
        public boolean isShutdown() { return false; }

        @Override
        public boolean isTerminated() { return false; }

        @Override
        public boolean awaitTermination(long timeout, @NonNull TimeUnit unit) { return true; }

        @Override
        public void execute(@NonNull Runnable command) { command.run(); }
    }

    private static final class MockTelemetryDao implements TelemetryDao {
        final List<TelemetryEntity> rows = new ArrayList<>();
        /** Следующая вставка сообщает неуспех (OnConflict.IGNORE: -1), как для уже существующей строки. */
        boolean failNextInsert;

        @Override
        public long insert(TelemetryEntity record) {
            if (failNextInsert) {
                failNextInsert = false;
                return -1L;
            }
            rows.add(record);
            return rows.size();
        }

        @Override
        public LiveData<TelemetryEntity> getLatestTelemetryForUser(long userId) { return null; }

        @Override
        public LiveData<List<TelemetryEntity>> getHistoryForUser(long userId, long fromTimestamp) { return null; }

        @Override
        public List<TelemetryEntity> getHistoryForUserSync(long userId, long fromTimestamp) { return Collections.emptyList(); }

        @Override
        public LiveData<TelemetryEntity> getLatestTelemetryForUserInNetwork(long userId, String networkId) { return null; }

        @Override
        public LiveData<List<TelemetryEntity>> getHistoryForUserInNetwork(long userId, String networkId, long fromTimestamp) { return null; }

        @Override
        public List<TelemetryEntity> getHistoryForUserInNetworkSync(long userId, String networkId, long fromTimestamp) { return Collections.emptyList(); }

        @Override
        public int deleteOlderThan(long cutoffTimestampSec) { return 0; }
    }
}
