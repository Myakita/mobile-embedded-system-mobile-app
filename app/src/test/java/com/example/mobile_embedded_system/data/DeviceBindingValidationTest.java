package com.example.mobile_embedded_system.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;

import com.example.mobile_embedded_system.data.local.DeviceDao;
import com.example.mobile_embedded_system.data.local.DeviceEntity;
import com.example.mobile_embedded_system.data.local.SubjectDao;
import com.example.mobile_embedded_system.data.local.SubjectEntity;
import com.example.mobile_embedded_system.data.local.TelemetryDao;
import com.example.mobile_embedded_system.data.local.TelemetryEntity;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Тестирование критериев AC-01.2 и AC-01.3 (проверка привязок устройств и детектирование несогласованности).
 */
public class DeviceBindingValidationTest {

    private TelemetryRepository repository;
    private MockDeviceDao mockDeviceDao;
    private MockSubjectDao mockSubjectDao;

    @Before
    public void setUp() {
        mockDeviceDao = new MockDeviceDao();
        mockSubjectDao = new MockSubjectDao();

        ExecutorService directExecutor = new DirectExecutor();
        mockTelemetryDao = new MockTelemetryDao();

        repository = new TelemetryRepository(
                mockTelemetryDao,
                null,
                null,
                mockSubjectDao,
                mockDeviceDao,
                null,
                directExecutor
        );
    }

    private MockTelemetryDao mockTelemetryDao;

    private void addSubject(String id, long userId, String name) {
        mockSubjectDao.insert(new SubjectEntity(id, "mesh-a", userId, name, null, "SOLDIER", null));
    }

    private DeviceOpResult register(long serial, String subjectId) {
        AtomicReference<DeviceOpResult> out = new AtomicReference<>();
        repository.registerDevice(new DeviceEntity("dev-" + serial + "-" + subjectId, "mesh-a", serial, subjectId,
                0L), out::set);
        assertNotNull("колбэк регистрации не вызван", out.get());
        return out.get();
    }

    private DeviceOpResult reassign(long serial, String subjectId) {
        AtomicReference<DeviceOpResult> out = new AtomicReference<>();
        repository.reassignDevice("mesh-a", serial, subjectId, out::set);
        assertNotNull("колбэк переназначения не вызван", out.get());
        return out.get();
    }

    private static TelemetryEntity frame(long serial, long sequence, long userId, long receivedAtMs) {
        TelemetryEntity t = new TelemetryEntity();
        t.networkId = "mesh-a";
        t.deviceSerial = serial;
        t.sequence = sequence;
        t.userId = userId;
        t.receivedAtMs = receivedAtMs;
        return t;
    }

    @Test
    public void testDuplicateDeviceRegistrationToDifferentUserBlocked() {
        // AC-01.2: Уже привязанное устройство нельзя незаметно назначить второму пользователю.
        addSubject("subj-1001", 1001L, "КОМАНДИР");
        addSubject("subj-1002", 1002L, "БОЕЦ");

        assertEquals(DeviceOpResult.Status.OK, register(99881100L, "subj-1001").status);

        DeviceOpResult second = register(99881100L, "subj-1002");
        assertEquals("Повторная регистрация на другого пользователя должна отклоняться (AC-01.2)",
                DeviceOpResult.Status.DUPLICATE_SERIAL, second.status);
        assertEquals("в отказе должно быть видно, за кем закреплён серийный номер", "subj-1001", second.conflictSubjectId);

        // Привязка осталась за исходным пользователем
        DeviceEntity existing = repository.getDeviceBySerialSync("mesh-a", 99881100L);
        assertEquals("subj-1001", existing.subjectId);
    }

    @Test
    public void testExplicitDeviceReassignmentAllowed() {
        // AC-01.3: После явного переназначения устройства новые сообщения относятся к новому пользователю
        addSubject("subj-1001", 1001L, "КОМАНДИР");
        addSubject("subj-1002", 1002L, "БОЕЦ");
        register(99881100L, "subj-1001");

        assertEquals(DeviceOpResult.Status.OK, reassign(99881100L, "subj-1002").status);

        DeviceEntity updated = repository.getDeviceBySerialSync("mesh-a", 99881100L);
        assertEquals("subj-1002", updated.subjectId);
    }

    @Test
    public void registerSameSerialAgainIsRejectedEvenForTheSameSubject() {
        // AC-01.2 / Р-02: повтор серийного номера в сети всегда отказ, строка не плодится и не меняется.
        addSubject("subj-1001", 1001L, "КОМАНДИР");
        register(99881100L, "subj-1001");
        DeviceOpResult again = register(99881100L, "subj-1001");
        assertEquals(DeviceOpResult.Status.DUPLICATE_SERIAL, again.status);
        assertEquals("subj-1001", again.conflictSubjectId);
        assertEquals(1, repository.getDevicesForNetworkSync("mesh-a").size());
    }

    @Test
    public void registerRejectsSecondDeviceForTheSameSubject() {
        addSubject("subj-1001", 1001L, "КОМАНДИР");
        register(99881100L, "subj-1001");

        DeviceOpResult result = register(99881101L, "subj-1001");
        assertEquals(DeviceOpResult.Status.SUBJECT_ALREADY_HAS_DEVICE, result.status);
        assertEquals("в отказе должен быть серийный номер уже закреплённого устройства",
                Long.valueOf(99881100L), result.conflictSerial);
        assertNull("второе устройство не создаётся", repository.getDeviceBySerialSync("mesh-a", 99881101L));
    }

    @Test
    public void registerRejectsSerialOutsideUint32() {
        addSubject("subj-1001", 1001L, "КОМАНДИР");
        assertEquals(DeviceOpResult.Status.INVALID_SERIAL, register(-1L, "subj-1001").status);
        assertEquals(DeviceOpResult.Status.INVALID_SERIAL, register(4294967296L, "subj-1001").status);
        assertTrue("ничего не записано", repository.getDevicesForNetworkSync("mesh-a").isEmpty());
    }

    @Test
    public void registerAcceptsUint32Bounds() {
        addSubject("subj-1001", 1001L, "КОМАНДИР");
        addSubject("subj-1002", 1002L, "БОЕЦ");
        assertEquals(DeviceOpResult.Status.OK, register(0L, "subj-1001").status);
        assertEquals(DeviceOpResult.Status.OK, register(4294967295L, "subj-1002").status);
    }

    @Test
    public void registerRejectsUnknownSubject() {
        addSubject("subj-1001", 1001L, "КОМАНДИР");
        // нет такого узла в сети
        assertEquals(DeviceOpResult.Status.UNKNOWN_SUBJECT, register(99881100L, "subj-9999").status);
        // пустой идентификатор
        assertEquals(DeviceOpResult.Status.UNKNOWN_SUBJECT, register(99881100L, null).status);
        assertEquals(DeviceOpResult.Status.UNKNOWN_SUBJECT, register(99881100L, "").status);
        // узел иерархии без userId (не боец): привязка всё равно не прошла бы проверку кадров
        mockSubjectDao.insert(new SubjectEntity("subj-platoon", "mesh-a", null, "ВЗВОД", null, "PLATOON", null));
        assertEquals(DeviceOpResult.Status.UNKNOWN_SUBJECT, register(99881100L, "subj-platoon").status);
        assertTrue(repository.getDevicesForNetworkSync("mesh-a").isEmpty());
    }

    @Test
    public void reassignOfUnregisteredSerialDoesNotCreateIt() {
        addSubject("subj-1002", 1002L, "БОЕЦ");

        assertEquals(DeviceOpResult.Status.NOT_FOUND, reassign(99881100L, "subj-1002").status);
        assertNull("переназначение не должно молча создавать устройство", repository.getDeviceBySerialSync("mesh-a", 99881100L));
        assertTrue(repository.getDevicesForNetworkSync("mesh-a").isEmpty());
    }

    @Test
    public void reassignRejectsBadSerialAndUnknownSubject() {
        addSubject("subj-1001", 1001L, "КОМАНДИР");
        register(99881100L, "subj-1001");

        assertEquals(DeviceOpResult.Status.INVALID_SERIAL, reassign(-5L, "subj-1001").status);
        assertEquals(DeviceOpResult.Status.UNKNOWN_SUBJECT, reassign(99881100L, "subj-9999").status);
        assertEquals("привязка не изменилась", "subj-1001", repository.getDeviceBySerialSync("mesh-a", 99881100L).subjectId);
    }

    @Test
    public void reassignToSubjectWithAnotherDeviceIsRefused() {
        addSubject("subj-1001", 1001L, "КОМАНДИР");
        addSubject("subj-1002", 1002L, "БОЕЦ");
        register(99881100L, "subj-1001");
        register(99881101L, "subj-1002");

        DeviceOpResult result = reassign(99881100L, "subj-1002");
        assertEquals(DeviceOpResult.Status.SUBJECT_ALREADY_HAS_DEVICE, result.status);
        assertEquals(Long.valueOf(99881101L), result.conflictSerial);
        assertEquals("subj-1001", repository.getDeviceBySerialSync("mesh-a", 99881100L).subjectId);
    }

    @Test
    public void reassignToCurrentSubjectIsNoOpOk() {
        addSubject("subj-1001", 1001L, "КОМАНДИР");
        register(99881100L, "subj-1001");
        assertEquals(DeviceOpResult.Status.OK, reassign(99881100L, "subj-1001").status);
        assertEquals("subj-1001", repository.getDeviceBySerialSync("mesh-a", 99881100L).subjectId);
    }

    @Test
    public void registerWithoutDeviceTableReportsErrorInsteadOfSilence() {
        TelemetryRepository bare = new TelemetryRepository(new MockTelemetryDao(), new DirectExecutor());
        AtomicReference<DeviceOpResult> out = new AtomicReference<>();
        bare.registerDevice(new DeviceEntity("d", "mesh-a", 1L, "s", 0L), out::set);
        assertNotNull(out.get());
        assertEquals(DeviceOpResult.Status.ERROR, out.get().status);

        out.set(null);
        bare.reassignDevice("mesh-a", 1L, "s", out::set);
        assertEquals(DeviceOpResult.Status.ERROR, out.get().status);
    }

    @Test
    public void reassignKeepsOldTelemetryWithTheirOwnUserIdAndRoutesNewFramesToNewUser() {
        // AC-01.3: старые строки хранят user_id на момент приёма; переназначение их не переписывает.
        addSubject("subj-1001", 1001L, "КОМАНДИР");
        addSubject("subj-1002", 1002L, "БОЕЦ");
        register(99881100L, "subj-1001");
        assertTrue(repository.isDeviceBindingValid("mesh-a", 99881100L, 1001L));

        repository.insert(frame(99881100L, 1, 1001L, 1_000L));
        repository.insert(frame(99881100L, 2, 1001L, 2_000L));

        assertEquals(DeviceOpResult.Status.OK, reassign(99881100L, "subj-1002").status);

        repository.insert(frame(99881100L, 3, 1002L, 3_000L));

        List<TelemetryEntity> rows = mockTelemetryDao.rows;
        assertEquals(3, rows.size());
        assertEquals("старый кадр 1 остался за прежним бойцом", 1001L, rows.get(0).userId);
        assertEquals("старый кадр 2 остался за прежним бойцом", 1001L, rows.get(1).userId);
        assertEquals("новый кадр относится к новому бойцу", 1002L, rows.get(2).userId);

        assertFalse("кадры со старым userId теперь несогласованны с привязкой",
                repository.isDeviceBindingValid("mesh-a", 99881100L, 1001L));
        assertTrue(repository.isDeviceBindingValid("mesh-a", 99881100L, 1002L));
    }

    @Test
    public void acceptedFrameMovesDeviceLastSeenForwardOnly() {
        addSubject("subj-1001", 1001L, "КОМАНДИР");
        register(99881100L, "subj-1001");
        assertEquals("новое устройство ещё не присылало кадров: «нет сигнала»", 0L,
                repository.getDeviceBySerialSync("mesh-a", 99881100L).lastSeenMs);

        repository.insert(frame(99881100L, 1, 1001L, 5_000L));
        assertEquals(5_000L, repository.getDeviceBySerialSync("mesh-a", 99881100L).lastSeenMs);

        // запоздавший кадр время не откатывает
        repository.insert(frame(99881100L, 2, 1001L, 1_000L));
        assertEquals(5_000L, repository.getDeviceBySerialSync("mesh-a", 99881100L).lastSeenMs);

        // кадр незарегистрированного устройства ничего не создаёт
        repository.insert(frame(55555L, 1, 1001L, 9_000L));
        assertNull(repository.getDeviceBySerialSync("mesh-a", 55555L));
    }

    @Test
    public void rejectedReRegistrationDoesNotTouchLastSeen() {
        addSubject("subj-1001", 1001L, "КОМАНДИР");
        register(99881100L, "subj-1001");
        AtomicReference<DeviceOpResult> out = new AtomicReference<>();
        repository.registerDevice(new DeviceEntity("again", "mesh-a", 99881100L, "subj-1001", 777_000L), out::set);
        assertEquals(DeviceOpResult.Status.DUPLICATE_SERIAL, out.get().status);
        assertEquals("отказанная регистрация не отмечает устройство живым", 0L,
                repository.getDeviceBySerialSync("mesh-a", 99881100L).lastSeenMs);

        repository.insert(frame(99881100L, 1, 1001L, 5_000L));
        repository.registerDevice(new DeviceEntity("again2", "mesh-a", 99881100L, "subj-1001", 900_000L), out::set);
        assertEquals(5_000L, repository.getDeviceBySerialSync("mesh-a", 99881100L).lastSeenMs);
    }

    @Test
    public void reassignDoesNotTouchLastSeen() {
        addSubject("subj-1001", 1001L, "КОМАНДИР");
        register(99881100L, "subj-1001");

        // Устройство, которое молчало: после переназначения остаётся «нет сигнала».
        addSubject("subj-1003", 1003L, "РАДИСТ");
        assertEquals(DeviceOpResult.Status.OK, reassign(99881100L, "subj-1003").status);
        assertEquals("переназначение не отмечает устройство живым", 0L,
                repository.getDeviceBySerialSync("mesh-a", 99881100L).lastSeenMs);

        // Устройство с реальным сигналом сохраняет его время, а не получает «сейчас».
        repository.insert(frame(99881100L, 1, 1003L, 6_000L));
        addSubject("subj-1004", 1004L, "САНИТАР");
        assertEquals(DeviceOpResult.Status.OK, reassign(99881100L, "subj-1004").status);
        assertEquals(6_000L, repository.getDeviceBySerialSync("mesh-a", 99881100L).lastSeenMs);
    }

    @Test
    public void testDeviceBindingValidationMatchesSubjectUserId() {
        // AC-01.3: Проверка соответствия привязки
        SubjectEntity subject1 = new SubjectEntity("subj-1001", "mesh-a", 1001L, "КОМАНДИР", null);
        mockSubjectDao.insert(subject1);

        DeviceEntity device1 = new DeviceEntity("dev-1", "mesh-a", 99881100L, "subj-1001", System.currentTimeMillis());
        repository.registerDevice(device1, null);

        // Пакет с deviceSerial=99881100 и userId=1001 - валиден
        assertTrue(repository.isDeviceBindingValid("mesh-a", 99881100L, 1001L));

        // Пакет с тем же deviceSerial, но чужим userId=1002 - невалиден (несогласованность)
        assertFalse(repository.isDeviceBindingValid("mesh-a", 99881100L, 1002L));
    }

    @Test
    public void testGetDeviceForUserSync() {
        SubjectEntity subject1 = new SubjectEntity("subj-1001", "mesh-a", 1001L, "КОМАНДИР", null);
        mockSubjectDao.insert(subject1);

        DeviceEntity device1 = new DeviceEntity("dev-1", "mesh-a", 99881100L, "subj-1001", System.currentTimeMillis());
        repository.registerDevice(device1, null);

        DeviceEntity found = repository.getDeviceForUserSync("mesh-a", 1001L);
        org.junit.Assert.assertNotNull(found);
        assertEquals(99881100L, found.serial);
    }

    // ---- Политика привязки: STRICT по умолчанию, LENIENT только явно ----

    private TelemetryRepository repositoryWith(TelemetryRepository.BindingPolicy policy) {
        return new TelemetryRepository(mockTelemetryDao, null, null, mockSubjectDao, mockDeviceDao, null,
                new DirectExecutor(), policy);
    }

    private static TelemetryRepository.FrameResult insertBound(TelemetryRepository repo, TelemetryEntity frame) {
        AtomicReference<TelemetryRepository.FrameResult> out = new AtomicReference<>();
        repo.insertBound(frame, out::set);
        assertNotNull("колбэк приёма кадра не вызван", out.get());
        return out.get();
    }

    @Test
    public void fullConstructorDefaultsToStrict() {
        assertEquals(TelemetryRepository.BindingPolicy.STRICT, repository.getBindingPolicy());
    }

    @Test
    public void strictDropsFrameFromSerialThatIsNotBoundAndStoresNothing() {
        addSubject("subj-1001", 1001L, "КОМАНДИР");

        assertFalse("нет привязки: кадр недопустим", repository.isDeviceBindingValid("mesh-a", 99881100L, 1001L));
        assertEquals(TelemetryRepository.BindingCheck.UNBOUND, repository.checkBinding("mesh-a", 99881100L, 1001L));
        assertEquals(TelemetryRepository.FrameResult.DROPPED_UNBOUND,
                insertBound(repository, frame(99881100L, 1, 1001L, 1_000L)));
        assertTrue("отброшенный кадр ничего не пишет", mockTelemetryDao.rows.isEmpty());
        assertNull("и не создаёт устройство", repository.getDeviceBySerialSync("mesh-a", 99881100L));
    }

    @Test
    public void lenientAcceptsFrameFromUnboundSerial() {
        TelemetryRepository lenient = repositoryWith(TelemetryRepository.BindingPolicy.LENIENT);

        assertTrue(lenient.isDeviceBindingValid("mesh-a", 99881100L, 1001L));
        assertEquals(TelemetryRepository.FrameResult.STORED,
                insertBound(lenient, frame(99881100L, 1, 1001L, 1_000L)));
        assertEquals(1, mockTelemetryDao.rows.size());
    }

    @Test
    public void lenientStillDropsFrameWithWrongUserIdForBoundSerial() {
        addSubject("subj-1001", 1001L, "КОМАНДИР");
        register(99881100L, "subj-1001");
        TelemetryRepository lenient = repositoryWith(TelemetryRepository.BindingPolicy.LENIENT);

        assertEquals(TelemetryRepository.FrameResult.DROPPED_MISMATCH,
                insertBound(lenient, frame(99881100L, 1, 1002L, 1_000L)));
        assertTrue(mockTelemetryDao.rows.isEmpty());
    }

    @Test
    public void droppedUnboundFrameDoesNotPoisonDedupAndIsAcceptedOnceDeviceIsBound() {
        addSubject("subj-1001", 1001L, "КОМАНДИР");
        assertEquals(TelemetryRepository.FrameResult.DROPPED_UNBOUND,
                insertBound(repository, frame(99881100L, 7, 1001L, 1_000L)));

        register(99881100L, "subj-1001");

        assertEquals("тот же кадр (serial, sequence) после привязки должен приняться",
                TelemetryRepository.FrameResult.STORED, insertBound(repository, frame(99881100L, 7, 1001L, 1_000L)));
        assertEquals(1, mockTelemetryDao.rows.size());
        assertEquals("настоящий повтор по-прежнему дубликат",
                TelemetryRepository.FrameResult.DUPLICATE, insertBound(repository, frame(99881100L, 7, 1001L, 1_000L)));
        assertEquals(1, mockTelemetryDao.rows.size());
    }

    @Test
    public void droppedMismatchFrameDoesNotPoisonDedupForTheCorrectUser() {
        addSubject("subj-1001", 1001L, "КОМАНДИР");
        register(99881100L, "subj-1001");

        assertEquals(TelemetryRepository.FrameResult.DROPPED_MISMATCH,
                insertBound(repository, frame(99881100L, 3, 1002L, 1_000L)));
        assertEquals(TelemetryRepository.FrameResult.STORED,
                insertBound(repository, frame(99881100L, 3, 1001L, 1_000L)));
    }

    @Test
    public void storedFrameTouchesLastSeenButDroppedFrameDoesNot() {
        addSubject("subj-1001", 1001L, "КОМАНДИР");
        register(99881100L, "subj-1001");

        insertBound(repository, frame(99881100L, 1, 1002L, 8_000L));
        assertEquals(0L, repository.getDeviceBySerialSync("mesh-a", 99881100L).lastSeenMs);

        insertBound(repository, frame(99881100L, 2, 1001L, 9_000L));
        assertEquals(9_000L, repository.getDeviceBySerialSync("mesh-a", 99881100L).lastSeenMs);
    }

    @Test
    public void setBindingPolicySwitchesBehaviourAtRuntime() {
        assertFalse(repository.isDeviceBindingValid("mesh-a", 5L, 1L));
        repository.setBindingPolicy(TelemetryRepository.BindingPolicy.LENIENT);
        assertTrue(repository.isDeviceBindingValid("mesh-a", 5L, 1L));
        repository.setBindingPolicy(null);
        assertEquals("null возвращает безопасный режим", TelemetryRepository.BindingPolicy.STRICT,
                repository.getBindingPolicy());
        assertFalse(repository.isDeviceBindingValid("mesh-a", 5L, 1L));
    }

    @Test
    public void strictWithoutDeviceTablesFailsClosedAndStrippedConstructorIsLenient() {
        TelemetryRepository bareStrict = new TelemetryRepository(new MockTelemetryDao(), null, null, null, null, null,
                new DirectExecutor(), TelemetryRepository.BindingPolicy.STRICT);
        assertFalse("проверить нечем: STRICT не пропускает", bareStrict.isDeviceBindingValid("mesh-a", 1L, 1L));

        TelemetryRepository stripped = new TelemetryRepository(new MockTelemetryDao(), new DirectExecutor());
        assertEquals(TelemetryRepository.BindingPolicy.LENIENT, stripped.getBindingPolicy());
        assertTrue(stripped.isDeviceBindingValid("mesh-a", 1L, 1L));
    }

    private static class DirectExecutor extends AbstractExecutorService {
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

    private static class MockDeviceDao implements DeviceDao {
        private final Map<String, DeviceEntity> devices = new HashMap<>();

        @Override
        public void insert(DeviceEntity device) {
            devices.put(device.networkId + ":" + device.serial, device);
        }

        @Override
        public void update(DeviceEntity device) {
            devices.put(device.networkId + ":" + device.serial, device);
        }

        @Override
        public long insertWithAbort(DeviceEntity device) {
            String key = device.networkId + ":" + device.serial;
            if (devices.containsKey(key)) {
                throw new RuntimeException("UNIQUE constraint failed");
            }
            devices.put(key, device);
            return 1L;
        }

        @Override
        public LiveData<List<DeviceEntity>> getDevicesForNetwork(String networkId) { return null; }

        @Override
        public List<DeviceEntity> getDevicesForNetworkSync(String networkId) {
            List<DeviceEntity> list = new ArrayList<>();
            for (DeviceEntity d : devices.values()) {
                if (d.networkId.equals(networkId)) list.add(d);
            }
            return list;
        }

        @Override
        public DeviceEntity getDeviceBySerialSync(String networkId, long serial) {
            return devices.get(networkId + ":" + serial);
        }

        @Override
        public DeviceEntity getDeviceBySubjectSync(String networkId, String subjectId) {
            for (DeviceEntity d : devices.values()) {
                if (d.networkId.equals(networkId) && subjectId.equals(d.subjectId)) return d;
            }
            return null;
        }

        @Override
        public int touchLastSeen(String networkId, long serial, long seenMs) {
            DeviceEntity d = devices.get(networkId + ":" + serial);
            if (d != null && d.lastSeenMs < seenMs) {
                d.lastSeenMs = seenMs;
                return 1;
            }
            return 0;
        }

        @Override
        public void deleteById(String id) {}
    }

    private static class MockSubjectDao implements SubjectDao {
        private final Map<String, SubjectEntity> subjects = new HashMap<>();

        @Override
        public void insert(SubjectEntity subject) {
            subjects.put(subject.networkId + "/" + subject.id, subject);
        }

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
        public SubjectEntity getSubjectByIdSync(String networkId, String id) {
            return subjects.get(networkId + "/" + id);
        }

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

    private static class MockTelemetryDao implements TelemetryDao {
        final List<TelemetryEntity> rows = new ArrayList<>();
        private final java.util.Set<String> keys = new java.util.HashSet<>();

        /** Как настоящий DAO: первичный ключ (сеть, serial, sequence), повтор игнорируется и даёт -1. */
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
}
