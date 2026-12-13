package com.example.mobile_embedded_system.data.local;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Map;

/**
 * Миграция 9 -> 10 на настоящей SQLite: у приказов появляется необязательная колонка fail_reason, старые строки
 * переживают её без изменений, а схема совпадает с {@link CommandEntity}.
 */
public class Migration9To10Test {

    /** БД схемы v9: приказы со статусом и направлением, без причины. */
    private static Connection openV9Database() throws SQLException {
        Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:");
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE commands ("
                    + "id TEXT NOT NULL, network_id TEXT, source_subject_id INTEGER NOT NULL, "
                    + "destination_subject_id INTEGER NOT NULL, command_type INTEGER NOT NULL, "
                    + "sequence INTEGER NOT NULL, timestamp_ms INTEGER NOT NULL, "
                    + "status TEXT NOT NULL DEFAULT 'DISPATCHED', direction TEXT NOT NULL DEFAULT 'OUT', "
                    + "PRIMARY KEY(id))");
            st.execute("INSERT INTO commands VALUES ('out-1', 'mesh-a', 1, 2, 3, 41, 1700000002000, 'FAILED', 'OUT')");
            st.execute("INSERT INTO commands VALUES ('in-1', 'mesh-a', 9, 1, 2, 100, 1700000004000, 'RECEIVED', 'IN')");
        }
        return conn;
    }

    private static void migrate(Connection conn) {
        AppDatabase.COMMAND_FAIL_REASON.migrate(JdbcTestSupport.asSupportDb(conn));
    }

    @Test
    public void migrationDeclaresVersions9To10() {
        assertEquals(9, AppDatabase.COMMAND_FAIL_REASON.startVersion);
        assertEquals(10, AppDatabase.COMMAND_FAIL_REASON.endVersion);
        assertTrue("версия БД не ниже 10", AppDatabase.VERSION >= 10);
        assertTrue(Arrays.asList(AppDatabase.MIGRATIONS).contains(AppDatabase.COMMAND_FAIL_REASON));
    }

    @Test
    public void existingCommandsSurviveWithAnEmptyReason() throws Exception {
        try (Connection conn = openV9Database()) {
            migrate(conn);

            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT id, network_id, destination_subject_id, command_type, sequence, "
                         + "status, direction, fail_reason FROM commands ORDER BY id")) {
                assertTrue(rs.next());
                assertEquals("in-1", rs.getString("id"));
                assertEquals("RECEIVED", rs.getString("status"));
                assertEquals("IN", rs.getString("direction"));
                assertNull(rs.getString("fail_reason"));
                assertTrue(rs.next());
                assertEquals("out-1", rs.getString("id"));
                assertEquals(41L, rs.getLong("sequence"));
                assertEquals("FAILED", rs.getString("status"));
                assertNull("у прежних строк причины нет", rs.getString("fail_reason"));
                assertFalse(rs.next());
            }
        }
    }

    @Test
    public void failReasonColumnIsNullableTextAndMatchesTheEntity() throws Exception {
        try (Connection conn = openV9Database()) {
            migrate(conn);

            Map<String, String[]> cols = JdbcTestSupport.columns(conn, "commands");
            assertEquals(JdbcTestSupport.persistedFieldCount(CommandEntity.class), cols.size());
            assertEquals("TEXT", cols.get("fail_reason")[0]);
            assertEquals("NULL допустим: Room ждёт колонку без NOT NULL", "0", cols.get("fail_reason")[1]);
        }
    }

    @Test
    public void reasonCanBeWrittenAndCleared() throws Exception {
        try (Connection conn = openV9Database()) {
            migrate(conn);

            try (Statement st = conn.createStatement()) {
                st.execute("UPDATE commands SET status = 'FAILED', fail_reason = 'нет ответа' WHERE id = 'out-1'");
                try (ResultSet rs = st.executeQuery("SELECT fail_reason FROM commands WHERE id = 'out-1'")) {
                    assertTrue(rs.next());
                    assertEquals("нет ответа", rs.getString(1));
                }
                st.execute("UPDATE commands SET status = 'ACKNOWLEDGED', fail_reason = NULL WHERE id = 'out-1'");
                try (ResultSet rs = st.executeQuery("SELECT fail_reason FROM commands WHERE id = 'out-1'")) {
                    assertTrue(rs.next());
                    assertNull("null очищает причину", rs.getString(1));
                }
            }
        }
    }

    @Test
    public void migrationTextMatchesTheDaoColumnName() {
        String sql = String.join(" ", TelemetryMigrations.migrate9to10());
        assertTrue(sql.contains("fail_reason TEXT"));
        assertFalse("DEFAULT и NOT NULL в сущности не объявлены", sql.contains("NOT NULL") || sql.contains("DEFAULT"));
    }
}
