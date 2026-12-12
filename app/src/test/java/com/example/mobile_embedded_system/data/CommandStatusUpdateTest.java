package com.example.mobile_embedded_system.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;

import com.example.mobile_embedded_system.data.local.CommandDao;
import com.example.mobile_embedded_system.data.local.CommandEntity;
import com.example.mobile_embedded_system.data.local.TelemetryDao;
import com.example.mobile_embedded_system.domain.orders.CommandStatus;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Смена статуса приказа идёт только по допустимым переходам CommandStatus; БД получает лишь разрешённые записи.
 */
public class CommandStatusUpdateTest {

    private MapCommandDao commandDao;
    private TelemetryRepository repository;

    @Before
    public void setUp() {
        commandDao = new MapCommandDao();
        repository = new TelemetryRepository(null, null, null, null, null, commandDao, new DirectExecutor(),
                TelemetryRepository.BindingPolicy.LENIENT);
    }

    private CommandEntity command(String id, CommandStatus status, String direction) {
        CommandEntity c = new CommandEntity(id, "mesh-a", 1, 2, 3, 4, 5);
        c.setStatusValue(status);
        c.direction = direction;
        commandDao.insert(c);
        return c;
    }

    private boolean update(String id, CommandStatus next) {
        AtomicReference<Boolean> out = new AtomicReference<>();
        repository.updateCommandStatus(id, next, out::set);
        assertNotNull("колбэк не вызван", out.get());
        return out.get();
    }

    @Test
    public void allowedTransitionIsWritten() {
        command("c1", CommandStatus.CREATED, CommandEntity.DIRECTION_OUT);

        assertTrue(update("c1", CommandStatus.DISPATCHED));
        assertEquals("DISPATCHED", commandDao.rows.get("c1").status);

        assertTrue(update("c1", CommandStatus.ACKNOWLEDGED));
        assertEquals("ACKNOWLEDGED", commandDao.rows.get("c1").status);
    }

    @Test
    public void inboundCommandFollowsFighterFlow() {
        command("in1", CommandStatus.RECEIVED, CommandEntity.DIRECTION_IN);

        assertTrue(update("in1", CommandStatus.REJECTED));
        assertEquals("IN", commandDao.rows.get("in1").direction);
    }

    @Test
    public void forbiddenTransitionChangesNothing() {
        command("c1", CommandStatus.CREATED, CommandEntity.DIRECTION_OUT);
        command("c2", CommandStatus.ACKNOWLEDGED, CommandEntity.DIRECTION_OUT);

        assertFalse("CREATED -> ACKNOWLEDGED минует отправку", update("c1", CommandStatus.ACKNOWLEDGED));
        assertEquals("CREATED", commandDao.rows.get("c1").status);

        assertFalse("конечное состояние не меняется", update("c2", CommandStatus.FAILED));
        assertEquals("ACKNOWLEDGED", commandDao.rows.get("c2").status);
        assertEquals("в БД не ушло ни одной записи", 0, commandDao.updateCalls);
    }

    @Test
    public void unknownIdAndNullStatusAreRefused() {
        command("c1", CommandStatus.CREATED, CommandEntity.DIRECTION_OUT);

        assertFalse(update("missing", CommandStatus.DISPATCHED));
        assertFalse(update("c1", null));
        assertEquals("CREATED", commandDao.rows.get("c1").status);
    }

    @Test
    public void repositoryWithoutCommandTableAnswersFalse() {
        TelemetryRepository bare = new TelemetryRepository(new NoopTelemetryDao(), new DirectExecutor());
        AtomicReference<Boolean> out = new AtomicReference<>();

        bare.updateCommandStatus("c1", CommandStatus.DISPATCHED, out::set);

        assertEquals(Boolean.FALSE, out.get());
    }

    private static class MapCommandDao implements CommandDao {
        final Map<String, CommandEntity> rows = new LinkedHashMap<>();
        int updateCalls;

        @Override public void insert(CommandEntity command) { rows.put(command.id, command); }
        @Override public LiveData<List<CommandEntity>> getCommandsForNetwork(String networkId) { return null; }
        @Override public List<CommandEntity> getCommandsForNetworkSync(String networkId) { return new ArrayList<>(rows.values()); }
        @Override public List<CommandEntity> getAllCommandsSync() { return new ArrayList<>(rows.values()); }
        @Override public CommandEntity getByIdSync(String id) { return rows.get(id); }

        @Override
        public List<CommandEntity> getByDirectionSync(String networkId, String direction) {
            List<CommandEntity> out = new ArrayList<>();
            for (CommandEntity c : rows.values()) {
                if (direction.equals(c.direction)) out.add(c);
            }
            return out;
        }

        @Override
        public int updateStatus(String id, String status) {
            updateCalls++;
            CommandEntity c = rows.get(id);
            if (c == null) return 0;
            c.status = status;
            return 1;
        }

        @Override
        public int updateStatusWithReason(String id, String status, String reason) {
            updateCalls++;
            CommandEntity c = rows.get(id);
            if (c == null) return 0;
            c.status = status;
            c.failReason = reason;
            return 1;
        }

        @Override
        public List<CommandEntity> getOutgoingBySequenceSync(String networkId, long sequence) {
            List<CommandEntity> out = new ArrayList<>();
            for (CommandEntity c : rows.values()) {
                if (CommandEntity.DIRECTION_OUT.equals(c.direction) && c.sequence == sequence
                        && networkId.equals(c.networkId)) out.add(c);
            }
            return out;
        }
    }

    private static class NoopTelemetryDao implements TelemetryDao {
        @Override public long insert(com.example.mobile_embedded_system.data.local.TelemetryEntity record) { return 1L; }
        @Override public LiveData<com.example.mobile_embedded_system.data.local.TelemetryEntity> getLatestTelemetryForUser(long userId) { return null; }
        @Override public LiveData<List<com.example.mobile_embedded_system.data.local.TelemetryEntity>> getHistoryForUser(long userId, long fromTimestamp) { return null; }
        @Override public List<com.example.mobile_embedded_system.data.local.TelemetryEntity> getHistoryForUserSync(long userId, long fromTimestamp) { return Collections.emptyList(); }
        @Override public LiveData<com.example.mobile_embedded_system.data.local.TelemetryEntity> getLatestTelemetryForUserInNetwork(long userId, String networkId) { return null; }
        @Override public LiveData<List<com.example.mobile_embedded_system.data.local.TelemetryEntity>> getHistoryForUserInNetwork(long userId, String networkId, long fromTimestamp) { return null; }
        @Override public List<com.example.mobile_embedded_system.data.local.TelemetryEntity> getHistoryForUserInNetworkSync(long userId, String networkId, long fromTimestamp) { return Collections.emptyList(); }
        @Override public int deleteOlderThan(long cutoffTimestampSec) { return 0; }
    }

    private static class DirectExecutor extends AbstractExecutorService {
        @Override public void shutdown() {}
        @NonNull @Override public List<Runnable> shutdownNow() { return Collections.emptyList(); }
        @Override public boolean isShutdown() { return false; }
        @Override public boolean isTerminated() { return false; }
        @Override public boolean awaitTermination(long timeout, @NonNull TimeUnit unit) { return true; }
        @Override public void execute(@NonNull Runnable command) { command.run(); }
    }
}
