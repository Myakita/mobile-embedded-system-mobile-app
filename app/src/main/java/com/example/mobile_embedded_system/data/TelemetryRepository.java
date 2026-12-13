package com.example.mobile_embedded_system.data;

import android.app.Application;
import androidx.lifecycle.LiveData;

import com.example.mobile_embedded_system.data.local.AppDatabase;
import com.example.mobile_embedded_system.data.local.CommandDao;
import com.example.mobile_embedded_system.data.local.CommandEntity;
import com.example.mobile_embedded_system.data.local.DeviceConfigDao;
import com.example.mobile_embedded_system.data.local.DeviceConfigEntity;
import com.example.mobile_embedded_system.data.local.DeviceDao;
import com.example.mobile_embedded_system.data.local.DeviceEntity;
import com.example.mobile_embedded_system.data.local.NetworkDao;
import com.example.mobile_embedded_system.data.local.NetworkEntity;
import com.example.mobile_embedded_system.data.local.SubjectDao;
import com.example.mobile_embedded_system.data.local.SubjectEntity;
import com.example.mobile_embedded_system.data.local.TelemetryDao;
import com.example.mobile_embedded_system.data.local.TelemetryEntity;
import com.example.mobile_embedded_system.data.model.ConfigSyncState;
import com.example.mobile_embedded_system.domain.network.ConfigExchange;
import com.example.mobile_embedded_system.domain.orders.CommandStatus;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Репозиторий слоя данных телеметрии (ТЗ §4.2, Архитектура MVVM).
 */
public class TelemetryRepository {

    private final TelemetryDao telemetryDao;
    private final DeviceConfigDao deviceConfigDao;
    private final NetworkDao networkDao;
    private final SubjectDao subjectDao;
    private final DeviceDao deviceDao;
    private final CommandDao commandDao;
    private final ExecutorService executorService;
    private volatile BindingPolicy bindingPolicy;

    /**
     * Что делать с кадром от серийного номера, который в сети ни за кем не закреплён.
     * STRICT (по умолчанию): кадр отбрасывается, привязка обязательна. LENIENT: прежнее поведение,
     * кадр от незарегистрированного устройства принимается; только для отладки и тестов.
     * Несовпадение userId у закреплённого устройства отбрасывается при любой политике.
     */
    public enum BindingPolicy { STRICT, LENIENT }

    /** Итог проверки привязки кадра. */
    public enum BindingCheck { OK, UNBOUND, MISMATCH }

    /** Итог приёма кадра через {@link #insertBound}. */
    public enum FrameResult { STORED, DUPLICATE, DROPPED_UNBOUND, DROPPED_MISMATCH }

    public interface FrameCallback {
        void onResult(FrameResult result);
    }

    public TelemetryRepository(Application application) {
        AppDatabase db = AppDatabase.getInstance(application);
        this.telemetryDao = db.telemetryDao();
        this.deviceConfigDao = db.deviceConfigDao();
        this.networkDao = db.networkDao();
        this.subjectDao = db.subjectDao();
        this.deviceDao = db.deviceDao();
        this.commandDao = db.commandDao();
        this.executorService = Executors.newSingleThreadExecutor();
        this.bindingPolicy = BindingPolicy.STRICT;

        initDefaultNetwork();
    }

    /**
     * Урезанный конструктор без таблиц устройств и бойцов: привязку проверить нечем, поэтому политика
     * здесь LENIENT. Только для тестов; в приложении используется конструктор с Application (STRICT).
     */
    public TelemetryRepository(TelemetryDao telemetryDao, ExecutorService executorService) {
        this(telemetryDao, null, executorService);
    }

    /** См. {@link #TelemetryRepository(TelemetryDao, ExecutorService)}: LENIENT, только для тестов. */
    public TelemetryRepository(TelemetryDao telemetryDao, DeviceConfigDao deviceConfigDao, ExecutorService executorService) {
        this(telemetryDao, deviceConfigDao, null, null, null, null, executorService, BindingPolicy.LENIENT);
    }

    /** Политика привязки по умолчанию: STRICT. */
    public TelemetryRepository(TelemetryDao telemetryDao,
                               DeviceConfigDao deviceConfigDao,
                               NetworkDao networkDao,
                               SubjectDao subjectDao,
                               DeviceDao deviceDao,
                               CommandDao commandDao,
                               ExecutorService executorService) {
        this(telemetryDao, deviceConfigDao, networkDao, subjectDao, deviceDao, commandDao, executorService,
                BindingPolicy.STRICT);
    }

    public TelemetryRepository(TelemetryDao telemetryDao,
                               DeviceConfigDao deviceConfigDao,
                               NetworkDao networkDao,
                               SubjectDao subjectDao,
                               DeviceDao deviceDao,
                               CommandDao commandDao,
                               ExecutorService executorService,
                               BindingPolicy bindingPolicy) {
        this.bindingPolicy = bindingPolicy == null ? BindingPolicy.STRICT : bindingPolicy;
        this.telemetryDao = telemetryDao;
        this.deviceConfigDao = deviceConfigDao;
        this.networkDao = networkDao;
        this.subjectDao = subjectDao;
        this.deviceDao = deviceDao;
        this.commandDao = commandDao;
        this.executorService = executorService;
    }

    private void initDefaultNetwork() {
        executorService.execute(() -> {
            if (networkDao != null && networkDao.getNetworkSync("mesh-a") == null) {
                networkDao.insert(new NetworkEntity("mesh-a", "Мультисеть А", "mesh-a", System.currentTimeMillis()));
                networkDao.insert(new NetworkEntity("mesh-b", "Мультисеть Б", "mesh-b", System.currentTimeMillis()));
            }
        });
    }

    public LiveData<List<NetworkEntity>> getAllNetworks() {
        return networkDao != null ? networkDao.getAllNetworks() : null;
    }

    public void createNetwork(NetworkEntity network) {
        if (networkDao != null && network != null) {
            executorService.execute(() -> networkDao.insert(network));
        }
    }

    public interface InsertCallback {
        void onResult(boolean inserted);
    }

    public void insert(TelemetryEntity entity) {
        insert(entity, null);
    }

    public void insert(TelemetryEntity entity, InsertCallback callback) {
        if (executorService != null && !executorService.isShutdown()) {
            executorService.execute(() -> {
                long rowId = telemetryDao.insert(entity);
                if (rowId != -1L) {
                    touchDeviceLastSeen(entity);
                }
                if (callback != null) {
                    callback.onResult(rowId != -1L);
                }
            });
        }
    }

    /** Кадр принят: обновить «последний сигнал» зарегистрированного устройства (если оно есть). */
    private void touchDeviceLastSeen(TelemetryEntity entity) {
        if (deviceDao == null) {
            return;
        }
        try {
            long seenMs = entity.receivedAtMs > 0 ? entity.receivedAtMs : System.currentTimeMillis();
            deviceDao.touchLastSeen(entity.networkId, entity.deviceSerial, seenMs);
        } catch (RuntimeException ignored) {
            // отметка времени не должна ломать приём кадра
        }
    }

    public void saveDeviceConfig(DeviceConfigEntity config) {
        if (deviceConfigDao != null && executorService != null && !executorService.isShutdown()) {
            executorService.execute(() -> deviceConfigDao.insertOrUpdate(config));
        }
    }

    /**
     * Сохраняет конфигурацию НОВОЙ версией (контракт K-4): версия = наибольшая из известных (сохранённая у записи,
     * у вызывающего, подтверждённая) плюс один, состояние PENDING, ожидаемый запрос {@code requestId}. Подтверждённая
     * версия и прежние ответы устройства не теряются. Запись и чтение версии идут на потоке репозитория подряд,
     * поэтому два сохранения не получат одну версию. {@code onSaved} вызывается на этом же потоке с записью,
     * как она сохранена (null, если сохранять нечем).
     */
    public void saveDeviceConfigAsNewVersion(DeviceConfigEntity config, String requestId,
                                             Consumer<DeviceConfigEntity> onSaved) {
        if (deviceConfigDao == null || executorService == null || executorService.isShutdown() || config == null) {
            if (onSaved != null) {
                onSaved.accept(null);
            }
            return;
        }
        executorService.execute(() -> {
            DeviceConfigEntity existing = deviceConfigDao.getConfigForDeviceSync(config.deviceSerial);
            long base = config.configVersion;
            long applied = config.appliedVersion;
            if (existing != null) {
                base = Math.max(base, Math.max(existing.configVersion, existing.appliedVersion));
                applied = existing.appliedVersion;
            }
            config.configVersion = base + 1L;
            config.appliedVersion = applied;
            config.pendingRequestId = requestId;
            config.syncState = ConfigSyncState.PENDING.name();
            config.syncError = null;
            config.lastSyncTimestampMs = System.currentTimeMillis();
            deviceConfigDao.insertOrUpdate(config);
            if (onSaved != null) {
                onSaved.accept(config);
            }
        });
    }

    /**
     * Применяет ответ устройства на конфигурацию. Решает {@link ConfigExchange#decide}: ответ на неизвестный
     * {@code id}, повтор уже обработанного ответа и APPLIED со старой версией ничего не меняют ({@code onDone} получает
     * null). APPLIED фиксирует подтверждённую версию и снимает ожидание; ERROR переводит запись в ошибку с причиной
     * и тоже снимает ожидание; при VERSION_CONFLICT версия приложения подтягивается к версии устройства, чтобы
     * следующее сохранение её обогнало. Выполняется на потоке репозитория, как и {@code onDone}.
     */
    public void applyConfigReply(long deviceSerial, ConfigExchange.Reply reply, Consumer<DeviceConfigEntity> onDone) {
        if (deviceConfigDao == null || executorService == null || executorService.isShutdown() || reply == null) {
            if (onDone != null) {
                onDone.accept(null);
            }
            return;
        }
        executorService.execute(() -> {
            DeviceConfigEntity entity = deviceConfigDao.getConfigForDeviceSync(deviceSerial);
            ConfigExchange.Decision decision = entity == null ? null
                    : ConfigExchange.decide(entity.pendingRequestId, entity.configVersion, reply);
            if (decision == null) {
                if (onDone != null) {
                    onDone.accept(null);
                }
                return;
            }
            entity.syncState = decision.state.name();
            entity.pendingRequestId = null;
            entity.lastSyncTimestampMs = System.currentTimeMillis();
            if (decision.state == ConfigSyncState.APPLIED) {
                entity.appliedVersion = decision.deviceVersion;
                entity.configVersion = Math.max(entity.configVersion, decision.deviceVersion);
                entity.syncError = null;
            } else {
                entity.syncError = decision.errorText;
                if (ConfigExchange.ERR_VERSION_CONFLICT.equals(decision.errorClass)) {
                    entity.configVersion = Math.max(entity.configVersion, decision.deviceVersion);
                }
            }
            deviceConfigDao.insertOrUpdate(entity);
            if (onDone != null) {
                onDone.accept(entity);
            }
        });
    }

    public LiveData<DeviceConfigEntity> getDeviceConfig(long deviceSerial) {
        return deviceConfigDao != null ? deviceConfigDao.getConfigForDevice(deviceSerial) : null;
    }

    public LiveData<TelemetryEntity> getLatestTelemetryForUser(long userId) {
        return telemetryDao.getLatestTelemetryForUser(userId);
    }

    public LiveData<List<TelemetryEntity>> getHistoryForUser(long userId, long sinceTimestamp) {
        return telemetryDao.getHistoryForUser(userId, sinceTimestamp);
    }

    public List<TelemetryEntity> getHistoryForUserSync(long userId, long sinceTimestamp) {
        return telemetryDao != null ? telemetryDao.getHistoryForUserSync(userId, sinceTimestamp) : Collections.emptyList();
    }

    public LiveData<TelemetryEntity> getLatestTelemetryForUserInNetwork(long userId, String networkId) {
        return telemetryDao != null ? telemetryDao.getLatestTelemetryForUserInNetwork(userId, networkId) : null;
    }

    public LiveData<List<TelemetryEntity>> getHistoryForUserInNetwork(long userId, String networkId, long sinceTimestamp) {
        return telemetryDao != null ? telemetryDao.getHistoryForUserInNetwork(userId, networkId, sinceTimestamp) : null;
    }

    public List<TelemetryEntity> getHistoryForUserInNetworkSync(long userId, String networkId, long sinceTimestamp) {
        return telemetryDao != null ? telemetryDao.getHistoryForUserInNetworkSync(userId, networkId, sinceTimestamp) : Collections.emptyList();
    }

    /**
     * Фоновая регламентная очистка старых пакетов телеметрии через управляемый пул потоков.
     * @param cutoffTimestampSec временная граница в секундах Unix Epoch.
     */
    public void pruneOlderThan(long cutoffTimestampSec) {
        if (executorService != null && !executorService.isShutdown()) {
            executorService.execute(() -> {
                try {
                    telemetryDao.deleteOlderThan(cutoffTimestampSec);
                } catch (Exception ignored) {
                }
            });
        }
    }

    public SubjectDao getSubjectDao() {
        return subjectDao;
    }

    public CommandDao getCommandDao() {
        return commandDao;
    }

    public DeviceDao getDeviceDao() {
        return deviceDao;
    }

    public ExecutorService getExecutorService() {
        return executorService;
    }

    public void insertCommand(CommandEntity command) {
        if (commandDao != null && executorService != null && !executorService.isShutdown()) {
            executorService.execute(() -> commandDao.insert(command));
        }
    }

    public LiveData<List<CommandEntity>> getCommandsForNetwork(String networkId) {
        return commandDao != null ? commandDao.getCommandsForNetwork(networkId) : null;
    }

    public List<CommandEntity> getCommandsForNetworkSync(String networkId) {
        return commandDao != null ? commandDao.getCommandsForNetworkSync(networkId) : Collections.emptyList();
    }

    public interface DeviceCallback {
        void onResult(DeviceOpResult result);
    }

    /**
     * Регистрация устройства в сети. Правила: серийный номер в пределах uint32; боец существует
     * в иерархии сети и имеет userId; серийный номер не занят другим бойцом; у бойца нет другого
     * устройства (одно основное устройство на бойца, чтобы переназначение было единственным
     * способом сменить привязку). Повторная регистрация на того же бойца допустима и ничего не
     * меняет (повтор серийного номера в сети: отказ DUPLICATE_SERIAL, ничего не пишется). lastSeenMs двигают только принятые кадры. Колбэк вызывается на потоке исполнителя.
     */
    public void registerDevice(DeviceEntity device, DeviceCallback callback) {
        if (!canRunDeviceOp()) {
            deliver(callback, DeviceOpResult.of(DeviceOpResult.Status.ERROR));
            return;
        }
        executorService.execute(() -> deliver(callback, doRegister(device)));
    }

    private DeviceOpResult doRegister(DeviceEntity device) {
        try {
            if (!DeviceSerial.isValid(device.serial)) {
                return DeviceOpResult.of(DeviceOpResult.Status.INVALID_SERIAL);
            }
            if (!isKnownSubject(device.networkId, device.subjectId)) {
                return DeviceOpResult.of(DeviceOpResult.Status.UNKNOWN_SUBJECT);
            }
            DeviceEntity existing = deviceDao.getDeviceBySerialSync(device.networkId, device.serial);
            if (existing != null) {
                // AC-01.2: повторная регистрация серийного номера в сети всегда отказ, в том числе за того же бойца.
                return DeviceOpResult.duplicateSerial(existing.subjectId);
            }
            DeviceEntity other = deviceDao.getDeviceBySubjectSync(device.networkId, device.subjectId);
            if (other != null) {
                return DeviceOpResult.subjectAlreadyHasDevice(other.serial);
            }
            deviceDao.insertWithAbort(device);
            return DeviceOpResult.of(DeviceOpResult.Status.OK);
        } catch (Exception e) {
            return DeviceOpResult.of(DeviceOpResult.Status.ERROR);
        }
    }

    /**
     * Явное переназначение существующего устройства другому бойцу (AC-01.3). Несуществующий
     * серийный номер НЕ создаётся: результат NOT_FOUND. Строки телеметрии не затрагиваются:
     * каждая хранит user_id на момент приёма, поэтому старые кадры остаются за прежним бойцом.
     */
    public void reassignDevice(String networkId, long serial, String newSubjectId, DeviceCallback callback) {
        if (!canRunDeviceOp()) {
            deliver(callback, DeviceOpResult.of(DeviceOpResult.Status.ERROR));
            return;
        }
        executorService.execute(() -> deliver(callback, doReassign(networkId, serial, newSubjectId)));
    }

    private DeviceOpResult doReassign(String networkId, long serial, String newSubjectId) {
        try {
            if (!DeviceSerial.isValid(serial)) {
                return DeviceOpResult.of(DeviceOpResult.Status.INVALID_SERIAL);
            }
            if (!isKnownSubject(networkId, newSubjectId)) {
                return DeviceOpResult.of(DeviceOpResult.Status.UNKNOWN_SUBJECT);
            }
            DeviceEntity existing = deviceDao.getDeviceBySerialSync(networkId, serial);
            if (existing == null) {
                return DeviceOpResult.of(DeviceOpResult.Status.NOT_FOUND);
            }
            if (java.util.Objects.equals(existing.subjectId, newSubjectId)) {
                return DeviceOpResult.of(DeviceOpResult.Status.OK);
            }
            DeviceEntity other = deviceDao.getDeviceBySubjectSync(networkId, newSubjectId);
            if (other != null && other.serial != serial) {
                return DeviceOpResult.subjectAlreadyHasDevice(other.serial);
            }
            existing.subjectId = newSubjectId;
            deviceDao.update(existing);
            return DeviceOpResult.of(DeviceOpResult.Status.OK);
        } catch (Exception e) {
            return DeviceOpResult.of(DeviceOpResult.Status.ERROR);
        }
    }

    private boolean canRunDeviceOp() {
        return deviceDao != null && executorService != null && !executorService.isShutdown();
    }

    /** Без таблицы бойцов (урезанные конструкторы) проверка пропускается; иначе нужен боец с userId. */
    private boolean isKnownSubject(String networkId, String subjectId) {
        if (subjectId == null || subjectId.isEmpty()) {
            return false;
        }
        if (subjectDao == null) {
            return true;
        }
        SubjectEntity subject = subjectDao.getSubjectByIdSync(networkId, subjectId);
        return subject != null && subject.userId != null && subject.userId > 0;
    }

    private static void deliver(DeviceCallback callback, DeviceOpResult result) {
        if (callback != null) {
            callback.onResult(result);
        }
    }

    public BindingPolicy getBindingPolicy() {
        return bindingPolicy;
    }

    /** Меняет политику привязки; LENIENT допустима только в отладке и тестах. */
    public void setBindingPolicy(BindingPolicy policy) {
        this.bindingPolicy = policy == null ? BindingPolicy.STRICT : policy;
    }

    /**
     * Проверка соответствия серийного номера устройства и userId по таблице привязок (AC-01.3).
     * @return true если привязка совпадает; для устройства, которое в сети не закреплено, зависит от
     * политики: STRICT даёт false, LENIENT даёт true. Синхронная работа с БД: не вызывать с главного потока.
     */
    public boolean isDeviceBindingValid(String networkId, long deviceSerial, long userId) {
        return checkBinding(networkId, deviceSerial, userId) == BindingCheck.OK;
    }

    /**
     * То же, что {@link #isDeviceBindingValid}, но с причиной отказа: UNBOUND (серийный номер в сети ни за кем
     * не закреплён) отличается от MISMATCH (закреплён за другим бойцом или привязка повреждена). Без таблиц
     * устройств и бойцов или при ошибке БД STRICT отказывает (UNBOUND / MISMATCH), а не пропускает.
     */
    public BindingCheck checkBinding(String networkId, long deviceSerial, long userId) {
        boolean lenient = bindingPolicy == BindingPolicy.LENIENT;
        if (deviceDao == null || subjectDao == null) {
            return lenient ? BindingCheck.OK : BindingCheck.UNBOUND;
        }
        try {
            DeviceEntity dev = deviceDao.getDeviceBySerialSync(networkId, deviceSerial);
            if (dev == null || dev.subjectId == null) {
                return lenient ? BindingCheck.OK : BindingCheck.UNBOUND;
            }
            SubjectEntity subj = subjectDao.getSubjectByIdSync(networkId, dev.subjectId);
            if (subj == null || subj.userId == null) return BindingCheck.MISMATCH;
            return subj.userId.longValue() == userId ? BindingCheck.OK : BindingCheck.MISMATCH;
        } catch (Exception e) {
            return BindingCheck.MISMATCH;
        }
    }

    /**
     * Приём кадра с проверкой привязки ДО записи: кадр, не прошедший привязку, ничего не оставляет
     * (ни строки, ни отметки «последний сигнал»), поэтому не «сжигает» ключ дедупликации: тот же кадр
     * (сеть, serial, sequence) принимается после того, как устройство закреплено. Колбэк вызывается на
     * потоке исполнителя; если исполнитель остановлен, не вызывается.
     */
    public void insertBound(TelemetryEntity entity, FrameCallback callback) {
        if (executorService == null || executorService.isShutdown()) {
            return;
        }
        executorService.execute(() -> {
            BindingCheck check = checkBinding(entity.networkId, entity.deviceSerial, entity.userId);
            FrameResult result;
            if (check == BindingCheck.UNBOUND) {
                result = FrameResult.DROPPED_UNBOUND;
            } else if (check == BindingCheck.MISMATCH) {
                result = FrameResult.DROPPED_MISMATCH;
            } else if (telemetryDao.insert(entity) != -1L) {
                touchDeviceLastSeen(entity);
                result = FrameResult.STORED;
            } else {
                result = FrameResult.DUPLICATE;
            }
            if (callback != null) {
                callback.onResult(result);
            }
        });
    }

    public interface StatusCallback {
        void onResult(boolean changed);
    }

    /**
     * Переводит приказ в новый статус, если переход допустим ({@code CommandStatus.canTransitionTo}).
     * Неизвестный id или недопустимый переход: ничего не меняется, колбэк получает false.
     */
    public void updateCommandStatus(String id, CommandStatus next, StatusCallback callback) {
        if (commandDao == null || executorService == null || executorService.isShutdown()) {
            if (callback != null) {
                callback.onResult(false);
            }
            return;
        }
        executorService.execute(() -> {
            boolean changed = false;
            CommandEntity current = commandDao.getByIdSync(id);
            if (current != null && current.statusValue().canTransitionTo(next)) {
                changed = commandDao.updateStatus(id, next.name()) > 0;
            }
            if (callback != null) {
                callback.onResult(changed);
            }
        });
    }

    public LiveData<List<DeviceEntity>> getDevicesForNetwork(String networkId) {
        return deviceDao != null ? deviceDao.getDevicesForNetwork(networkId) : null;
    }

    public List<DeviceEntity> getDevicesForNetworkSync(String networkId) {
        return deviceDao != null ? deviceDao.getDevicesForNetworkSync(networkId) : Collections.emptyList();
    }

    public DeviceEntity getDeviceBySerialSync(String networkId, long serial) {
        return deviceDao != null ? deviceDao.getDeviceBySerialSync(networkId, serial) : null;
    }

    public DeviceEntity getDeviceBySubjectSync(String networkId, String subjectId) {
        return deviceDao != null ? deviceDao.getDeviceBySubjectSync(networkId, subjectId) : null;
    }

    public DeviceEntity getDeviceForUserSync(String networkId, long userId) {
        if (subjectDao != null && deviceDao != null) {
            SubjectEntity subject = subjectDao.getSubjectByUserIdSync(networkId, userId);
            if (subject != null) {
                DeviceEntity device = deviceDao.getDeviceBySubjectSync(networkId, subject.id);
                if (device != null) return device;
            }
            DeviceEntity devDirect = deviceDao.getDeviceBySubjectSync(networkId, String.valueOf(userId));
            if (devDirect != null) return devDirect;
            return deviceDao.getDeviceBySubjectSync(networkId, "sub-" + userId);
        }
        return null;
    }
}