package com.example.mobile_embedded_system.transport;

import android.util.Log;

import com.example.mobile_embedded_system.data.TelemetryRepository;
import com.example.mobile_embedded_system.data.local.TelemetryEntity;
import com.example.mobile_embedded_system.data.model.LMashPayload;
import com.example.mobile_embedded_system.data.model.PacketDiagnosticsModel;
import com.example.mobile_embedded_system.domain.network.ConfigExchange;
import com.example.mobile_embedded_system.domain.network.MqttTopicBuilder;
import com.example.mobile_embedded_system.domain.TacticalCommand;
import com.example.mobile_embedded_system.domain.orders.CommandSequencer;
import com.example.mobile_embedded_system.domain.orders.ReplayGuard;
import com.example.mobile_embedded_system.domain.orders.SequenceStore;
import com.example.mobile_embedded_system.security.CryptoErrorCode;
import com.example.mobile_embedded_system.security.CryptoException;
import com.example.mobile_embedded_system.security.KeyStoreManager;

import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.MqttTopic;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import javax.net.ssl.SSLContext;

/**
 * Сетевой транспорт телеметрии и команд на базе MQTT (ТЗ §4.1, §14, §19).
 *
 * <p>Только {@code ssl://}: любой другой адрес брокера отклоняется в {@link #connect} ошибкой в колбэке.
 * Имя хоста сверяется с сертификатом брокера всегда, свой CA ({@link BrokerSecurity}) это не отключает.
 *
 * <p>Порядок обработки входящего кадра ({@link #processIncomingMessage}):
 * <ol>
 *   <li>топик с {@code /config/to/} — сообщение конфигурации (контракт K-4, JSON, не LMash): оно уходит в
 *       {@link #handleConfigMessage} ДО проверок длины и конверта, которые отбросили бы его как мусор;</li>
 *   <li>длина и разбор конверта, расшифровка по паре (networkId, keyId): флаг {@code 0x01} с пустым AAD,
 *       флаг {@code 0x03} с AAD из заголовка и хвоста реального топика ({@link EnvelopeAad});</li>
 *   <li>в защищённой сети ({@link #setProtectedNetwork}) открытый 54-байтный кадр отбрасывается;</li>
 *   <li>проверка версии/типа/TTL;</li>
 *   <li>COMMAND уходит в командную ветку ДО привязки и дедупликации;</li>
 *   <li>ACK (телеметрия с битом {@code 0x40}) идёт отдельной веткой {@link #handleAck}: в БД телеметрии не пишется
 *       и телеметрией не считается, получатель {@link AckListener};</li>
 *   <li>телеметрия: привязка устройства, и только потом ключ дедупликации, поэтому поддельный или
 *       непривязанный кадр не отравляет кэш дедупликации.</li>
 * </ol>
 *
 * <p>Командная ветка (боец): команду принимает только расшифрованный ключом сети кадр с адресатом, равным
 * {@link #setOwnSerial собственному серийному номеру}, и вердиктом ACCEPT от {@link ReplayGuard}. Отметка
 * повтора фиксируется только после того, как {@link CommandListener} вернулся без исключения.
 */
public class MqttTransportManager {

    private static final String TAG = "MqttTransport";

    public static final byte FLAG_ENCRYPTED = 0x01;
    private static final int DEDUP_CACHE_SIZE = 500;
    private static final int COMMAND_QOS = 1;
    /** ACK идёт с QoS 1 (обычная телеметрия с QoS 0). */
    private static final int ACK_QOS = 1;
    /** Запрос конфигурации: QoS 1 и retained (config-v1). */
    private static final int CONFIG_QOS = 1;

    // Настройки сети (ТЗ §1.40) - динамически настраивается через setNetworkConfig
    private String networkId = "mesh-a";
    private String networkRoot = "mesh-a";
    private volatile long networkGeneration;
    private String hierarchyPath = "7F10/21A0";

    private final TelemetryRepository repository;
    private final KeyStoreManager keyStoreManager;
    /**
     * Источник исходящих sequence. Совместимые конструкторы ставят сюда {@link InMemorySequenceStore}: он НЕ
     * переживает перезапуск (нумерация снова с 1) и годится только для тестов и стенда. Production-код обязан
     * передать общий постоянный sequencer (тот же, что у прямого канала) конструктором или
     * {@link #setCommandSequencer}.
     */
    private volatile CommandSequencer commandSequencer;
    private final PacketDiagnosticsModel diagnosticsModel =
            new PacketDiagnosticsModel();
    private final Set<String> dedupCache = Collections.newSetFromMap(
            new LinkedHashMap<String, Boolean>(DEDUP_CACHE_SIZE, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > DEDUP_CACHE_SIZE;
                }
            }
    );
    private MqttClient mqttClient;
    private boolean isConnecting = false;
    /** Растёт при каждом connect/disconnect: повторы первого подключения старой попытки на этом останавливаются. */
    private volatile long connectEpoch;

    private volatile boolean protectedNetwork;
    private volatile CommandListener commandListener;
    private volatile AckListener ackListener;
    private volatile CheckInResponseListener checkInResponseListener;
    private volatile ConfigReplyListener configReplyListener;
    /** Собственный серийный номер командира: клиент в топиках конфигурации (не userId). */
    private volatile long clientSerial;
    private volatile boolean clientSerialSet;
    private volatile ReplayGuard replayGuard;
    private volatile long ownSerial;
    private volatile boolean ownSerialSet;
    private volatile long commandKeyId;
    private volatile boolean commandKeyIdSet;
    private final Object commandLock = new Object();
    private final AtomicLong commandsAccepted = new AtomicLong();
    private final AtomicLong acksReceived = new AtomicLong();
    private final AtomicLong configRepliesReceived = new AtomicLong();
    private final Map<DropReason, AtomicLong> dropped = new ConcurrentHashMap<>();

    public interface ConnectionCallback {
        void onConnected();
        void onDisconnected(String reason);
        void onError(String error);
    }

    /** Получатель принятых бойцом команд. Исключение из метода означает «не принято»: отметка повтора не ставится. */
    public interface CommandListener {
        void onCommand(IncomingCommand command);
    }

    /**
     * Получатель принятых ACK (командир). Вызывается на потоке MQTT-обратного вызова: долгую работу получатель
     * переносит на свой поток. Исключение из метода логируется и кадр не откатывает.
     */
    public interface AckListener {
        void onAck(IncomingAck ack);
    }

    /**
     * Получатель ответов устройств на CHECK_IN (командир): кадр телеметрии с битом {@link LMashPayload#FLAG_CHECK_IN_RESPONSE}.
     * Вызывается только после того, как кадр записан в БД; повтор того же кадра получателя не вызывает.
     * Исключение из метода логируется и кадр не откатывает.
     */
    public interface CheckInResponseListener {
        void onCheckInResponse(String networkId, long deviceSerial, long sequence);
    }

    /**
     * Получатель ответов устройств на конфигурацию (командир). Вызывается на потоке MQTT-обратного вызова: БД и
     * экран получатель трогает на своих потоках. Исключение из метода логируется и ответ не откатывает.
     */
    public interface ConfigReplyListener {
        void onConfigReply(long deviceSerial, ConfigExchange.Reply reply);
    }

    /** Почему входящий кадр отброшен (кроме уже существующих счётчиков {@link PacketDiagnosticsModel}). */
    public enum DropReason {
        /** Открытый кадр в защищённой сети. */
        PLAINTEXT_IN_PROTECTED_NETWORK,
        /** Команда не была зашифрована ключом сети. */
        PLAINTEXT_COMMAND,
        /** Адресат команды не равен собственному серийному номеру (или он не задан). */
        WRONG_DESTINATION,
        /** Метка времени команды вне окна {@link ReplayGuard}. */
        STALE_COMMAND,
        /** sequence команды не больше принятого ранее. */
        REPLAYED_COMMAND,
        /** Получатель команды выбросил исключение. */
        LISTENER_FAILED,
        /** Кадр с обоими битами 0x40 (ACK) и 0x80 (CHECK_IN_RESPONSE): нарушение формата. */
        MALFORMED_ACK,
        /** Сообщение конфигурации не в форме ответа на наш запрос: не тот топик или не JSON ответа. */
        MALFORMED_CONFIG_REPLY
    }

    /**
     * Принятая бойцом команда (LMash COMMAND после расшифровки). Поля телеметрии в команде не используются;
     * координаты цели лежат в latitudeE7/longitudeE7 (см. {@link TacticalCommand#toLMashPayload}).
     */
    public static final class IncomingCommand {
        private final String networkId;
        private final long sourceUserId;
        private final long sourceSerial;
        private final long destinationSerial;
        private final int commandType;
        private final int latitudeE7;
        private final int longitudeE7;
        private final long sequence;
        private final long timestampSec;

        public IncomingCommand(String networkId, long sourceUserId, long sourceSerial, long destinationSerial,
                               int commandType, int latitudeE7, int longitudeE7, long sequence, long timestampSec) {
            this.networkId = networkId;
            this.sourceUserId = sourceUserId;
            this.sourceSerial = sourceSerial;
            this.destinationSerial = destinationSerial;
            this.commandType = commandType;
            this.latitudeE7 = latitudeE7;
            this.longitudeE7 = longitudeE7;
            this.sequence = sequence;
            this.timestampSec = timestampSec;
        }

        public String getNetworkId() { return networkId; }
        /** userId командира в кадре. */
        public long getSourceUserId() { return sourceUserId; }
        /** deviceSerial источника: по нему ведётся high-water {@link ReplayGuard}. */
        public long getSourceSerial() { return sourceSerial; }
        public long getDestinationSerial() { return destinationSerial; }
        /** Одно из {@code LMashPayload.CMD_*}. */
        public int getCommandType() { return commandType; }
        public int getLatitudeE7() { return latitudeE7; }
        public int getLongitudeE7() { return longitudeE7; }
        public double getLatitude() { return latitudeE7 / 1e7; }
        public double getLongitude() { return longitudeE7 / 1e7; }
        public long getSequence() { return sequence; }
        /** Время Unix в секундах из кадра. */
        public long getTimestampSec() { return timestampSec; }
    }

    /**
     * Принятый ACK: подтверждение приказа от устройства или приложения бойца. Поля как в
     * {@code protocol/spec/lmash-v1.md}: кто ответил, кому адресовано, какую команду и с каким результатом.
     */
    public static final class IncomingAck {
        private final String networkId;
        private final long fromSerial;
        private final long fromUserId;
        private final long destinationId;
        private final long ackedSequence;
        private final int result;
        private final long timestampSec;

        public IncomingAck(String networkId, long fromSerial, long fromUserId, long destinationId,
                           long ackedSequence, int result, long timestampSec) {
            this.networkId = networkId;
            this.fromSerial = fromSerial;
            this.fromUserId = fromUserId;
            this.destinationId = destinationId;
            this.ackedSequence = ackedSequence;
            this.result = result;
            this.timestampSec = timestampSec;
        }

        public String getNetworkId() { return networkId; }
        /** deviceSerial отвечающего. */
        public long getFromSerial() { return fromSerial; }
        /** userId отвечающего. */
        public long getFromUserId() { return fromUserId; }
        /** userId источника подтверждаемой команды (командир). */
        public long getDestinationId() { return destinationId; }
        /** sequence подтверждаемой команды. */
        public long getAckedSequence() { return ackedSequence; }
        /** {@code LMashPayload.ACK_ACCEPTED}, {@code ACK_REJECTED} или {@code ACK_RECEIVED}. */
        public int getResult() { return result; }
        /** Время Unix в секундах из кадра. */
        public long getTimestampSec() { return timestampSec; }
    }

    /** Готовая к отправке команда: топик и байты конверта. */
    static final class OutboundCommand {
        final String topic;
        final byte[] payload;
        final long sequence;

        OutboundCommand(String topic, byte[] payload, long sequence) {
            this.topic = topic;
            this.payload = payload;
            this.sequence = sequence;
        }
    }

    /**
     * Совместимый конструктор: sequence выдаёт нестойкий in-memory sequencer (см. {@link #commandSequencer}).
     */
    public MqttTransportManager(TelemetryRepository repository) {
        this(repository, new KeyStoreManager());
    }

    public MqttTransportManager(TelemetryRepository repository, KeyStoreManager keyStoreManager) {
        this(repository, keyStoreManager, new CommandSequencer(new InMemorySequenceStore()));
    }

    public MqttTransportManager(TelemetryRepository repository, KeyStoreManager keyStoreManager,
                                CommandSequencer commandSequencer) {
        this.repository = repository;
        this.keyStoreManager = (keyStoreManager != null) ? keyStoreManager : new KeyStoreManager();
        this.commandSequencer = Objects.requireNonNull(commandSequencer, "commandSequencer");
    }

    private final Object networkLock = new Object();

    public void setNetworkConfig(String id, String root, String path) {
        synchronized (networkLock) {
            ++networkGeneration;
            this.networkId = id;
            this.networkRoot = root;
            this.hierarchyPath = path;
        }
    }

    /** Общий постоянный источник sequence (тот же экземпляр, что у прямого канала). */
    public void setCommandSequencer(CommandSequencer commandSequencer) {
        this.commandSequencer = Objects.requireNonNull(commandSequencer, "commandSequencer");
    }

    /**
     * Защищённая сеть: открытый 54-байтный кадр отбрасывается, принимаются только конверты с шифрованием.
     * По умолчанию false (стенд и прежние тесты шлют телеметрию открытым кадром).
     */
    public void setProtectedNetwork(boolean protectedNetwork) {
        this.protectedNetwork = protectedNetwork;
    }

    public boolean isProtectedNetwork() {
        return protectedNetwork;
    }

    /** Получатель команд бойца; null отключает приём команд (счётчик команд растёт, дальше они не идут). */
    public void setCommandListener(CommandListener listener) {
        this.commandListener = listener;
    }

    /** Получатель ACK (командир); null: ACK принимаются и считаются, дальше не идут. */
    public void setAckListener(AckListener listener) {
        this.ackListener = listener;
    }

    /** Получатель ответов на CHECK_IN (командир); null: ответы сохраняются как телеметрия, дальше не идут. */
    public void setCheckInResponseListener(CheckInResponseListener listener) {
        this.checkInResponseListener = listener;
    }

    /** Получатель ответов на конфигурацию; null: ответы принимаются и считаются, дальше не идут. */
    public void setConfigReplyListener(ConfigReplyListener listener) {
        this.configReplyListener = listener;
    }

    /**
     * Серийный номер командира из подключения: он стоит в топиках конфигурации как клиент
     * ({@link MqttTopicBuilder#buildConfigRequestTopic}). Без него запросы не уходят, а ответы не принимаются.
     */
    public void setClientSerial(long serial) {
        this.clientSerial = serial;
        this.clientSerialSet = true;
    }

    /**
     * Защита от повтора для входящих команд. Без неё (null, по умолчанию) повтор и устаревшие метки не
     * проверяются: так оставлено только ради прежних тестов, боевой код обязан передать guard.
     */
    public void setReplayGuard(ReplayGuard guard) {
        this.replayGuard = guard;
    }

    /**
     * Серийный номер этого устройства: на него адресуются команды. При следующем подключении (или сразу,
     * если уже подключены) оформляются подписки {@code <root>/<prefix>/command/to/<serial>/#} на каждом уровне пути, см.
     * {@link MqttTopicBuilder#buildCommandSubscriptionsAlongPath}.
     */
    public void setOwnSerial(long serial) {
        this.ownSerial = serial;
        this.ownSerialSet = true;
        MqttClient client = mqttClient;
        if (client != null && client.isConnected()) {
            // подписка ждёт SUBACK: с вызывающего (возможно, UI) потока в сеть не ходим
            Thread subscriber = new Thread(this::subscribeToOwnCommands, "mqtt-own-command-subscribe");
            subscriber.setDaemon(true);
            subscriber.start();
        }
    }

    /**
     * keyId сетевого ключа, которым шифруются исходящие команды (ключ лежит под парой (сеть, keyId)).
     * Пока не задан, команды не отправляются: открытый LMash командой не уходит.
     */
    public void setCommandKeyId(long keyId) {
        this.commandKeyId = keyId;
        this.commandKeyIdSet = true;
    }

    public void clearCommandKeyId() {
        this.commandKeyIdSet = false;
    }

    /**
     * Параметры подключения: ssl-сокет (системные CA или CA из {@code security}), обязательная проверка имени
     * хоста, логин/пароль из {@code security}.
     */
    MqttConnectOptions buildConnectOptions(BrokerSecurity security) throws GeneralSecurityException {
        MqttConnectOptions options = new MqttConnectOptions();
        options.setAutomaticReconnect(true);
        options.setCleanSession(true);
        options.setConnectionTimeout(5);
        options.setKeepAliveInterval(10);

        SSLContext sslContext = SSLContext.getInstance("TLSv1.2");
        sslContext.init(null, null, null);
        options.setSocketFactory(sslContext.getSocketFactory());
        options.setHttpsHostnameVerificationEnabled(true);
        options.setSSLHostnameVerifier(BrokerSecurity.strictHostnameVerifier());
        if (security != null) {
            security.applyTo(options);
        }
        return options;
    }

    /**
     * Асинхронное подключение к брокеру телеметрии.
     */
    public synchronized void connect(String brokerUrl, String clientId, ConnectionCallback callback) {
        connect(brokerUrl, clientId, null, callback);
    }

    /**
     * То же, но для брокера со своим CA и/или логином (тестовый стенд, {@link StandBrokerConfig}).
     * {@code security == null}: доверие системным CA. Адрес не {@code ssl://} отклоняется сразу, на вызывающем
     * потоке, через {@link ConnectionCallback#onError}; соединение не открывается.
     */
    public synchronized void connect(String brokerUrl, String clientId, BrokerSecurity security,
                                     ConnectionCallback callback) {
        String urlError = BrokerSecurity.brokerUrlError(brokerUrl);
        if (urlError != null) {
            Log.e(TAG, "Подключение отклонено: " + urlError);
            if (callback != null) callback.onError(urlError);
            return;
        }

        if (mqttClient != null && mqttClient.isConnected()) {
            if (callback != null) callback.onConnected();
            return;
        }

        if (isConnecting) {
            return;
        }

        isConnecting = true;

        final long generation = networkGeneration;
        final long epoch = ++connectEpoch;
        new Thread(() -> {
            try {
                MqttConnectOptions options = buildConnectOptions(security);
                Log.i(TAG, "TLS 1.2 с проверкой имени хоста для подключения к: " + brokerUrl);
                // F-4: автопереподключение Paho включается только после первого успеха, поэтому первое
                // подключение к брокеру, который ещё не готов, повторяем сами.
                ConnectRetry.run(() -> connectOnce(brokerUrl, clientId, options, generation, callback),
                        ConnectRetry.MAX_ATTEMPTS, ConnectRetry.FIRST_DELAY_MS, ConnectRetry.MAX_DELAY_MS,
                        () -> epoch != connectEpoch, Thread::sleep);
            } catch (MqttException e) {
                Log.e(TAG, "Ошибка подключения к брокеру MQTT: " + e.getMessage(), e);
                if (epoch == connectEpoch && callback != null) callback.onError("Сбой MQTT: " + e.getReasonCode());
            } catch (Throwable t) {
                Log.e(TAG, "Непредвиденная ошибка подключения: " + t.getMessage(), t);
                if (epoch == connectEpoch && callback != null) callback.onError("Ошибка подключения: " + t.getMessage());
            } finally {
                synchronized (MqttTransportManager.this) {
                    if (epoch == connectEpoch) isConnecting = false;
                }
            }
        }).start();
    }

    /** Одна попытка подключения: новый клиент с колбэками и {@code connect}; прежний клиент закрывается. */
    private void connectOnce(String brokerUrl, String clientId, MqttConnectOptions options, long generation,
                             ConnectionCallback callback) throws MqttException {
        disconnectInternal();
        mqttClient = new MqttClient(brokerUrl, clientId, new MemoryPersistence());

        mqttClient.setCallback(new MqttCallbackExtended() {
            @Override
            public void connectComplete(boolean reconnect, String serverURI) {
                if (generation != networkGeneration) return;
                Log.i(TAG, "MQTT подключен к: " + serverURI + " (reconnect=" + reconnect + ")");
                diagnosticsModel.setConnectionState("ПОДКЛЮЧЕНО");
                diagnosticsModel.setLastReconnectTimestampMs(System.currentTimeMillis());
                diagnosticsModel.setBrokerUrl(serverURI);
                diagnosticsModel.setActiveSubscriptionTopic(MqttTopicBuilder.buildSubtreeSubscriptionTopic(networkRoot, hierarchyPath));
                subscribeToTelemetry();
                subscribeToOwnCommands();
                if (callback != null) callback.onConnected();
            }

            @Override
            public void connectionLost(Throwable cause) {
                if (generation != networkGeneration) return;
                Log.w(TAG, "MQTT связь потеряна: " + (cause != null ? cause.getMessage() : "unknown"));
                diagnosticsModel.setConnectionState("ОТКЛЮЧЕНО");
                if (callback != null) callback.onDisconnected(cause != null ? cause.getMessage() : "Соединение разорвано");
            }

            @Override
            public void messageArrived(String topic, MqttMessage message) {
                synchronized (networkLock) {
                    if (generation != networkGeneration) return;
                    if (isTopicSubscribed(topic)) {
                        processIncomingMessage(topic, message.getPayload());
                    } else {
                        Log.w(TAG, "Топик вне наших подписок, кадр отброшен: " + topic);
                    }
                }
            }

            @Override
            public void deliveryComplete(IMqttDeliveryToken token) {
                // QoS 1: брокер вернул PUBACK, то есть команда ОТПРАВЛЕНА (DISPATCHED), а не доставлена
                // бойцу: о приёме бойцом скажет только его ответ.
                Log.d(TAG, "Публикация принята брокером (PUBACK)");
            }
        });

        mqttClient.connect(options);
    }

    /**
     * Входит ли топик в то, на что мы подписаны: поддерево своего пути или собственные команды на любом уровне
     * пути (см. {@link MqttTopicBuilder#buildCommandSubscriptionsAlongPath}). Вызывать под {@code networkLock}.
     * Проверка нужна потому, что брокер доставляет и по подпискам, которых после смены сети уже нет.
     */
    boolean isTopicSubscribed(String topic) {
        if (MqttTopic.isMatched(MqttTopicBuilder.buildSubtreeSubscriptionTopic(networkRoot, hierarchyPath), topic)) {
            return true;
        }
        if (!ownSerialSet) {
            return false;
        }
        for (String filter : MqttTopicBuilder.buildCommandSubscriptionsAlongPath(networkRoot, hierarchyPath, ownSerial)) {
            if (MqttTopic.isMatched(filter, topic)) {
                return true;
            }
        }
        return false;
    }

    private void subscribeToTelemetry() {
        try {
            if (mqttClient != null && mqttClient.isConnected()) {
                String topic = MqttTopicBuilder.buildSubtreeSubscriptionTopic(networkRoot, hierarchyPath);
                mqttClient.subscribe(topic, 1);
                Log.i(TAG, "Подписка оформлена на: " + topic);
            }
        } catch (MqttException e) {
            Log.e(TAG, "Ошибка подписки на топик телеметрии", e);
        }
    }

    private void subscribeToOwnCommands() {
        if (!ownSerialSet) {
            return;
        }
        try {
            MqttClient client = mqttClient;
            if (client != null && client.isConnected()) {
                List<String> filters;
                synchronized (networkLock) {
                    filters = MqttTopicBuilder.buildCommandSubscriptionsAlongPath(networkRoot, hierarchyPath, ownSerial);
                }
                int[] qos = new int[filters.size()];
                Arrays.fill(qos, COMMAND_QOS);
                client.subscribe(filters.toArray(new String[0]), qos);
                Log.i(TAG, "Подписка на команды оформлена на: " + filters);
            }
        } catch (MqttException e) {
            Log.e(TAG, "Ошибка подписки на топик команд", e);
        }
    }

    /**
     * Обработка входящего бинарного пакета с проверкой конверта шифрования (ТЗ §14, MVP §12.60–12.69).
     * Порядок шагов описан в документации класса.
     */
    public void processIncomingMessage(String topic, byte[] payloadBytes) {
        // Конфигурация — JSON, а не LMash: короткий ответ нельзя пускать в проверку длины 54 байт ниже
        if (MqttTopicBuilder.isConfigTopic(topic)) {
            handleConfigMessage(topic, payloadBytes);
            return;
        }
        if (payloadBytes == null || payloadBytes.length < LMashPayload.PAYLOAD_SIZE) {
            diagnosticsModel.incrementMalformedPackets();
            Log.w(TAG, "Отброшен некорректный пакет. Длина: " + (payloadBytes != null ? payloadBytes.length : 0));
            return;
        }

        diagnosticsModel.incrementTotalPackets();

        final String netId;
        synchronized (networkLock) {
            netId = networkId;
        }

        byte[] unencryptedBytes = payloadBytes;
        boolean encrypted = false;

        // Конверт: [флаг: 0x01 пустой AAD / 0x03 AAD с топиком][8 байт keyId][ivLen][IV + CipherText + тег]
        if (payloadBytes.length > LMashPayload.PAYLOAD_SIZE && (payloadBytes[0] & FLAG_ENCRYPTED) != 0) {
            try {
                unencryptedBytes = EnvelopeAad.open(keyStoreManager, netId, payloadBytes, topic);
                encrypted = true;
                Log.d(TAG, "Успешно расшифрован пакет по keyId=" + EnvelopeAad.keyIdOf(payloadBytes));
            } catch (CryptoException ce) {
                diagnosticsModel.recordCryptoError(ce.getErrorCode());
                Log.e(TAG, "Ошибка расшифрования пакета (" + ce.getErrorCode().getDescription() + "): " + ce.getMessage());
                return;
            } catch (Exception e) {
                diagnosticsModel.incrementMalformedPackets();
                Log.e(TAG, "Ошибка разбора конверта шифрования пакета", e);
                return;
            }
        } else if (protectedNetwork) {
            drop(DropReason.PLAINTEXT_IN_PROTECTED_NETWORK, "открытый кадр в защищённой сети");
            return;
        }

        try {
            String reason = LMashPayload.wireError(unencryptedBytes);
            if (reason != null) {
                diagnosticsModel.incrementMalformedPackets();
                Log.w(TAG, "Отброшен пакет, класс ошибки: " + reason);
                return;
            }

            LMashPayload payload = LMashPayload.fromBytes(unencryptedBytes);

            // Проверка исчерпания TTL (AC-06.3, Архитектура v3 §17)
            if (payload.getTtl() <= 0) {
                Log.d(TAG, "Отброшен пакет с исчерпанным TTL=" + payload.getTtl());
                return;
            }

            // Команды идут в свою ветку ДО привязки и дедупликации телеметрии
            if (payload.isCommand()) {
                handleCommand(netId, payload, encrypted);
                return;
            }

            // ACK: отдельная ветка, до обычной телеметрии (в БД телеметрии не пишется)
            if (payload.isTelemetry() && (payload.getFlags() & LMashPayload.FLAG_ACK) != 0) {
                handleAck(netId, payload);
                return;
            }

            handleTelemetry(netId, payload);
        } catch (IllegalArgumentException e) {
            diagnosticsModel.incrementMalformedPackets();
            Log.e(TAG, "Ошибка декодирования бинарного пакета телеметрии", e);
        }
    }

    /**
     * Ветка конфигурации: принимается только ответ устройства нашему клиенту по точному топику
     * {@code <root>/<path>/config/to/<наш серийный номер>/from/<устройство>}. Всё остальное, в том числе наш
     * собственный запрос, вернувшийся с брокера по подписке на поддерево ({@code to} = устройство), отбрасывается
     * без шума. Что делать с ответом (совпал ли id, какая версия), решает получатель через {@link ConfigExchange}.
     */
    private void handleConfigMessage(String topic, byte[] payloadBytes) {
        String[] ends = MqttTopicBuilder.parseConfigTopic(topic);
        if (ends == null) {
            drop(DropReason.MALFORMED_CONFIG_REPLY, "топик конфигурации не той формы: " + topic);
            return;
        }
        if (!clientSerialSet) {
            Log.d(TAG, "Сообщение конфигурации пропущено: серийный номер клиента не задан");
            return;
        }
        long client = clientSerial;
        if (!ends[0].equals(MqttTopicBuilder.formatHexId(client))) {
            // не нам: чаще всего наш же запрос (to = устройство), вернувшийся по подписке
            Log.d(TAG, "Сообщение конфигурации не нам, пропущено: " + topic);
            return;
        }
        long deviceSerial = Long.parseUnsignedLong(ends[1], 16);
        String expectedTopic;
        synchronized (networkLock) {
            expectedTopic = MqttTopicBuilder.buildConfigReplyTopic(networkRoot, hierarchyPath, client, deviceSerial);
        }
        if (!expectedTopic.equals(topic)) {
            drop(DropReason.MALFORMED_CONFIG_REPLY, "ответ конфигурации из чужого корня: " + topic);
            return;
        }
        ConfigExchange.Reply reply = ConfigExchange.parseReply(payloadBytes);
        if (reply == null) {
            drop(DropReason.MALFORMED_CONFIG_REPLY, "тело не похоже на ответ конфигурации, устройство " + ends[1]);
            return;
        }
        configRepliesReceived.incrementAndGet();
        ConfigReplyListener listener = configReplyListener;
        if (listener == null) {
            return;
        }
        try {
            listener.onConfigReply(deviceSerial, reply);
        } catch (RuntimeException e) {
            Log.e(TAG, "Получатель ответа конфигурации выбросил исключение, устройство " + ends[1], e);
        }
    }

    private void handleTelemetry(String netId, LMashPayload payload) {
        String packetKey = TelemetryEntity.dedupKey(netId, payload.getDeviceSerial(), payload.getSequence());

        // Дубликат уже принятого кадра отсекается без обращения к БД и без изменения кэша
        synchronized (dedupCache) {
            if (dedupCache.contains(packetKey)) {
                diagnosticsModel.incrementDuplicatesDropped();
                Log.d(TAG, "Отброшен дубликат пакета (in-memory): " + packetKey);
                return;
            }
        }

        // AC-01.3: привязка проверяется ДО того, как ключ дедупликации попадёт в кэш: поддельный или
        // непривязанный кадр не мешает позже принять тот же (serial, sequence) от настоящего устройства.
        // Политика STRICT/LENIENT - у репозитория; урезанный тестовый конструктор LENIENT без таблиц
        // устройств даёт OK, поэтому прежние тесты без DAO проходят как раньше.
        TelemetryRepository.BindingCheck binding =
                repository.checkBinding(netId, payload.getDeviceSerial(), payload.getUserId());
        if (binding != TelemetryRepository.BindingCheck.OK) {
            diagnosticsModel.incrementBindingMismatchErrors();
            Log.e(TAG, "ОШИБКА ПРИВЯЗКИ (AC-01.3, " + binding + "): устройство [" + payload.getDeviceSerial() +
                    "], пакет с userId=" + payload.getUserId());
            return;
        }

        synchronized (dedupCache) {
            if (!dedupCache.add(packetKey)) {
                diagnosticsModel.incrementDuplicatesDropped();
                Log.d(TAG, "Отброшен дубликат пакета (in-memory): " + packetKey);
                return;
            }
        }

        diagnosticsModel.incrementTelemetryPackets();

        TelemetryEntity entity = convertToEntity(netId, payload);
        repository.insert(entity, inserted -> {
            if (!inserted) {
                diagnosticsModel.incrementDuplicatesDropped();
                Log.d(TAG, "Строка (сеть=" + entity.networkId + ", serial=" + entity.deviceSerial
                        + ", seq=" + entity.sequence + ") уже есть в БД, повторная вставка проигнорирована");
            } else {
                Log.d(TAG, "Телеметрия сохранена от бойца [" + entity.userId + "], seq=" + entity.sequence);
                if ((payload.getFlags() & LMashPayload.FLAG_CHECK_IN_RESPONSE) != 0) {
                    notifyCheckInResponse(netId, payload.getDeviceSerial(), payload.getSequence());
                }
            }
        });
    }

    /** Ответ на CHECK_IN, уже сохранённый в БД: получатель (командир) решает, что он значит. */
    private void notifyCheckInResponse(String netId, long deviceSerial, long sequence) {
        CheckInResponseListener listener = checkInResponseListener;
        if (listener == null) {
            return;
        }
        try {
            listener.onCheckInResponse(netId, deviceSerial, sequence);
        } catch (RuntimeException e) {
            Log.e(TAG, "Получатель ответа на CHECK_IN выбросил исключение, serial=" + deviceSerial
                    + ", seq=" + sequence, e);
        }
    }

    /**
     * Ветка ACK. Открытый ACK в защищённой сети сюда не доходит (он отброшен вместе с открытой телеметрией).
     * Привязка устройства проверяется как у телеметрии (поддельный userId не годится); дедупликация по
     * (serial, sequence) идёт в своём пространстве ключей: у ACK приложения счётчик sequence свой, и совпадение
     * номера с телеметрией того же устройства не должно стоить кадра.
     */
    private void handleAck(String netId, LMashPayload payload) {
        if ((payload.getFlags() & LMashPayload.FLAG_CHECK_IN_RESPONSE) != 0) {
            drop(DropReason.MALFORMED_ACK, "ACK с битом CHECK_IN_RESPONSE, serial=" + payload.getDeviceSerial());
            return;
        }
        if (ackListener == null) {
            // Боец подписан на всё поддерево и видит чужие и собственные ACK: он их не разбирает, привязку не проверяет.
            acksReceived.incrementAndGet();
            Log.d(TAG, "ACK пропущен: получатель не задан (serial=" + payload.getDeviceSerial() + ")");
            return;
        }
        String ackKey = "ack|" + TelemetryEntity.dedupKey(netId, payload.getDeviceSerial(), payload.getSequence());
        synchronized (dedupCache) {
            if (dedupCache.contains(ackKey)) {
                diagnosticsModel.incrementDuplicatesDropped();
                Log.d(TAG, "Отброшен дубликат ACK: " + ackKey);
                return;
            }
        }
        TelemetryRepository.BindingCheck binding =
                repository.checkBinding(netId, payload.getDeviceSerial(), payload.getUserId());
        if (binding != TelemetryRepository.BindingCheck.OK) {
            diagnosticsModel.incrementBindingMismatchErrors();
            Log.e(TAG, "ОШИБКА ПРИВЯЗКИ ACK (" + binding + "): устройство [" + payload.getDeviceSerial() +
                    "], userId=" + payload.getUserId());
            return;
        }
        synchronized (dedupCache) {
            if (!dedupCache.add(ackKey)) {
                diagnosticsModel.incrementDuplicatesDropped();
                return;
            }
        }

        acksReceived.incrementAndGet();
        AckListener listener = ackListener;
        if (listener == null) {
            return;
        }
        IncomingAck ack = new IncomingAck(netId, payload.getDeviceSerial(), payload.getUserId(),
                payload.getDestinationId(), payload.getAckedSequence(), (int) payload.getAckResult(),
                payload.getTimestamp());
        try {
            listener.onAck(ack);
        } catch (RuntimeException e) {
            Log.e(TAG, "Получатель ACK выбросил исключение, serial=" + payload.getDeviceSerial()
                    + ", seq=" + payload.getAckedSequence(), e);
        }
    }

    /**
     * Командная ветка бойца. Принимается только расшифрованный ключом сети кадр, адресованный этому
     * устройству и прошедший {@link ReplayGuard}; отметка повтора ставится после возврата получателя.
     */
    private void handleCommand(String netId, LMashPayload payload, boolean encrypted) {
        diagnosticsModel.incrementCommandPackets();

        CommandListener listener = commandListener;
        if (listener == null) {
            Log.d(TAG, "Команда пропущена: получатель команд не задан (type=" + payload.getCommandType() + ")");
            return;
        }
        if (!encrypted) {
            drop(DropReason.PLAINTEXT_COMMAND, "команда без шифрования ключом сети");
            return;
        }
        if (!ownSerialSet || payload.getDestinationId() != ownSerial) {
            drop(DropReason.WRONG_DESTINATION, "команда адресована " + payload.getDestinationId());
            return;
        }

        ReplayGuard guard = replayGuard;
        String source = MqttTopicBuilder.formatHexId(payload.getDeviceSerial());
        synchronized (commandLock) {
            if (guard != null) {
                ReplayGuard.Verdict verdict = guard.check(netId, source, payload.getSequence(),
                        payload.getTimestamp() * 1000L);
                if (verdict == ReplayGuard.Verdict.STALE) {
                    drop(DropReason.STALE_COMMAND, "метка времени команды вне окна, seq=" + payload.getSequence());
                    return;
                }
                if (verdict == ReplayGuard.Verdict.REPLAY) {
                    diagnosticsModel.incrementDuplicatesDropped();
                    drop(DropReason.REPLAYED_COMMAND, "повтор команды, seq=" + payload.getSequence());
                    return;
                }
            }

            IncomingCommand command = new IncomingCommand(netId, payload.getUserId(), payload.getDeviceSerial(),
                    payload.getDestinationId(), payload.getCommandType(), payload.getLatitudeE7(),
                    payload.getLongitudeE7(), payload.getSequence(), payload.getTimestamp());
            try {
                listener.onCommand(command);
            } catch (RuntimeException e) {
                drop(DropReason.LISTENER_FAILED, "получатель команды завершился с ошибкой, seq=" + payload.getSequence());
                Log.e(TAG, "Получатель команды выбросил исключение", e);
                return;
            }

            if (guard != null) {
                try {
                    guard.commit(netId, source, payload.getSequence());
                } catch (RuntimeException e) {
                    Log.e(TAG, "Не удалось записать отметку повтора команды seq=" + payload.getSequence(), e);
                }
            }
            commandsAccepted.incrementAndGet();
        }
    }

    private void drop(DropReason reason, String detail) {
        dropped.computeIfAbsent(reason, r -> new AtomicLong()).incrementAndGet();
        Log.w(TAG, "Отброшен кадр (" + reason + "): " + detail);
    }

    public PacketDiagnosticsModel getDiagnosticsModel() {
        return diagnosticsModel;
    }

    /** Сколько кадров отброшено по этой причине с создания менеджера. */
    public long getDroppedCount(DropReason reason) {
        AtomicLong counter = dropped.get(reason);
        return counter == null ? 0L : counter.get();
    }

    /** Сколько команд принято и передано получателю. */
    public long getCommandsAccepted() {
        return commandsAccepted.get();
    }

    /** Сколько ответов на конфигурацию принято (топик и тело в форме ответа), независимо от получателя. */
    public long getConfigRepliesReceived() {
        return configRepliesReceived.get();
    }

    /** Сколько ACK принято (после привязки и дедупликации), независимо от того, задан ли получатель. */
    public long getAcksReceived() {
        return acksReceived.get();
    }

    private TelemetryEntity convertToEntity(String netId, LMashPayload payload) {
        TelemetryEntity entity = new TelemetryEntity();
        entity.networkId = netId;
        entity.deviceSerial = payload.getDeviceSerial();
        entity.sequence = payload.getSequence();
        entity.userId = payload.getUserId();
        entity.destinationId = payload.getDestinationId();
        entity.timestamp = payload.getTimestamp();
        entity.latitude = payload.getLatitude();
        entity.longitude = payload.getLongitude();
        entity.headingDegrees = payload.getHeadingDegrees();
        entity.pulseBpm = payload.getPulseBpm();
        entity.temperatureCelsius = payload.getTemperatureCelsius();
        entity.pressureSys = payload.getPressureSys();
        entity.pressureDia = payload.getPressureDia();
        entity.positionQuality = payload.getPositionQuality();
        entity.receivedAtMs = System.currentTimeMillis();
        return entity;
    }

    private synchronized void disconnectInternal() {
        if (mqttClient != null) {
            try {
                mqttClient.setCallback(null);
                if (mqttClient.isConnected()) {
                    mqttClient.disconnectForcibly(1000L);
                }
                mqttClient.close();
            } catch (Exception e) {
                Log.w(TAG, "Ошибка закрытия предыдущего MQTT клиента: " + e.getMessage());
            } finally {
                mqttClient = null;
            }
        }
    }

    public synchronized void disconnect() {
        connectEpoch++;
        disconnectInternal();
        isConnecting = false;
    }

    public boolean isConnected() {
        return mqttClient != null && mqttClient.isConnected();
    }

    /**
     * Старая форма без адресата. Топик команды строится по серийному номеру устройства, а userId его не даёт,
     * поэтому публикация отклоняется. Вызывающий обязан перейти на
     * {@link #publishCommand(TacticalCommand, long, long)} (TelemetryViewModel, пакет P8).
     *
     * @deprecated нет серийного номера получателя
     */
    @Deprecated
    public boolean publishCommand(TacticalCommand command, long sourceId) {
        Log.e(TAG, "Команда не отправлена: не указан серийный номер получателя (publishCommand без destinationSerial)");
        return false;
    }

    /**
     * Публикация команды в топик {@code .../command/to/<destinationSerial>/from/<sourceId>} (ТЗ §4.1, §14).
     * Кадр всегда шифруется ключом сети, заданным {@link #setCommandKeyId}; без него ничего не уходит.
     * Номер sequence берёт общий {@link CommandSequencer} и расходуется при каждой попытке.
     *
     * <p>Возврат true означает «отправлено»: клиент синхронный, QoS 1, вызов вернулся после PUBACK брокера.
     * Это статус DISPATCHED («отправлено»), а не доставка бойцу.
     *
     * @param destinationSerial серийный номер устройства бойца; кладётся и в топик, и в destinationId кадра
     */
    public boolean publishCommand(TacticalCommand command, long sourceId, long destinationSerial) {
        MqttClient client = mqttClient;
        if (client == null || !client.isConnected()) {
            return false;
        }

        OutboundCommand outbound;
        try {
            outbound = prepareCommand(command, sourceId, destinationSerial);
        } catch (CommandSequencer.SequenceException e) {
            Log.e(TAG, "Команда не отправлена: sequence недоступен (" + e.getReason() + ")");
            return false;
        } catch (CryptoException e) {
            Log.e(TAG, "Команда не отправлена: ошибка шифрования (" + e.getErrorCode().getDescription() + ")");
            return false;
        } catch (IllegalArgumentException e) {
            Log.e(TAG, "Команда не отправлена: " + e.getMessage());
            return false;
        }

        try {
            MqttMessage message = new MqttMessage(outbound.payload);
            message.setQos(COMMAND_QOS); // Гарантированная доставка до брокера
            message.setRetained(false);

            client.publish(outbound.topic, message);
            Log.i(TAG, "Зашифрованная команда отправлена в топик: " + outbound.topic + " (seq=" + outbound.sequence + ")");
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Ошибка отправки команды", e);
            return false;
        }
    }

    /**
     * Собирает топик и зашифрованный конверт {@code [0x03][keyId LE 8][ivLen][iv][шифротекст + тег]} с AAD,
     * привязанным к хвосту топика ({@link EnvelopeAad}). Без сети: отдельный шаг, чтобы формат можно было проверить без брокера.
     *
     * @throws IllegalArgumentException нет команды или серийного номера получателя
     * @throws CryptoException          keyId не задан, ключа нет или шифрование не удалось
     */
    OutboundCommand prepareCommand(TacticalCommand command, long sourceId, long destinationSerial)
            throws CryptoException {
        if (command == null) {
            throw new IllegalArgumentException("команда не задана");
        }
        if (destinationSerial == 0L) {
            throw new IllegalArgumentException("не указан серийный номер получателя");
        }
        if (!commandKeyIdSet) {
            throw new CryptoException(CryptoErrorCode.UNKNOWN_KEY, "keyId сетевого ключа для команд не задан");
        }
        final long keyId = commandKeyId;
        final String netId;
        final String root;
        final String path;
        synchronized (networkLock) {
            netId = networkId;
            root = networkRoot;
            path = hierarchyPath;
        }

        long sequence = commandSequencer.next(netId);
        LMashPayload payload = command.toLMashPayload(sequence, sourceId);
        payload.setDestinationId(destinationSerial);

        String topic = MqttTopicBuilder.buildCommandPublishTopic(root, path, destinationSerial, sourceId);
        return new OutboundCommand(topic, EnvelopeAad.seal(keyStoreManager, netId, keyId, payload.toBytes(), topic),
                sequence);
    }

    /**
     * Публикация ACK на принятую команду (см. {@link #prepareAck}). Возврат true: брокер принял публикацию
     * (клиент синхронный, QoS 1, вызов вернулся после PUBACK). Вызывать не с потока MQTT-обратного вызова и не с
     * главного потока.
     */
    public boolean publishAck(IncomingCommand command, int result, long ownUserId) {
        if (command == null) {
            return false;
        }
        return publishAck(command.getSourceUserId(), command.getSequence(), result, ownUserId);
    }

    /**
     * То же по userId командира и sequence подтверждаемой команды (когда исходного кадра под рукой уже нет:
     * «Принял» нажато из журнала).
     */
    public boolean publishAck(long commanderUserId, long ackedSequence, int result, long ownUserId) {
        MqttClient client = mqttClient;
        if (client == null || !client.isConnected()) {
            return false;
        }

        OutboundCommand outbound;
        try {
            outbound = prepareAck(commanderUserId, ackedSequence, result, ownUserId);
        } catch (CommandSequencer.SequenceException e) {
            Log.e(TAG, "ACK не отправлен: sequence недоступен (" + e.getReason() + ")");
            return false;
        } catch (CryptoException e) {
            Log.e(TAG, "ACK не отправлен: ошибка шифрования (" + e.getErrorCode().getDescription() + ")");
            return false;
        } catch (IllegalArgumentException e) {
            Log.e(TAG, "ACK не отправлен: " + e.getMessage());
            return false;
        }

        try {
            MqttMessage message = new MqttMessage(outbound.payload);
            message.setQos(ACK_QOS);
            message.setRetained(false);
            client.publish(outbound.topic, message);
            Log.i(TAG, "ACK отправлен в топик: " + outbound.topic + " (seq=" + outbound.sequence
                    + ", acked=" + ackedSequence + ", result=" + result + ")");
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Ошибка отправки ACK", e);
            return false;
        }
    }

    /**
     * Собирает ACK без сети: телеметрический топик {@code <root>/<path>/telemetry/to/<commanderUserId>/from/<ownSerial>}
     * (путь собственный) и конверт {@code 0x03}. {@code sequence} берёт общий {@link CommandSequencer} и
     * расходуется при каждой попытке; {@code deviceSerial} — собственный серийный номер.
     *
     * @throws IllegalArgumentException собственный серийный номер или userId командира не заданы, либо результат неизвестен
     * @throws CryptoException          keyId не задан, ключа нет или шифрование не удалось
     */
    OutboundCommand prepareAck(long commanderUserId, long ackedSequence, int result, long ownUserId)
            throws CryptoException {
        if (!ownSerialSet) {
            throw new IllegalArgumentException("не задан собственный серийный номер");
        }
        if (commanderUserId == 0L) {
            throw new IllegalArgumentException("не указан userId командира");
        }
        if (result != LMashPayload.ACK_ACCEPTED && result != LMashPayload.ACK_REJECTED
                && result != LMashPayload.ACK_RECEIVED) {
            throw new IllegalArgumentException("неизвестный результат ACK: " + result);
        }
        if (!commandKeyIdSet) {
            throw new CryptoException(CryptoErrorCode.UNKNOWN_KEY, "keyId сетевого ключа не задан");
        }
        final long keyId = commandKeyId;
        final long serial = ownSerial;
        final String netId;
        final String root;
        final String path;
        synchronized (networkLock) {
            netId = networkId;
            root = networkRoot;
            path = hierarchyPath;
        }

        long sequence = commandSequencer.next(netId);
        LMashPayload payload = LMashPayload.createAck(sequence, System.currentTimeMillis() / 1000L, serial,
                ownUserId, commanderUserId, ackedSequence, result);
        String topic = MqttTopicBuilder.buildTelemetryPublishTopic(root, path, commanderUserId, serial);
        return new OutboundCommand(topic, EnvelopeAad.seal(keyStoreManager, netId, keyId, payload.toBytes(), topic),
                sequence);
    }

    /**
     * Топик запроса конфигурации устройства {@code <root>/<path>/config/to/<устройство>/from/<клиент>}; клиент — серийный
     * номер из {@link #setClientSerial}.
     *
     * @throws IllegalStateException серийный номер клиента не задан
     */
    String configRequestTopic(long deviceSerial) {
        if (!clientSerialSet) {
            throw new IllegalStateException("не задан серийный номер клиента");
        }
        synchronized (networkLock) {
            return MqttTopicBuilder.buildConfigRequestTopic(networkRoot, hierarchyPath, deviceSerial, clientSerial);
        }
    }

    /**
     * Публикует запрос конфигурации: открытый JSON (не конверт), QoS 1, retained (config-v1: запрос сохраняется
     * у брокера, Р-05). Возврат true: брокер принял публикацию (вызов синхронный, вернулся после PUBACK). Не
     * отправляется (false), если нет соединения или серийного номера клиента, либо тело больше 1024 байт. Не вызывать
     * с главного потока и с потока MQTT-обратного вызова.
     */
    public boolean publishConfigRequest(long deviceSerial, byte[] body) {
        MqttClient client = mqttClient;
        if (client == null || !client.isConnected() || !clientSerialSet) {
            return false;
        }
        if (body == null || body.length == 0 || body.length > ConfigExchange.MAX_BODY_BYTES) {
            Log.e(TAG, "Запрос конфигурации не отправлен: тело пустое или больше " + ConfigExchange.MAX_BODY_BYTES + " байт");
            return false;
        }
        try {
            String topic = configRequestTopic(deviceSerial);
            MqttMessage message = new MqttMessage(body);
            message.setQos(CONFIG_QOS);
            message.setRetained(true);
            client.publish(topic, message);
            Log.i(TAG, "Запрос конфигурации отправлен в топик: " + topic);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Ошибка отправки запроса конфигурации", e);
            return false;
        }
    }

    /**
     * Нестойкое хранилище sequence для совместимых конструкторов (тесты, стенд): теряется при перезапуске.
     */
    private static final class InMemorySequenceStore implements SequenceStore {
        private final Map<String, Long> outbound = new ConcurrentHashMap<>();
        private final Map<String, Long> highWater = new ConcurrentHashMap<>();

        @Override
        public long highWater(String networkId, String source) {
            Long value = highWater.get(networkId + "\u0000" + source);
            return value == null ? 0L : value;
        }

        @Override
        public void setHighWater(String networkId, String source, long seq) {
            highWater.put(networkId + "\u0000" + source, seq);
        }

        @Override
        public long lastOutbound(String networkId) {
            Long value = outbound.get(networkId);
            return value == null ? 0L : value;
        }

        @Override
        public void setLastOutbound(String networkId, long seq) {
            outbound.put(networkId, seq);
        }
    }
}
