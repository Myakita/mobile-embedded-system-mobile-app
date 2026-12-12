package com.example.mobile_embedded_system.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;

import com.example.mobile_embedded_system.data.TelemetryRepository;
import com.example.mobile_embedded_system.data.local.DeviceDao;
import com.example.mobile_embedded_system.data.local.DeviceEntity;
import com.example.mobile_embedded_system.data.local.SubjectDao;
import com.example.mobile_embedded_system.data.local.SubjectEntity;
import com.example.mobile_embedded_system.data.local.TelemetryDao;
import com.example.mobile_embedded_system.data.local.TelemetryEntity;
import com.example.mobile_embedded_system.data.model.LMashPayload;
import com.example.mobile_embedded_system.domain.TacticalCommand;
import com.example.mobile_embedded_system.domain.network.MqttTopicBuilder;
import com.example.mobile_embedded_system.domain.orders.CommandSequencer;
import com.example.mobile_embedded_system.domain.orders.ReplayGuard;
import com.example.mobile_embedded_system.domain.orders.SequenceStore;
import com.example.mobile_embedded_system.security.CryptoAlgorithm;
import com.example.mobile_embedded_system.security.CryptoErrorCode;
import com.example.mobile_embedded_system.security.CryptoException;
import com.example.mobile_embedded_system.security.FakeKeyBackend;
import com.example.mobile_embedded_system.security.KeyStoreManager;
import com.example.mobile_embedded_system.security.NetworkKeyStore;
import com.example.mobile_embedded_system.transport.MqttTransportManager.DropReason;
import com.example.mobile_embedded_system.transport.MqttTransportManager.IncomingCommand;

import org.junit.Before;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Конвейер входящих кадров MQTT после усиления: привязка до дедупа, защищённая сеть, командная ветка бойца
 * (ключ сети, адресат, повтор, устаревшая метка), исходящая команда (шифрование, топик по serial, общий sequence).
 */
public class MqttTransportManagerCommandTest {

    private static final String NET = "mesh-a";
    private static final long KEY_ID = 7L;
    private static final long OWN_SERIAL = 0x19AA0221L;
    private static final long COMMANDER = 1001L;
    private static final long NOW_MS = 1_700_000_000_000L;
    private static final long NOW_SEC = NOW_MS / 1000L;
    private static final byte[] NO_AAD = new byte[0];

    private KeyStoreManager keys;
    private MapSequenceStore sequenceStore;
    private final List<IncomingCommand> received = new ArrayList<>();

    @Before
    public void setUp() throws Exception {
        keys = new KeyStoreManager(new NetworkKeyStore(new FakeKeyBackend(), new FakeKeyBackend.MemoryBlobStore()));
        keys.importNetworkKey(NET, KEY_ID, CryptoAlgorithm.AES_256_GCM, material(1));
        sequenceStore = new MapSequenceStore();
    }

    private static byte[] material(int seed) {
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) key[i] = (byte) (seed * 31 + i);
        return key;
    }

    private static TelemetryRepository lenientRepository() {
        return new TelemetryRepository(new MockTelemetryDao(), new DirectExecutor());
    }

    /** Боец: принимает команды на OWN_SERIAL, replay-guard на фиксированных часах и общем хранилище. */
    private MqttTransportManager fighter(TelemetryRepository repository, SequenceStore store) {
        MqttTransportManager manager = new MqttTransportManager(repository, keys);
        manager.setOwnSerial(OWN_SERIAL);
        manager.setCommandListener(received::add);
        manager.setReplayGuard(new ReplayGuard(store, () -> NOW_MS));
        return manager;
    }

    private static LMashPayload command(long seq, long tsSec, long source, long destination, int type) {
        LMashPayload payload = LMashPayload.createCommand(seq, tsSec, source, source, destination, type);
        payload.setLatitudeE7(550000000);
        payload.setLongitudeE7(370000000);
        return payload;
    }

    private static LMashPayload telemetry(long serial, long seq, long userId) {
        LMashPayload payload = new LMashPayload();
        payload.setMessageType(LMashPayload.MSG_TELEMETRY);
        payload.setDeviceSerial(serial);
        payload.setSequence(seq);
        payload.setUserId(userId);
        payload.setTimestamp(NOW_SEC);
        payload.setPulseBpm(80);
        return payload;
    }

    /** Конверт v1 собран здесь независимо от менеджера: [0x01][keyId LE][ivLen][iv][шифротекст+тег]. */
    private byte[] envelope(String encryptNetwork, long encryptKeyId, long headerKeyId, byte[] plain) throws Exception {
        byte[] encrypted = keys.encrypt(encryptNetwork, encryptKeyId, plain, NO_AAD);
        ByteBuffer buffer = ByteBuffer.allocate(1 + 8 + encrypted.length).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put((byte) 0x01);
        buffer.putLong(headerKeyId);
        buffer.put(encrypted);
        return buffer.array();
    }

    private byte[] encrypted(LMashPayload payload) throws Exception {
        return envelope(NET, KEY_ID, KEY_ID, payload.toBytes());
    }

    // ---- привязка до дедупликации -------------------------------------------------------------

    @Test
    public void fighterDeeperThanTheCommanderStillAcceptsTheOrderTopic() {
        // Приказ публикуется в путь командира, боец живёт глубже: раньше обработчик молча отбрасывал такой топик.
        MqttTransportManager manager = fighter(lenientRepository(), new MapSequenceStore());
        manager.setNetworkConfig(NET, "mesh-a", "BN1/CO2/PL3/SQ1/1001/1002");

        assertTrue(manager.isTopicSubscribed(
                MqttTopicBuilder.buildCommandPublishTopic("mesh-a", "BN1/CO2/PL3/SQ1", OWN_SERIAL, COMMANDER)));
        assertTrue(manager.isTopicSubscribed(
                MqttTopicBuilder.buildCommandPublishTopic("mesh-a", "BN1/CO2/PL3/SQ1/1001/1002", OWN_SERIAL, COMMANDER)));
        assertFalse("чужой serial", manager.isTopicSubscribed(
                MqttTopicBuilder.buildCommandPublishTopic("mesh-a", "BN1/CO2/PL3/SQ1", OWN_SERIAL + 1, COMMANDER)));
        assertFalse("соседняя ветка", manager.isTopicSubscribed(
                MqttTopicBuilder.buildCommandPublishTopic("mesh-a", "BN1/CO2/PL4", OWN_SERIAL, COMMANDER)));
    }

    @Test
    public void deviceWithoutOwnSerialAcceptsOnlyItsSubtree() {
        MqttTransportManager manager = new MqttTransportManager(lenientRepository(), keys);
        manager.setNetworkConfig(NET, "mesh-a", "BN1/CO2");

        assertTrue(manager.isTopicSubscribed("mesh-a/BN1/CO2/telemetry/to/0000000000000001/from/0000000000000002"));
        assertFalse(manager.isTopicSubscribed(
                MqttTopicBuilder.buildCommandPublishTopic("mesh-a", "BN1", OWN_SERIAL, COMMANDER)));
    }

    @Test
    public void frameFromUnboundDeviceIsDroppedAndDoesNotPoisonDedupForTheSameFrameAfterBinding() {
        MockDeviceDao devices = new MockDeviceDao();
        MockSubjectDao subjects = new MockSubjectDao();
        MockTelemetryDao rows = new MockTelemetryDao();
        MqttTransportManager manager = new MqttTransportManager(strictRepository(rows, subjects, devices), keys);
        byte[] frame = telemetry(99881100L, 3L, 1002L).toBytes();

        manager.processIncomingMessage("t", frame);

        assertEquals("STRICT: непривязанное устройство", 0, rows.rows.size());
        assertEquals(1, manager.getDiagnosticsModel().getBindingMismatchErrorsCount());

        subjects.insert(new SubjectEntity("subj-1002", NET, 1002L, "Боец", null, "SOLDIER", null));
        devices.insert(new DeviceEntity("dev-1", NET, 99881100L, "subj-1002", 0L));
        manager.processIncomingMessage("t", frame);

        assertEquals("тот же кадр принят после привязки", 1, rows.rows.size());
        assertEquals("отброшенный кадр не должен считаться дубликатом", 0,
                manager.getDiagnosticsModel().getDuplicatesDroppedCount());
    }

    @Test
    public void forgedUserIdFrameDoesNotBlockTheGenuineFrameWithTheSameSerialAndSequence() {
        MockDeviceDao devices = new MockDeviceDao();
        MockSubjectDao subjects = new MockSubjectDao();
        MockTelemetryDao rows = new MockTelemetryDao();
        subjects.insert(new SubjectEntity("subj-1002", NET, 1002L, "Боец", null, "SOLDIER", null));
        devices.insert(new DeviceEntity("dev-1", NET, 99881100L, "subj-1002", 0L));
        MqttTransportManager manager = new MqttTransportManager(strictRepository(rows, subjects, devices), keys);

        manager.processIncomingMessage("t", telemetry(99881100L, 5L, 1003L).toBytes());
        assertEquals(0, rows.rows.size());

        manager.processIncomingMessage("t", telemetry(99881100L, 5L, 1002L).toBytes());
        assertEquals(1, rows.rows.size());
        assertEquals(1002L, rows.rows.get(0).userId);

        manager.processIncomingMessage("t", telemetry(99881100L, 5L, 1002L).toBytes());
        assertEquals("после приёма настоящий дубликат отсекается", 1, rows.rows.size());
    }

    // ---- защищённая сеть ----------------------------------------------------------------------

    @Test
    public void plaintextFrameIsDroppedInProtectedNetworkButEncryptedOneIsStored() throws Exception {
        MockTelemetryDao rows = new MockTelemetryDao();
        MqttTransportManager manager = new MqttTransportManager(
                new TelemetryRepository(rows, new DirectExecutor()), keys);
        manager.setProtectedNetwork(true);

        manager.processIncomingMessage("t", telemetry(555L, 1L, 1002L).toBytes());

        assertEquals(0, rows.rows.size());
        assertEquals(1, manager.getDroppedCount(DropReason.PLAINTEXT_IN_PROTECTED_NETWORK));

        manager.processIncomingMessage("t", encrypted(telemetry(555L, 2L, 1002L)));

        assertEquals(1, rows.rows.size());
        assertEquals(2L, rows.rows.get(0).sequence);
    }

    @Test
    public void plaintextFrameIsStillAcceptedWhenTheNetworkIsNotProtected() {
        MockTelemetryDao rows = new MockTelemetryDao();
        MqttTransportManager manager = new MqttTransportManager(
                new TelemetryRepository(rows, new DirectExecutor()), keys);

        manager.processIncomingMessage("t", telemetry(555L, 1L, 1002L).toBytes());

        assertEquals(1, rows.rows.size());
        assertEquals(0, manager.getDroppedCount(DropReason.PLAINTEXT_IN_PROTECTED_NETWORK));
    }

    // ---- командная ветка бойца ----------------------------------------------------------------

    @Test
    public void validEncryptedCommandIsDeliveredToTheListenerWithItsFields() throws Exception {
        MqttTransportManager manager = fighter(lenientRepository(), sequenceStore);

        manager.processIncomingMessage("c", encrypted(command(42L, NOW_SEC, COMMANDER, OWN_SERIAL, LMashPayload.CMD_HOLD)));

        assertEquals(1, received.size());
        IncomingCommand c = received.get(0);
        assertEquals(NET, c.getNetworkId());
        assertEquals(COMMANDER, c.getSourceUserId());
        assertEquals(COMMANDER, c.getSourceSerial());
        assertEquals(OWN_SERIAL, c.getDestinationSerial());
        assertEquals(LMashPayload.CMD_HOLD, c.getCommandType());
        assertEquals(42L, c.getSequence());
        assertEquals(NOW_SEC, c.getTimestampSec());
        assertEquals(55.0, c.getLatitude(), 1e-6);
        assertEquals(37.0, c.getLongitude(), 1e-6);
        assertEquals(1, manager.getCommandsAccepted());
    }

    @Test
    public void replayedCommandAndOlderSequenceAreDroppedAndCounted() throws Exception {
        MqttTransportManager manager = fighter(lenientRepository(), sequenceStore);
        byte[] first = encrypted(command(10L, NOW_SEC, COMMANDER, OWN_SERIAL, LMashPayload.CMD_CHECK_IN));

        manager.processIncomingMessage("c", first);
        manager.processIncomingMessage("c", first);
        manager.processIncomingMessage("c", encrypted(command(9L, NOW_SEC, COMMANDER, OWN_SERIAL, LMashPayload.CMD_RETURN)));

        assertEquals("до получателя дошла только первая", 1, received.size());
        assertEquals(2, manager.getDroppedCount(DropReason.REPLAYED_COMMAND));
        assertEquals(2, manager.getDiagnosticsModel().getDuplicatesDroppedCount());

        manager.processIncomingMessage("c", encrypted(command(11L, NOW_SEC, COMMANDER, OWN_SERIAL, LMashPayload.CMD_RETURN)));
        assertEquals(2, received.size());
    }

    @Test
    public void staleTimestampCommandIsDroppedInBothDirections() throws Exception {
        MqttTransportManager manager = fighter(lenientRepository(), sequenceStore);

        manager.processIncomingMessage("c", encrypted(command(1L, NOW_SEC - 120, COMMANDER, OWN_SERIAL, LMashPayload.CMD_HOLD)));
        manager.processIncomingMessage("c", encrypted(command(2L, NOW_SEC + 120, COMMANDER, OWN_SERIAL, LMashPayload.CMD_HOLD)));

        assertTrue(received.isEmpty());
        assertEquals(2, manager.getDroppedCount(DropReason.STALE_COMMAND));
        assertEquals("устаревший кадр не двигает high-water", 0L,
                sequenceStore.highWater(NET, MqttTopicBuilder.formatHexId(COMMANDER)));
    }

    @Test
    public void commandForAnotherSerialIsNotDeliveredAndDoesNotAdvanceTheReplayMark() throws Exception {
        MqttTransportManager manager = fighter(lenientRepository(), sequenceStore);

        manager.processIncomingMessage("c", encrypted(command(5L, NOW_SEC, COMMANDER, OWN_SERIAL + 1, LMashPayload.CMD_HOLD)));

        assertTrue(received.isEmpty());
        assertEquals(1, manager.getDroppedCount(DropReason.WRONG_DESTINATION));

        manager.processIncomingMessage("c", encrypted(command(5L, NOW_SEC, COMMANDER, OWN_SERIAL, LMashPayload.CMD_HOLD)));
        assertEquals("seq 5 свободен: чужая команда его не заняла", 1, received.size());
    }

    @Test
    public void commandIsRejectedWhenTheOwnSerialIsNotSet() throws Exception {
        MqttTransportManager manager = new MqttTransportManager(lenientRepository(), keys);
        manager.setCommandListener(received::add);

        manager.processIncomingMessage("c", encrypted(command(1L, NOW_SEC, COMMANDER, 0L, LMashPayload.CMD_HOLD)));

        assertTrue("без собственного serial адресат 0 не считается своим", received.isEmpty());
        assertEquals(1, manager.getDroppedCount(DropReason.WRONG_DESTINATION));
    }

    @Test
    public void commandEncryptedWithAWrongKeyOrNetworkOrUnknownKeyIdIsDroppedAsDecryptionError() throws Exception {
        keys.importNetworkKey(NET, 8L, CryptoAlgorithm.AES_256_GCM, material(2));
        keys.importNetworkKey("mesh-b", KEY_ID, CryptoAlgorithm.AES_256_GCM, material(3));
        MqttTransportManager manager = fighter(lenientRepository(), sequenceStore);
        byte[] plain = command(1L, NOW_SEC, COMMANDER, OWN_SERIAL, LMashPayload.CMD_HOLD).toBytes();

        // другой ключ той же сети под чужим keyId в заголовке
        manager.processIncomingMessage("c", envelope(NET, 8L, KEY_ID, plain));
        // ключ другой сети с тем же keyId
        manager.processIncomingMessage("c", envelope("mesh-b", KEY_ID, KEY_ID, plain));
        // keyId, которого нет
        manager.processIncomingMessage("c", envelope(NET, KEY_ID, 99L, plain));

        assertTrue(received.isEmpty());
        assertEquals(3, manager.getDiagnosticsModel().getDecryptionErrorsCount());
    }

    @Test
    public void plaintextCommandIsDroppedEvenWithTheCorrectDestination() {
        MqttTransportManager manager = fighter(lenientRepository(), sequenceStore);

        manager.processIncomingMessage("c", command(1L, NOW_SEC, COMMANDER, OWN_SERIAL, LMashPayload.CMD_HOLD).toBytes());

        assertTrue(received.isEmpty());
        assertEquals(1, manager.getDroppedCount(DropReason.PLAINTEXT_COMMAND));
    }

    @Test
    public void replayMarkIsCommittedOnlyAfterTheListenerReturnedNormally() throws Exception {
        MqttTransportManager manager = fighter(lenientRepository(), sequenceStore);
        byte[] frame = encrypted(command(7L, NOW_SEC, COMMANDER, OWN_SERIAL, LMashPayload.CMD_HOLD));

        manager.setCommandListener(c -> {
            throw new IllegalStateException("UI not ready");
        });
        manager.processIncomingMessage("c", frame);

        assertEquals(1, manager.getDroppedCount(DropReason.LISTENER_FAILED));
        assertEquals(0, manager.getCommandsAccepted());

        manager.setCommandListener(received::add);
        manager.processIncomingMessage("c", frame);

        assertEquals("после сбоя получателя та же команда ещё не повтор", 1, received.size());
    }

    @Test
    public void firstCommandAfterRestartIsCheckedAgainstThePersistedHighWater() throws Exception {
        String source = MqttTopicBuilder.formatHexId(COMMANDER);
        sequenceStore.setHighWater(NET, source, 41L); // осталось от прошлого запуска
        MqttTransportManager restarted = fighter(lenientRepository(), sequenceStore);

        restarted.processIncomingMessage("c", encrypted(command(41L, NOW_SEC, COMMANDER, OWN_SERIAL, LMashPayload.CMD_HOLD)));
        assertTrue("seq из прошлого запуска - повтор", received.isEmpty());

        restarted.processIncomingMessage("c", encrypted(command(42L, NOW_SEC, COMMANDER, OWN_SERIAL, LMashPayload.CMD_HOLD)));
        assertEquals(1, received.size());
        assertEquals(42L, received.get(0).getSequence());
        assertEquals(42L, sequenceStore.highWater(NET, source));
    }

    @Test
    public void commandBranchRunsBeforeBindingAndDoesNotTouchTelemetryDedup() throws Exception {
        MockDeviceDao devices = new MockDeviceDao();
        MockSubjectDao subjects = new MockSubjectDao();
        MockTelemetryDao rows = new MockTelemetryDao();
        MqttTransportManager manager = fighter(strictRepository(rows, subjects, devices), sequenceStore);

        // командир ни за кем не закреплён (STRICT), но приказ всё равно доходит
        manager.processIncomingMessage("c", encrypted(command(1L, NOW_SEC, COMMANDER, OWN_SERIAL, LMashPayload.CMD_HOLD)));
        assertEquals(1, received.size());
        assertEquals(0, manager.getDiagnosticsModel().getBindingMismatchErrorsCount());

        // телеметрия с тем же (serial, sequence) не считается дубликатом команды
        subjects.insert(new SubjectEntity("subj-1001", NET, COMMANDER, "Командир", null, "COMMANDER", null));
        devices.insert(new DeviceEntity("dev-c", NET, COMMANDER, "subj-1001", 0L));
        manager.processIncomingMessage("t", telemetry(COMMANDER, 1L, COMMANDER).toBytes());
        assertEquals(1, rows.rows.size());
    }

    // ---- исходящая команда --------------------------------------------------------------------

    @Test
    public void preparedCommandIsEncryptedWithTheNetworkKeyAndAddressedToTheSerialTopic() throws Exception {
        sequenceStore.setLastOutbound(NET, 41L);
        MqttTransportManager commander = new MqttTransportManager(lenientRepository(), keys,
                new CommandSequencer(sequenceStore));
        commander.setCommandKeyId(KEY_ID);

        MqttTransportManager.OutboundCommand out = commander.prepareCommand(
                TacticalCommand.createHold(1002L, 55.0, 37.0), COMMANDER, OWN_SERIAL);

        assertEquals("mesh-a/7F10/21A0/command/to/0000000019AA0221/from/00000000000003E9", out.topic);
        assertEquals(42L, out.sequence);
        assertEquals("ключ нумерации записан до отправки", 42L, sequenceStore.lastOutbound(NET));
        assertEquals("конверт: 1 + 8 + (1 + 12 + 54 + 16)", 92, out.payload.length);
        assertEquals("MQTT-команда шифруется с AAD, привязанным к топику", 0x03, out.payload[0]);
        assertEquals(KEY_ID, ByteBuffer.wrap(out.payload, 1, 8).order(ByteOrder.LITTLE_ENDIAN).getLong());

        byte[] plain = EnvelopeAad.open(keys, NET, out.payload, out.topic);
        assertThrows("без топика (пустой AAD) расшифровать нельзя", CryptoException.class,
                () -> keys.decrypt(NET, KEY_ID, Arrays.copyOfRange(out.payload, 9, out.payload.length), NO_AAD));
        LMashPayload decoded = LMashPayload.fromBytes(plain);
        assertTrue(decoded.isCommand());
        assertEquals(LMashPayload.CMD_HOLD, decoded.getCommandType());
        assertEquals(OWN_SERIAL, decoded.getDestinationId());
        assertEquals(42L, decoded.getSequence());
        assertFalse("открытого кадра в конверте нет", containsSubsequence(out.payload, plain));
    }

    @Test
    public void commandIsRefusedWithoutKeyIdAndWithoutAnythingBeingPublishedOrNumbered() {
        MqttTransportManager commander = new MqttTransportManager(lenientRepository(), keys,
                new CommandSequencer(sequenceStore));

        CryptoException e = assertThrows(CryptoException.class,
                () -> commander.prepareCommand(TacticalCommand.createCheckIn(1002L), COMMANDER, OWN_SERIAL));

        assertEquals(CryptoErrorCode.UNKNOWN_KEY, e.getErrorCode());
        assertEquals("номер не расходуется", 0L, sequenceStore.lastOutbound(NET));
        assertFalse(commander.publishCommand(TacticalCommand.createCheckIn(1002L), COMMANDER, OWN_SERIAL));
    }

    @Test
    public void commandWithoutDestinationSerialIsRefused() {
        MqttTransportManager commander = new MqttTransportManager(lenientRepository(), keys,
                new CommandSequencer(sequenceStore));
        commander.setCommandKeyId(KEY_ID);

        assertThrows(IllegalArgumentException.class,
                () -> commander.prepareCommand(TacticalCommand.createReturn(1002L), COMMANDER, 0L));
        assertEquals(0L, sequenceStore.lastOutbound(NET));
        //noinspection deprecation: старая форма без серийного номера не публикует ничего
        assertFalse(commander.publishCommand(TacticalCommand.createReturn(1002L), COMMANDER));
    }

    @Test
    public void exhaustedSequenceStopsTheCommandInsteadOfWrapping() {
        sequenceStore.setLastOutbound(NET, CommandSequencer.MAX_SEQUENCE);
        MqttTransportManager commander = new MqttTransportManager(lenientRepository(), keys,
                new CommandSequencer(sequenceStore));
        commander.setCommandKeyId(KEY_ID);

        CommandSequencer.SequenceException e = assertThrows(CommandSequencer.SequenceException.class,
                () -> commander.prepareCommand(TacticalCommand.createReturn(1002L), COMMANDER, OWN_SERIAL));

        assertEquals(CommandSequencer.Reason.SEQUENCE_EXHAUSTED, e.getReason());
    }

    @Test
    public void twoManagersOnOneSequencerNeverIssueTheSameSequence() throws Exception {
        CommandSequencer shared = new CommandSequencer(sequenceStore);
        MqttTransportManager a = new MqttTransportManager(lenientRepository(), keys, shared);
        MqttTransportManager b = new MqttTransportManager(lenientRepository(), keys, shared);
        a.setCommandKeyId(KEY_ID);
        b.setCommandKeyId(KEY_ID);

        long first = a.prepareCommand(TacticalCommand.createCheckIn(1002L), COMMANDER, OWN_SERIAL).sequence;
        long second = b.prepareCommand(TacticalCommand.createCheckIn(1002L), COMMANDER, OWN_SERIAL).sequence;

        assertEquals(1L, first);
        assertEquals(2L, second);
    }

    @Test
    public void commandFromTheCommanderManagerReachesTheFighterManagerEndToEnd() throws Exception {
        MqttTransportManager commander = new MqttTransportManager(lenientRepository(), keys,
                new CommandSequencer(new MapSequenceStore()));
        commander.setCommandKeyId(KEY_ID);
        MqttTransportManager fighter = new MqttTransportManager(lenientRepository(), keys);
        fighter.setOwnSerial(OWN_SERIAL);
        fighter.setCommandListener(received::add);
        fighter.setReplayGuard(new ReplayGuard(new MapSequenceStore(), System::currentTimeMillis));

        MqttTransportManager.OutboundCommand out = commander.prepareCommand(
                TacticalCommand.createHold(1002L, 55.0, 37.0), COMMANDER, OWN_SERIAL);
        fighter.processIncomingMessage(out.topic, out.payload);
        fighter.processIncomingMessage(out.topic, out.payload);

        assertEquals("доставлена один раз, повтор отброшен", 1, received.size());
        assertEquals(LMashPayload.CMD_HOLD, received.get(0).getCommandType());
        assertEquals(OWN_SERIAL, received.get(0).getDestinationSerial());
        assertEquals(1L, received.get(0).getSequence());
    }

    @Test
    public void publishCommandReturnsFalseWhenNotConnected() {
        MqttTransportManager commander = new MqttTransportManager(lenientRepository(), keys,
                new CommandSequencer(sequenceStore));
        commander.setCommandKeyId(KEY_ID);

        assertFalse(commander.publishCommand(TacticalCommand.createHold(1002L, 1.0, 2.0), COMMANDER, OWN_SERIAL));
        assertEquals("без связи номер не расходуется", 0L, sequenceStore.lastOutbound(NET));
    }

    /** Боец на настоящих часах: приказы, собранные prepareCommand, несут текущую метку времени. */
    private MqttTransportManager realClockFighter() {
        MqttTransportManager manager = new MqttTransportManager(lenientRepository(), keys);
        manager.setOwnSerial(OWN_SERIAL);
        manager.setCommandListener(received::add);
        manager.setReplayGuard(new ReplayGuard(new MapSequenceStore(), System::currentTimeMillis));
        return manager;
    }

    @Test
    public void commandRedirectedToAnotherTopicFailsAuthenticationAndIsNotDelivered() throws Exception {
        MqttTransportManager commander = new MqttTransportManager(lenientRepository(), keys,
                new CommandSequencer(new MapSequenceStore()));
        commander.setCommandKeyId(KEY_ID);
        MqttTransportManager fighter = realClockFighter();
        MqttTransportManager.OutboundCommand out = commander.prepareCommand(
                TacticalCommand.createHold(1002L, 55.0, 37.0), COMMANDER, OWN_SERIAL);

        fighter.processIncomingMessage(
                MqttTopicBuilder.buildCommandPublishTopic("mesh-a", "7F10/21A0", OWN_SERIAL + 1, COMMANDER), out.payload);
        fighter.processIncomingMessage(
                MqttTopicBuilder.buildTelemetryPublishTopic("mesh-a", "7F10/21A0", OWN_SERIAL, COMMANDER), out.payload);

        assertTrue(received.isEmpty());
        assertEquals("обе подмены топика: тег не сошёлся", 2, fighter.getDiagnosticsModel().getDecryptionErrorsCount());

        fighter.processIncomingMessage(out.topic, out.payload);
        assertEquals("в настоящий топик кадр доходит", 1, received.size());
    }

    @Test
    public void commandSealedWithEmptyAadByAnOlderSenderIsStillAccepted() throws Exception {
        MqttTransportManager fighter = fighter(lenientRepository(), sequenceStore);

        fighter.processIncomingMessage("mesh-a/7F10/command/to/0000000019AA0221/from/00000000000003E9",
                encrypted(command(3L, NOW_SEC, COMMANDER, OWN_SERIAL, LMashPayload.CMD_HOLD)));

        assertEquals(1, received.size());
    }

    // ---- ACK: отправка ----------------------------------------------------------------------------

    private static final long FIGHTER_USER = 2000L;

    private MqttTransportManager ackSender() {
        MqttTransportManager fighter = new MqttTransportManager(lenientRepository(), keys,
                new CommandSequencer(new MapSequenceStore()));
        fighter.setOwnSerial(OWN_SERIAL);
        fighter.setCommandKeyId(KEY_ID);
        return fighter;
    }

    @Test
    public void preparedAckIsATelemetryFrameToTheCommanderEncryptedWithTheBoundAad() throws Exception {
        MqttTransportManager fighter = ackSender();

        MqttTransportManager.OutboundCommand out = fighter.prepareAck(COMMANDER, 102L, LMashPayload.ACK_RECEIVED, FIGHTER_USER);

        assertEquals("mesh-a/7F10/21A0/telemetry/to/00000000000003E9/from/0000000019AA0221", out.topic);
        assertEquals(1L, out.sequence);
        assertEquals(0x03, out.payload[0]);
        LMashPayload ack = LMashPayload.fromBytes(EnvelopeAad.open(keys, NET, out.payload, out.topic));
        assertTrue(ack.isAck());
        assertEquals(LMashPayload.MSG_TELEMETRY, ack.getMessageType());
        assertEquals(LMashPayload.CMD_NONE, ack.getCommandType());
        assertEquals(OWN_SERIAL, ack.getDeviceSerial());
        assertEquals(FIGHTER_USER, ack.getUserId());
        assertEquals(COMMANDER, ack.getDestinationId());
        assertEquals(102L, ack.getAckedSequence());
        assertEquals(LMashPayload.ACK_RECEIVED, ack.getAckResult());
        assertEquals("sequence ACK — собственный счётчик", 1L, ack.getSequence());
        assertEquals(0, ack.getPositionQuality());
        assertEquals(4, ack.getTtl());
    }

    @Test
    public void ackSequencesComeFromTheSharedSequencerAndAreNotReused() throws Exception {
        CommandSequencer shared = new CommandSequencer(sequenceStore);
        MqttTransportManager fighter = new MqttTransportManager(lenientRepository(), keys, shared);
        fighter.setOwnSerial(OWN_SERIAL);
        fighter.setCommandKeyId(KEY_ID);

        long first = fighter.prepareAck(COMMANDER, 5L, LMashPayload.ACK_RECEIVED, FIGHTER_USER).sequence;
        long second = fighter.prepareAck(COMMANDER, 5L, LMashPayload.ACK_ACCEPTED, FIGHTER_USER).sequence;

        assertEquals(1L, first);
        assertEquals(2L, second);
        assertEquals("общий счётчик записан", 2L, sequenceStore.lastOutbound(NET));
    }

    @Test
    public void ackIsRefusedWithoutOwnSerialKeyIdCommanderOrAKnownResultAndBurnsNoSequence() {
        MqttTransportManager noSerial = new MqttTransportManager(lenientRepository(), keys,
                new CommandSequencer(sequenceStore));
        noSerial.setCommandKeyId(KEY_ID);
        assertThrows(IllegalArgumentException.class,
                () -> noSerial.prepareAck(COMMANDER, 1L, LMashPayload.ACK_ACCEPTED, FIGHTER_USER));

        MqttTransportManager noKey = new MqttTransportManager(lenientRepository(), keys,
                new CommandSequencer(sequenceStore));
        noKey.setOwnSerial(OWN_SERIAL);
        CryptoException e = assertThrows(CryptoException.class,
                () -> noKey.prepareAck(COMMANDER, 1L, LMashPayload.ACK_ACCEPTED, FIGHTER_USER));
        assertEquals(CryptoErrorCode.UNKNOWN_KEY, e.getErrorCode());

        MqttTransportManager sender = new MqttTransportManager(lenientRepository(), keys,
                new CommandSequencer(sequenceStore));
        sender.setOwnSerial(OWN_SERIAL);
        sender.setCommandKeyId(KEY_ID);
        assertThrows(IllegalArgumentException.class,
                () -> sender.prepareAck(0L, 1L, LMashPayload.ACK_ACCEPTED, FIGHTER_USER));
        assertThrows(IllegalArgumentException.class, () -> sender.prepareAck(COMMANDER, 1L, 7, FIGHTER_USER));

        assertEquals("ни одна неудачная попытка не расходует номер", 0L, sequenceStore.lastOutbound(NET));
    }

    @Test
    public void publishAckReturnsFalseWhenNotConnectedAndForANullCommand() {
        MqttTransportManager fighter = ackSender();
        IncomingCommand command = new IncomingCommand(NET, COMMANDER, COMMANDER, OWN_SERIAL,
                LMashPayload.CMD_HOLD, 0, 0, 42L, NOW_SEC);

        assertFalse(fighter.publishAck(command, LMashPayload.ACK_RECEIVED, FIGHTER_USER));
        assertFalse(fighter.publishAck(COMMANDER, 42L, LMashPayload.ACK_ACCEPTED, FIGHTER_USER));
        assertFalse(fighter.publishAck(null, LMashPayload.ACK_RECEIVED, FIGHTER_USER));
    }

    // ---- ACK: приём ---------------------------------------------------------------------------------

    private final List<MqttTransportManager.IncomingAck> acks = new ArrayList<>();

    private MqttTransportManager commanderReceiving(TelemetryRepository repository) {
        MqttTransportManager commander = new MqttTransportManager(repository, keys);
        commander.setAckListener(acks::add);
        return commander;
    }

    private MqttTransportManager.OutboundCommand ackFrom(long ackedSequence, int result) throws Exception {
        return ackSender().prepareAck(COMMANDER, ackedSequence, result, FIGHTER_USER);
    }

    @Test
    public void ackFromTheFighterReachesTheCommanderListenerAndIsNotTelemetry() throws Exception {
        MockTelemetryDao rows = new MockTelemetryDao();
        MqttTransportManager commander = commanderReceiving(new TelemetryRepository(rows, new DirectExecutor()));
        MqttTransportManager.OutboundCommand out = ackFrom(102L, LMashPayload.ACK_ACCEPTED);

        commander.processIncomingMessage(out.topic, out.payload);

        assertEquals(1, acks.size());
        MqttTransportManager.IncomingAck ack = acks.get(0);
        assertEquals(NET, ack.getNetworkId());
        assertEquals(OWN_SERIAL, ack.getFromSerial());
        assertEquals(FIGHTER_USER, ack.getFromUserId());
        assertEquals(COMMANDER, ack.getDestinationId());
        assertEquals(102L, ack.getAckedSequence());
        assertEquals(LMashPayload.ACK_ACCEPTED, ack.getResult());
        assertTrue(ack.getTimestampSec() > 0);
        assertEquals("ACK не пишется в БД телеметрии", 0, rows.rows.size());
        assertEquals("ACK не считается телеметрией", 0, commander.getDiagnosticsModel().getTelemetryPacketsCount());
        assertEquals(1, commander.getAcksReceived());
    }

    @Test
    public void duplicateAckIsDroppedByTheSerialAndSequenceKey() throws Exception {
        MqttTransportManager commander = commanderReceiving(lenientRepository());
        MqttTransportManager.OutboundCommand out = ackFrom(102L, LMashPayload.ACK_RECEIVED);

        commander.processIncomingMessage(out.topic, out.payload);
        commander.processIncomingMessage(out.topic, out.payload);

        assertEquals(1, acks.size());
        assertEquals(1, commander.getDiagnosticsModel().getDuplicatesDroppedCount());
    }

    @Test
    public void ackDoesNotPoisonTheTelemetryDedupOfTheSameSerialAndSequence() throws Exception {
        MockTelemetryDao rows = new MockTelemetryDao();
        MqttTransportManager commander = commanderReceiving(new TelemetryRepository(rows, new DirectExecutor()));
        MqttTransportManager.OutboundCommand out = ackFrom(102L, LMashPayload.ACK_ACCEPTED);

        commander.processIncomingMessage(out.topic, out.payload);
        commander.processIncomingMessage("t", telemetry(OWN_SERIAL, out.sequence, FIGHTER_USER).toBytes());

        assertEquals("телеметрия с тем же (serial, sequence) принята", 1, rows.rows.size());
        assertEquals(1, acks.size());
    }

    @Test
    public void plaintextAckIsDroppedInAProtectedNetworkButEncryptedOneIsDelivered() throws Exception {
        MqttTransportManager commander = commanderReceiving(lenientRepository());
        commander.setProtectedNetwork(true);
        LMashPayload open = LMashPayload.createAck(9L, NOW_SEC, OWN_SERIAL, FIGHTER_USER, COMMANDER, 5L,
                LMashPayload.ACK_ACCEPTED);

        commander.processIncomingMessage("t", open.toBytes());

        assertTrue(acks.isEmpty());
        assertEquals(1, commander.getDroppedCount(DropReason.PLAINTEXT_IN_PROTECTED_NETWORK));

        MqttTransportManager.OutboundCommand out = ackFrom(5L, LMashPayload.ACK_ACCEPTED);
        commander.processIncomingMessage(out.topic, out.payload);
        assertEquals(1, acks.size());
    }

    @Test
    public void plaintextAckIsAcceptedWhenTheNetworkIsNotProtected() {
        MqttTransportManager commander = commanderReceiving(lenientRepository());

        commander.processIncomingMessage("t", LMashPayload.createAck(9L, NOW_SEC, OWN_SERIAL, FIGHTER_USER, COMMANDER,
                5L, LMashPayload.ACK_REJECTED).toBytes());

        assertEquals(1, acks.size());
        assertEquals(LMashPayload.ACK_REJECTED, acks.get(0).getResult());
    }

    @Test
    public void ackOfAnUnboundDeviceOrWithAForgedUserIdIsDropped() throws Exception {
        MockDeviceDao devices = new MockDeviceDao();
        MockSubjectDao subjects = new MockSubjectDao();
        MqttTransportManager commander = commanderReceiving(strictRepository(new MockTelemetryDao(), subjects, devices));
        MqttTransportManager.OutboundCommand out = ackFrom(102L, LMashPayload.ACK_ACCEPTED);

        commander.processIncomingMessage(out.topic, out.payload);
        assertTrue("устройство не закреплено", acks.isEmpty());
        assertEquals(1, commander.getDiagnosticsModel().getBindingMismatchErrorsCount());

        subjects.insert(new SubjectEntity("subj-9", NET, 9999L, "Другой", null, "SOLDIER", null));
        devices.insert(new DeviceEntity("dev-1", NET, OWN_SERIAL, "subj-9", 0L));
        commander.processIncomingMessage(out.topic, out.payload);
        assertTrue("устройство закреплено за другим userId", acks.isEmpty());

        subjects.insert(new SubjectEntity("subj-2000", NET, FIGHTER_USER, "Боец", null, "SOLDIER", null));
        devices.update(new DeviceEntity("dev-1", NET, OWN_SERIAL, "subj-2000", 0L));
        commander.processIncomingMessage(out.topic, out.payload);
        assertEquals("после привязки тот же ACK принят: отброшенный не отравил дедупликацию", 1, acks.size());
    }

    @Test
    public void ackBitTogetherWithCheckInResponseBitIsMalformed() {
        MqttTransportManager commander = commanderReceiving(lenientRepository());
        LMashPayload both = LMashPayload.createAck(9L, NOW_SEC, OWN_SERIAL, FIGHTER_USER, COMMANDER, 5L,
                LMashPayload.ACK_ACCEPTED);
        both.setFlags(LMashPayload.FLAG_ACK | LMashPayload.FLAG_CHECK_IN_RESPONSE);

        commander.processIncomingMessage("t", both.toBytes());

        assertTrue(acks.isEmpty());
        assertEquals(1, commander.getDroppedCount(DropReason.MALFORMED_ACK));
    }

    @Test
    public void ackWithoutAListenerIsCountedAndAListenerFailureDoesNotEscape() throws Exception {
        MqttTransportManager commander = new MqttTransportManager(lenientRepository(), keys);
        MqttTransportManager sender = ackSender();
        MqttTransportManager.OutboundCommand first = sender.prepareAck(COMMANDER, 1L, LMashPayload.ACK_ACCEPTED, FIGHTER_USER);
        MqttTransportManager.OutboundCommand second = sender.prepareAck(COMMANDER, 2L, LMashPayload.ACK_ACCEPTED, FIGHTER_USER);

        commander.processIncomingMessage(first.topic, first.payload);
        assertEquals(1, commander.getAcksReceived());

        commander.setAckListener(a -> {
            throw new IllegalStateException("boom");
        });
        commander.processIncomingMessage(second.topic, second.payload);
        assertEquals(2, commander.getAcksReceived());
    }

    @Test
    public void ackRedirectedToTheCommandTopicFailsAuthentication() throws Exception {
        MqttTransportManager commander = commanderReceiving(lenientRepository());
        MqttTransportManager.OutboundCommand out = ackFrom(102L, LMashPayload.ACK_ACCEPTED);

        commander.processIncomingMessage(
                MqttTopicBuilder.buildCommandPublishTopic("mesh-a", "7F10/21A0", COMMANDER, OWN_SERIAL), out.payload);
        commander.processIncomingMessage(
                MqttTopicBuilder.buildTelemetryPublishTopic("mesh-a", "7F10/21A0", COMMANDER + 1, OWN_SERIAL), out.payload);

        assertTrue(acks.isEmpty());
        assertEquals(2, commander.getDiagnosticsModel().getDecryptionErrorsCount());
    }

    @Test
    public void commandThroughTheCommandBranchStillWorksNextToAcks() throws Exception {
        MqttTransportManager both = fighter(lenientRepository(), sequenceStore);
        both.setAckListener(acks::add);
        MqttTransportManager.OutboundCommand ack = ackFrom(7L, LMashPayload.ACK_RECEIVED);

        both.processIncomingMessage(ack.topic, ack.payload);
        both.processIncomingMessage("c", encrypted(command(8L, NOW_SEC, COMMANDER, OWN_SERIAL, LMashPayload.CMD_RETURN)));

        assertEquals(1, acks.size());
        assertEquals(1, received.size());
        assertEquals(LMashPayload.CMD_RETURN, received.get(0).getCommandType());
    }

    @Test
    public void wipeCommandCarriesTheTokenInTheTargetFieldsThroughTheWholeChain() throws Exception {
        long token = 0x9904C5915E89A42FL;
        MqttTransportManager commander = new MqttTransportManager(lenientRepository(), keys,
                new CommandSequencer(new MapSequenceStore()));
        commander.setCommandKeyId(KEY_ID);
        MqttTransportManager fighter = realClockFighter();

        MqttTransportManager.OutboundCommand out = commander.prepareCommand(
                TacticalCommand.createWipe(1002L, token), COMMANDER, OWN_SERIAL);
        fighter.processIncomingMessage(out.topic, out.payload);

        assertEquals(1, received.size());
        IncomingCommand c = received.get(0);
        assertEquals(LMashPayload.CMD_WIPE, c.getCommandType());
        assertEquals(token, LMashPayload.wipeTokenOf(c.getLatitudeE7(), c.getLongitudeE7()));
    }

    private static boolean containsSubsequence(byte[] haystack, byte[] needle) {
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            if (Arrays.equals(Arrays.copyOfRange(haystack, i, i + needle.length), needle)) return true;
        }
        return false;
    }

    private static TelemetryRepository strictRepository(MockTelemetryDao telemetry, MockSubjectDao subjects,
                                                        MockDeviceDao devices) {
        return new TelemetryRepository(telemetry, null, null, subjects, devices, null, new DirectExecutor());
    }

    // ---- фейки ---------------------------------------------------------------------------------

    private static final class MapSequenceStore implements SequenceStore {
        private final Map<String, Long> highWater = new HashMap<>();
        private final Map<String, Long> outbound = new HashMap<>();

        @Override
        public long highWater(String networkId, String source) {
            Long v = highWater.get(networkId + "|" + source);
            return v == null ? 0L : v;
        }

        @Override
        public void setHighWater(String networkId, String source, long seq) {
            highWater.put(networkId + "|" + source, seq);
        }

        @Override
        public long lastOutbound(String networkId) {
            Long v = outbound.get(networkId);
            return v == null ? 0L : v;
        }

        @Override
        public void setLastOutbound(String networkId, long seq) {
            outbound.put(networkId, seq);
        }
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
        private final Set<String> keys = new HashSet<>();

        @Override
        public long insert(TelemetryEntity record) {
            if (!keys.add(TelemetryEntity.dedupKey(record.networkId, record.deviceSerial, record.sequence))) {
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

    private static final class MockDeviceDao implements DeviceDao {
        private final Map<String, DeviceEntity> devices = new HashMap<>();

        @Override
        public void insert(DeviceEntity device) { devices.put(device.networkId + ":" + device.serial, device); }

        @Override
        public void update(DeviceEntity device) { devices.put(device.networkId + ":" + device.serial, device); }

        @Override
        public long insertWithAbort(DeviceEntity device) {
            insert(device);
            return 1L;
        }

        @Override
        public LiveData<List<DeviceEntity>> getDevicesForNetwork(String networkId) { return null; }

        @Override
        public List<DeviceEntity> getDevicesForNetworkSync(String networkId) { return new ArrayList<>(devices.values()); }

        @Override
        public DeviceEntity getDeviceBySerialSync(String networkId, long serial) { return devices.get(networkId + ":" + serial); }

        @Override
        public DeviceEntity getDeviceBySubjectSync(String networkId, String subjectId) {
            for (DeviceEntity d : devices.values()) {
                if (d.networkId.equals(networkId) && subjectId.equals(d.subjectId)) return d;
            }
            return null;
        }

        @Override
        public int touchLastSeen(String networkId, long serial, long seenMs) { return 0; }

        @Override
        public void deleteById(String id) {}
    }

    private static final class MockSubjectDao implements SubjectDao {
        private final Map<String, SubjectEntity> subjects = new HashMap<>();

        @Override
        public void insert(SubjectEntity subject) { subjects.put(subject.networkId + "/" + subject.id, subject); }

        @Override
        public void insertAll(List<SubjectEntity> list) {
            for (SubjectEntity s : list) insert(s);
        }

        @Override
        public List<SubjectEntity> getAllSubjectsSync() { return new ArrayList<>(subjects.values()); }

        @Override
        public void deleteAll() { subjects.clear(); }

        @Override
        public LiveData<List<SubjectEntity>> getSubjectsForNetwork(String networkId) { return null; }

        @Override
        public List<SubjectEntity> getSubjectsForNetworkSync(String networkId) { return new ArrayList<>(subjects.values()); }

        @Override
        public SubjectEntity getSubjectByIdSync(String networkId, String id) { return subjects.get(networkId + "/" + id); }

        @Override
        public SubjectEntity getSubjectByUserIdSync(String networkId, long userId) {
            for (SubjectEntity s : subjects.values()) {
                if (s.networkId.equals(networkId) && s.userId != null && s.userId == userId) return s;
            }
            return null;
        }

        @Override
        public void deleteForNetwork(String networkId) {}
    }
}
