package com.example.mobile_embedded_system.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;

import com.example.mobile_embedded_system.data.local.DeviceConfigDao;
import com.example.mobile_embedded_system.data.local.DeviceConfigEntity;
import com.example.mobile_embedded_system.data.local.TelemetryDao;
import com.example.mobile_embedded_system.data.model.ConfigSyncState;
import com.example.mobile_embedded_system.data.model.DeviceConfigModel;
import com.example.mobile_embedded_system.domain.network.ConfigExchange;

import org.junit.Before;
import org.junit.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Машина состояний подтверждения конфигурации на уровне хранилища (AC-03.2/3.3): новая версия всегда PENDING,
 * «Применено» появляется только по ответу устройства на ожидаемый id и переживает перезапуск (лежит в БД).
 */
public class DeviceConfigConfirmationTest {

    private static final long DEVICE = 99881100L;
    private static final String ID_1 = "11111111-0a4d-4e8b-9c11-5d6e7f8a9b0c";
    private static final String ID_2 = "22222222-0a4d-4e8b-9c11-5d6e7f8a9b0c";

    private FakeConfigDao dao;
    private TelemetryRepository repository;

    @Before
    public void setUp() {
        dao = new FakeConfigDao();
        repository = new TelemetryRepository((TelemetryDao) null, dao, new DirectExecutor());
    }

    private static ConfigExchange.Reply applied(String id, long version) {
        return ConfigExchange.parseReply("{\"id\":\"" + id + "\",\"status\":\"APPLIED\",\"version\":" + version + "}");
    }

    private static ConfigExchange.Reply error(String id, long version, String cls) {
        return ConfigExchange.parseReply(
                "{\"id\":\"" + id + "\",\"status\":\"ERROR\",\"version\":" + version + ",\"error\":\"" + cls + "\"}");
    }

    private DeviceConfigEntity save(String requestId) {
        DeviceConfigEntity entity = DeviceConfigEntity.fromModel(new DeviceConfigModel(DEVICE, 1002L, 1001L));
        DeviceConfigEntity[] out = new DeviceConfigEntity[1];
        repository.saveDeviceConfigAsNewVersion(entity, requestId, saved -> out[0] = saved);
        assertNotNull(out[0]);
        return out[0];
    }

    private DeviceConfigEntity stored() {
        return dao.getConfigForDeviceSync(DEVICE);
    }

    @Test
    public void freshConfigIsPendingNotAppliedAndHasNeverBeenConfirmed() {
        assertEquals(ConfigSyncState.PENDING, new DeviceConfigModel().getSyncState());

        DeviceConfigEntity saved = save(ID_1);

        assertEquals(ConfigSyncState.PENDING.name(), saved.syncState);
        assertEquals(1L, saved.configVersion);
        assertEquals("подтверждений не было", 0L, saved.appliedVersion);
        assertEquals(ID_1, saved.pendingRequestId);
    }

    @Test
    public void unrecognisedStoredStateFallsBackToPendingNotApplied() {
        DeviceConfigEntity entity = DeviceConfigEntity.fromModel(new DeviceConfigModel(DEVICE, 1L, 0L));
        entity.syncState = "что-то непонятное";
        assertEquals(ConfigSyncState.PENDING, entity.toModel().getSyncState());

        entity.syncState = null;
        assertEquals(ConfigSyncState.PENDING, entity.toModel().getSyncState());
    }

    @Test
    public void bookkeepingSurvivesTheEntityRoundTrip() {
        DeviceConfigModel model = new DeviceConfigModel(DEVICE, 1L, 0L);
        model.setConfigVersion(5L);
        model.setAppliedVersion(4L);
        model.setPendingRequestId(ID_1);
        model.setSyncError("причина");

        DeviceConfigModel back = DeviceConfigEntity.fromModel(model).toModel();

        assertEquals(5L, back.getConfigVersion());
        assertEquals(4L, back.getAppliedVersion());
        assertEquals(ID_1, back.getPendingRequestId());
        assertEquals("причина", back.getSyncError());
    }

    @Test
    public void versionGrowsByOneOnEverySave() {
        assertEquals(1L, save(ID_1).configVersion);
        assertEquals(2L, save(ID_2).configVersion);
        assertEquals(3L, save("33333333-0a4d-4e8b-9c11-5d6e7f8a9b0c").configVersion);
        assertEquals(3L, stored().configVersion);
    }

    @Test
    public void appliedOnlyAfterAMatchingReplyAndStaysAppliedInTheStore() {
        save(ID_1);

        repository.applyConfigReply(DEVICE, applied(ID_1, 1L), null);

        DeviceConfigEntity after = stored();
        assertEquals(ConfigSyncState.APPLIED.name(), after.syncState);
        assertEquals(1L, after.appliedVersion);
        assertNull("ожидание снято", after.pendingRequestId);
        assertNull(after.syncError);
        // «перезапуск»: состояние читается из хранилища, а не из памяти
        assertEquals(ConfigSyncState.APPLIED, after.toModel().getSyncState());
    }

    @Test
    public void replyForAnUnknownIdLeavesThePendingConfigPending() {
        save(ID_1);
        boolean[] ignored = {false};

        repository.applyConfigReply(DEVICE, applied(ID_2, 1L), updated -> ignored[0] = updated == null);

        assertTrue(ignored[0]);
        assertEquals(ConfigSyncState.PENDING.name(), stored().syncState);
        assertEquals(0L, stored().appliedVersion);
        assertEquals(ID_1, stored().pendingRequestId);
    }

    @Test
    public void replyForADeviceWithoutAConfigIsIgnored() {
        boolean[] ignored = {false};

        repository.applyConfigReply(DEVICE + 7, applied(ID_1, 1L), updated -> ignored[0] = updated == null);

        assertTrue(ignored[0]);
        assertNull(dao.getConfigForDeviceSync(DEVICE + 7));
    }

    @Test
    public void errorReplyGivesErrorWithRussianReasonAndClearsThePending() {
        save(ID_1);

        repository.applyConfigReply(DEVICE, error(ID_1, 0L, ConfigExchange.ERR_INVALID), null);

        DeviceConfigEntity after = stored();
        assertEquals(ConfigSyncState.ERROR.name(), after.syncState);
        assertEquals(ConfigExchange.errorText(ConfigExchange.ERR_INVALID), after.syncError);
        assertNull(after.pendingRequestId);
        assertEquals("ERROR не подтверждает версию", 0L, after.appliedVersion);
    }

    @Test
    public void repeatedAppliedReplyAfterTheFirstOneChangesNothing() {
        save(ID_1);
        repository.applyConfigReply(DEVICE, applied(ID_1, 1L), null);
        long stamp = stored().lastSyncTimestampMs;
        boolean[] ignored = {false};

        repository.applyConfigReply(DEVICE, applied(ID_1, 1L), updated -> ignored[0] = updated == null);

        assertTrue("повтор того же ответа: ожидания уже нет", ignored[0]);
        assertEquals(stamp, stored().lastSyncTimestampMs);
    }

    @Test
    public void lateErrorForAnOlderRequestDoesNotSpoilTheNewerConfirmation() {
        save(ID_1);
        save(ID_2);
        repository.applyConfigReply(DEVICE, applied(ID_2, 2L), null);

        repository.applyConfigReply(DEVICE, error(ID_1, 1L, ConfigExchange.ERR_VERSION_CONFLICT), null);

        assertEquals(ConfigSyncState.APPLIED.name(), stored().syncState);
        assertEquals(2L, stored().appliedVersion);
    }

    @Test
    public void newSaveAfterConfirmationIsPendingAgainButRemembersTheConfirmedVersion() {
        save(ID_1);
        repository.applyConfigReply(DEVICE, applied(ID_1, 1L), null);

        DeviceConfigEntity next = save(ID_2);

        assertEquals(ConfigSyncState.PENDING.name(), next.syncState);
        assertEquals(2L, next.configVersion);
        assertEquals("подтверждённая версия не теряется", 1L, next.appliedVersion);
        // а поздний ответ на СТАРЫЙ запрос уже не подтверждает новый
        repository.applyConfigReply(DEVICE, applied(ID_1, 1L), null);
        assertEquals(ConfigSyncState.PENDING.name(), stored().syncState);
    }

    @Test
    public void versionConflictPullsTheLocalVersionAboveTheDevices() {
        save(ID_1);

        repository.applyConfigReply(DEVICE, error(ID_1, 9L, ConfigExchange.ERR_VERSION_CONFLICT), null);

        assertEquals(ConfigSyncState.ERROR.name(), stored().syncState);
        assertEquals(9L, stored().configVersion);
        assertEquals("следующее сохранение обгонит устройство", 10L, save(ID_2).configVersion);
    }

    /** Версия берётся из хранилища, а не только у вызывающего: устаревшая копия модели её не откатывает. */
    @Test
    public void staleCallerCopyCannotRollTheVersionBack() {
        save(ID_1);
        save(ID_2);

        DeviceConfigEntity stale = DeviceConfigEntity.fromModel(new DeviceConfigModel(DEVICE, 1002L, 1001L));
        stale.configVersion = 0L;
        DeviceConfigEntity[] out = new DeviceConfigEntity[1];
        repository.saveDeviceConfigAsNewVersion(stale, "44444444-0a4d-4e8b-9c11-5d6e7f8a9b0c", saved -> out[0] = saved);

        assertEquals(3L, out[0].configVersion);
    }

    private static final class FakeConfigDao implements DeviceConfigDao {
        private final Map<Long, DeviceConfigEntity> rows = new HashMap<>();

        @Override
        public void insertOrUpdate(DeviceConfigEntity config) {
            rows.put(config.deviceSerial, copy(config));
        }

        @Override
        public LiveData<DeviceConfigEntity> getConfigForDevice(long deviceSerial) {
            return null;
        }

        @Override
        public DeviceConfigEntity getConfigForDeviceSync(long deviceSerial) {
            DeviceConfigEntity row = rows.get(deviceSerial);
            return row == null ? null : copy(row);
        }

        /** Как БД: что записали, то и читаем, без общих ссылок на объект. */
        private static DeviceConfigEntity copy(DeviceConfigEntity src) {
            return DeviceConfigEntity.fromModel(src.toModel());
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
}
