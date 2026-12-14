package com.example.mobile_embedded_system.ui;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Transformations;

import com.example.mobile_embedded_system.AppServices;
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
import com.example.mobile_embedded_system.domain.network.ConfigExchange;
import com.example.mobile_embedded_system.domain.UnitHierarchyManager;
import android.os.Handler;
import android.os.Looper;

import com.example.mobile_embedded_system.domain.GpxTrackSerializer;
import com.example.mobile_embedded_system.domain.HierarchyNode;
import com.example.mobile_embedded_system.domain.KmlTrackSerializer;
import com.example.mobile_embedded_system.domain.orders.CommandStatus;
import com.example.mobile_embedded_system.domain.orders.IncomingOrder;
import com.example.mobile_embedded_system.domain.orders.OrderJournalEntry;
import com.example.mobile_embedded_system.domain.orders.OrderReplies;
import com.example.mobile_embedded_system.domain.orders.OutgoingOrders;
import com.example.mobile_embedded_system.domain.orders.RemoteWipe;
import com.example.mobile_embedded_system.enroll.EnrollmentIssuer;
import com.example.mobile_embedded_system.enroll.EnrollmentRecord;
import com.example.mobile_embedded_system.enroll.IssuedCode;
import com.example.mobile_embedded_system.enroll.Permissions;
import com.example.mobile_embedded_system.enroll.RepositoryDeviceRegistrar;
import com.example.mobile_embedded_system.enroll.Role;
import com.example.mobile_embedded_system.enroll.RosterApplier;
import com.example.mobile_embedded_system.enroll.SubordinateRegistrar;
import com.example.mobile_embedded_system.enroll.WipeTokens;
import com.example.mobile_embedded_system.security.AndroidWipeTargets;
import com.example.mobile_embedded_system.security.KeyStoreManager;
import com.example.mobile_embedded_system.security.WipeManager;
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
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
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

    /** Итог приказа приходит на главном потоке: отправка идёт на потоке репозитория (она работает с БД). */
    public interface DispatchCallback {
        void onResult(DispatchResult result);
    }

    public interface WipeCallback {
        void onDone(WipeManager.WipeReport report);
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

    private static final long NO_USER = -1L;

    private final AppServices services;
    /** Подключение, выданное при enrollment; null, если приложение не подключено (тогда ViewModel инертна). */
    private final EnrollmentRecord enrollment;
    private final Role role;
    /** Личность владельца приложения: из enrollment, не меняется до конца жизни ViewModel. */
    private final long selfUserId;
    private final TelemetryRepository repository;
    private final KeyStoreManager keyStoreManager;
    private final MockTelemetryGenerator mockGenerator;
    private final MqttTransportManager mqttTransport;
    private final DirectConnectionManager directTransport;
    private final TacticalWaypointManager waypointManager;
    private final UnitHierarchyManager hierarchyManager;
    private final OrderNotifier orderNotifier;
    private final CommandDispatcher commandDispatcher;
    /** Командир: ACK, сроки и журнал исходящих приказов. */
    private final OutgoingOrders outgoingOrders;
    /** Боец: ACK «получено», «принято» и «отклонено». */
    private final OrderReplies orderReplies;
    /** Боец: исполнение приказа WIPE. */
    private final RemoteWipe remoteWipe;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile boolean wiped = false;

    /**
     * Токены удалённого стирания. До {@link #setWipeTokens} токенов нет: боец отклоняет любой WIPE (ACK
     * «отклонено»), командир не может его отдать.
     */
    private volatile WipeTokens wipeTokens = NO_WIPE_TOKENS;
    private static final WipeTokens NO_WIPE_TOKENS = new WipeTokens() {
        @Override
        public boolean verify(long presented) {
            return false;
        }

        @Override
        public long tokenFor(long serial) {
            return 0L;
        }
    };
    private final MutableLiveData<WipeManager.WipeReport> remoteWipeDone = new MutableLiveData<>();
    private LiveData<List<OrderJournalEntry>> orderJournal;
    private static final long ORDER_SWEEP_INTERVAL_MS = 5_000L;
    private final Runnable orderSweepTask = new Runnable() {
        @Override
        public void run() {
            if (wiped) {
                return;
            }
            sweepOrders();
            mainHandler.postDelayed(this, ORDER_SWEEP_INTERVAL_MS);
        }
    };

    private final AtomicLong connectionGeneration = new AtomicLong();
    private final MutableLiveData<ConnectionState> connectionState = new MutableLiveData<>(ConnectionState.DISCONNECTED);
    private final MutableLiveData<String> loadedHierarchy = new MutableLiveData<>();

    public LiveData<String> getLoadedHierarchy() {
        return loadedHierarchy;
    }

    private final MutableLiveData<String> activeNetworkId;

    private final Object ordersLock = new Object();
    private final List<IncomingOrder> incomingOrderList = new ArrayList<>();
    private final MutableLiveData<List<IncomingOrder>> incomingOrders = new MutableLiveData<>(new ArrayList<>());

    // Сохранение состояния экрана при смене тем и конфигурации
    private double lastLat = Double.NaN;
    private double lastLon = Double.NaN;
    private double lastZoom = 14.0;
    private double lastBearing = 0.0;
    private boolean hasSavedCamera = false;

    private final java.util.Map<String, Long> userSerialCache = new java.util.concurrent.ConcurrentHashMap<>();

    /** Боец, выбранный на карте или в списке: только выбор экрана, личность и права не меняет. */
    private volatile long selectedUnitId;
    private boolean isTrackUp = false;

    private volatile LinkMode linkMode = LinkMode.MOCK;
    /** Параметры последнего MQTT-подключения: по ним эфир возвращается, когда пользователь вернулся в сеть из подключения. */
    private volatile String lastBrokerUrl;
    private volatile String lastClientId;
    private volatile BrokerSecurity lastBrokerSecurity;
    private final MutableLiveData<LinkMode> linkModeLive = new MutableLiveData<>(LinkMode.MOCK);
    private boolean initialLinkClaimed = false;

    // Состав сети грузится из БД асинхронно; пока он не загружен, имитатор не пишет данных.
    private volatile boolean rosterReady = false;
    private final AtomicLong rosterEpoch = new AtomicLong();

    /**
     * Строится только после enrollment: роль и userId берутся из подключения, а не выбираются на экране.
     * Если подключения нет, ViewModel инертна (ни имитатора, ни иерархии, ни прав); экран подключения с ней
     * не работает. Вызывать на главном потоке можно, если {@link AppServices} уже прогреты.
     */
    public TelemetryViewModel(@NonNull Application application) {
        super(application);
        this.services = AppServices.get(application);
        // Токены удалённого стирания лежат в защищённом хранилище; их читают только в фоне (verify и tokenFor).
        setWipeTokens(services.getWipeTokens());
        this.enrollment = services.enrollmentSnapshot();
        this.role = enrollment != null ? enrollment.getRole() : null;
        this.selfUserId = enrollment != null ? enrollment.getUserId() : NO_USER;
        this.selectedUnitId = selfUserId;
        this.activeNetworkId = new MutableLiveData<>(enrollment != null ? enrollment.getNetworkId() : "mesh-a");
        this.repository = new TelemetryRepository(application);
        this.keyStoreManager = services.keyStoreManager();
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
        this.mqttTransport = new MqttTransportManager(repository, keyStoreManager, services.commandSequencer());
        this.directTransport = new DirectConnectionManager(repository, keyStoreManager,
                mqttTransport.getDiagnosticsModel(), services.commandSequencer());
        this.waypointManager = new TacticalWaypointManager();
        this.hierarchyManager = UnitHierarchyManager.detached(repository.getSubjectDao(), repository.getExecutorService());
        this.orderNotifier = new OrderNotifier(application);
        this.commandDispatcher = new CommandDispatcher(this::transmit, this::storeCommand, REASON_NO_LINK);
        this.outgoingOrders = new OutgoingOrders(repository.getCommandDao(), (net, userId) -> {
            DeviceEntity device = repository.getDeviceForUserSync(net, userId);
            return device != null ? Long.valueOf(device.serial) : null;
        }, System::currentTimeMillis);
        this.orderReplies = new OrderReplies(repository.getCommandDao(), this::sendAck);
        this.remoteWipe = new RemoteWipe(new WipeTokens() {
            @Override
            public boolean verify(long presented) {
                return wipeTokens.verify(presented);
            }

            @Override
            public long tokenFor(long serial) {
                return wipeTokens.tokenFor(serial);
            }
        }, this::sendAck, this::wipeRemotely);

        this.hierarchyManager.setOnNetworkLoaded(() -> {
            loadedHierarchy.postValue(hierarchyManager.getCurrentNetworkId());
            applyPendingRosterOnce();
        });
        if (enrollment != null) {
            bindEnrollment();
            markRosterLoading();
            prewarmUserSerialCache(enrollment.getNetworkId());
            // Генератор здесь не запускается: до выбора связи (карта делает его один раз, claimInitialLink) он
            // писал бы строки в записи реальных участников, и после перезапуска они перекрывали бы принятые
            // кадры (Р-12, D-1).
        }
    }

    /** Связывает транспорты, иерархию и права с подключением. Один раз, из конструктора. */
    private void bindEnrollment() {
        final String netId = enrollment.getNetworkId();
        hierarchyManager.setEditPermission(() -> Permissions.canEditHierarchy(role));
        hierarchyManager.attachSelf(selfUserId, netId);

        mqttTransport.setNetworkConfig(netId, enrollment.getRootTopic(), enrollment.getHierarchyPath());
        directTransport.setNetworkRoot(netId);
        boolean lenient = AppServices.isStandLenientBinding();
        repository.setBindingPolicy(lenient ? TelemetryRepository.BindingPolicy.LENIENT : TelemetryRepository.BindingPolicy.STRICT);
        mqttTransport.setProtectedNetwork(!lenient);
        mqttTransport.setReplayGuard(services.replayGuard());
        mqttTransport.setCommandKeyId(enrollment.getKeyId());
        directTransport.setCommandKeyId(enrollment.getKeyId());
        repository.createNetwork(new NetworkEntity(netId, "Сеть " + netId, enrollment.getRootTopic(), System.currentTimeMillis()));

        if (role == Role.FIGHTER) {
            Long serial = com.example.mobile_embedded_system.data.DeviceSerial.parse(enrollment.getSerial());
            if (serial != null) {
                mqttTransport.setOwnSerial(serial);
            }
            mqttTransport.setCommandListener(this::onIncomingCommand);
            loadIncomingOrdersFromJournal(netId);
        } else if (role == Role.COMMANDER) {
            mqttTransport.setAckListener(this::onAck);
            mqttTransport.setCheckInResponseListener(this::onCheckInResponse);
            // Конфигурация устройств (K-4): клиент в топиках - серийный номер из подключения, а не userId
            Long clientSerial = com.example.mobile_embedded_system.data.DeviceSerial.parse(enrollment.getSerial());
            if (clientSerial != null) {
                mqttTransport.setClientSerial(clientSerial);
            }
            mqttTransport.setConfigReplyListener(this::onConfigReply);
            mainHandler.postDelayed(orderSweepTask, ORDER_SWEEP_INTERVAL_MS);
        }
    }

    /**
     * Токены удалённого стирания (реализация и хранение в пакете enroll). Вызывается один раз после создания
     * ViewModel; до этого WIPE у бойца отклоняется, а командир его отдать не может.
     */
    public void setWipeTokens(WipeTokens tokens) {
        this.wipeTokens = tokens != null ? tokens : NO_WIPE_TOKENS;
    }

    // ---- Выпуск кодов подключения и состав из кода MES2 (командир) ----

    /** Итог выпуска кода: на главном потоке, ровно один из двух методов. */
    public interface IssueCallback {
        void onIssued(IssuedCode code);

        /** @param message понятная командиру причина отказа */
        void onRefused(String message);
    }

    /**
     * Выпускает код подключения бойцу или подкомандиру (только командир). Считает PBKDF2 и читает ключ сети из
     * Keystore, поэтому идёт на отдельном потоке; в БД и дерево ничего не пишет: боец вносится отдельным шагом
     * {@link #registerIssuedCode}, чтобы экран успел показать код.
     */
    public void issueEnrollmentCode(long userId, long serial, Role recipientRole, String relPath, IssueCallback callback) {
        if (!isEnrolled() || !Permissions.canIssueEnrollmentCodes(role)) {
            mainHandler.post(() -> callback.onRefused("Выпускать коды может только командир."));
            return;
        }
        final EnrollmentIssuer issuer = services.enrollmentIssuer(hierarchyManager,
                (networkId, candidate) -> repository.getDeviceBySerialSync(networkId, candidate) != null);
        new Thread(() -> {
            try {
                IssuedCode issued = issuer.issue(userId, serial, recipientRole, relPath);
                mainHandler.post(() -> callback.onIssued(issued));
            } catch (EnrollmentIssuer.IssueException e) {
                mainHandler.post(() -> callback.onRefused(e.getMessage()));
            } catch (RuntimeException e) {
                Log.e("TelemetryVM", "Выпуск кода не удался: " + e.getClass().getSimpleName());
                mainHandler.post(() -> callback.onRefused("Код не выпущен: внутренняя ошибка. Повторите."));
            }
        }, "issue-code").start();
    }

    /** Вносит выпущенного бойца в дерево и закрепляет за ним устройство; итог приходит на главном потоке. */
    public void registerIssuedCode(IssuedCode issued, java.util.function.Consumer<SubordinateRegistrar.Outcome> done) {
        if (!isEnrolled() || !Permissions.canEditHierarchy(role)) {
            mainHandler.post(() -> done.accept(null));
            return;
        }
        EnrollmentIssuer.registerIssued(issued, hierarchyManager, new RepositoryDeviceRegistrar(repository),
                outcome -> mainHandler.post(() -> {
                    if (outcome != null && outcome.isOk()) {
                        // Серийный номер нового бойца нужен журналу приказов: кэш устарел.
                        userSerialCache.clear();
                        prewarmUserSerialCache(currentNetworkId());
                    }
                    done.accept(outcome);
                }));
    }

    /** Состав из кода MES2 применяется один раз за жизнь ViewModel, после загрузки дерева. */
    private final AtomicBoolean rosterApplyStarted = new AtomicBoolean();

    /** Итог применения отложенного состава: одна строка, ровно как для лога и тоста. */
    private final MutableLiveData<String> rosterApplied = new MutableLiveData<>();

    public LiveData<String> getRosterApplied() {
        return rosterApplied;
    }

    /**
     * Вызывается после каждой загрузки иерархии (поток исполнителя, под замком менеджера): у командира с
     * отложенным составом из кода MES2 вносит его в дерево. Тяжёлое (чтение секрета в Keystore) уходит на свой
     * поток, чтобы не держать замок иерархии.
     */
    private void applyPendingRosterOnce() {
        if (enrollment == null || role != Role.COMMANDER || wiped) {
            return;
        }
        if (!enrollment.getNetworkId().equals(hierarchyManager.getCurrentNetworkId())
                || !rosterApplyStarted.compareAndSet(false, true)) {
            return;
        }
        new Thread(() -> {
            try {
                new RosterApplier(hierarchyManager, new RepositoryDeviceRegistrar(repository))
                        .applyPending(services.enrollment(), report -> {
                            if (report.getAdded() == 0 && report.getAlreadyPresent().isEmpty()
                                    && report.getFailures().isEmpty()) {
                                return; // отложенного состава не было: сообщать нечего
                            }
                            StringBuilder line = new StringBuilder(IssueUiText.rosterSummary(report.getAdded(),
                                    report.getAlreadyPresent().size(), report.getFailures().size()));
                            for (RosterApplier.Failure failure : report.getFailures()) {
                                line.append("; ").append(failure.getUserId()).append(": ").append(failure.getOutcome());
                            }
                            Log.i("TelemetryVM", line.toString());
                            rosterApplied.postValue(line.toString());
                            if (report.getAdded() > 0) {
                                userSerialCache.clear();
                                prewarmUserSerialCache(currentNetworkId());
                            }
                        });
            } catch (RuntimeException e) {
                Log.w("TelemetryVM", "Состав из кода не применён: " + e.getClass().getSimpleName());
                rosterApplyStarted.set(false);
            }
        }, "roster-apply").start();
    }

    // ---- Личность и права ----

    /** Подключено ли приложение (и не стёрто ли оно). Пока нет, ни приказов, ни прав. */
    public boolean isEnrolled() {
        return enrollment != null && !wiped;
    }

    /** Роль из enrollment; null, если не подключено. */
    public Role getRole() {
        return enrollment != null ? role : null;
    }

    /** userId владельца приложения: личность, выданная при enrollment. Не равен выбору на карте. */
    public long getSelfUserId() {
        return selfUserId;
    }

    public boolean canDispatchOrders() {
        return isEnrolled() && Permissions.canDispatchOrders(role);
    }

    public boolean canEditHierarchy() {
        return isEnrolled() && Permissions.canEditHierarchy(role);
    }

    public boolean canSeeUsersAndHierarchy() {
        return isEnrolled() && Permissions.canSeeUsersAndHierarchy(role);
    }

    public boolean isFighter() {
        return isEnrolled() && role == Role.FIGHTER;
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
     * Начальный выбор связи (MQTT стенда или имитатор) делается один раз на жизнь ViewModel: возврат на вкладку
     * «Карта» или пересоздание экрана не должны каждый раз гасить имитатор и переподключать брокер.
     *
     * @return true только при первом вызове
     */
    public boolean claimInitialLink() {
        if (initialLinkClaimed) {
            return false;
        }
        initialLinkClaimed = true;
        return true;
    }

    /** Бойцы, которых показывает экран: командир видит свой состав, боец только себя. */
    public List<Long> getSquadUserIds() {
        if (isFighter()) {
            return java.util.Collections.singletonList(selfUserId);
        }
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
            boolean enrolledNetwork = enrollment != null && networkId.equals(enrollment.getNetworkId());
            mqttTransport.setNetworkConfig(networkId, enrolledNetwork ? enrollment.getRootTopic() : root,
                    enrolledNetwork ? enrollment.getHierarchyPath() : "7F10/21A0");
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
            } else if (linkMode == LinkMode.MQTT && enrolledNetwork && lastBrokerUrl != null) {
                // Вернулись в сеть из подключения (Р-01): ключи и корень темы у неё есть, эфир поднимаем сами.
                // В чужой сети (без ключей) MQTT остаётся выключенным: ей нечем расшифровывать.
                startMqttMode(lastBrokerUrl, lastClientId, lastBrokerSecurity);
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

    /** Выбранный на экране боец. Только выбор; кто отдаёт приказы, определяет {@link #getSelfUserId()}. */
    public long getSelectedUnitId() {
        return selectedUnitId;
    }

    public void setSelectedUnitId(long unitId) {
        this.selectedUnitId = unitId;
    }

    /** @deprecated прежнее имя {@link #getSelectedUnitId()}; личность владельца это {@link #getSelfUserId()}. */
    @Deprecated
    public long getActiveUserId() {
        return selectedUnitId;
    }

    /** @deprecated прежнее имя {@link #setSelectedUnitId(long)}. */
    @Deprecated
    public void setActiveUserId(long activeUserId) {
        this.selectedUnitId = activeUserId;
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
        lastBrokerUrl = brokerUrl;
        lastClientId = clientId;
        lastBrokerSecurity = security;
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

    /**
     * Подключение к брокеру из enrollment: {@code ssl://host:port}, доверие только CA из подключения, проверка
     * имени хоста. Логина в подключении нет: брокер с логином (стенд) подключается через
     * {@link #startMqttMode(String, String, BrokerSecurity)} с его настройками.
     *
     * @return false, если приложение не подключено или CA из подключения не годится
     */
    public boolean startEnrolledMqttMode(String clientId) {
        if (!isEnrolled()) {
            return false;
        }
        try {
            BrokerSecurity security = BrokerSecurity.of(null, null, enrollment.getCaPem());
            startMqttMode("ssl://" + enrollment.getBrokerHost() + ":" + enrollment.getBrokerPort(), clientId, security);
            return true;
        } catch (java.security.GeneralSecurityException | java.io.IOException e) {
            Log.e("TelemetryVM", "CA брокера из подключения не годится: " + e.getMessage());
            return false;
        }
    }

    /**
     * «Стереть всё»: транспорты, БД, ключи, настройки, файлы стенда, кэши, уведомления (порядок в
     * {@link WipeManager}). Идёт на отдельном потоке; после этого ViewModel мертва, а {@link AppServices}
     * сброшены. Экран обязан вернуться к подключению (перезапуск активности).
     */
    public void wipeAll(WipeCallback callback) {
        wiped = true;
        orderNotifier.cancel();
        mainHandler.removeCallbacks(orderSweepTask);
        Thread worker = new Thread(() -> {
            java.util.concurrent.ExecutorService executor = repository.getExecutorService();
            List<AndroidWipeTargets.TransportStopper> stoppers = Arrays.asList(
                    () -> mainHandler.post(mockGenerator::stop),
                    mqttTransport::disconnect,
                    directTransport::disconnect,
                    () -> {
                        if (executor != null) {
                            executor.shutdownNow();
                        }
                    });
            WipeManager.WipeReport report = new WipeManager(
                    new AndroidWipeTargets(getApplication(), stoppers, services.networkKeys())).wipe();
            AppServices.reset();
            if (callback != null) {
                mainHandler.post(() -> callback.onDone(report));
            }
        }, "wipe-all");
        worker.start();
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
        mainHandler.removeCallbacks(orderSweepTask);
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

        // Трек берётся только из активной сети: одинаковый userId в сети А и Б не должен смешиваться (AC-02, A6).
        final String exportNetworkId = activeNetworkId.getValue() != null ? activeNetworkId.getValue() : "mesh-a";
        repository.getExecutorService().execute(() -> {
            try {
                List<TelemetryEntity> history = repository.getHistoryForUserInNetworkSync(userId, exportNetworkId, 0L);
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
    private static final String REASON_NOT_ENROLLED = "ПРИЛОЖЕНИЕ НЕ ПОДКЛЮЧЕНО К СЕТИ";
    private static final String REASON_NO_ROLE = "ВАША РОЛЬ НЕ ПОЗВОЛЯЕТ ОТДАВАТЬ ПРИКАЗЫ";
    private static final String REASON_NO_DEVICE = "У БОЙЦА НЕТ ЗАРЕГИСТРИРОВАННОГО УСТРОЙСТВА";
    private static final String REASON_NO_WIPE_TOKEN = "ТОКЕН СТИРАНИЯ НЕДОСТУПЕН";
    private static final String REASON_WIPE_NEEDS_LINK = "СТИРАНИЕ ДОСТУПНО ТОЛЬКО ПРИ РЕАЛЬНОЙ СВЯЗИ";
    private static final String REASON_WIPE_SELF = "НЕЛЬЗЯ СТЕРЕТЬ СВОЁ УСТРОЙСТВО ПРИКАЗОМ";

    private String currentNetworkId() {
        String id = activeNetworkId.getValue();
        return id != null ? id : "mesh-a";
    }

    /** Серийный номер устройства бойца в активной сети; null, если устройство не зарегистрировано. Не на главном потоке. */
    private Long registeredSerialOf(long userId) {
        DeviceEntity device = repository.getDeviceForUserSync(currentNetworkId(), userId);
        return device != null ? Long.valueOf(device.serial) : null;
    }

    /** Отправка в эфир на потоке репозитория: адресат — серийный номер устройства бойца (топик {@code to/<serial>}). */
    private boolean transmit(TacticalCommand command) {
        Long serial = registeredSerialOf(command.getTargetUserId());
        if (serial == null) {
            return false;
        }
        boolean sent = false;
        // токен стирания по прямому каналу не ходит: WIPE только через MQTT (прямой канал не менялся)
        if (command.getCommandType() != LMashPayload.CMD_WIPE && directTransport.isConnected()) {
            sent |= directTransport.sendCommandDirect(command, selfUserId, serial);
        }
        if (mqttTransport.isConnected()) {
            sent |= mqttTransport.publishCommand(command, selfUserId, serial);
        }
        return sent;
    }

    private void storeCommand(long targetUserId, int commandType, CommandStatus status, boolean sentOverAir) {
        String netId = currentNetworkId();
        long now = System.currentTimeMillis();
        long sequence = 0L;
        if (sentOverAir) {
            try {
                sequence = services.sequences().lastOutbound(netId);
            } catch (RuntimeException e) {
                Log.w("TelemetryVM", "Не удалось прочитать последний sequence", e);
            }
        }
        CommandEntity entity = new CommandEntity(UUID.randomUUID().toString(), netId, selfUserId, targetUserId,
                commandType, sequence, now);
        entity.setStatusValue(status);
        repository.insertCommand(entity);
    }

    /**
     * Проверка прав до отправки: подключено ли приложение, позволяет ли роль отдавать приказы и стоит ли цель
     * ниже владельца в дереве (AC-02.2). Права по роли проверяются здесь же, а не только в UI.
     *
     * @return причина отказа или null, если можно
     */
    private String authorizationError(long targetUserId, String what) {
        if (!isEnrolled()) {
            return REASON_NOT_ENROLLED;
        }
        if (!Permissions.canDispatchOrders(role)) {
            Log.w("TelemetryVM", "Отказ отправки " + what + ": роль " + role + " не отдаёт приказов");
            return REASON_NO_ROLE;
        }
        if (!hierarchyManager.isSubordinate(selfUserId, targetUserId)) {
            Log.w("TelemetryVM", "Отказ отправки " + what + ": боец [" + selfUserId + "] не уполномочен [" + targetUserId + "]");
            return notAuthorizedReason(selfUserId, targetUserId);
        }
        return null;
    }

    private static String notAuthorizedReason(long senderUserId, long targetUserId) {
        return "БОЕЦ [" + senderUserId + "] НЕ УПОЛНОМОЧЕН КОМАНДОВАТЬ [" + targetUserId + "]";
    }

    /**
     * Общий путь приказа: права, затем (на потоке репозитория) устройство адресата, имитатор или эфир, запись в
     * журнал со статусом. Итог приходит на главном потоке. {@code onAccepted} выполняется там же, до
     * {@code callback}, и только если приказ принят.
     */
    private void dispatch(TacticalCommand command, int commandType, String what, Runnable mockEffect,
                          Runnable onAccepted, DispatchCallback callback) {
        final long target = command.getTargetUserId();
        String denied = authorizationError(target, what);
        if (denied != null) {
            finishDispatch(DispatchResult.rejected(denied), null, callback);
            return;
        }
        java.util.concurrent.ExecutorService executor = repository.getExecutorService();
        if (executor == null || executor.isShutdown()) {
            finishDispatch(DispatchResult.rejected(REASON_NO_LINK), null, callback);
            return;
        }
        final boolean mock = isMockMode();
        executor.execute(() -> {
            DispatchResult result;
            if (!mock && registeredSerialOf(target) == null) {
                result = DispatchResult.rejected(REASON_NO_DEVICE);
            } else {
                // Имитатор живёт на главном потоке (его таймер на Looper), поэтому эффект уходит туда.
                Runnable effect = mockEffect == null ? null : () -> mainHandler.post(mockEffect);
                try {
                    result = commandDispatcher.dispatch(command, target, commandType, mock, effect);
                } catch (RuntimeException e) {
                    Log.e("TelemetryVM", "Приказ не отправлен: " + e.getMessage(), e);
                    result = DispatchResult.rejected(REASON_NO_LINK);
                }
            }
            finishDispatch(result, onAccepted, callback);
        });
    }

    private void finishDispatch(DispatchResult result, Runnable onAccepted, DispatchCallback callback) {
        Runnable deliver = () -> {
            if (result.accepted && onAccepted != null) {
                onAccepted.run();
            }
            if (callback != null) {
                callback.onResult(result);
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            deliver.run();
        } else {
            mainHandler.post(deliver);
        }
    }

    /**
     * Передача целеуказания подчиненному юниту. Права по роли и субординации (AC-02.2), затем журнал приказов
     * (AC-05.3). В режиме имитатора цель применяется к генератору независимо от транспорта; в реальном
     * режиме приказ принят только если он ушёл в эфир. Метку и линию наведения рисуют только после
     * {@code accepted}. Итог приходит в {@code callback} на главном потоке.
     */
    public void dispatchTargetCommand(long targetUserId, Waypoint waypoint, DispatchCallback callback) {
        if (waypoint == null) {
            finishDispatch(DispatchResult.rejected("ОРИЕНТИР НЕ ЗАДАН"), null, callback);
            return;
        }
        TacticalCommand command = new TacticalCommand(
                targetUserId,
                waypoint.getCallsign(),
                waypoint.getLatitude(),
                waypoint.getLongitude()
        );
        dispatch(command, command.getCommandType(), "приказа",
                () -> mockGenerator.setUnitTarget(targetUserId, waypoint.getLatitude(), waypoint.getLongitude()),
                null, callback);
    }

    /** Запрос квитанции связи (CHECK_IN); в режиме имитатора боец отвечает внеочередным кадром. */
    public void dispatchCheckInCommand(long targetUserId, DispatchCallback callback) {
        dispatch(TacticalCommand.createCheckIn(targetUserId), LMashPayload.CMD_CHECK_IN, "CHECK_IN",
                () -> mockGenerator.checkInUnit(targetUserId), null, callback);
    }

    public void dispatchHoldCommand(long targetUserId, DispatchCallback callback) {
        dispatchHoldCommand(targetUserId, 0.0, 0.0, callback);
    }

    /** HOLD: боец останавливается, прежняя цель и её ориентир снимаются. */
    public void dispatchHoldCommand(long targetUserId, double lat, double lon, DispatchCallback callback) {
        dispatch(TacticalCommand.createHold(targetUserId, lat, lon), LMashPayload.CMD_HOLD, "HOLD",
                () -> mockGenerator.holdUnit(targetUserId),
                () -> waypointManager.removeWaypointOfUnit(targetUserId), callback);
    }

    /** RETURN: целью бойца становится база (точка старта имитатора); прежний ориентир снимается. */
    public void dispatchReturnCommand(long targetUserId, DispatchCallback callback) {
        dispatch(TacticalCommand.createReturn(targetUserId), LMashPayload.CMD_RETURN, "RETURN",
                () -> mockGenerator.returnUnitToBase(targetUserId),
                () -> waypointManager.removeWaypointOfUnit(targetUserId), callback);
    }

    /**
     * Удалённое стирание бойца (WIPE). Только командир (право и субординация как у остальных приказов); боец
     * должен быть из дерева с зарегистрированным устройством, токен берётся из {@link WipeTokens#tokenFor}
     * (0 — отказ «токен недоступен»). В режиме имитатора WIPE не отдаётся: стирать там нечего, а «подтверждение»
     * без бойца было бы ложью. Приказ записывается в журнал как остальные; его статус меняется по ACK бойца
     * («принято» -> ACKNOWLEDGED, «отклонено» -> REJECTED) или по сроку. Экран обязан вызывать метод только из
     * {@code OrderAuth.confirm} после отдельного подтверждения (удержание кнопки); это проверяет OrderAuthGateTest.
     */
    public void dispatchWipeCommand(long targetUserId, DispatchCallback callback) {
        String denied = authorizationError(targetUserId, "WIPE");
        if (denied == null && targetUserId == selfUserId) {
            denied = REASON_WIPE_SELF;
        }
        if (denied == null && isMockMode()) {
            denied = REASON_WIPE_NEEDS_LINK;
        }
        java.util.concurrent.ExecutorService executor = repository.getExecutorService();
        if (denied == null && (executor == null || executor.isShutdown())) {
            denied = REASON_NO_LINK;
        }
        if (denied != null) {
            finishDispatch(DispatchResult.rejected(denied), null, callback);
            return;
        }
        executor.execute(() -> {
            DispatchResult result;
            Long serial = registeredSerialOf(targetUserId);
            long token = serial != null ? wipeTokens.tokenFor(serial) : 0L;
            if (serial == null) {
                result = DispatchResult.rejected(REASON_NO_DEVICE);
            } else if (token == 0L) {
                result = DispatchResult.rejected(REASON_NO_WIPE_TOKEN);
            } else {
                try {
                    result = commandDispatcher.dispatch(TacticalCommand.createWipe(targetUserId, token), targetUserId,
                            LMashPayload.CMD_WIPE, false, null);
                } catch (RuntimeException e) {
                    Log.e("TelemetryVM", "WIPE не отправлен: " + e.getMessage(), e);
                    result = DispatchResult.rejected(REASON_NO_LINK);
                }
            }
            finishDispatch(result, null, callback);
        });
    }

    // ---- ACK, сроки и журнал приказов командира ----

    /** ACK из сети (поток MQTT-обратного вызова): обработка уходит на поток репозитория. Обрабатывает только командир. */
    private void onAck(MqttTransportManager.IncomingAck ack) {
        java.util.concurrent.ExecutorService executor = repository.getExecutorService();
        if (repository.getCommandDao() == null || executor == null || executor.isShutdown()) {
            return;
        }
        final boolean commander = isEnrolled() && role == Role.COMMANDER;
        executor.execute(() -> {
            OutgoingOrders.AckOutcome outcome = outgoingOrders.onAck(ack, selfUserId, commander);
            if (outcome != OutgoingOrders.AckOutcome.APPLIED) {
                Log.d("TelemetryVM", "ACK не применён (" + outcome + "): serial=" + ack.getFromSerial()
                        + ", acked=" + ack.getAckedSequence() + ", result=" + ack.getResult());
            }
        });
    }

    /**
     * Ответ устройства на CHECK_IN, уже сохранённый в БД (поток MQTT-обратного вызова): обработка уходит на поток
     * репозитория. Обрабатывает только командир.
     */
    private void onCheckInResponse(String netId, long deviceSerial, long sequence) {
        java.util.concurrent.ExecutorService executor = repository.getExecutorService();
        if (repository.getCommandDao() == null || executor == null || executor.isShutdown()) {
            return;
        }
        final boolean commander = isEnrolled() && role == Role.COMMANDER;
        executor.execute(() -> {
            OutgoingOrders.ResponseOutcome outcome = outgoingOrders.onCheckInResponse(netId, deviceSerial, commander);
            if (outcome != OutgoingOrders.ResponseOutcome.APPLIED) {
                Log.d("TelemetryVM", "Ответ на CHECK_IN не применён (" + outcome + "): serial=" + deviceSerial
                        + ", seq=" + sequence);
            }
        });
    }

    /** Проверка сроков ответа исходящих приказов (раз в {@link #ORDER_SWEEP_INTERVAL_MS}, на потоке репозитория). */
    private void sweepOrders() {
        java.util.concurrent.ExecutorService executor = repository.getExecutorService();
        if (repository.getCommandDao() == null || executor == null || executor.isShutdown()) {
            return;
        }
        final String netId = currentNetworkId();
        executor.execute(() -> {
            try {
                outgoingOrders.sweep(netId);
            } catch (RuntimeException e) {
                Log.w("TelemetryVM", "Проверка сроков приказов не удалась: " + e.getMessage());
            }
        });
    }

    /**
     * Журнал приказов командира: исходящие приказы активной сети, новые первыми, с адресатом (userId и serial),
     * подписью типа, статусом, причиной FAILED и временем. Обновляется сам при смене статуса (ACK, срок).
     * У бойца журнал пуст. Экран: {@code OrdersJournalFragment}.
     */
    public LiveData<List<OrderJournalEntry>> getOrderJournal() {
        if (orderJournal == null) {
            orderJournal = Transformations.switchMap(activeNetworkId, netId -> {
                final String net = netId != null ? netId : "mesh-a";
                LiveData<List<CommandEntity>> source = isEnrolled() && role == Role.COMMANDER
                        ? repository.getCommandsForNetwork(net) : null;
                if (source == null) {
                    return new MutableLiveData<List<OrderJournalEntry>>(new ArrayList<>());
                }
                return Transformations.map(source, rows -> OrderJournalEntry.outgoing(rows, userId -> {
                    Long cached = userSerialCache.get(net + "/" + userId);
                    return cached != null ? cached : 0L;
                }));
            });
        }
        return orderJournal;
    }

    /** Отправка ACK по сети с серийного номера и userId этого устройства; блокирует до PUBACK. true: брокер принял. */
    private boolean sendAck(long commanderUserId, long ackedSequence, int result) {
        return mqttTransport.publishAck(commanderUserId, ackedSequence, result, selfUserId);
    }

    // ---- Приём приказов бойцом ----

    /** Принятые приказы, новые первыми. Пустой список у командира. */
    public LiveData<List<IncomingOrder>> getIncomingOrders() {
        return incomingOrders;
    }

    /** Вызывается транспортом после расшифровки, проверки адресата и защиты от повтора; исключение означает «не принято». */
    private void onIncomingCommand(MqttTransportManager.IncomingCommand command) {
        if (command.getCommandType() == LMashPayload.CMD_WIPE) {
            onIncomingWipe(command);
            return;
        }
        if (!isFighter()) {
            throw new IllegalStateException("команды принимает только боец");
        }
        java.util.concurrent.ExecutorService executor = repository.getExecutorService();
        if (repository.getCommandDao() == null || executor == null || executor.isShutdown()) {
            throw new IllegalStateException("журнал приказов недоступен");
        }
        CommandEntity entity = IncomingOrder.toEntity(command, selfUserId, System.currentTimeMillis());
        repository.insertCommand(entity);
        IncomingOrder order = IncomingOrder.from(entity, command);
        synchronized (ordersLock) {
            incomingOrderList.add(0, order);
            incomingOrders.postValue(new ArrayList<>(incomingOrderList));
        }
        applyOrderToLocalMap(order);
        orderNotifier.notifyOrder(order);
        // ACK «получено»: кадр дошёл, решения человека ещё нет. Уходит с потока репозитория, после записи приказа.
        executor.execute(() -> orderReplies.onReceived(command));
    }

    /**
     * WIPE: не приказ для списка и не требует OrderAuth бойца. Командир (владелец приложения) его игнорирует. Проверка
     * токена, ACK и стирание идут на потоке репозитория: ACK блокирует до PUBACK и не должен идти с потока MQTT.
     */
    private void onIncomingWipe(MqttTransportManager.IncomingCommand command) {
        if (!isFighter()) {
            Log.w("TelemetryVM", "WIPE игнорирован: приложение не бойца");
            return;
        }
        java.util.concurrent.ExecutorService executor = repository.getExecutorService();
        if (executor == null || executor.isShutdown()) {
            throw new IllegalStateException("исполнитель недоступен");
        }
        executor.execute(() -> {
            RemoteWipe.Outcome outcome = remoteWipe.handle(command);
            Log.w("TelemetryVM", "WIPE от [" + command.getSourceUserId() + "]: " + outcome);
        });
    }

    /** Стирание по приказу: как «Стереть всё», итог для экрана приходит в {@link #getRemoteWipeDone()}. */
    private void wipeRemotely() {
        wipeAll(remoteWipeDone::setValue);
    }

    /**
     * Событие «стёрто удалённо»: приходит на главном потоке, когда стирание по приказу WIPE закончено. Экран
     * обязан вернуться к подключению (как после «Стереть всё»: {@code MainActivity.onWiped()}). null, пока
     * стирания не было.
     */
    public LiveData<WipeManager.WipeReport> getRemoteWipeDone() {
        return remoteWipeDone;
    }

    /** Метка цели бойца на карте: новая цель заменяет прежнюю, HOLD и RETURN её снимают. */
    private void applyOrderToLocalMap(IncomingOrder order) {
        mainHandler.post(() -> {
            if (order.getKind() == IncomingOrder.Kind.ASSIGN_TARGET) {
                Waypoint wp = waypointManager.addWaypoint(order.getLatitude(), order.getLongitude());
                waypointManager.assignTargetToUnit(selfUserId, wp.getId());
            } else if (order.getKind() == IncomingOrder.Kind.HOLD || order.getKind() == IncomingOrder.Kind.RETURN) {
                waypointManager.removeWaypointOfUnit(selfUserId);
            }
        });
    }

    private void loadIncomingOrdersFromJournal(String netId) {
        java.util.concurrent.ExecutorService executor = repository.getExecutorService();
        if (repository.getCommandDao() == null || executor == null || executor.isShutdown()) {
            return;
        }
        executor.execute(() -> {
            List<CommandEntity> rows = repository.getCommandDao().getByDirectionSync(netId, CommandEntity.DIRECTION_IN);
            List<IncomingOrder> loaded = new ArrayList<>(rows.size());
            for (CommandEntity row : rows) {
                loaded.add(IncomingOrder.fromJournal(row));
            }
            synchronized (ordersLock) {
                // Свежепринятые за время загрузки остаются, из журнала добавляются только неизвестные id.
                for (IncomingOrder old : loaded) {
                    boolean known = false;
                    for (IncomingOrder current : incomingOrderList) {
                        if (current.getId().equals(old.getId())) {
                            known = true;
                            break;
                        }
                    }
                    if (!known) {
                        incomingOrderList.add(old);
                    }
                }
                incomingOrders.postValue(new ArrayList<>(incomingOrderList));
            }
        });
    }

    /**
     * «Принял»: RECEIVED -> ACKNOWLEDGED в журнале бойца и ACK «принято» командиру по сети (ACK уходит только если
     * статус действительно изменился).
     *
     * @param callback true, если статус изменился (на главном потоке); может быть null
     */
    public void acknowledgeOrder(String orderId, java.util.function.Consumer<Boolean> callback) {
        answerOrder(orderId, CommandStatus.ACKNOWLEDGED, orderReplies::accept, callback);
    }

    /**
     * «Не могу»: RECEIVED -> REJECTED и ACK «отклонено» командиру (кнопка «ОТКЛОНИТЬ» на экране приказов бойца).
     *
     * @param callback true, если статус изменился (на главном потоке); может быть null
     */
    public void rejectOrder(String orderId, java.util.function.Consumer<Boolean> callback) {
        answerOrder(orderId, CommandStatus.REJECTED, orderReplies::reject, callback);
    }

    private void answerOrder(String orderId, CommandStatus target,
                             java.util.function.Predicate<String> answer, java.util.function.Consumer<Boolean> callback) {
        java.util.concurrent.ExecutorService executor = repository.getExecutorService();
        if (!isFighter() || repository.getCommandDao() == null || executor == null || executor.isShutdown()) {
            if (callback != null) {
                callback.accept(false);
            }
            return;
        }
        executor.execute(() -> {
            boolean changed;
            try {
                changed = answer.test(orderId);
            } catch (RuntimeException e) {
                Log.e("TelemetryVM", "Ответ на приказ не записан: " + e.getMessage(), e);
                changed = false;
            }
            final boolean done = changed;
            mainHandler.post(() -> {
                if (done) {
                    synchronized (ordersLock) {
                        for (int i = 0; i < incomingOrderList.size(); i++) {
                            IncomingOrder order = incomingOrderList.get(i);
                            if (order.getId().equals(orderId)) {
                                incomingOrderList.set(i, order.withStatus(target));
                            }
                        }
                        incomingOrders.setValue(new ArrayList<>(incomingOrderList));
                    }
                    orderNotifier.cancel();
                }
                if (callback != null) {
                    callback.accept(done);
                }
            });
        });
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

    /** Единственное место решения «можно ли управлять устройствами»: только командир. Экраны спрашивают этот метод. */
    public boolean canManageDevices() {
        return isEnrolled() && Permissions.canManageDevices(role);
    }

    private boolean denyDeviceOp(DeviceResultCallback callback) {
        if (canManageDevices()) {
            return false;
        }
        if (callback != null) {
            DeviceOpResult denied = DeviceOpResult.of(DeviceOpResult.Status.NOT_ALLOWED);
            mainHandler.post(() -> callback.onResult(denied));
        }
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
        if (denyDeviceOp(callback)) {
            return;
        }
        String netId = activeNetworkId.getValue() != null ? activeNetworkId.getValue() : "mesh-a";
        DeviceEntity device = new DeviceEntity(UUID.randomUUID().toString(), netId, serial, subjectId, 0L);
        repository.registerDevice(device, result -> onDeviceOpDone(netId, result, callback));
    }

    /** Явно переназначает уже зарегистрированное устройство другому бойцу активной сети. */
    public void reassignDevice(long serial, String newSubjectId, DeviceResultCallback callback) {
        if (denyDeviceOp(callback)) {
            return;
        }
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

    // ---- Конфигурация устройства (контракт K-4, protocol/spec/config-v1.md) ----

    private static final String CFG_NOT_ENROLLED = "ПРИЛОЖЕНИЕ НЕ ПОДКЛЮЧЕНО К СЕТИ";
    private static final String CFG_NO_ROLE = "ВАША РОЛЬ НЕ ПОЗВОЛЯЕТ МЕНЯТЬ КОНФИГУРАЦИЮ УСТРОЙСТВ";
    private static final String CFG_NO_LINK = "КОНФИГУРАЦИЯ ПЕРЕДАЁТСЯ ТОЛЬКО ЧЕРЕЗ БРОКЕР: ВКЛЮЧИТЕ СВЯЗЬ ЧЕРЕЗ СЕТЬ";
    private static final String CFG_NOT_CONNECTED = "НЕТ СОЕДИНЕНИЯ С БРОКЕРОМ";
    private static final String CFG_NO_CLIENT = "В ПОДКЛЮЧЕНИИ НЕТ СЕРИЙНОГО НОМЕРА КОМАНДИРА";
    private static final String CFG_BROKER_REFUSED = "БРОКЕР НЕ ПРИНЯЛ ЗАПРОС";

    /**
     * Итог сохранения конфигурации. {@code saved}: новая версия записана в БД (состояние «ожидает применения»);
     * {@code sent}: брокер принял запрос. Подтверждение придёт только ответом устройства: до него это не «применено».
     * {@code message} всегда заполнен, по-русски, для показа пользователю.
     */
    public static final class ConfigSaveResult {
        public final boolean saved;
        public final boolean sent;
        public final String message;

        ConfigSaveResult(boolean saved, boolean sent, String message) {
            this.saved = saved;
            this.sent = sent;
            this.message = message;
        }
    }

    /** Итог приходит на главном потоке. */
    public interface ConfigSaveCallback {
        void onResult(ConfigSaveResult result);
    }

    /**
     * Сохранение конфигурации устройства новой версией и отправка запроса.
     * По ТЗ §18 и AC-03 статус выставляется PENDING («Ожидает применения») и остаётся им, пока устройство не ответит
     * APPLIED на этот запрос (см. {@link TelemetryRepository#applyConfigReply}). Запрос уходит только в режиме
     * MQTT при установленном соединении командира; иначе версия сохранена, а пользователю сказано, что ничего
     * не отправлено. Значения вне диапазона протокола и тело больше 1024 байт отклоняются до записи.
     */
    public void saveAndTransmitDeviceConfig(DeviceConfigModel config, ConfigSaveCallback callback) {
        if (config == null) {
            postConfigResult(callback, new ConfigSaveResult(false, false, "КОНФИГУРАЦИЯ НЕ ЗАДАНА"));
            return;
        }
        String invalid = config.validationError();
        if (invalid != null) {
            postConfigResult(callback, new ConfigSaveResult(false, false, invalid));
            return;
        }
        final String requestId = UUID.randomUUID().toString();
        final Long client = com.example.mobile_embedded_system.data.DeviceSerial.parse(
                enrollment != null ? enrollment.getSerial() : null);
        try {
            // размер на самой длинной версии (10 цифр): после записи отказывать уже поздно
            ConfigExchange.buildRequest(requestId, client != null ? client : 0L, config.getDeviceSerial(),
                    ConfigExchange.MAX_VERSION, config);
        } catch (IllegalArgumentException e) {
            postConfigResult(callback, new ConfigSaveResult(false, false, e.getMessage()));
            return;
        }

        config.setSyncState(ConfigSyncState.PENDING);
        config.setLastSyncTimestampMs(System.currentTimeMillis());
        final DeviceConfigEntity entity = DeviceConfigEntity.fromModel(config);
        repository.saveDeviceConfigAsNewVersion(entity, requestId, saved -> {
            if (saved == null) {
                postConfigResult(callback, new ConfigSaveResult(false, false, "НЕ УДАЛОСЬ СОХРАНИТЬ КОНФИГУРАЦИЮ"));
                return;
            }
            final long device = saved.deviceSerial;
            final long version = saved.configVersion;
            String notSent = configNotSentReason(client);
            if (notSent == null) {
                try {
                    byte[] body = ConfigExchange.buildRequestBytes(requestId, client, device, version, saved.toModel());
                    if (!mqttTransport.publishConfigRequest(device, body)) {
                        notSent = CFG_BROKER_REFUSED;
                    }
                } catch (IllegalArgumentException e) {
                    notSent = e.getMessage();
                }
            }
            String text = notSent == null
                    ? "ЗАПРОС ВЕРСИИ " + version + " ОТПРАВЛЕН, ОЖИДАЕТ ПОДТВЕРЖДЕНИЯ ОТ УСТРОЙСТВА [" + device + "]"
                    : "ВЕРСИЯ " + version + " СОХРАНЕНА, НО НИЧЕГО НЕ ОТПРАВЛЕНО: " + notSent;
            postConfigResult(callback, new ConfigSaveResult(true, notSent == null, text));
        });
    }

    /** Причина, по которой запрос сейчас не уйдёт в эфир, или null, если можно отправлять. */
    private String configNotSentReason(Long client) {
        if (!isEnrolled()) {
            return CFG_NOT_ENROLLED;
        }
        if (!Permissions.canManageDevices(role)) {
            return CFG_NO_ROLE;
        }
        if (client == null) {
            return CFG_NO_CLIENT;
        }
        if (linkMode != LinkMode.MQTT) {
            return CFG_NO_LINK;
        }
        if (!mqttTransport.isConnected()) {
            return CFG_NOT_CONNECTED;
        }
        return null;
    }

    private void postConfigResult(ConfigSaveCallback callback, ConfigSaveResult result) {
        if (callback != null) {
            mainHandler.post(() -> callback.onResult(result));
        }
    }

    /**
     * Ответ устройства на конфигурацию (поток MQTT-обратного вызова). Решение, подтверждён ли запрос, принимает
     * репозиторий по id и версии ожидающего запроса; чужой id и повторы он игнорирует. Экран узнаёт об итоге
     * из LiveData конфигурации.
     */
    private void onConfigReply(long deviceSerial, ConfigExchange.Reply reply) {
        repository.applyConfigReply(deviceSerial, reply, updated -> {
            if (updated == null) {
                Log.d("TelemetryVM", "Ответ конфигурации проигнорирован: устройство " + deviceSerial);
            } else {
                Log.i("TelemetryVM", "Ответ конфигурации принят: устройство " + deviceSerial + ", состояние "
                        + updated.syncState + ", подтверждённая версия " + updated.appliedVersion);
            }
        });
    }
}
