package com.example.mobile_embedded_system.transport;

import android.util.Log;

import com.example.mobile_embedded_system.data.TelemetryRepository;
import com.example.mobile_embedded_system.data.local.TelemetryEntity;
import com.example.mobile_embedded_system.data.model.LMashPayload;
import com.example.mobile_embedded_system.data.model.PacketDiagnosticsModel;
import com.example.mobile_embedded_system.domain.TacticalCommand;
import com.example.mobile_embedded_system.domain.orders.CommandSequencer;
import com.example.mobile_embedded_system.domain.orders.SequenceStore;
import com.example.mobile_embedded_system.security.CryptoErrorCode;
import com.example.mobile_embedded_system.security.CryptoException;
import com.example.mobile_embedded_system.security.KeyStoreManager;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Менеджер прямого Wi-Fi подключения к Edge-терминалу без внешнего брокера
 * (ТЗ §12, US-11, AC-07).
 * Обеспечивает прямое чтение телеметрии, отправку разрешенных команд (CHECK_IN, HOLD, RETURN)
 * и синхронизацию настроек при недоступности центрального MQTT-брокера.
 *
 * <p>Реальный путь ({@link #connect(String, int, ConnectionCallback)}) работает строго по protocol/spec/direct-v1.md: сообщение — это
 * u16 big-endian длина и тело-конверт длиной ровно 92 байта (envelope-v1, AAD пуст). Открытый LMash (54 байта)
 * по этому пути запрещён ({@link DirectError#PLAINTEXT_FORBIDDEN}), любая другая длина — {@link DirectError#BAD_LENGTH};
 * при любой ошибке уровня обрамления или конверта соединение закрывается без ответа.
 *
 * <p>Отладочный режим стенда — единственный путь с открытым LMash. Его переключатель —
 * {@link #connectStandTelemetry(int, ConnectionCallback)} (параметр {@code standTelemetryOnly} приватного
 * {@code connect}): только loopback 127.0.0.1, кадр u16 + ровно 54 байта открытого LMash, исходящих команд нет.
 * Поведение этого пути не менялось.
 */
public class DirectConnectionManager {

    private static final String TAG = "DirectConnection";
    public static final String DEFAULT_EDGE_HOST = "192.168.4.1";
    public static final int DEFAULT_EDGE_PORT = 9000;
    public static final byte FLAG_ENCRYPTED = 0x01;
    /** Единственная допустимая длина тела по direct-v1: конверт с нагрузкой LMash v1 (22 + 54 + 16). */
    public static final int ENVELOPE_SIZE = 92;
    private static final int FRAME_HEADER_SIZE = 2;
    private static final int ENVELOPE_HEADER_SIZE = 9;
    private static final byte[] EMPTY_AAD = new byte[0];
    private static final int DEDUP_CACHE_SIZE = 500;

    /** Классы ошибок direct-v1 и envelope-v1; при любой из них соединение закрывается без ответа. */
    public enum DirectError {
        PLAINTEXT_FORBIDDEN,
        BAD_LENGTH,
        UNKNOWN_KEY,
        UNSUPPORTED_CRYPTO,
        DECRYPTION_FAILED,
        AUTHENTICATION_FAILED
    }

    private String networkRoot = "mesh-a";
    private final TelemetryRepository repository;
    private final KeyStoreManager keyStoreManager;
    private final PacketDiagnosticsModel diagnosticsModel;
    private CommandSequencer commandSequencer;
    private long commandKeyId;
    private boolean commandKeyIdSet;

    private final Set<String> dedupCache = Collections.newSetFromMap(
            new LinkedHashMap<String, Boolean>(DEDUP_CACHE_SIZE, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > DEDUP_CACHE_SIZE;
                }
            }
    );

    private Socket socket;
    private long connectionGeneration;
    private DataInputStream inStream;
    private DataOutputStream outStream;
    private final AtomicBoolean isRunning = new AtomicBoolean(false);
    private final ExecutorService networkExecutor = Executors.newSingleThreadExecutor();

    public interface ConnectionCallback {
        void onConnected();
        void onDisconnected(String reason);
        void onError(String error);
    }

    /**
     * Совместимый конструктор для старых вызывающих. Номера команд тогда выдаёт локальный
     * {@link CommandSequencer} поверх {@link InMemorySequenceStore}: он НЕ переживает перезапуск приложения
     * (нумерация снова с 1), пригоден только для debug/стенда. Production-код обязан передать постоянный
     * sequencer через {@link #DirectConnectionManager(TelemetryRepository, KeyStoreManager, PacketDiagnosticsModel, CommandSequencer)}
     * или {@link #setCommandSequencer}.
     */
    public DirectConnectionManager(TelemetryRepository repository, KeyStoreManager keyStoreManager, PacketDiagnosticsModel diagnosticsModel) {
        this(repository, keyStoreManager, diagnosticsModel, new CommandSequencer(new InMemorySequenceStore()));
    }

    public DirectConnectionManager(TelemetryRepository repository, KeyStoreManager keyStoreManager,
                                   PacketDiagnosticsModel diagnosticsModel, CommandSequencer commandSequencer) {
        this.repository = repository;
        this.keyStoreManager = (keyStoreManager != null) ? keyStoreManager : new KeyStoreManager();
        this.diagnosticsModel = (diagnosticsModel != null) ? diagnosticsModel : new PacketDiagnosticsModel();
        this.commandSequencer = Objects.requireNonNull(commandSequencer, "commandSequencer");
    }

    public synchronized void setCommandSequencer(CommandSequencer commandSequencer) {
        this.commandSequencer = Objects.requireNonNull(commandSequencer, "commandSequencer");
    }

    /**
     * keyId сетевого ключа из enrollment/конфигурации, которым шифруются исходящие команды. Сам ключ должен
     * лежать в {@code KeyStoreManager} под парой (текущая сеть, keyId). Пока keyId не задан, команды не
     * отправляются: открытый LMash по прямому каналу не передаётся.
     */
    public synchronized void setCommandKeyId(long keyId) {
        this.commandKeyId = keyId;
        this.commandKeyIdSet = true;
    }

    public synchronized void clearCommandKeyId() {
        this.commandKeyIdSet = false;
    }

    public synchronized void setNetworkRoot(String root) {
        if (!root.equals(networkRoot)) disconnect();
        this.networkRoot = root;
    }

    public synchronized boolean isConnected() {
        return socket != null && socket.isConnected() && !socket.isClosed() && isRunning.get();
    }

    /**
     * Асинхронное прямое подключение к Wi-Fi AP Edge-устройства.
     */
    public synchronized void connect(String host, int port, ConnectionCallback callback) {
        connect(host, port, false, callback);
    }

    public synchronized void connectStandTelemetry(int port, ConnectionCallback callback) {
        connect("127.0.0.1", port, true, callback);
    }

    private void connect(String host, int port, boolean standTelemetryOnly, ConnectionCallback callback) {
        if (isConnected() && !standTelemetryOnly && outStream != null) {
            if (callback != null) callback.onConnected();
            return;
        }

        disconnect();
        isRunning.set(true);
        final long generation = connectionGeneration;
        final String sessionNetwork = networkRoot;
        final String targetHost = host != null && !host.trim().isEmpty() ? host : DEFAULT_EDGE_HOST;
        final int targetPort = port > 0 ? port : DEFAULT_EDGE_PORT;
        networkExecutor.execute(() ->
                runConnection(targetHost, targetPort, standTelemetryOnly, callback, sessionNetwork, generation));
    }

    private void runConnection(String host, int port, boolean standTelemetryOnly, ConnectionCallback callback,
                               String sessionNetwork, long generation) {
        try (Socket connection = new Socket()) {
            synchronized (this) {
                if (generation != connectionGeneration) return;
                socket = connection;
            }
            connection.connect(new InetSocketAddress(host, port), 5000);
            DataInputStream reader = new DataInputStream(new BufferedInputStream(connection.getInputStream()));
            synchronized (this) {
                if (generation != connectionGeneration) return;
                inStream = reader;
                if (!standTelemetryOnly) {
                    outStream = new DataOutputStream(new BufferedOutputStream(connection.getOutputStream()));
                }
                diagnosticsModel.setConnectionState("DIRECT_WIFI");
                diagnosticsModel.setLastReconnectTimestampMs(System.currentTimeMillis());
                diagnosticsModel.setBrokerUrl("direct://" + host + ":" + port);
                Log.i(TAG, "Прямое Wi-Fi соединение успешно установлено");
                if (callback != null) callback.onConnected();
            }
            DirectError closedBy = startReadLoop(reader, sessionNetwork, generation, standTelemetryOnly);
            synchronized (this) {
                if (generation != connectionGeneration) return;
                disconnect();
                if (closedBy != null) {
                    Log.w(TAG, "Прямое соединение закрыто из-за ошибки протокола: " + closedBy);
                    if (callback != null) callback.onError("Прямое соединение закрыто: " + closedBy);
                } else if (callback != null) {
                    callback.onDisconnected("Прямое Wi-Fi соединение разорвано");
                }
            }
        } catch (IOException e) {
            synchronized (this) {
                if (generation != connectionGeneration) return;
                Log.e(TAG, "Ошибка прямого Wi-Fi подключения к Edge: " + e.getMessage(), e);
                disconnect();
                if (callback != null) callback.onError("Сбой прямого Wi-Fi подключения: " + e.getMessage());
            }
        }
    }

    /**
     * @return класс ошибки, из-за которого соединение надо закрыть; null — штатный конец потока.
     */
    private DirectError startReadLoop(DataInputStream reader, String sessionNetwork, long generation,
                                      boolean standTelemetryOnly) throws IOException {
        if (standTelemetryOnly) {
            readStandLoop(reader, sessionNetwork, generation);
            return null;
        }
        FrameReader framer = new FrameReader();
        byte[] chunk = new byte[512];
        while (true) {
            int read = reader.read(chunk);
            if (read < 0) return null;
            List<byte[]> bodies = framer.feed(chunk, 0, read);
            for (byte[] body : bodies) {
                synchronized (this) {
                    if (generation != connectionGeneration || !sessionNetwork.equals(networkRoot)) return null;
                    DirectError error = processDirectBody(body);
                    if (error != null) return error;
                }
            }
            if (framer.getError() != null) {
                diagnosticsModel.incrementMalformedPackets();
                return framer.getError();
            }
        }
    }

    /** Отладочный путь стенда: u16 + ровно 54 байта открытого LMash. Не менялся. */
    private void readStandLoop(DataInputStream reader, String sessionNetwork, long generation) throws IOException {
        byte[] buffer = new byte[1024];
        while (true) {
            int length;
            try {
                length = reader.readUnsignedShort();
            } catch (EOFException e) {
                return;
            }
            if (length != LMashPayload.PAYLOAD_SIZE) {
                throw new IOException("Некорректная длина кадра телеметрии стенда: " + length);
            }
            reader.readFully(buffer, 0, length);
            synchronized (this) {
                if (generation != connectionGeneration || !sessionNetwork.equals(networkRoot)) return;
                processDirectIncomingPacket(Arrays.copyOf(buffer, length));
            }
        }
    }

    /**
     * Строгая обработка тела сообщения реального пути direct-v1: ровно 92 байта, конверт, AAD пуст, ключ —
     * по паре (текущая сеть, keyId из конверта) через слой 0. Открытый LMash (54) и любая другая длина
     * отклоняются; ошибка означает, что вызывающий закрывает соединение.
     *
     * @return null, если тело принято (в том числе когда нагрузка LMash отброшена уровнем выше: TTL, дубликат,
     * привязка, неверная версия — соединение это не закрывает); иначе класс ошибки.
     */
    public DirectError processDirectBody(byte[] body) {
        if (body != null && body.length == LMashPayload.PAYLOAD_SIZE) {
            diagnosticsModel.incrementMalformedPackets();
            Log.w(TAG, "Открытый LMash по прямому каналу запрещён");
            return DirectError.PLAINTEXT_FORBIDDEN;
        }
        if (body == null || body.length != ENVELOPE_SIZE) {
            diagnosticsModel.incrementMalformedPackets();
            return DirectError.BAD_LENGTH;
        }

        diagnosticsModel.incrementTotalPackets();
        diagnosticsModel.incrementDirectWifiPackets();

        byte[] plain;
        try {
            if ((body[0] & FLAG_ENCRYPTED) == 0) {
                throw new CryptoException(CryptoErrorCode.DECRYPTION_FAILED,
                        "Байт 0 конверта не имеет признака шифрования");
            }
            long keyId = ByteBuffer.wrap(body, 1, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
            byte[] encrypted = Arrays.copyOfRange(body, ENVELOPE_HEADER_SIZE, body.length);
            plain = keyStoreManager.decrypt(networkRoot, keyId, encrypted, EMPTY_AAD);
            Log.d(TAG, "Прямой пакет успешно расшифрован по keyId=" + keyId);
        } catch (CryptoException ce) {
            diagnosticsModel.recordCryptoError(ce.getErrorCode());
            Log.e(TAG, "Ошибка расшифрования прямого пакета: " + ce.getMessage());
            return toDirectError(ce);
        } catch (RuntimeException e) {
            diagnosticsModel.incrementMalformedPackets();
            Log.e(TAG, "Ошибка разбора конверта шифрования прямого пакета", e);
            return DirectError.DECRYPTION_FAILED;
        }

        acceptLMash(plain);
        return null;
    }

    private static DirectError toDirectError(CryptoException e) {
        switch (e.getErrorCode()) {
            case UNKNOWN_KEY:
                return DirectError.UNKNOWN_KEY;
            case UNSUPPORTED_CRYPTO:
                return DirectError.UNSUPPORTED_CRYPTO;
            case AUTHENTICATION_FAILED:
                return DirectError.AUTHENTICATION_FAILED;
            default:
                return DirectError.DECRYPTION_FAILED;
        }
    }

    /**
     * Отладочный/стендовый вход: принимает кадр как есть, в том числе открытый LMash в 54 байта. Реальный
     * путь его не вызывает (там {@link #processDirectBody}); оставлен ради стенда и совместимости. Тело
     * длиннее 54 байт разбирается как конверт по {@link #processDirectBody}.
     */
    public void processDirectIncomingPacket(byte[] payloadBytes) {
        if (payloadBytes == null || payloadBytes.length < LMashPayload.PAYLOAD_SIZE) {
            diagnosticsModel.incrementMalformedPackets();
            return;
        }
        if (payloadBytes.length > LMashPayload.PAYLOAD_SIZE) {
            processDirectBody(payloadBytes);
            return;
        }

        diagnosticsModel.incrementTotalPackets();
        diagnosticsModel.incrementDirectWifiPackets();
        acceptLMash(payloadBytes);
    }

    /**
     * Обработка открытой нагрузки LMash с дедупликацией и валидацией привязок (AC-01.3, AC-07).
     */
    private void acceptLMash(byte[] unencryptedBytes) {
        try {
            String reason = LMashPayload.wireError(unencryptedBytes);
            if (reason != null) {
                diagnosticsModel.incrementMalformedPackets();
                Log.w(TAG, "Отброшен прямой пакет, класс ошибки: " + reason);
                return;
            }

            LMashPayload payload = LMashPayload.fromBytes(unencryptedBytes);

            if (payload.getTtl() <= 0) {
                Log.d(TAG, "Отброшен прямой пакет с TTL=" + payload.getTtl());
                return;
            }

            // In-memory дедупликация (AC-07.3, Архитектура v3 §13)
            String packetKey = TelemetryEntity.dedupKey(networkRoot, payload.getDeviceSerial(), payload.getSequence());
            synchronized (dedupCache) {
                if (dedupCache.contains(packetKey)) {
                    diagnosticsModel.incrementDuplicatesDropped();
                    Log.d(TAG, "Отброшен дубликат прямого пакета: " + packetKey);
                    return;
                }
                dedupCache.add(packetKey);
            }

            // AC-01.3: Проверка несогласованности привязки
            if (!repository.isDeviceBindingValid(networkRoot, payload.getDeviceSerial(), payload.getUserId())) {
                diagnosticsModel.incrementBindingMismatchErrors();
                Log.e(TAG, "ОШИБКА НЕСОГЛАСОВАННОСТИ (AC-01.3): Прямой пакет от [" + payload.getDeviceSerial() +
                        "] с неверным userId=" + payload.getUserId());
                return;
            }

            if (payload.isTelemetry()) {
                diagnosticsModel.incrementTelemetryPackets();
            } else if (payload.isCommand()) {
                diagnosticsModel.incrementCommandPackets();
                return;
            }

            TelemetryEntity entity = TelemetryEntity.fromPayload(payload);
            entity.networkId = this.networkRoot;

            repository.insert(entity, inserted -> {
                if (!inserted) {
                    diagnosticsModel.incrementDuplicatesDropped();
                    Log.d(TAG, "Строка (сеть=" + entity.networkId + ", serial=" + entity.deviceSerial
                            + ", seq=" + entity.sequence + ") уже есть в БД, повторная вставка проигнорирована");
                } else {
                    Log.d(TAG, "Прямая телеметрия сохранена от бойца [" + entity.userId + "], seq=" + entity.sequence);
                }
            });

        } catch (IllegalArgumentException e) {
            diagnosticsModel.incrementMalformedPackets();
            Log.e(TAG, "Ошибка разбора бинарного пакета прямой телеметрии", e);
        }
    }

    /**
     * Прямая передача тактической команды на Edge-устройство через открытый сокет (US-11, AC-07.1).
     * Шифрует ключом, заданным через {@link #setCommandKeyId}; пока он не задан, не отправляет ничего
     * (открытый LMash по прямому каналу запрещён) и возвращает false.
     *
     * @param destinationSerial серийный номер устройства бойца: он идёт в destinationId кадра, как и в команде по MQTT
     *                          ({@code MqttTransportManager#prepareCommand}); Edge отбрасывает команду с чужим адресатом
     */
    public synchronized boolean sendCommandDirect(TacticalCommand command, long sourceId, long destinationSerial) {
        if (!commandKeyIdSet) {
            Log.w(TAG, "Команда не отправлена: keyId сетевого ключа не задан");
            return false;
        }
        return sendCommandDirect(command, sourceId, destinationSerial, commandKeyId);
    }

    /** Как {@link #sendCommandDirect(TacticalCommand, long, long)}, но с явным keyId; шифрование всегда включено. */
    public synchronized boolean sendCommandDirect(TacticalCommand command, long sourceId, long destinationSerial,
                                                  long keyId) {
        if (!isConnected() || outStream == null) {
            return false;
        }

        try {
            byte[] frame = buildCommandFrame(command, sourceId, destinationSerial, keyId);
            outStream.write(frame);
            outStream.flush();
            Log.i(TAG, "Команда успешно передана напрямую в сокет Edge (type=" + command.getCommandType() + ")");
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Ошибка отправки прямой команды на Edge: " + e.getMessage());
            return false;
        }
    }

    /**
     * Собирает готовое к отправке сообщение direct-v1: u16 big-endian 92 и конверт
     * {@code [0x01][keyId LE 8][ivLen][iv][шифротекст + тег]}, ключ сети — (текущая сеть, keyId), AAD пуст.
     * Номер sequence берёт {@link CommandSequencer}: каждый вызов расходует один номер.
     *
     * @throws IllegalArgumentException          если серийный номер получателя не задан (0)
     * @throws CommandSequencer.SequenceException если номер выдать нельзя
     * @throws CryptoException                    если нет ключа или шифрование не удалось
     */
    public synchronized byte[] buildCommandFrame(TacticalCommand command, long sourceId, long destinationSerial,
                                                 long keyId) throws CryptoException {
        if (destinationSerial == 0L) {
            throw new IllegalArgumentException("не указан серийный номер получателя");
        }
        long seq = commandSequencer.next(networkRoot);
        LMashPayload payload = command.toLMashPayload(seq, sourceId);
        payload.setDestinationId(destinationSerial);
        byte[] plain = payload.toBytes();
        byte[] encrypted = keyStoreManager.encrypt(networkRoot, keyId, plain, EMPTY_AAD);
        byte[] body = buildEnvelope(keyId, encrypted);
        if (body.length != ENVELOPE_SIZE) {
            throw new IllegalStateException("Конверт команды имеет длину " + body.length + ", ожидалось " + ENVELOPE_SIZE);
        }
        return frame(body);
    }

    /** {@code [0x01][keyId, little-endian][encrypted = ivLen + iv + шифротекст + тег]}. */
    public static byte[] buildEnvelope(long keyId, byte[] encrypted) {
        ByteBuffer envelope = ByteBuffer.allocate(ENVELOPE_HEADER_SIZE + encrypted.length);
        envelope.order(ByteOrder.LITTLE_ENDIAN);
        envelope.put(FLAG_ENCRYPTED);
        envelope.putLong(keyId);
        envelope.put(encrypted);
        return envelope.array();
    }

    /** Обрамление direct-v1: u16 big-endian длина тела и само тело. */
    public static byte[] frame(byte[] body) {
        if (body.length == 0 || body.length > 0xFFFF) {
            throw new IllegalArgumentException("Недопустимая длина тела: " + body.length);
        }
        byte[] out = new byte[FRAME_HEADER_SIZE + body.length];
        out[0] = (byte) (body.length >>> 8);
        out[1] = (byte) body.length;
        System.arraycopy(body, 0, out, FRAME_HEADER_SIZE, body.length);
        return out;
    }

    /**
     * Потоковый разборщик обрамления direct-v1 (реальный путь). Склеивает частичные чтения и режет
     * склеенные кадры. Длина читается из заголовка сразу: 54 — {@link DirectError#PLAINTEXT_FORBIDDEN},
     * любая, кроме 92 (включая 0 и 65535), — {@link DirectError#BAD_LENGTH}, без ожидания тела. После
     * ошибки разборщик больше ничего не выдаёт: соединение должно быть закрыто. Не потокобезопасен.
     */
    public static final class FrameReader {
        private final byte[] header = new byte[FRAME_HEADER_SIZE];
        private final byte[] body = new byte[ENVELOPE_SIZE];
        private int headerFill;
        private int bodyFill;
        private boolean inBody;
        private DirectError error;

        /** Принимает очередную порцию байтов и возвращает завершённые тела, в порядке поступления. */
        public List<byte[]> feed(byte[] data, int offset, int length) {
            List<byte[]> completed = new ArrayList<>();
            int pos = offset;
            int end = offset + length;
            while (pos < end && error == null) {
                if (!inBody) {
                    while (pos < end && headerFill < FRAME_HEADER_SIZE) {
                        header[headerFill++] = data[pos++];
                    }
                    if (headerFill < FRAME_HEADER_SIZE) break;
                    int bodyLength = ((header[0] & 0xFF) << 8) | (header[1] & 0xFF);
                    if (bodyLength == LMashPayload.PAYLOAD_SIZE) {
                        error = DirectError.PLAINTEXT_FORBIDDEN;
                    } else if (bodyLength != ENVELOPE_SIZE) {
                        error = DirectError.BAD_LENGTH;
                    } else {
                        inBody = true;
                        bodyFill = 0;
                    }
                } else {
                    int take = Math.min(ENVELOPE_SIZE - bodyFill, end - pos);
                    System.arraycopy(data, pos, body, bodyFill, take);
                    bodyFill += take;
                    pos += take;
                    if (bodyFill == ENVELOPE_SIZE) {
                        completed.add(Arrays.copyOf(body, ENVELOPE_SIZE));
                        inBody = false;
                        headerFill = 0;
                        bodyFill = 0;
                    }
                }
            }
            return completed;
        }

        public List<byte[]> feed(byte[] data) {
            return feed(data, 0, data.length);
        }

        /** Класс ошибки обрамления или null. */
        public DirectError getError() {
            return error;
        }

        /** Байты незавершённого сообщения (вместе с двумя байтами длины); 0 после ошибки. */
        public int pendingBytes() {
            if (error != null) return 0;
            return inBody ? FRAME_HEADER_SIZE + bodyFill : headerFill;
        }
    }

    /**
     * Нестойкое хранилище sequence для совместимого конструктора (debug/стенд): теряется при перезапуске.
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

    public synchronized void disconnect() {
        connectionGeneration++;
        isRunning.set(false);
        try {
            if (socket != null && !socket.isClosed()) socket.close();
            if (inStream != null) inStream.close();
            if (outStream != null) outStream.close();
        } catch (IOException ignored) {
        } finally {
            inStream = null;
            outStream = null;
            socket = null;
        }
        diagnosticsModel.setConnectionState("ОТКЛЮЧЕНО");
    }
}
