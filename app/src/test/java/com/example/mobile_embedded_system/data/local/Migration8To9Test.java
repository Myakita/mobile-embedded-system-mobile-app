package com.example.mobile_embedded_system.data.local;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Миграция 8 -> 9 на настоящей SQLite: строки telemetry_records и commands переживают её, появляются
 * enrollment и seq_state, у приказов появляются статус и направление с безопасными значениями для старых строк.
 */
public class Migration8To9Test {

    private static final String V8_TELEMETRY = TelemetryMigrations.migrate7to8()[0]
            .replace("telemetry_records_new", "telemetry_records");

    private static final String V8_COMMANDS = "CREATE TABLE commands ("
            + "id TEXT NOT NULL, network_id TEXT, source_subject_id INTEGER NOT NULL, "
            + "destination_subject_id INTEGER NOT NULL, command_type INTEGER NOT NULL, "
            + "sequence INTEGER NOT NULL, timestamp_ms INTEGER NOT NULL, PRIMARY KEY(id))";

    /** БД схемы v8 с двумя строками телеметрии и двумя приказами. */
    private static Connection openV8Database() throws SQLException {
        Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:");
        try (Statement st = conn.createStatement()) {
            st.execute(V8_TELEMETRY);
            st.execute("INSERT INTO telemetry_records VALUES ('mesh-a', 11, 1, 1001, 0, 1700000000, 36.6, 71, 120, 80, "
                    + "55.75, 37.62, 90.5, 2, 1700000000123)");
            st.execute("INSERT INTO telemetry_records VALUES ('mesh-b', 11, 1, 1002, 0, 1700000001, 36.7, 72, 121, 81, "
                    + "55.76, 37.63, 91.5, 3, 1700000001123)");
            st.execute(V8_COMMANDS);
            st.execute("INSERT INTO commands VALUES ('cmd-1', 'mesh-a', 1, 2, 3, 41, 1700000002000)");
            st.execute("INSERT INTO commands VALUES ('cmd-2', NULL, 1, 5, 4, 42, 1700000003000)");
        }
        return conn;
    }

    private static void migrate(Connection conn) {
        AppDatabase.ENROLLMENT_AND_SEQUENCES.migrate(JdbcTestSupport.asSupportDb(conn));
    }

    @Test
    public void migrationDeclaresVersions8To9AndIsPartOfTheChain() {
        assertEquals(8, AppDatabase.ENROLLMENT_AND_SEQUENCES.startVersion);
        assertEquals(9, AppDatabase.ENROLLMENT_AND_SEQUENCES.endVersion);
        assertTrue("версия БД не ниже 9", AppDatabase.VERSION >= 9);
        assertTrue(Arrays.asList(AppDatabase.MIGRATIONS).contains(AppDatabase.ENROLLMENT_AND_SEQUENCES));
    }

    @Test
    public void telemetryRowsSurviveUntouched() throws Exception {
        try (Connection conn = openV8Database()) {
            migrate(conn);

            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT network_id, device_serial, sequence, user_id, pulse_bpm, "
                         + "temperature_celsius, latitude, received_at_ms FROM telemetry_records "
                         + "ORDER BY network_id")) {
                assertTrue(rs.next());
                assertEquals("mesh-a", rs.getString("network_id"));
                assertEquals(11L, rs.getLong("device_serial"));
                assertEquals(1001L, rs.getLong("user_id"));
                assertEquals(71, rs.getInt("pulse_bpm"));
                assertEquals(36.6, rs.getDouble("temperature_celsius"), 1e-9);
                assertEquals(55.75, rs.getDouble("latitude"), 1e-9);
                assertEquals(1700000000123L, rs.getLong("received_at_ms"));
                assertTrue(rs.next());
                assertEquals("mesh-b", rs.getString("network_id"));
                assertFalse(rs.next());
            }
        }
    }

    @Test
    public void oldCommandsKeepTheirDataAndGetDispatchedOutStatus() throws Exception {
        try (Connection conn = openV8Database()) {
            migrate(conn);

            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT id, network_id, source_subject_id, destination_subject_id, "
                         + "command_type, sequence, timestamp_ms, status, direction FROM commands ORDER BY id")) {
                assertTrue(rs.next());
                assertEquals("cmd-1", rs.getString("id"));
                assertEquals("mesh-a", rs.getString("network_id"));
                assertEquals(2L, rs.getLong("destination_subject_id"));
                assertEquals(3, rs.getInt("command_type"));
                assertEquals(41L, rs.getLong("sequence"));
                assertEquals(1700000002000L, rs.getLong("timestamp_ms"));
                assertEquals("старый приказ уже был отправлен", "DISPATCHED", rs.getString("status"));
                assertEquals("входящих приказов раньше не хранили", "OUT", rs.getString("direction"));
                assertTrue(rs.next());
                assertEquals("cmd-2", rs.getString("id"));
                assertEquals("DISPATCHED", rs.getString("status"));
                assertEquals("OUT", rs.getString("direction"));
                assertFalse(rs.next());
            }
        }
    }

    @Test
    public void defaultStatusNamesAreRealCommandStatusValues() {
        // Если константу в SQL переименуют, старые строки перестанут читаться как приказы с известным статусом.
        String sql = String.join(" ", TelemetryMigrations.migrate8to9());
        assertTrue(sql.contains("DEFAULT '" + com.example.mobile_embedded_system.domain.orders.CommandStatus.DISPATCHED.name() + "'"));
        assertTrue(sql.contains("DEFAULT '" + CommandEntity.DIRECTION_OUT + "'"));
    }

    @Test
    public void enrollmentTableMatchesEntityShape() throws Exception {
        try (Connection conn = openV8Database()) {
            migrate(conn);

            Map<String, String[]> cols = JdbcTestSupport.columns(conn, "enrollment");
            assertEquals("колонок столько же, сколько сохраняемых полей сущности: расхождение роняет проверку схемы Room",
                    JdbcTestSupport.persistedFieldCount(EnrollmentEntity.class), cols.size());
            List<String> expected = Arrays.asList("id", "network_id", "role", "user_id", "serial", "root",
                    "hierarchy_path", "key_id", "algorithm", "broker_host", "broker_port", "ca_pem",
                    "not_after_epoch_sec", "enrolled_at_ms");
            assertEquals(expected, Arrays.asList(cols.keySet().toArray(new String[0])));
            for (Map.Entry<String, String[]> c : cols.entrySet()) {
                assertEquals("NOT NULL ждёт Room: " + c.getKey(), "1", c.getValue()[1]);
            }
            assertEquals("BLOB", cols.get("ca_pem")[0]);
            assertEquals("первичный ключ только id", "1", cols.get("id")[2]);
            assertEquals("0", cols.get("network_id")[2]);
            assertFalse("сырого ключа сети в enrollment нет и быть не должно",
                    cols.containsKey("key") || cols.containsKey("raw_key") || cols.containsKey("network_key"));
        }
    }

    @Test
    public void seqStateHasCompositeKeyInDeclaredOrder() throws Exception {
        try (Connection conn = openV8Database()) {
            migrate(conn);

            Map<String, String[]> cols = JdbcTestSupport.columns(conn, "seq_state");
            assertEquals(JdbcTestSupport.persistedFieldCount(SeqEntity.class), cols.size());
            assertEquals("1", cols.get("kind")[2]);
            assertEquals("2", cols.get("network_id")[2]);
            assertEquals("3", cols.get("source")[2]);
            assertEquals("0", cols.get("value")[2]);
            for (String[] c : cols.values()) {
                assertEquals("1", c[1]);
            }
        }
    }

    @Test
    public void commandsColumnsMatchEntityFieldCount() throws Exception {
        try (Connection conn = openV8Database()) {
            migrate(conn);
            // сущность уже на версии 10: колонку причины добавляет следующая миграция цепочки
            AppDatabase.COMMAND_FAIL_REASON.migrate(JdbcTestSupport.asSupportDb(conn));

            Map<String, String[]> cols = JdbcTestSupport.columns(conn, "commands");
            assertEquals(JdbcTestSupport.persistedFieldCount(CommandEntity.class), cols.size());
            assertEquals("status NOT NULL", "1", cols.get("status")[1]);
            assertEquals("direction NOT NULL", "1", cols.get("direction")[1]);
            assertEquals("TEXT", cols.get("status")[0]);
            assertEquals("TEXT", cols.get("direction")[0]);
        }
    }

    @Test
    public void commandsAcceptInboundRowsAndRejectNullStatusAfterMigration() throws Exception {
        try (Connection conn = openV8Database()) {
            migrate(conn);

            try (Statement st = conn.createStatement()) {
                st.execute("INSERT INTO commands VALUES ('cmd-in', 'mesh-a', 9, 1, 7, 100, 1700000004000, 'RECEIVED', 'IN')");
                try (ResultSet rs = st.executeQuery("SELECT status, direction FROM commands WHERE id = 'cmd-in'")) {
                    assertTrue(rs.next());
                    assertEquals("RECEIVED", rs.getString(1));
                    assertEquals("IN", rs.getString(2));
                }
                try {
                    st.execute("INSERT INTO commands VALUES ('cmd-bad', 'mesh-a', 9, 1, 7, 101, 1700000005000, NULL, 'IN')");
                    fail("NULL в status должен нарушать NOT NULL");
                } catch (SQLException expected) {
                    assertTrue(String.valueOf(expected.getMessage()).toLowerCase().contains("constraint"));
                }
            }
        }
    }

    @Test
    public void enrollmentReplaceKeepsExactlyOneRow() throws Exception {
        try (Connection conn = openV8Database()) {
            migrate(conn);

            try (Statement st = conn.createStatement()) {
                String values = "(1, 'net-%s', 'FIGHTER', 42, '430572065', 'mesh-a', '7F10', 3, 'AES_256_GCM', "
                        + "'broker.example.org', 8883, x'0102', 1800000600, 1700000000000)";
                st.execute("INSERT OR REPLACE INTO enrollment VALUES " + String.format(values, "one"));
                st.execute("INSERT OR REPLACE INTO enrollment VALUES " + String.format(values, "two"));
                try (ResultSet rs = st.executeQuery("SELECT COUNT(*), MAX(network_id) FROM enrollment")) {
                    assertTrue(rs.next());
                    assertEquals(1, rs.getInt(1));
                    assertEquals("повторный enrollment заменяет прежний", "net-two", rs.getString(2));
                }
            }
        }
    }
}
