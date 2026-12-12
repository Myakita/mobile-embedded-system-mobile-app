package com.example.mobile_embedded_system.data.local;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import com.example.mobile_embedded_system.domain.orders.ReplayGuard;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * RoomSequenceStore поверх SeqDao, который исполняет запросы на настоящей SQLite (SELECT/DELETE: SeqDao.SQL_*):
 * проверяются и отображение (kind/сеть/источник), и сам SQL, и то, что значение переживает «рестарт»
 * (новый объект хранилища над той же БД).
 */
public class RoomSequenceStoreTest {

    private Connection conn;
    private RoomSequenceStore store;

    @Before
    public void setUp() throws Exception {
        conn = DriverManager.getConnection("jdbc:sqlite::memory:");
        try (Statement st = conn.createStatement()) {
            for (String sql : TelemetryMigrations.migrate8to9()) {
                if (sql.startsWith("CREATE TABLE IF NOT EXISTS seq_state")) {
                    st.execute(sql);
                }
            }
        }
        store = new RoomSequenceStore(new JdbcSeqDao(conn));
    }

    @After
    public void tearDown() throws Exception {
        conn.close();
    }

    @Test
    public void emptyStoreReportsZero() {
        assertEquals(0L, store.highWater("net", "cmdr"));
        assertEquals(0L, store.lastOutbound("net"));
    }

    @Test
    public void highWaterRoundTripsAndOverwrites() {
        store.setHighWater("net", "cmdr", 41L);
        assertEquals(41L, store.highWater("net", "cmdr"));

        store.setHighWater("net", "cmdr", 42L);
        assertEquals("запись заменяет значение, а не плодит строки", 42L, store.highWater("net", "cmdr"));
        assertEquals(1, rowCount());
    }

    @Test
    public void valuesAreIsolatedByNetworkSourceAndKind() {
        store.setHighWater("net-a", "cmdr", 10L);
        store.setHighWater("net-a", "other", 20L);
        store.setHighWater("net-b", "cmdr", 30L);
        store.setLastOutbound("net-a", 99L);

        assertEquals(10L, store.highWater("net-a", "cmdr"));
        assertEquals(20L, store.highWater("net-a", "other"));
        assertEquals(30L, store.highWater("net-b", "cmdr"));
        assertEquals(99L, store.lastOutbound("net-a"));
        assertEquals("исходящий счётчик сети b не задан", 0L, store.lastOutbound("net-b"));
        assertEquals("исходящий не путается с принятым от источника с пустым именем", 0L, store.highWater("net-a", ""));
    }

    @Test
    public void outboundCounterAndInboundCounterOfSameNetworkDoNotCollide() {
        store.setLastOutbound("net", 5L);
        store.setHighWater("net", "cmdr", 7L);

        assertEquals(5L, store.lastOutbound("net"));
        assertEquals(7L, store.highWater("net", "cmdr"));
    }

    @Test
    public void valuesSurviveRestartAndKeepFull32BitSequence() {
        store.setHighWater("net", "cmdr", 4_294_967_295L);
        store.setLastOutbound("net", 4_294_967_294L);

        RoomSequenceStore afterRestart = new RoomSequenceStore(new JdbcSeqDao(conn));

        assertEquals(4_294_967_295L, afterRestart.highWater("net", "cmdr"));
        assertEquals(4_294_967_294L, afterRestart.lastOutbound("net"));
    }

    @Test
    public void rejectsNullKeysAndNegativeValues() {
        assertThrows(NullPointerException.class, () -> store.highWater(null, "cmdr"));
        assertThrows(NullPointerException.class, () -> store.highWater("net", null));
        assertThrows(NullPointerException.class, () -> store.lastOutbound(null));
        assertThrows(IllegalArgumentException.class, () -> store.setHighWater("net", "cmdr", -1L));
        assertThrows(IllegalArgumentException.class, () -> store.setLastOutbound("net", -1L));
        assertEquals("отказ не записал ничего", 0, rowCount());
    }

    @Test
    public void replayGuardOverPersistentStoreRejectsReplayAfterRestart() {
        long now = 1_700_000_000_000L;
        ReplayGuard guard = new ReplayGuard(store, () -> now);
        assertEquals(ReplayGuard.Verdict.ACCEPT, guard.check("net", "cmdr", 5L, now));
        guard.commit("net", "cmdr", 5L);

        ReplayGuard afterRestart = new ReplayGuard(new RoomSequenceStore(new JdbcSeqDao(conn)), () -> now);

        assertEquals(ReplayGuard.Verdict.REPLAY, afterRestart.check("net", "cmdr", 5L, now));
        assertEquals(ReplayGuard.Verdict.REPLAY, afterRestart.check("net", "cmdr", 4L, now));
        assertEquals(ReplayGuard.Verdict.ACCEPT, afterRestart.check("net", "cmdr", 6L, now));
    }

    @Test
    public void clearQueryRemovesEverything() throws Exception {
        store.setHighWater("net", "cmdr", 3L);
        store.setLastOutbound("net", 4L);

        new JdbcSeqDao(conn).clear();

        assertEquals(0, rowCount());
        assertEquals(0L, store.highWater("net", "cmdr"));
    }

    @Test
    public void resetInboundDeletesOnlyInboundRowsOfThatNetwork() {
        store.setHighWater("net-a", "cmdr", 500L);
        store.setHighWater("net-a", "other", 20L);
        store.setHighWater("net-b", "cmdr", 30L);
        store.setLastOutbound("net-a", 99L);
        store.setLastOutbound("net-b", 5L);

        store.resetInbound("net-a");

        assertEquals(0L, store.highWater("net-a", "cmdr"));
        assertEquals(0L, store.highWater("net-a", "other"));
        assertEquals("другая сеть не затронута", 30L, store.highWater("net-b", "cmdr"));
        assertEquals("исходящий счётчик не сбрасывается", 99L, store.lastOutbound("net-a"));
        assertEquals(5L, store.lastOutbound("net-b"));
        assertEquals(3, rowCount());
    }

    @Test
    public void resetInboundAllowsSequenceOneAgainAndSurvivesRestart() {
        long now = 1_700_000_000_000L;
        ReplayGuard guard = new ReplayGuard(store, () -> now);
        guard.commit("net", "cmdr", 500L);
        assertEquals(ReplayGuard.Verdict.REPLAY, guard.check("net", "cmdr", 1L, now));

        store.resetInbound("net");

        ReplayGuard afterRestart = new ReplayGuard(new RoomSequenceStore(new JdbcSeqDao(conn)), () -> now);
        assertEquals(ReplayGuard.Verdict.ACCEPT, afterRestart.check("net", "cmdr", 1L, now));
    }

    @Test
    public void resetInboundOnEmptyNetworkIsHarmlessAndRejectsNull() {
        store.setHighWater("net", "cmdr", 3L);

        store.resetInbound("unknown");

        assertEquals(3L, store.highWater("net", "cmdr"));
        assertThrows(NullPointerException.class, () -> store.resetInbound(null));
    }

    private int rowCount() {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM seq_state")) {
            rs.next();
            return rs.getInt(1);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * SeqDao на JDBC: SELECT и DELETE исполняются теми же текстами, что лежат в аннотациях Room; запись
     * повторяет SQL, который Room генерирует для @Insert(REPLACE) (сам генерированный код на JVM недоступен).
     */
    private static final class JdbcSeqDao implements SeqDao {
        private final Connection conn;

        JdbcSeqDao(Connection conn) {
            this.conn = conn;
        }

        @Override
        public Long get(String kind, String networkId, String source) {
            try (PreparedStatement ps = JdbcTestSupport.prepare(conn, SQL_GET,
                    JdbcTestSupport.params("kind", kind, "networkId", networkId, "source", source));
                 ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }

        /** Room для @Insert(REPLACE) генерирует именно INSERT OR REPLACE по всем колонкам сущности. */
        @Override
        public void put(SeqEntity entry) {
            try (PreparedStatement ps = JdbcTestSupport.prepare(conn,
                    "INSERT OR REPLACE INTO seq_state (kind, network_id, source, value) "
                            + "VALUES (:kind, :networkId, :source, :value)",
                    JdbcTestSupport.params("kind", entry.kind, "networkId", entry.networkId,
                            "source", entry.source, "value", entry.value))) {
                ps.executeUpdate();
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public void clear() {
            try (Statement st = conn.createStatement()) {
                st.execute(SQL_CLEAR);
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public void clearInbound(String networkId) {
            try (PreparedStatement ps = JdbcTestSupport.prepare(conn, SQL_CLEAR_INBOUND,
                    JdbcTestSupport.params("networkId", networkId))) {
                ps.executeUpdate();
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
