package com.example.mobile_embedded_system.transport;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;

import com.example.mobile_embedded_system.data.TelemetryRepository;
import com.example.mobile_embedded_system.data.local.TelemetryDao;
import com.example.mobile_embedded_system.data.local.TelemetryEntity;
import com.example.mobile_embedded_system.data.model.LMashPayload;
import com.example.mobile_embedded_system.data.model.PacketDiagnosticsModel;
import com.example.mobile_embedded_system.domain.TacticalCommand;
import com.example.mobile_embedded_system.domain.orders.CommandSequencer;
import com.example.mobile_embedded_system.domain.orders.SequenceStore;
import com.example.mobile_embedded_system.security.CryptoAlgorithm;
import com.example.mobile_embedded_system.security.CryptoErrorCode;
import com.example.mobile_embedded_system.security.CryptoException;
import com.example.mobile_embedded_system.security.FakeKeyBackend;
import com.example.mobile_embedded_system.security.KeyStoreManager;
import com.example.mobile_embedded_system.security.NetworkKeyStore;
import com.example.mobile_embedded_system.transport.DirectConnectionManager.DirectError;
import com.example.mobile_embedded_system.transport.DirectConnectionManager.FrameReader;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Тестирование прямого Wi-Fi подключения к Edge-устройству (US-11, AC-07): обрамление и конверты по
 * protocol/spec/direct-v1.md, отладочный путь стенда и исходящие команды.
 */
public class DirectConnectionManagerTest {

    private static final String NET = "mesh-a";
    private static final long KEY_ID = 0x55AABBCCDDEEFF00L;
    private static final long DEVICE = 430572065L;
    private static final byte[] NO_AAD = new byte[0];
    private static final int ENVELOPE = DirectConnectionManager.ENVELOPE_SIZE;

    private DirectConnectionManager directManager;
    private MockTelemetryDao mockDao;
    private KeyStoreManager receiverKeys;
    private KeyStoreManager senderKeys;
    private PacketDiagnosticsModel diagnosticsModel;
    private MemorySequenceStore sequenceStore;

    @Before
    public void setUp() throws Exception {
        mockDao = new MockTelemetryDao();
        diagnosticsModel = new PacketDiagnosticsModel();
        sequenceStore = new MemorySequenceStore();

        byte[] rawKey = new byte[16];
        for (int i = 0; i < 16; i++) rawKey[i] = (byte) (i + 1);
        receiverKeys = keyStoreWith(NET, KEY_ID, rawKey);
        senderKeys = keyStoreWith(NET, KEY_ID, rawKey);

        ExecutorService directExecutor = new AbstractExecutorService() {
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
        };

        TelemetryRepository repository = new TelemetryRepository(mockDao, directExecutor);
        directManager = new DirectConnectionManager(repository, receiverKeys, diagnosticsModel,
                new CommandSequencer(sequenceStore));
    }

    @After
    public void tearDown() {
        directManager.disconnect();
    }

    // ---------- Отладочный путь стенда (открытый LMash, без конверта): поведение не менялось ----------

    @Test
    public void testProcessDirectIncomingPacketInsertsToRepository() {
        LMashPayload payload = new LMashPayload();
        payload.setMessageType(LMashPayload.MSG_TELEMETRY);
        payload.setDeviceSerial(554433L);
        payload.setSequence(10L);
        payload.setUserId(1003L);
        payload.setLatitudeE7((int) (59.9342802 * 1e7));
        payload.setLongitudeE7((int) (30.3350986 * 1e7));
        payload.setPulseBpm(85);
        payload.setTemperatureX100((short) 3660);

        byte[] packet = payload.toBytes();
        directManager.processDirectIncomingPacket(packet);

        assertEquals(1, mockDao.inserted.size());
        TelemetryEntity saved = mockDao.inserted.get(0);
        assertEquals(554433L, saved.deviceSerial);
        assertEquals(10L, saved.sequence);
        assertEquals(1003L, saved.userId);
        assertEquals(1L, diagnosticsModel.getDirectWifiPacketsCount());
    }

    @Test
    public void testDirectConnectionInMemDeduplication() {
        byte[] packet = telemetry(554433L, 15L).toBytes();
        directManager.processDirectIncomingPacket(packet);
        assertEquals(1, mockDao.inserted.size());

        // Повторная доставка того же пакета по прямому соединению (AC-07.3)
        directManager.processDirectIncomingPacket(packet);
        assertEquals(1, mockDao.inserted.size());
        assertEquals(1L, diagnosticsModel.getDuplicatesDroppedCount());
    }

    @Test
    public void testDirectIncomingPacketWithExpiredTtlDropped() {
        LMashPayload payload = telemetry(554433L, 20L);
        payload.setTtl((byte) 0);

        directManager.processDirectIncomingPacket(payload.toBytes());

        assertEquals(0, mockDao.inserted.size());
    }

    @Test
    public void wireErrorFrameIsCountedAndNotStoredButValidFrameIsStored() throws IOException {
        long malformedBefore = diagnosticsModel.getMalformedPacketsCount();

        directManager.processDirectIncomingPacket(wireOf("lmash-errors/unsupported-version.json"));

        assertEquals(0, mockDao.inserted.size());
        assertEquals(malformedBefore + 1, diagnosticsModel.getMalformedPacketsCount());

        directManager.processDirectIncomingPacket(wireOf("telemetry-v1.json"));

        assertEquals(1, mockDao.inserted.size());
    }

    // ---------- FrameReader: векторы direct/direct-v1.json ----------

    @Test
    public void directVectorsGiveExpectedMessagesErrorAndPendingWhenFedAtOnce() throws IOException {
        List<Vector> vectors = loadVectors();
        assertEquals("в direct-v1.json ожидалось 6 случаев", 6, vectors.size());

        for (Vector v : vectors) {
            FrameReader reader = new FrameReader();
            List<String> got = hexes(reader.feed(v.stream));
            assertEquals(v.name + ": messages", v.messages, got);
            assertEquals(v.name + ": error", v.error, errorName(reader));
            assertEquals(v.name + ": pendingBytes", v.pendingBytes, reader.pendingBytes());
        }
    }

    @Test
    public void directVectorsGiveSameResultWhenFedByteByByte() throws IOException {
        for (Vector v : loadVectors()) {
            FrameReader reader = new FrameReader();
            List<String> got = new ArrayList<>();
            for (byte b : v.stream) {
                got.addAll(hexes(reader.feed(new byte[]{b})));
            }
            assertEquals(v.name + ": messages", v.messages, got);
            assertEquals(v.name + ": error", v.error, errorName(reader));
            assertEquals(v.name + ": pendingBytes", v.pendingBytes, reader.pendingBytes());
        }
    }

    @Test
    public void twoEnvelopesSplitAtEveryPositionAreReassembled() throws IOException {
        Vector two = vectorNamed("two-envelopes");
        for (int split = 1; split < two.stream.length; split++) {
            FrameReader reader = new FrameReader();
            List<String> got = new ArrayList<>();
            got.addAll(hexes(reader.feed(Arrays.copyOfRange(two.stream, 0, split))));
            got.addAll(hexes(reader.feed(Arrays.copyOfRange(two.stream, split, two.stream.length))));
            assertEquals("разрез на " + split, two.messages, got);
            assertNull("разрез на " + split, reader.getError());
            assertEquals("разрез на " + split, 0, reader.pendingBytes());
        }
    }

    @Test
    public void coalescedFramesInOneReadAreSplitInOrder() {
        byte[][] bodies = {filled(1), filled(2), filled(3)};
        byte[] stream = concat(DirectConnectionManager.frame(bodies[0]),
                DirectConnectionManager.frame(bodies[1]), DirectConnectionManager.frame(bodies[2]));

        FrameReader reader = new FrameReader();
        List<byte[]> got = reader.feed(stream);

        assertEquals(3, got.size());
        for (int i = 0; i < 3; i++) {
            assertArrayEquals("тело " + i, bodies[i], got.get(i));
        }
        assertNull(reader.getError());
        assertEquals(0, reader.pendingBytes());
    }

    @Test
    public void zeroLengthIsBadLengthEvenWhenHeaderArrivesInTwoReads() {
        FrameReader reader = new FrameReader();

        assertTrue(reader.feed(new byte[]{0x00}).isEmpty());
        assertNull(reader.getError());
        assertEquals(1, reader.pendingBytes());

        assertTrue(reader.feed(new byte[]{0x00}).isEmpty());
        assertEquals(DirectError.BAD_LENGTH, reader.getError());
    }

    @Test
    public void lengthsOtherThan92And54AreBadLengthFromHeaderAlone() {
        int[] lengths = {1, 53, 55, 91, 93, 0x0100, 0xFFFF};
        for (int length : lengths) {
            FrameReader reader = new FrameReader();
            reader.feed(new byte[]{(byte) (length >>> 8), (byte) length});
            assertEquals("длина " + length, DirectError.BAD_LENGTH, reader.getError());
        }
    }

    @Test
    public void length54IsPlaintextForbiddenFromHeaderAlone() {
        FrameReader reader = new FrameReader();

        reader.feed(new byte[]{0x00, 0x36});

        assertEquals(DirectError.PLAINTEXT_FORBIDDEN, reader.getError());
    }

    @Test
    public void nothingIsDeliveredAfterAnError() {
        FrameReader reader = new FrameReader();
        reader.feed(new byte[]{0x00, 0x00});
        assertEquals(DirectError.BAD_LENGTH, reader.getError());

        assertTrue(reader.feed(DirectConnectionManager.frame(filled(9))).isEmpty());
        assertEquals(DirectError.BAD_LENGTH, reader.getError());
        assertEquals(0, reader.pendingBytes());
    }

    @Test
    public void validFrameBeforeErrorInSameReadIsStillDelivered() {
        byte[] stream = concat(DirectConnectionManager.frame(filled(5)), new byte[]{0x00, 0x00});

        FrameReader reader = new FrameReader();
        List<byte[]> got = reader.feed(stream);

        assertEquals(1, got.size());
        assertArrayEquals(filled(5), got.get(0));
        assertEquals(DirectError.BAD_LENGTH, reader.getError());
    }

    // ---------- processDirectBody: конверт, ключ сети, AAD ----------

    @Test
    public void testDirectIncomingEncryptedPacketDecryptedSuccessfully() throws Exception {
        byte[] body = sealed(senderKeys, KEY_ID, NO_AAD, telemetry(991122L, 55L).toBytes());
        assertEquals(ENVELOPE, body.length);

        DirectError result = directManager.processDirectBody(body);

        assertNull(result);
        assertEquals(1, mockDao.inserted.size());
        TelemetryEntity saved = mockDao.inserted.get(0);
        assertEquals(991122L, saved.deviceSerial);
        assertEquals(55L, saved.sequence);
        assertEquals(NET, saved.networkId);
        assertEquals(0L, diagnosticsModel.getDecryptionErrorsCount());
        assertEquals(1L, diagnosticsModel.getDirectWifiPacketsCount());
    }

    @Test
    public void duplicateEnvelopeIsStoredOnce() throws Exception {
        byte[] first = sealed(senderKeys, KEY_ID, NO_AAD, telemetry(991122L, 56L).toBytes());
        // Тот же логический кадр, другой IV: у конвертов разные байты, дедупликация идёт по (serial, sequence).
        byte[] second = sealed(senderKeys, KEY_ID, NO_AAD, telemetry(991122L, 56L).toBytes());
        assertFalse(Arrays.equals(first, second));

        assertNull(directManager.processDirectBody(first));
        assertNull(directManager.processDirectBody(second));

        assertEquals(1, mockDao.inserted.size());
        assertEquals(1L, diagnosticsModel.getDuplicatesDroppedCount());
    }

    @Test
    public void plaintext54ByteBodyIsRejectedAsPlaintextForbidden() {
        DirectError result = directManager.processDirectBody(telemetry(554433L, 1L).toBytes());

        assertEquals(DirectError.PLAINTEXT_FORBIDDEN, result);
        assertEquals(0, mockDao.inserted.size());
        assertEquals(1L, diagnosticsModel.getMalformedPacketsCount());
        assertEquals(0L, diagnosticsModel.getTotalPacketsReceived());
    }

    @Test
    public void bodiesOfWrongLengthAreBadLength() {
        for (int length : new int[]{0, 1, 91, 93, 200}) {
            assertEquals("длина " + length, DirectError.BAD_LENGTH, directManager.processDirectBody(new byte[length]));
        }
        assertEquals(DirectError.BAD_LENGTH, directManager.processDirectBody(null));
        assertEquals(0, mockDao.inserted.size());
    }

    @Test
    public void unknownKeyIdInEnvelopeIsUnknownKey() throws Exception {
        long otherKeyId = 9L;
        byte[] body = sealed(senderKeys, KEY_ID, NO_AAD, telemetry(991122L, 57L).toBytes());
        // keyId в заголовке (байты 1–8, little-endian) подменён на ключ, которого у получателя нет
        ByteBuffer.wrap(body, 1, 8).order(ByteOrder.LITTLE_ENDIAN).putLong(otherKeyId);

        assertEquals(DirectError.UNKNOWN_KEY, directManager.processDirectBody(body));
        assertEquals(0, mockDao.inserted.size());
        assertEquals(1L, diagnosticsModel.getDecryptionErrorsCount());
    }

    @Test
    public void keyIsScopedToNetworkSoOtherNetworkCannotOpenIt() throws Exception {
        byte[] body = sealed(senderKeys, KEY_ID, NO_AAD, telemetry(991122L, 58L).toBytes());

        directManager.setNetworkRoot("mesh-b");

        assertEquals(DirectError.UNKNOWN_KEY, directManager.processDirectBody(body));
        assertEquals(0, mockDao.inserted.size());
    }

    @Test
    public void wrongKeyMaterialUnderSameKeyIdIsAuthenticationFailed() throws Exception {
        byte[] otherRaw = new byte[16];
        Arrays.fill(otherRaw, (byte) 0x7F);
        KeyStoreManager wrongKeys = keyStoreWith(NET, KEY_ID, otherRaw);
        byte[] body = sealed(wrongKeys, KEY_ID, NO_AAD, telemetry(991122L, 59L).toBytes());

        assertEquals(DirectError.AUTHENTICATION_FAILED, directManager.processDirectBody(body));
        assertEquals(0, mockDao.inserted.size());
        assertEquals(1L, diagnosticsModel.getDecryptionErrorsCount());
    }

    @Test
    public void tamperedCiphertextAndNonEmptyAadAreAuthenticationFailed() throws Exception {
        byte[] tampered = sealed(senderKeys, KEY_ID, NO_AAD, telemetry(991122L, 60L).toBytes());
        tampered[40] ^= 0x01;
        assertEquals(DirectError.AUTHENTICATION_FAILED, directManager.processDirectBody(tampered));

        // AAD по envelope-v1 пуст: конверт, запечатанный с непустым AAD, не должен открываться
        byte[] withAad = sealed(senderKeys, KEY_ID, new byte[]{1, 2, 3}, telemetry(991122L, 61L).toBytes());
        assertEquals(DirectError.AUTHENTICATION_FAILED, directManager.processDirectBody(withAad));

        assertEquals(0, mockDao.inserted.size());
    }

    @Test
    public void badIvLengthIsDecryptionFailedAndNonEnvelopeFlagToo() throws Exception {
        byte[] badIv = sealed(senderKeys, KEY_ID, NO_AAD, telemetry(991122L, 62L).toBytes());
        badIv[9] = 16;
        assertEquals(DirectError.DECRYPTION_FAILED, directManager.processDirectBody(badIv));

        byte[] badFlag = sealed(senderKeys, KEY_ID, NO_AAD, telemetry(991122L, 63L).toBytes());
        badFlag[0] = 0x00;
        assertEquals(DirectError.DECRYPTION_FAILED, directManager.processDirectBody(badFlag));

        assertEquals(0, mockDao.inserted.size());
    }

    @Test
    public void lmashWireErrorInsideValidEnvelopeIsCountedWithoutClosingConnection() throws Exception {
        byte[] badVersion = sealed(senderKeys, KEY_ID, NO_AAD, wireOf("lmash-errors/unsupported-version.json"));

        // null: соединение не закрывается, ошибка нагрузки LMash — не ошибка обрамления или конверта
        assertNull(directManager.processDirectBody(badVersion));
        assertEquals(0, mockDao.inserted.size());
        assertEquals(1L, diagnosticsModel.getMalformedPacketsCount());

        assertNull(directManager.processDirectBody(sealed(senderKeys, KEY_ID, NO_AAD, wireOf("telemetry-v1.json"))));
        assertEquals(1, mockDao.inserted.size());
    }

    // ---------- Реальный сокет: обрамление, закрытие, стенд, исходящие команды ----------

    @Test
    public void realPathReassemblesSplitFrameAndSplitsCoalescedFrames() throws Exception {
        byte[] first = DirectConnectionManager.frame(sealed(senderKeys, KEY_ID, NO_AAD, telemetry(1L, 100L).toBytes()));
        byte[] second = DirectConnectionManager.frame(sealed(senderKeys, KEY_ID, NO_AAD, telemetry(1L, 101L).toBytes()));
        byte[] third = DirectConnectionManager.frame(sealed(senderKeys, KEY_ID, NO_AAD, telemetry(1L, 102L).toBytes()));

        try (EdgeServer server = new EdgeServer()) {
            Events events = new Events();
            directManager.connect("127.0.0.1", server.port(), events);
            Socket peer = server.peer();
            assertTrue(events.connected.await(5, TimeUnit.SECONDS));

            peer.setTcpNoDelay(true);
            peer.getOutputStream().write(first, 0, 1);
            peer.getOutputStream().flush();
            peer.getOutputStream().write(first, 1, 40);
            peer.getOutputStream().flush();
            // остаток первого кадра, весь второй и третий — одной записью (склейка)
            peer.getOutputStream().write(concat(Arrays.copyOfRange(first, 41, first.length), second, third));
            peer.getOutputStream().flush();
            peer.close();

            assertTrue(events.finished.await(5, TimeUnit.SECONDS));
        }

        assertEquals(3, mockDao.inserted.size());
        List<Long> sequences = new ArrayList<>();
        for (TelemetryEntity e : mockDao.inserted) sequences.add(e.sequence);
        assertEquals(Arrays.asList(100L, 101L, 102L), sequences);
    }

    @Test
    public void realPathClosesConnectionOnPlaintextFrame() throws Exception {
        try (EdgeServer server = new EdgeServer()) {
            Events events = new Events();
            directManager.connect("127.0.0.1", server.port(), events);
            Socket peer = server.peer();
            assertTrue(events.connected.await(5, TimeUnit.SECONDS));

            // кадр стенда: u16 = 54 и открытый LMash. На реальном пути это запрещено
            peer.getOutputStream().write(DirectConnectionManager.frame(telemetry(1L, 200L).toBytes()));
            peer.getOutputStream().flush();

            assertTrue(events.finished.await(5, TimeUnit.SECONDS));
            assertNotNull(events.error);
            assertTrue(events.error, events.error.contains("PLAINTEXT_FORBIDDEN"));
            assertTrue("клиент должен закрыть соединение", server.closedByClient(peer));
        }
        assertEquals(0, mockDao.inserted.size());
        assertFalse(directManager.isConnected());
    }

    @Test
    public void realPathClosesConnectionOnBadLengthAfterValidFrame() throws Exception {
        byte[] valid = DirectConnectionManager.frame(sealed(senderKeys, KEY_ID, NO_AAD, telemetry(1L, 300L).toBytes()));

        try (EdgeServer server = new EdgeServer()) {
            Events events = new Events();
            directManager.connect("127.0.0.1", server.port(), events);
            Socket peer = server.peer();
            assertTrue(events.connected.await(5, TimeUnit.SECONDS));

            peer.getOutputStream().write(concat(valid, new byte[]{0x00, 0x00}));
            peer.getOutputStream().flush();

            assertTrue(events.finished.await(5, TimeUnit.SECONDS));
            assertNotNull(events.error);
            assertTrue(events.error, events.error.contains("BAD_LENGTH"));
            assertTrue(server.closedByClient(peer));
        }
        // валидный кадр до ошибки обработан
        assertEquals(1, mockDao.inserted.size());
        assertEquals(300L, mockDao.inserted.get(0).sequence);
    }

    @Test
    public void realPathClosesConnectionOnWrongKey() throws Exception {
        byte[] otherRaw = new byte[16];
        Arrays.fill(otherRaw, (byte) 0x42);
        KeyStoreManager wrongKeys = keyStoreWith(NET, KEY_ID, otherRaw);
        byte[] frame = DirectConnectionManager.frame(sealed(wrongKeys, KEY_ID, NO_AAD, telemetry(1L, 400L).toBytes()));

        try (EdgeServer server = new EdgeServer()) {
            Events events = new Events();
            directManager.connect("127.0.0.1", server.port(), events);
            Socket peer = server.peer();
            assertTrue(events.connected.await(5, TimeUnit.SECONDS));

            peer.getOutputStream().write(frame);
            peer.getOutputStream().flush();

            assertTrue(events.finished.await(5, TimeUnit.SECONDS));
            assertTrue(events.error, events.error != null && events.error.contains("AUTHENTICATION_FAILED"));
            assertTrue(server.closedByClient(peer));
        }
        assertEquals(0, mockDao.inserted.size());
    }

    @Test
    public void standPathStillAcceptsPlainFrameOnLoopback() throws Exception {
        try (EdgeServer server = new EdgeServer()) {
            Events events = new Events();
            directManager.connectStandTelemetry(server.port(), events);
            Socket peer = server.peer();
            assertTrue(events.connected.await(5, TimeUnit.SECONDS));

            peer.getOutputStream().write(DirectConnectionManager.frame(telemetry(554433L, 500L).toBytes()));
            peer.getOutputStream().flush();
            peer.close();

            assertTrue(events.finished.await(5, TimeUnit.SECONDS));
        }
        assertEquals(1, mockDao.inserted.size());
        assertEquals(500L, mockDao.inserted.get(0).sequence);
    }

    @Test
    public void standPathStillRejectsFrameThatIsNot54Bytes() throws Exception {
        try (EdgeServer server = new EdgeServer()) {
            Events events = new Events();
            directManager.connectStandTelemetry(server.port(), events);
            Socket peer = server.peer();
            assertTrue(events.connected.await(5, TimeUnit.SECONDS));

            peer.getOutputStream().write(DirectConnectionManager.frame(filled(7)));
            peer.getOutputStream().flush();

            assertTrue(events.finished.await(5, TimeUnit.SECONDS));
            assertNotNull(events.error);
            assertTrue(events.error, events.error.contains("Некорректная длина кадра телеметрии стенда"));
        }
        assertEquals(0, mockDao.inserted.size());
    }

    @Test
    public void commandIsSentEncryptedFramedAndNumberedBySequencer() throws Exception {
        try (EdgeServer server = new EdgeServer()) {
            Events events = new Events();
            directManager.connect("127.0.0.1", server.port(), events);
            Socket peer = server.peer();
            assertTrue(events.connected.await(5, TimeUnit.SECONDS));
            peer.setSoTimeout(5000);
            DataInputStream in = new DataInputStream(peer.getInputStream());
            TacticalCommand command = TacticalCommand.createCheckIn(1003L);

            // keyId не задан: открытый LMash не уходит, номер не расходуется
            assertFalse(directManager.sendCommandDirect(command, 42L, DEVICE));
            assertEquals(0L, sequenceStore.lastOutbound(NET));

            directManager.setCommandKeyId(KEY_ID);
            assertTrue(directManager.sendCommandDirect(command, 42L, DEVICE));
            assertTrue(directManager.sendCommandDirect(command, 42L, DEVICE));

            byte[] stream = new byte[2 * (2 + ENVELOPE)];
            in.readFully(stream);
            List<byte[]> bodies = new FrameReader().feed(stream);
            assertEquals(2, bodies.size());

            long[] sequences = new long[2];
            for (int i = 0; i < 2; i++) {
                byte[] body = bodies.get(i);
                assertEquals(ENVELOPE, body.length);
                assertEquals(0x01, body[0]);
                assertEquals(KEY_ID, ByteBuffer.wrap(body, 1, 8).order(ByteOrder.LITTLE_ENDIAN).getLong());
                byte[] plain = senderKeys.decrypt(NET, KEY_ID, Arrays.copyOfRange(body, 9, body.length), NO_AAD);
                assertNull(LMashPayload.wireError(plain));
                LMashPayload payload = LMashPayload.fromBytes(plain);
                assertTrue(payload.isCommand());
                assertEquals(LMashPayload.CMD_CHECK_IN, payload.getCommandType());
                assertEquals("Edge сверяет адресата с серийным номером устройства, а не с номером бойца",
                        DEVICE, payload.getDestinationId());
                sequences[i] = payload.getSequence();
            }
            assertEquals(1L, sequences[0]);
            assertEquals(2L, sequences[1]);
            assertEquals(2L, sequenceStore.lastOutbound(NET));
            assertFalse("разные IV: конверты не совпадают", Arrays.equals(bodies.get(0), bodies.get(1)));
        }
    }

    @Test
    public void commandIsNotSentWithoutConnectionAndSequenceExhaustionFailsClosed() throws Exception {
        TacticalCommand command = TacticalCommand.createReturn(1003L);
        directManager.setCommandKeyId(KEY_ID);
        assertFalse(directManager.sendCommandDirect(command, 42L, DEVICE));

        sequenceStore.setLastOutbound(NET, CommandSequencer.MAX_SEQUENCE);
        try {
            directManager.buildCommandFrame(command, 42L, DEVICE, KEY_ID);
            fail("ожидалось SEQUENCE_EXHAUSTED");
        } catch (CommandSequencer.SequenceException e) {
            assertEquals(CommandSequencer.Reason.SEQUENCE_EXHAUSTED, e.getReason());
        }
    }

    @Test
    public void commandWithoutDeviceSerialIsNotBuiltAndSpendsNoSequence() throws Exception {
        directManager.setCommandKeyId(KEY_ID);
        try {
            directManager.buildCommandFrame(TacticalCommand.createCheckIn(1003L), 42L, 0L, KEY_ID);
            fail("ожидалось IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertEquals(0L, sequenceStore.lastOutbound(NET));
        }
    }

    @Test
    public void commandWithUnknownKeyIsNotBuiltAsPlaintext() throws Exception {
        try {
            directManager.buildCommandFrame(TacticalCommand.createCheckIn(1003L), 42L, DEVICE, 12345L);
            fail("ожидалась CryptoException UNKNOWN_KEY");
        } catch (CryptoException e) {
            assertEquals(CryptoErrorCode.UNKNOWN_KEY, e.getErrorCode());
        }
    }

    // ---------- Помощники ----------

    private static KeyStoreManager keyStoreWith(String networkId, long keyId, byte[] raw) throws Exception {
        NetworkKeyStore store = new NetworkKeyStore(new FakeKeyBackend(), new FakeKeyBackend.MemoryBlobStore());
        KeyStoreManager manager = new KeyStoreManager(store);
        manager.importNetworkKey(networkId, keyId, CryptoAlgorithm.AES_128_GCM, raw);
        return manager;
    }

    /** Тело direct-v1: [0x01][keyId LE][ivLen][iv][шифротекст + тег] — собирается независимо от кода менеджера. */
    private static byte[] sealed(KeyStoreManager keys, long keyId, byte[] aad, byte[] plain) throws Exception {
        byte[] encrypted = keys.encrypt(NET, keyId, plain, aad);
        ByteBuffer envelope = ByteBuffer.allocate(1 + 8 + encrypted.length).order(ByteOrder.LITTLE_ENDIAN);
        envelope.put((byte) 0x01);
        envelope.putLong(keyId);
        envelope.put(encrypted);
        return envelope.array();
    }

    private static LMashPayload telemetry(long serial, long sequence) {
        LMashPayload payload = new LMashPayload();
        payload.setMessageType(LMashPayload.MSG_TELEMETRY);
        payload.setDeviceSerial(serial);
        payload.setSequence(sequence);
        payload.setUserId(1003L);
        return payload;
    }

    private static byte[] filled(int value) {
        byte[] body = new byte[ENVELOPE];
        Arrays.fill(body, (byte) value);
        return body;
    }

    private static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] part : parts) total += part.length;
        byte[] out = new byte[total];
        int pos = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, pos, part.length);
            pos += part.length;
        }
        return out;
    }

    private static String errorName(FrameReader reader) {
        return reader.getError() == null ? null : reader.getError().name();
    }

    private static List<String> hexes(List<byte[]> bodies) {
        List<String> out = new ArrayList<>();
        for (byte[] body : bodies) out.add(toHex(body));
        return out;
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b & 0xFF));
        return sb.toString();
    }

    private static byte[] fromHex(String hex) {
        byte[] bytes = new byte[hex.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return bytes;
    }

    private static String readVector(String relativePath) throws IOException {
        String dir = System.getProperty("protocolVectors");
        assertNotNull("Не задано системное свойство protocolVectors", dir);
        return new String(Files.readAllBytes(new File(dir, relativePath).toPath()), StandardCharsets.UTF_8);
    }

    private static byte[] wireOf(String relativePath) throws IOException {
        Matcher matcher = Pattern.compile("\"wireHex\"\\s*:\\s*\"([0-9a-fA-F]+)\"").matcher(readVector(relativePath));
        assertTrue(relativePath + ": нет wireHex", matcher.find());
        return fromHex(matcher.group(1));
    }

    private static final class Vector {
        String name;
        byte[] stream;
        List<String> messages = new ArrayList<>();
        String error;
        int pendingBytes;
    }

    private static Vector vectorNamed(String name) throws IOException {
        for (Vector v : loadVectors()) {
            if (v.name.equals(name)) return v;
        }
        throw new AssertionError("нет вектора " + name);
    }

    /** Файл — массив плоских объектов без вложенных объектов, поэтому достаточно regex (org.json на JVM — заглушка). */
    private static List<Vector> loadVectors() throws IOException {
        Matcher objects = Pattern.compile("\\{[^{}]*\\}").matcher(readVector("direct/direct-v1.json"));
        List<Vector> vectors = new ArrayList<>();
        while (objects.find()) {
            String text = objects.group();
            Vector v = new Vector();
            v.name = group(text, "\"name\"\\s*:\\s*\"([^\"]*)\"");
            v.stream = fromHex(group(text, "\"streamHex\"\\s*:\\s*\"([0-9a-fA-F]*)\""));
            v.pendingBytes = Integer.parseInt(group(text, "\"pendingBytes\"\\s*:\\s*(\\d+)"));
            Matcher error = Pattern.compile("\"error\"\\s*:\\s*(null|\"([A-Z_]+)\")").matcher(text);
            assertTrue(v.name + ": нет error", error.find());
            v.error = error.group(2);
            Matcher messages = Pattern.compile("\"messagesHex\"\\s*:\\s*\\[([^\\]]*)\\]").matcher(text);
            assertTrue(v.name + ": нет messagesHex", messages.find());
            Matcher item = Pattern.compile("\"([0-9a-fA-F]+)\"").matcher(messages.group(1));
            while (item.find()) v.messages.add(item.group(1).toLowerCase());
            vectors.add(v);
        }
        return vectors;
    }

    private static String group(String text, String regex) {
        Matcher matcher = Pattern.compile(regex).matcher(text);
        assertTrue("нет поля по шаблону " + regex, matcher.find());
        return matcher.group(1);
    }

    /** Loopback-сервер на месте Edge: принимает одно соединение. */
    private static final class EdgeServer implements AutoCloseable {
        private final ServerSocket server;
        private final CompletableFuture<Socket> accepted = new CompletableFuture<>();

        EdgeServer() throws IOException {
            server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
            Thread acceptor = new Thread(() -> {
                try {
                    accepted.complete(server.accept());
                } catch (IOException e) {
                    accepted.completeExceptionally(e);
                }
            });
            acceptor.setDaemon(true);
            acceptor.start();
        }

        int port() {
            return server.getLocalPort();
        }

        Socket peer() throws Exception {
            return accepted.get(5, TimeUnit.SECONDS);
        }

        /** true, если клиент закрыл соединение (EOF или сброс); таймаут чтения — нет. */
        boolean closedByClient(Socket peer) throws IOException {
            peer.setSoTimeout(5000);
            try {
                return peer.getInputStream().read() < 0;
            } catch (SocketTimeoutException e) {
                return false;
            } catch (SocketException e) {
                return true;
            }
        }

        @Override
        public void close() throws IOException {
            if (accepted.isDone() && !accepted.isCompletedExceptionally()) {
                accepted.getNow(null).close();
            }
            server.close();
        }
    }

    private static final class Events implements DirectConnectionManager.ConnectionCallback {
        final CountDownLatch connected = new CountDownLatch(1);
        final CountDownLatch finished = new CountDownLatch(1);
        volatile String error;
        volatile String disconnected;

        @Override
        public void onConnected() {
            connected.countDown();
        }

        @Override
        public void onDisconnected(String reason) {
            disconnected = reason;
            finished.countDown();
        }

        @Override
        public void onError(String message) {
            error = message;
            finished.countDown();
        }
    }

    private static final class MemorySequenceStore implements SequenceStore {
        private final Map<String, Long> outbound = new HashMap<>();

        @Override
        public long highWater(String networkId, String source) {
            return 0L;
        }

        @Override
        public void setHighWater(String networkId, String source, long seq) {
        }

        @Override
        public synchronized long lastOutbound(String networkId) {
            Long value = outbound.get(networkId);
            return value == null ? 0L : value;
        }

        @Override
        public synchronized void setLastOutbound(String networkId, long seq) {
            outbound.put(networkId, seq);
        }
    }

    private static class MockTelemetryDao implements TelemetryDao {
        final List<TelemetryEntity> inserted = Collections.synchronizedList(new ArrayList<>());

        @Override
        public long insert(TelemetryEntity record) {
            inserted.add(record);
            return inserted.size();
        }

        @Override
        public LiveData<TelemetryEntity> getLatestTelemetryForUser(long userId) {
            return null;
        }

        @Override
        public LiveData<List<TelemetryEntity>> getHistoryForUser(long userId, long fromTimestamp) {
            return null;
        }

        @Override
        public List<TelemetryEntity> getHistoryForUserSync(long userId, long fromTimestamp) {
            return Collections.emptyList();
        }

        @Override
        public LiveData<TelemetryEntity> getLatestTelemetryForUserInNetwork(long userId, String networkId) {
            return null;
        }

        @Override
        public LiveData<List<TelemetryEntity>> getHistoryForUserInNetwork(long userId, String networkId, long fromTimestamp) {
            return null;
        }

        @Override
        public List<TelemetryEntity> getHistoryForUserInNetworkSync(long userId, String networkId, long fromTimestamp) {
            return Collections.emptyList();
        }

        @Override
        public int deleteOlderThan(long cutoffTimestampSec) {
            return 0;
        }
    }
}
