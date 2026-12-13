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
 * Миграция 10 -> 11 на настоящей SQLite: у конфигурации устройства появляются версия, подтверждённая версия, id
 * ожидаемого запроса и причина ошибки. Прежние строки сохраняются, а «Применено» без подтверждения устройства
 * (так было до K-4) возвращается в «Ожидает применения».
 */
public class Migration10To11Test {

    /** device_configs схемы v10 (колонки как в сущности до K-4). */
    private static Connection openV10Database() throws SQLException {
        Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:");
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE device_configs ("
                    + "device_serial INTEGER NOT NULL, user_id INTEGER NOT NULL, default_destination_id INTEGER NOT NULL, "
                    + "temp_enabled INTEGER NOT NULL, pulse_enabled INTEGER NOT NULL, pressure_enabled INTEGER NOT NULL, "
                    + "gnss_enabled INTEGER NOT NULL, imu_enabled INTEGER NOT NULL, telemetry_period_sec INTEGER NOT NULL, "
                    + "lora_enabled INTEGER NOT NULL, lora_frequency_mhz INTEGER NOT NULL, "
                    + "lora_spreading_factor INTEGER NOT NULL, lora_bandwidth_khz INTEGER NOT NULL, "
                    + "lora_tx_power_dbm INTEGER NOT NULL, wifi_enabled INTEGER NOT NULL, wifi_ssid TEXT, wifi_password TEXT, "
                    + "lte_enabled INTEGER NOT NULL, lte_apn TEXT, broker_url TEXT, network_root TEXT, hierarchy_path TEXT, "
                    + "sync_state TEXT, last_sync_timestamp_ms INTEGER NOT NULL, PRIMARY KEY(device_serial))");
            st.execute(row(1001L, "APPLIED"));
            st.execute(row(1002L, "PENDING"));
            st.execute(row(1003L, "ERROR"));
        }
        return conn;
    }

    private static String row(long serial, String state) {
        return "INSERT INTO device_configs VALUES (" + serial + ", 7, 0, 1, 1, 1, 1, 1, 60, 1, 868, 7, 125, 14, 1, "
                + "'AP', '', 1, 'internet', '', 'mesh-a', '7F10/21A0', '" + state + "', 1700000000000)";
    }

    private static void migrate(Connection conn) {
        AppDatabase.DEVICE_CONFIG_VERSIONS.migrate(JdbcTestSupport.asSupportDb(conn));
    }

    @Test
    public void migrationDeclaresVersions10To11AndIsInTheChain() {
        assertEquals(10, AppDatabase.DEVICE_CONFIG_VERSIONS.startVersion);
        assertEquals(11, AppDatabase.DEVICE_CONFIG_VERSIONS.endVersion);
        assertTrue("версия БД не ниже 11", AppDatabase.VERSION >= 11);
        assertTrue(Arrays.asList(AppDatabase.MIGRATIONS).contains(AppDatabase.DEVICE_CONFIG_VERSIONS));
    }

    @Test
    public void newColumnsMatchTheEntity() throws Exception {
        try (Connection conn = openV10Database()) {
            migrate(conn);

            Map<String, String[]> cols = JdbcTestSupport.columns(conn, "device_configs");
            assertEquals(JdbcTestSupport.persistedFieldCount(DeviceConfigEntity.class), cols.size());
            assertEquals("INTEGER", cols.get("config_version")[0]);
            assertEquals("long в сущности = NOT NULL", "1", cols.get("config_version")[1]);
            assertEquals("INTEGER", cols.get("applied_version")[0]);
            assertEquals("1", cols.get("applied_version")[1]);
            assertEquals("TEXT", cols.get("pending_request_id")[0]);
            assertEquals("String без @NonNull = допускает NULL", "0", cols.get("pending_request_id")[1]);
            assertEquals("TEXT", cols.get("sync_error")[0]);
            assertEquals("0", cols.get("sync_error")[1]);
        }
    }

    @Test
    public void unconfirmedAppliedRowsGoBackToPendingOthersKeepTheirState() throws Exception {
        try (Connection conn = openV10Database()) {
            migrate(conn);

            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT device_serial, sync_state, config_version, applied_version, "
                         + "pending_request_id, sync_error, telemetry_period_sec FROM device_configs ORDER BY device_serial")) {
                assertTrue(rs.next());
                assertEquals(1001L, rs.getLong("device_serial"));
                assertEquals("APPLIED без ответа устройства больше не показывается", "PENDING", rs.getString("sync_state"));
                assertEquals(0L, rs.getLong("config_version"));
                assertEquals(0L, rs.getLong("applied_version"));
                assertNull(rs.getString("pending_request_id"));
                assertNull(rs.getString("sync_error"));
                assertEquals("прочие поля не тронуты", 60, rs.getInt("telemetry_period_sec"));
                assertTrue(rs.next());
                assertEquals("PENDING", rs.getString("sync_state"));
                assertTrue(rs.next());
                assertEquals("ERROR", rs.getString("sync_state"));
                assertFalse(rs.next());
            }
        }
    }

    @Test
    public void migrationTextMatchesTheEntityColumns() {
        String sql = String.join(" ", TelemetryMigrations.migrate10to11());
        assertTrue(sql.contains("config_version INTEGER NOT NULL DEFAULT 0"));
        assertTrue(sql.contains("applied_version INTEGER NOT NULL DEFAULT 0"));
        assertTrue(sql.contains("pending_request_id TEXT"));
        assertTrue(sql.contains("sync_error TEXT"));
    }
}
