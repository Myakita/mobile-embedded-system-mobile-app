package com.example.mobile_embedded_system.ui;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Transformations;

import com.example.mobile_embedded_system.data.MockSquadSimulator;
import com.example.mobile_embedded_system.data.MockTelemetryGenerator;
import com.example.mobile_embedded_system.data.DeviceOpResult;
import com.example.mobile_embedded_system.data.TelemetryRepository;
import com.example.mobile_embedded_system.data.local.DeviceConfigEntity;
import com.example.mobile_embedded_system.data.local.DeviceEntity;
import com.example.mobile_embedded_system.data.local.NetworkEntity;
import com.example.mobile_embedded_system.data.local.TelemetryEntity;
import com.example.mobile_embedded_system.data.model.ConfigSyncState;
import com.example.mobile_embedded_system.data.model.DeviceConfigModel;
import com.example.mobile_embedded_system.data.model.PacketDiagnosticsModel;
import com.example.mobile_embedded_system.domain.TacticalWaypointManager;
import com.example.mobile_embedded_system.domain.UnitHierarchyManager;
import android.os.Handler;
import android.os.Looper;

import com.example.mobile_embedded_system.domain.GpxTrackSerializer;
import com.example.mobile_embedded_system.domain.HierarchyNode;
import com.example.mobile_embedded_system.domain.KmlTrackSerializer;
import com.example.mobile_embedded_system.security.KeyStoreManager;
import com.example.mobile_embedded_system.transport.BrokerSecurity;
import com.example.mobile_embedded_system.transport.DirectConnectionManager;
import com.example.mobile_embedded_system.transport.MqttTransportManager;
import com.example.mobile_embedded_system.domain.TacticalCommand;
import com.example.mobile_embedded_system.domain.Waypoint;

import android.util.Log;
import com.example.mobile_embedded_system.data.local.CommandEntity;
import com.example.mobile_embedded_system.data.local.SubjectEntity;
import com.example.mobile_embedded_system.data.model.LMashPayload;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * MVVM-фасад для доступа к телеметрии и сохранения состояния экрана (ТЗ §4.2).
 */
public class TelemetryViewModel extends AndroidViewModel {

    public enum ConnectionState {
        DISCONNECTED,
        CONNECTING,
        CONNECTED,
        DIRECT_WIFI,
        MOCK_MODE
    }

    /**
     * Выбранный способ связи. Живёт в ViewModel, а не во фрагменте: пересоздание экрана
     * (смена темы, поворот) не должно сбрасывать режим.
     */
    public enum LinkMode {
        MOCK,
        MQTT,
        DIRECT
    }

    /**
     * Итог попытки отдать приказ. accepted: приказ принят к исполнению (в режиме имитатора
     * применён к генератору, в реальном режиме передан в эфир). sentOverAir: приказ действительно
     * ушёл в MQTT или Direct. reason заполнен только при отказе.
     */
    public static final class DispatchResult {
        public final boolean accepted;
        public final boolean sentOverAir;
        public final String reason;

        private DispatchResult(boolean accepted, boolean sentOverAir, String reason) {
            this.accepted = accepted;
            this.sentOverAir = sentOverAir;
            this.reason = reason;
        }

        static DispatchResult accepted(boolean sentOverAir) {
            return new DispatchResult(true, sentOverAir, null);
        }

        static DispatchResult rejected(String reason) {
            return new DispatchResult(false, false, reason);
        }
    }

    public enum ExportFormat {
        GPX,
        KML,
        BOTH
    }

    public interface ExportCallback {
        void onSuccess(String fileName, int count);
        void onError(String error);
    }

    private final TelemetryRepository repository;
    private final KeyStoreManager keyStoreManager;
    private final MockTelemetryGenerator mockGenerator;
    private final MqttTransportManager mqttTransport;
    private final DirectConnectionManager directTransport;
    private final TacticalWaypointManager waypointManager;
    private final UnitHierarchyManager hierarchyManager;

    private final AtomicLong connectionGeneration = new AtomicLong();
    private final MutableLiveData<ConnectionState> connectionState = new MutableLiveData<>(ConnectionState.DISCONNECTED);
    private final MutableLiveData<String> loadedHierarchy = new MutableLiveData<>();

    public LiveData<String> getLoadedHierarchy() {
        return loadedHierarchy;
    }

    private final MutableLiveData<String> activeNetworkId = new MutableLiveData<>("mesh-a");

    // Сохранение состояния экрана при смене тем и конфигурации
    private double lastLat = Double.NaN;
    private double lastLon = Double.NaN;
    private double lastZoom = 14.0;
    private double lastBearing = 0.0;
    private boolean hasSavedCamera = false;

    private final java.util.Map<String, Long> userSerialCache = new java.util.concurrent.ConcurrentHashMap<>();

    private long activeUserId = 1001L;
    private boolean isTrackUp = false;

    private volatile LinkMode linkMode = LinkMode.MOCK;
    private final MutableLiveData<LinkMode> linkModeLive = new MutableLiveData<>(LinkMode.MOCK);
    private boolean standAutostartClaimed = false;

    // Состав сети грузится из БД асинхронно; пока он не загружен, имитатор не пишет данных.
    private volatile boolean rosterReady = false;
    private final AtomicLong rosterEpoch = new AtomicLong();

    public TelemetryViewModel(@NonNull Application application) {
        super(application);
        this.repository = new TelemetryRepository(application);
        this.keyStoreManager = new KeyStoreManager();
        this.mockGenerator = new MockTelemetryGenerator(new MockTelemetryGenerator.Host() {
            @Override
            public String getActiveNetworkId() {
                String id = activeNetworkId.getValue();
                return id != null ? id : "mesh-a";
            }

            @Override
            public List<MockSquadSimulator.Member> getRoster() {
                return buildMockRoster();
            }

            @Override
            public void onTelemetry(TelemetryEntity entity) {
                insertTelemetry(entity);
            }
        });
        this.mqttTransport = new MqttTransportManager(repository, keyStoreManager);
        this.directTransport = new DirectConnectionManager(repository, keyStoreManager, mqttTransport.getDiagnosticsModel());
        this.waypointManager = new TacticalWaypointManager();
        this.hierarchyManager = new UnitHierarchyManager(repository.getSubjectDao(), repository.getExecutorService());

        this.hierarchyManager.setOnNetworkLoaded(() -> loadedHierarchy.postValue(hierarchyManager.getCurrentNetworkId()));
        markRosterLoading();
        prewarmUserSerialCache("mesh-a");
        // Единственный запуск генератора на жизнь ViewModel; ViewModel общий для всех вкладок
        // (ViewModelProvider(requireActivity())), поэтому второго генератора быть не может.
        startMockMode();
    }

    /**
     * Состав сети считается загруженным, когда отработала очередь репозитория после запроса
     * загрузки (исполнитель однопоточный; вызывать только после того, как загрузка поставлена в очередь). Эпоха защищает
     * от быстрых переключений: отметка устаревшей загрузки новую не «готовит».
     */
    private void markRosterLoading() {
        final long epoch = rosterEpoch.incrementAndGet();
        rosterReady = false;
        if (repository.getExecutorService() != null && !repository.getExecutorService().isShutdown()) {
            repository.getExecutorService().execute(() -> {
                if (rosterEpoch.get() == epoch) {
                    rosterReady = true;
                }
            });
        }
    }

    /**
     * Состав для имитатора: бойцы иерархии активной сети; демо-состав только если иерархия
     * загружена и пуста; null, пока иерархия ещё грузится.
     */
    private List<MockSquadSimulator.Member> buildMockRoster() {
        List<Long> ids = hierarchyManager.getAllUnitUserIds();
        if (ids.isEmpty()) {
            if (!rosterReady) {
                return null;
            }
            ids = new ArrayList<>();
            for (long demo : MockSquadSimulator.DEMO_USER_IDS) {
                ids.add(demo);
            }
        }
        List<MockSquadSimulator.Member> roster = new ArrayList<>(ids.size());
        for (long uid : ids) {
            roster.add(new MockSquadSimulator.Member(uid, getSerialForUser(uid)));
        }
        return roster;
    }

    /** Выбранный способ связи; MapFragment подписывается и не держит своего флага. */
    public LiveData<LinkMode> getLinkMode() {
        return linkModeLive;
    }

    private void setLinkMode(LinkMode mode) {
        linkMode = mode;
        linkModeLive.postValue(mode);
    }

    public boolean isMockMode() {
        return linkMode == LinkMode.MOCK;
    }

    /**
     * Автозапуск MQTT стенда выполняется один раз на жизнь ViewModel: возврат на вкладку «Карта»
     * или пересоздание экрана не должны каждый раз гасить имитатор и переподключать брокер.
     *
     * @return true только при первом вызове
     */
    public boolean claimStandAutostart() {
        if (standAutostartClaimed) {
            return false;
        }
        standAutostartClaimed = true;
        return true;
    }

    public List<Long> getSquadUserIds() {
        return hierarchyManager.getAllUnitUserIds();
    }

    public String getCallsignForUser(long userId) {
        HierarchyNode node = hierarchyManager.findNodeByUserId(userId);
        return (node != null && node.getName() != null) ? node.getName().toUpperCase(Locale.ROOT) : "БОЕЦ [" + userId + "]";
    }

    public long getSerialForUser(long userId) {
        String netId = activeNetworkId.getValue() != null ? activeNetworkId.getValue() : "mesh-a";
        String cacheKey = netId + "/" + userId;
        Long cached = userSerialCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }

        final long fallback;
        if (userId == 1001L) fallback = 99881100L;
        else if (userId == 1002L) fallback = 99881101L;
        else if (userId == 1003L) fallback = 99881102L;
        else fallback = userId;

        if (repository != null && repository.getExecutorService() != null && !repository.getExecutorService().isShutdown()) {
            repository.getExecutorService().execute(() -> {
                DeviceEntity device = repository.getDeviceForUserSync(netId, userId);
                if (device != null) {
                    userSerialCache.put(cacheKey, device.serial);
                } else {
                    userSerialCache.put(cacheKey, fallback);
                }
            });
        }
        return fallback;
    }

    private void prewarmUserSerialCache(String networkId) {
        if (repository != null && repository.getExecutorService() != null && !repository.getExecutorService().isShutdown()) {
            repository.getExecutorService().execute(() -> {
                for (long uid : hierarchyManager.getAllUnitUserIds()) {
                    DeviceEntity device = repository.getDeviceForUserSync(networkId, uid);
                    if (device != null) {
                        userSerialCache.put(networkId + "/" + uid, device.serial);
                    }
                }
            });
        }
    }

    public java.util.concurrent.ExecutorService getRepositoryExecutor() {
        return repository.getExecutorService();
    }

    public LiveData<String> getActiveNetworkId() {
        return activeNetworkId;
    }

    public void setActiveNetwork(NetworkEntity network) {
        String networkId = network.id;
        if (!networkId.equals(activeNetworkId.getValue())) {
            connectionGeneration.incrementAndGet();
            String root = network.mqttRoot == null || network.mqttRoot.trim().isEmpty() ? networkId : network.mqttRoot;
            mqttTransport.setNetworkConfig(networkId, root, "7F10/21A0");
            mqttTransport.disconnect();
            directTransport.setNetworkRoot(networkId);

            // Цели, ориентиры и позиции имитатора принадлежат прежней сети.
            mockGenerator.stop();
            mockGenerator.reset();
            waypointManager.clear();

            // Отметка «состав готов» ставится в очередь после загрузки, поэтому строго после selectNetwork.
            hierarchyManager.selectNetwork(networkId);
            markRosterLoading();
            userSerialCache.clear();
            prewarmUserSerialCache(networkId);
            activeNetworkId.setValue(networkId);

            if (linkMode == LinkMode.MOCK) {
                // Имитатор продолжает работать уже для новой сети, экран не остаётся в «ОТКЛЮЧЕНО».
                mockGenerator.start();
                connectionState.setValue(ConnectionState.MOCK_MODE);
            } else {
                connectionState.setValue(ConnectionState.DISCONNECTED);
            }
        }
    }

    public LiveData<List<NetworkEntity>> getAllNetworks() {
        return repository.getAllNetworks();
    }

    public void createNetwork(String id, String name, String mqttRoot) {
        repository.createNetwork(new NetworkEntity(id, name, mqttRoot, System.currentTimeMillis()));
    }

    public KeyStoreManager getKeyStoreManager() {
        return keyStoreManager;
    }

    public TacticalWaypointManager getWaypointManager() {
        return waypointManager;
    }

    public UnitHierarchyManager getHierarchyManager() {
        return hierarchyManager;
    }

    public void saveCameraState(double lat, double lon, double zoom, double bearing) {
        this.lastLat = lat;
        this.lastLon = lon;
        this.lastZoom = zoom;
        this.lastBearing = bearing;
        this.hasSavedCamera = true;
    }

    public boolean hasSavedCamera() {
        return hasSavedCamera;
    }

    public double getLastLat() { return lastLat; }
    public double getLastLon() { return lastLon; }
    public double getLastZoom() { return lastZoom; }
    public double getLastBearing() { return lastBearing; }

    public long getActiveUserId() {
        return activeUserId;
    }

    public void setActiveUserId(long activeUserId) {
        this.activeUserId = activeUserId;
    }

    public boolean isTrackUp() {
        return isTrackUp;
    }

    public void setTrackUp(boolean trackUp) {
        isTrackUp = trackUp;
    }

    public void insertTelemetry(TelemetryEntity entity) {
        repository.insert(entity);
    }

    public LiveData<TelemetryEntity> getLatestTelemetry(long userId) {
        return Transformations.switchMap(activeNetworkId, netId ->
                repository.getLatestTelemetryForUserInNetwork(userId, netId != null ? netId : "mesh-a")
        );
    }

    public LiveData<List<TelemetryEntity>> getHistory(long userId, long since) {
        return Transformations.switchMap(activeNetworkId, netId ->
                repository.getHistoryForUserInNetwork(userId, netId != null ? netId : "mesh-a", since)
        );
    }

    public LiveData<ConnectionState> getConnectionState() {
        return connectionState;
    }

    public PacketDiagnosticsModel getDiagnosticsModel() {
        return mqttTransport.getDiagnosticsModel();
    }

    public void clearUnitTarget(long userId) {
        mockGenerator.clearUnitTarget(userId);
    }

    public void startMockMode() {
        connectionGeneration.incrementAndGet();
        setLinkMode(LinkMode.MOCK);
        mqttTransport.disconnect();
        directTransport.disconnect();
        // Не тащим в имитатор цели и позиции с прошлого раза (в том числе после реального эфира).
        mockGenerator.stop();
        mockGenerator.reset();
        mockGenerator.start();
        connectionState.postValue(ConnectionState.MOCK_MODE);
    }

    public void startMqttMode(String brokerUrl, String clientId) {
        startMqttMode(brokerUrl, clientId, null);
    }

    public void startMqttMode(String brokerUrl, String clientId, BrokerSecurity security) {
        final long generation = connectionGeneration.incrementAndGet();
        setLinkMode(LinkMode.MQTT);
        mockGenerator.stop();
        mockGenerator.clearAllTargets();
        directTransport.disconnect();
        connectionState.postValue(ConnectionState.CONNECTING);

        mqttTransport.connect(brokerUrl, clientId, security, new MqttTransportManager.ConnectionCallback() {
            @Override
            public void onConnected() {
                if (connectionGeneration.get() == generation) connectionState.postValue(ConnectionState.CONNECTED);
            }

            @Override
            public void onDisconnected(String reason) {
                if (connectionGeneration.get() == generation) connectionState.postValue(ConnectionState.DISCONNECTED);
            }

            @Override
            public void onError(String error) {
                if (connectionGeneration.get() == generation) connectionState.postValue(ConnectionState.DISCONNECTED);
            }
        });
    }

    /**
     * Прямое подключение к Edge по локальному Wi-Fi без внешнего брокера (US-11, AC-07).
     */
    public void startDirectWifiMode(String host, int port) {
        startDirectWifiMode(host, port, false);
    }

    public void startStandDirectTelemetry(int port) {
        startDirectWifiMode("127.0.0.1", port, true);
    }

    private void startDirectWifiMode(String host, int port, boolean standTelemetryOnly) {
        final long generation = connectionGeneration.incrementAndGet();
        setLinkMode(LinkMode.DIRECT);
        mockGenerator.stop();
        mockGenerator.clearAllTargets();
        mqttTransport.disconnect();
        connectionState.postValue(ConnectionState.CONNECTING);

        DirectConnectionManager.ConnectionCallback callback = new DirectConnectionManager.ConnectionCallback() {
            @Override
            public void onConnected() {
                if (connectionGeneration.get() == generation) connectionState.postValue(ConnectionState.DIRECT_WIFI);
            }

            @Override
            public void onDisconnected(String reason) {
                if (connectionGeneration.get() == generation) connectionState.postValue(ConnectionState.DISCONNECTED);
            }

            @Override
            public void onError(String error) {
                if (connectionGeneration.get() == generation) connectionState.postValue(ConnectionState.DISCONNECTED);
            }
        };
        if (standTelemetryOnly) {
            directTransport.connectStandTelemetry(port, callback);
        } else {
            directTransport.connect(host, port, callback);
        }
    }

    public DirectConnectionManager getDirectTransport() {
        return directTransport;
    }

    @Override
    protected void onCleared() {
        connectionGeneration.incrementAndGet();
        super.onCleared();
        mockGenerator.stop();
        mqttTransport.disconnect();
        directTransport.disconnect();
    }
    public void pruneOldTelemetry(long retentionMillis) {
        long cutoffTimestampSec = (System.currentTimeMillis() - retentionMillis) / 1000L;
        repository.pruneOlderThan(cutoffTimestampSec);
    }

    /**
     * Экспорт сессии телеметрии в форматы GPX 1.1 и/или KML 2.2 (ТЗ §4.3, §6.9, §6.10).
     */
    public void exportTrackSession(long userId, File baseDir, ExportFormat format, ExportCallback callback) {
        if (baseDir == null) {
            if (callback != null) {
                new Handler(Looper.getMainLooper()).post(() -> callback.onError("НЕ УКАЗАНА ДИРЕКТОРИЯ"));
            }
            return;
        }

        repository.getExecutorService().execute(() -> {
            try {
                List<TelemetryEntity> history = repository.getHistoryForUserSync(userId, 0L);
                if (history == null || history.isEmpty()) {
                    if (callback != null) {
                        new Handler(Looper.getMainLooper()).post(() -> callback.onError("НЕТ ДАННЫХ ДЛЯ ЭКСПОРТА"));
                    }
                    return;
                }

                File exportDir = new File(baseDir, "tracks");
                if (!exportDir.exists()) {
                    exportDir.mkdirs();
                }

                String callsign = getCallsignForUser(userId);
                long epochSec = System.currentTimeMillis() / 1000L;
                StringBuilder resultNames = new StringBuilder();

                if (format == ExportFormat.GPX || format == ExportFormat.BOTH) {
                    String gpxContent = GpxTrackSerializer.serialize(callsign, history);
                    String gpxFileName = String.format(Locale.US, "track_%d_%d.gpx", userId, epochSec);
                    File gpxFile = new File(exportDir, gpxFileName);
                    try (FileOutputStream fos = new FileOutputStream(gpxFile);
                         OutputStreamWriter writer = new OutputStreamWriter(fos, StandardCharsets.UTF_8)) {
                        writer.write(gpxContent);
                        writer.flush();
                    }
                    resultNames.append(gpxFileName);
                }

                if (format == ExportFormat.KML || format == ExportFormat.BOTH) {
                    String kmlContent = KmlTrackSerializer.serialize(callsign, history);
                    String kmlFileName = String.format(Locale.US, "track_%d_%d.kml", userId, epochSec);
                    File kmlFile = new File(exportDir, kmlFileName);
                    try (FileOutputStream fos = new FileOutputStream(kmlFile);
                         OutputStreamWriter writer = new OutputStreamWriter(fos, StandardCharsets.UTF_8)) {
                        writer.write(kmlContent);
                        writer.flush();
                    }
                    if (resultNames.length() > 0) {
                        resultNames.append(" / ");
                    }
                    resultNames.append(kmlFileName);
                }

                // Регламентная фоновая очистка записей старше 24 часов (ТЗ §4.3)
                pruneOldTelemetry(24L * 60L * 60L * 1000L);

                final String savedNames = resultNames.toString();
                final int count = history.size();
                if (callback != null) {
                    new Handler(Looper.getMainLooper()).post(() -> callback.onSuccess(savedNames, count));
                }
            } catch (Exception e) {
                if (callback != null) {
                    new Handler(Looper.getMainLooper()).post(() -> callback.onError("ОШИБКА ЭКСПОРТА: " + e.getMessage()));
                }
            }
        });
    }

    private static final String REASON_NO_LINK = "НЕТ СВЯЗИ: ПРИКАЗ НЕ ПЕРЕДАН";

    private final CommandDispatcher commandDispatcher = new CommandDispatcher(this::transmit, this::storeCommand, REASON_NO_LINK);

    private boolean transmit(TacticalCommand command) {
        boolean sent = false;
        if (directTransport.isConnected()) {
            sent |= directTransport.sendCommandDirect(command, activeUserId);
        }
        if (mqttTransport.isConnected()) {
            sent |= mqttTransport.publishCommand(command, activeUserId);
        }
        return sent;
    }

    private void storeCommand(long targetUserId, int commandType) {
        String netId = activeNetworkId.getValue() != null ? activeNetworkId.getValue() : "mesh-a";
        long now = System.currentTimeMillis();
        repository.insertCommand(new CommandEntity(
                UUID.randomUUID().toString(), netId, activeUserId, targetUserId, commandType, now, now));
    }

    private boolean isAuthorized(long targetUserId, String what) {
        // Валидация прав доступа (ACL) по AC-02.2
        if (hierarchyManager.isSubordinate(activeUserId, targetUserId)) {
            return true;
        }
        Log.w("TelemetryVM", "Отказ отправки " + what + ": боец [" + activeUserId + "] не уполномочен [" + targetUserId + "]");
        return false;
    }

    private static String notAuthorizedReason(long senderUserId, long targetUserId) {
        return "БОЕЦ [" + senderUserId + "] НЕ УПОЛНОМОЧЕН КОМАНДОВАТЬ [" + targetUserId + "]";
    }

    /**
     * Передача целеуказания подчиненному юниту (автономно + по эфиру).
     * Валидация прав субординации по ТЗ (AC-02.2) и сохранение в БД (AC-05.3).
     * В режиме имитатора цель применяется к генератору независимо от транспорта; в реальном
     * режиме приказ принят только если он ушёл в эфир. Метку и линию наведения рисуют только
     * после {@code accepted}.
     */
    public DispatchResult dispatchTargetCommand(long targetUserId, Waypoint waypoint) {
        if (waypoint == null) {
            return DispatchResult.rejected("ОРИЕНТИР НЕ ЗАДАН");
        }
        if (!isAuthorized(targetUserId, "приказа")) {
            return DispatchResult.rejected(notAuthorizedReason(activeUserId, targetUserId));
        }

        TacticalCommand command = new TacticalCommand(
                targetUserId,
                waypoint.getCallsign(),
                waypoint.getLatitude(),
                waypoint.getLongitude()
        );

        return commandDispatcher.dispatch(command, targetUserId, command.getCommandType(), isMockMode(),
                () -> mockGenerator.setUnitTarget(targetUserId, waypoint.getLatitude(), waypoint.getLongitude()));
    }

    /**
     * Передача команды запроса квитанции связи (CHECK_IN) подчиненному юниту (AC-05).
     * Валидация прав субординации по ТЗ (AC-02.2) и сохранение в БД (AC-05.3).
     * В режиме имитатора боец отвечает внеочередным кадром.
     */
    public boolean dispatchCheckInCommand(long targetUserId) {
        if (!isAuthorized(targetUserId, "CHECK_IN")) {
            return false;
        }
        TacticalCommand command = TacticalCommand.createCheckIn(targetUserId);

        return commandDispatcher.dispatch(command, targetUserId, LMashPayload.CMD_CHECK_IN, isMockMode(),
                () -> mockGenerator.checkInUnit(targetUserId)).accepted;
    }

    public boolean dispatchHoldCommand(long targetUserId) {
        return dispatchHoldCommand(targetUserId, 0.0, 0.0);
    }

    /**
     * HOLD: боец останавливается, прежняя цель и её ориентир снимаются.
     */
    public boolean dispatchHoldCommand(long targetUserId, double lat, double lon) {
        if (!isAuthorized(targetUserId, "HOLD")) {
            return false;
        }
        TacticalCommand command = TacticalCommand.createHold(targetUserId, lat, lon);

        boolean accepted = commandDispatcher.dispatch(command, targetUserId, LMashPayload.CMD_HOLD, isMockMode(),
                () -> mockGenerator.holdUnit(targetUserId)).accepted;
        if (accepted) {
            waypointManager.removeWaypointOfUnit(targetUserId);
        }
        return accepted;
    }

    /**
     * RETURN: целью бойца становится база (точка старта имитатора); прежний ориентир снимается.
     */
    public boolean dispatchReturnCommand(long targetUserId) {
        if (!isAuthorized(targetUserId, "RETURN")) {
            return false;
        }
        TacticalCommand command = TacticalCommand.createReturn(targetUserId);

        boolean accepted = commandDispatcher.dispatch(command, targetUserId, LMashPayload.CMD_RETURN, isMockMode(),
                () -> mockGenerator.returnUnitToBase(targetUserId)).accepted;
        if (accepted) {
            waypointManager.removeWaypointOfUnit(targetUserId);
        }
        return accepted;
    }

    public LiveData<List<CommandEntity>> getCommandsForActiveNetwork() {
        String netId = activeNetworkId.getValue() != null ? activeNetworkId.getValue() : "mesh-a";
        return repository.getCommandsForNetwork(netId);
    }

    public LiveData<DeviceConfigEntity> getDeviceConfig(long deviceSerial) {
        return repository.getDeviceConfig(deviceSerial);
    }

    // ---- Устройства сети: список, регистрация, переназначение ----

    public interface DeviceResultCallback {
        void onResult(DeviceOpResult result);
    }

    private LiveData<List<DeviceEntity>> devices;

    /**
     * Единственное место решения «можно ли управлять устройствами». Сейчас всегда да;
     * в волне 2 здесь появится проверка роли COMMANDER, экраны уже спрашивают именно этот метод.
     */
    public boolean canManageDevices() {
        return true;
    }

    /** Устройства активной сети; при смене сети список переключается сам. */
    public LiveData<List<DeviceEntity>> getDevices() {
        if (devices == null) {
            devices = Transformations.switchMap(activeNetworkId, netId -> {
                LiveData<List<DeviceEntity>> source = repository.getDevicesForNetwork(netId != null ? netId : "mesh-a");
                return source != null ? source : new MutableLiveData<List<DeviceEntity>>(new ArrayList<>());
            });
        }
        return devices;
    }

    /** Закрепляет серийный номер за бойцом (subjectId = id узла иерархии) в активной сети. */
    public void registerDevice(long serial, String subjectId, DeviceResultCallback callback) {
        String netId = activeNetworkId.getValue() != null ? activeNetworkId.getValue() : "mesh-a";
        DeviceEntity device = new DeviceEntity(UUID.randomUUID().toString(), netId, serial, subjectId, 0L);
        repository.registerDevice(device, result -> onDeviceOpDone(netId, result, callback));
    }

    /** Явно переназначает уже зарегистрированное устройство другому бойцу активной сети. */
    public void reassignDevice(long serial, String newSubjectId, DeviceResultCallback callback) {
        String netId = activeNetworkId.getValue() != null ? activeNetworkId.getValue() : "mesh-a";
        repository.reassignDevice(netId, serial, newSubjectId, result -> onDeviceOpDone(netId, result, callback));
    }

    private void onDeviceOpDone(String netId, DeviceOpResult result, DeviceResultCallback callback) {
        if (result.isOk()) {
            // Серийный номер бойца кэшируется: после смены привязки кэш устарел (чистим на потоке репозитория).
            userSerialCache.clear();
            prewarmUserSerialCache(netId);
        }
        if (callback != null) {
            new Handler(Looper.getMainLooper()).post(() -> callback.onResult(result));
        }
    }

    /** Бойцы активной иерархии, которых можно закрепить за устройством. */
    public List<HierarchyNode> getSoldierNodes() {
        // Менеджер синхронизируется на себе; список обходим под тем же замком, пока загрузка не меняет дерево.
        synchronized (hierarchyManager) {
            return DeviceUiText.soldiers(hierarchyManager.getRootNodes());
        }
    }

    /** Подпись бойца по subjectId устройства; для удалённого из иерархии бойца видно сырой идентификатор. */
    public String getSubjectLabel(String subjectId) {
        if (subjectId != null) {
            try {
                HierarchyNode node = hierarchyManager.findNodeById(Long.parseLong(subjectId));
                if (node != null) {
                    return DeviceUiText.subjectLabel(node);
                }
            } catch (NumberFormatException ignored) {
                // идентификатор не числовой: показываем как есть
            }
        }
        return DeviceUiText.unknownSubjectLabel(subjectId);
    }

    /**
     * Сохранение конфигурации устройства.
     * По ТЗ §18 и AC-03 статус выставляется PENDING («Ожидает применения»).
     * Локальное сохранение не считается успешным применением на устройстве (APPLIED).
     */
    public boolean saveAndTransmitDeviceConfig(DeviceConfigModel config) {
        if (config == null) return false;

        config.setSyncState(ConfigSyncState.PENDING);
        config.setLastSyncTimestampMs(System.currentTimeMillis());

        repository.saveDeviceConfig(DeviceConfigEntity.fromModel(config));
        return true;
    }
}
