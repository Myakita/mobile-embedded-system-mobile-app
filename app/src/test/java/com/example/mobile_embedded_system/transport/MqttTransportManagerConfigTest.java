package com.example.mobile_embedded_system.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import com.example.mobile_embedded_system.data.TelemetryRepository;
import com.example.mobile_embedded_system.data.local.DeviceConfigDao;
import com.example.mobile_embedded_system.data.local.TelemetryDao;
import com.example.mobile_embedded_system.data.model.DeviceConfigModel;
import com.example.mobile_embedded_system.domain.network.ConfigExchange;
import com.example.mobile_embedded_system.domain.network.MqttTopicBuilder;
import com.example.mobile_embedded_system.security.FakeKeyBackend;
import com.example.mobile_embedded_system.security.KeyStoreManager;
import com.example.mobile_embedded_system.security.NetworkKeyStore;
import com.example.mobile_embedded_system.transport.MqttTransportManager.DropReason;

import org.junit.Before;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Ветка конфигурации во входящем конвейере (K-4): ответ устройства (JSON короче 54 байт LMash) доходит до
 * получателя, а не отбрасывается как мусор; чужое, собственное эхо и неверная форма не доходят.
 */
public class MqttTransportManagerConfigTest {

    private static final String NET = "mesh-a";
    private static final String ROOT = "mesh-a";
    private static final String PATH = "7F10/21A0";
    private static final long CLIENT = 2055410180L;     // 000000007A831204
    private static final long DEVICE = 99881100L;       // 0000000005F4108C
    private static final String ID = "3f2b8c1e-0a4d-4e8b-9c11-5d6e7f8a9b0c";
    private static final String APPLIED = "{\"id\":\"" + ID + "\",\"status\":\"APPLIED\",\"version\":4}";

    private MqttTransportManager manager;
    private final List<Long> devices = new ArrayList<>();
    private final List<ConfigExchange.Reply> replies = new ArrayList<>();

    @Before
    public void setUp() {
        KeyStoreManager keys = new KeyStoreManager(new NetworkKeyStore(new FakeKeyBackend(), new FakeKeyBackend.MemoryBlobStore()));
        TelemetryRepository repository = new TelemetryRepository((TelemetryDao) null, (DeviceConfigDao) null, new DirectExecutor());
        manager = new MqttTransportManager(repository, keys);
        manager.setNetworkConfig(NET, ROOT, PATH);
        manager.setProtectedNetwork(true);
        manager.setClientSerial(CLIENT);
        manager.setConfigReplyListener((device, reply) -> {
            devices.add(device);
            replies.add(reply);
        });
    }

    private static String replyTopic() {
        return MqttTopicBuilder.buildConfigReplyTopic(ROOT, PATH, CLIENT, DEVICE);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    public void jsonReplyReachesTheListenerInsteadOfGoingThroughLMashDecoding() {
        manager.processIncomingMessage(replyTopic(), bytes(APPLIED));

        assertEquals(Collections.singletonList(DEVICE), devices);
        assertEquals(1, replies.size());
        assertEquals(ID, replies.get(0).id);
        assertTrue(replies.get(0).applied);
        assertEquals(4L, replies.get(0).version);
        assertEquals(1L, manager.getConfigRepliesReceived());
        assertEquals("не считается ни мусором, ни телеметрией", 0L,
                manager.getDiagnosticsModel().getMalformedPacketsCount());
        assertEquals(0L, manager.getDiagnosticsModel().getTotalPacketsReceived());
    }

    @Test
    public void errorReplyIsDeliveredWithItsClass() {
        manager.processIncomingMessage(replyTopic(),
                bytes("{\"id\":\"" + ID + "\",\"status\":\"ERROR\",\"version\":3,\"error\":\"DENIED\"}"));

        assertEquals(1, replies.size());
        assertFalse(replies.get(0).applied);
        assertEquals("DENIED", replies.get(0).error);
    }

    @Test
    public void ourOwnRequestComingBackFromTheBrokerIsNotDelivered() {
        DeviceConfigModel config = new DeviceConfigModel(DEVICE, 1002L, 1001L);
        byte[] request = ConfigExchange.buildRequestBytes(ID, CLIENT, DEVICE, 4L, config);

        manager.processIncomingMessage(manager.configRequestTopic(DEVICE), request);

        assertTrue("to = устройство, а не мы", replies.isEmpty());
        assertEquals(0L, manager.getConfigRepliesReceived());
    }

    @Test
    public void replyAddressedToAnotherClientIsNotDelivered() {
        String other = MqttTopicBuilder.buildConfigReplyTopic(ROOT, PATH, CLIENT + 1, DEVICE);

        manager.processIncomingMessage(other, bytes(APPLIED));

        assertTrue(replies.isEmpty());
    }

    @Test
    public void replyFromAnotherRootIsDroppedAndCounted() {
        String foreign = MqttTopicBuilder.buildConfigReplyTopic("mesh-b", PATH, CLIENT, DEVICE);

        manager.processIncomingMessage(foreign, bytes(APPLIED));

        assertTrue(replies.isEmpty());
        assertEquals(1L, manager.getDroppedCount(DropReason.MALFORMED_CONFIG_REPLY));
    }

    @Test
    public void malformedBodiesAreDroppedAndCountedNotDelivered() {
        String topic = replyTopic();
        manager.processIncomingMessage(topic, bytes("{"));
        manager.processIncomingMessage(topic, bytes("garbage"));
        manager.processIncomingMessage(topic, new byte[0]);
        manager.processIncomingMessage(topic, null);
        manager.processIncomingMessage(topic, bytes("{\"id\":\"" + ID + "\",\"status\":\"MAYBE\",\"version\":4}"));

        assertTrue(replies.isEmpty());
        assertEquals(5L, manager.getDroppedCount(DropReason.MALFORMED_CONFIG_REPLY));
        assertEquals(0L, manager.getConfigRepliesReceived());
    }

    @Test
    public void configTopicWithABrokenTailIsDroppedNotSentToLMashDecoding() {
        manager.processIncomingMessage("mesh-a/7F10/21A0/config/to/short/from/also", bytes(APPLIED));

        assertTrue(replies.isEmpty());
        assertEquals(1L, manager.getDroppedCount(DropReason.MALFORMED_CONFIG_REPLY));
        assertEquals("в LMash-разбор не попало", 0L, manager.getDiagnosticsModel().getTotalPacketsReceived());
    }

    @Test
    public void withoutAClientSerialNothingIsAccepted() {
        MqttTransportManager bare = new MqttTransportManager(
                new TelemetryRepository((TelemetryDao) null, (DeviceConfigDao) null, new DirectExecutor()),
                new KeyStoreManager(new NetworkKeyStore(new FakeKeyBackend(), new FakeKeyBackend.MemoryBlobStore())));
        bare.setNetworkConfig(NET, ROOT, PATH);
        bare.setConfigReplyListener((device, reply) -> replies.add(reply));

        bare.processIncomingMessage(replyTopic(), bytes(APPLIED));

        assertTrue(replies.isEmpty());
        assertThrows(IllegalStateException.class, () -> bare.configRequestTopic(DEVICE));
    }

    @Test
    public void listenerFailureDoesNotBreakTheReceiver() {
        manager.setConfigReplyListener((device, reply) -> {
            throw new IllegalStateException("тест");
        });

        manager.processIncomingMessage(replyTopic(), bytes(APPLIED));

        assertEquals(1L, manager.getConfigRepliesReceived());
    }

    @Test
    public void requestTopicUsesTheNetworkRootPathAndTheClientSerial() {
        assertEquals("mesh-a/7F10/21A0/config/to/0000000005F4108C/from/000000007A831204",
                manager.configRequestTopic(DEVICE));

        manager.setNetworkConfig("mesh-b", "mesh-b", "AA/BB");
        assertEquals("mesh-b/AA/BB/config/to/0000000005F4108C/from/000000007A831204",
                manager.configRequestTopic(DEVICE));
    }

    @Test
    public void requestIsNotPublishedWithoutAConnectionOrAnOversizedBody() {
        byte[] body = ConfigExchange.buildRequestBytes(ID, CLIENT, DEVICE, 4L, new DeviceConfigModel(DEVICE, 1002L, 1001L));

        assertFalse("нет соединения с брокером", manager.publishConfigRequest(DEVICE, body));
        assertFalse(manager.publishConfigRequest(DEVICE, new byte[ConfigExchange.MAX_BODY_BYTES + 1]));
        assertFalse(manager.publishConfigRequest(DEVICE, null));
    }

    @Test
    public void plainTelemetryAndCommandsAreStillRoutedOutsideTheConfigBranch() {
        // топик без /config/to/ идёт прежним путём: короткое тело - мусор LMash
        manager.processIncomingMessage("mesh-a/7F10/21A0/telemetry/to/00000000000003E9/from/0000000005F4108C",
                bytes("short"));

        assertTrue(replies.isEmpty());
        assertEquals(1L, manager.getDiagnosticsModel().getMalformedPacketsCount());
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
}
