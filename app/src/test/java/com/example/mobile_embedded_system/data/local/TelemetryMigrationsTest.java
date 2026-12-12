package com.example.mobile_embedded_system.data.local;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Миграция 7 -> 8 (первичный ключ telemetry_records с network_id) и цепочка миграций БД.
 * SQL исполняется на настоящей SQLite (sqlite-jdbc) через сам объект Migration: проверяются
 * сохранность строк, подстановка сети по умолчанию, позиции ключа в PRAGMA table_info, индексы,
 * а также соответствие сущности и отсутствие разрывов в цепочке.
 */
public class TelemetryMigrationsTest {

    private static String createStatement() {
        return TelemetryMigrations.migrate7to8()[0];
    }

    @Test
    public void columnListMatchesEntityFieldCount() {
        // Новое поле сущности без миграции приводит к падению проверки схемы Room при открытии БД.
        int persisted = 0;
        for (Field f : TelemetryEntity.class.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && Modifier.isPublic(f.getModifiers())) {
                persisted++;
            }
        }
        assertEquals(persisted, TelemetryMigrations.COLUMNS.length);
        assertEquals(TelemetryMigrations.COLUMNS.length, createStatement().split(" NOT NULL").length - 1);
    }

    // ---- Реальная SQLite (sqlite-jdbc): миграция исполняется, а не сверяется по тексту ----

    private static final String V7_CREATE = "CREATE TABLE telemetry_records ("
            + "network_id TEXT, device_serial INTEGER NOT NULL, sequence INTEGER NOT NULL, "
            + "user_id INTEGER NOT NULL, destination_id INTEGER NOT NULL, timestamp INTEGER NOT NULL, "
            + "temperature_celsius REAL NOT NULL, pulse_bpm INTEGER NOT NULL, "
            + "pressure_sys INTEGER NOT NULL, pressure_dia INTEGER NOT NULL, "
            + "latitude REAL NOT NULL, longitude REAL NOT NULL, heading_degrees REAL NOT NULL, "
            + "position_quality INTEGER NOT NULL, received_at_ms INTEGER NOT NULL, "
            + "PRIMARY KEY(device_serial, sequence))";

    private static void insertV7Row(Statement st, String networkIdLiteral, long serial, long sequence,
                                    int pulse) throws SQLException {
        st.execute("INSERT INTO telemetry_records VALUES (" + networkIdLiteral + ", " + serial + ", " + sequence
                + ", 1001, 0, 1700000000, 36.6, " + pulse + ", 120, 80, 55.75, 37.62, 90.5, 2, 1700000000123)");
    }

    /** Подготавливает БД схемы v7 с тремя строками: NULL, '' и обычная сеть. */
    private static Connection openV7Database() throws SQLException {
        Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:");
        try (Statement st = conn.createStatement()) {
            st.execute(V7_CREATE);
            st.execute("CREATE INDEX index_telemetry_records_user_id_timestamp ON telemetry_records (user_id, timestamp)");
            st.execute("CREATE INDEX index_telemetry_records_network_id ON telemetry_records (network_id)");
            insertV7Row(st, "NULL", 1, 1, 71);
            insertV7Row(st, "''", 1, 2, 72);
            insertV7Row(st, "'mesh-b'", 2, 1, 73);
        }
        return conn;
    }

    private static SupportSQLiteDatabase asSupportDb(Connection conn) {
        return (SupportSQLiteDatabase) Proxy.newProxyInstance(
                TelemetryMigrationsTest.class.getClassLoader(), new Class<?>[]{SupportSQLiteDatabase.class},
                (proxy, method, args) -> {
                    if ("execSQL".equals(method.getName())) {
                        try (Statement st = conn.createStatement()) {
                            st.execute((String) args[0]);
                        }
                    }
                    return null;
                });
    }

    @Test
    public void migrationRunOnRealSqlitePreservesRowsAndFillsLegacyNetwork() throws Exception {
        try (Connection conn = openV7Database()) {
            AppDatabase.TELEMETRY_NETWORK_KEY.migrate(asSupportDb(conn));

            try (Statement st = conn.createStatement()) {
                try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM telemetry_records")) {
                    assertTrue(rs.next());
                    assertEquals("строки не должны теряться", 3, rs.getInt(1));
                }
                try (ResultSet rs = st.executeQuery("SELECT network_id, device_serial, sequence, pulse_bpm, "
                        + "temperature_celsius, latitude, heading_degrees, received_at_ms "
                        + "FROM telemetry_records ORDER BY device_serial, sequence")) {
                    assertTrue(rs.next());
                    assertEquals("NULL -> сеть по умолчанию", "mesh-a", rs.getString("network_id"));
                    assertEquals(71, rs.getInt("pulse_bpm"));
                    assertEquals(36.6, rs.getDouble("temperature_celsius"), 1e-9);
                    assertEquals(55.75, rs.getDouble("latitude"), 1e-9);
                    assertEquals(90.5, rs.getDouble("heading_degrees"), 1e-9);
                    assertEquals(1700000000123L, rs.getLong("received_at_ms"));
                    assertTrue(rs.next());
                    assertEquals("'' -> сеть по умолчанию", "mesh-a", rs.getString("network_id"));
                    assertEquals(2, rs.getLong("sequence"));
                    assertTrue(rs.next());
                    assertEquals("настоящая сеть не трогается", "mesh-b", rs.getString("network_id"));
                    assertFalse(rs.next());
                }
            }
        }
    }

    @Test
    public void migratedTableHasKeyOrderNotNullColumnsAndIndexes() throws Exception {
        try (Connection conn = openV7Database()) {
            AppDatabase.TELEMETRY_NETWORK_KEY.migrate(asSupportDb(conn));

            Map<String, Integer> pk = new HashMap<>();
            List<String> names = new ArrayList<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("PRAGMA table_info(telemetry_records)")) {
                while (rs.next()) {
                    String name = rs.getString("name");
                    names.add(name);
                    pk.put(name, rs.getInt("pk"));
                    assertEquals("NOT NULL ждёт Room: " + name, 1, rs.getInt("notnull"));
                }
            }
            assertEquals(Arrays.asList(TelemetryMigrations.COLUMNS), names);
            assertEquals(1, (int) pk.get("network_id"));
            assertEquals(2, (int) pk.get("device_serial"));
            assertEquals(3, (int) pk.get("sequence"));
            assertEquals(0, (int) pk.get("user_id"));

            List<String> indexes = new ArrayList<>();
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT name FROM sqlite_master WHERE type = 'index' "
                         + "AND tbl_name = 'telemetry_records' AND name LIKE 'index_%' ORDER BY name")) {
                while (rs.next()) {
                    indexes.add(rs.getString(1));
                }
            }
            assertEquals(Arrays.asList("index_telemetry_records_network_id",
                    "index_telemetry_records_user_id_timestamp"), indexes);

            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM sqlite_master WHERE name = 'telemetry_records_new'")) {
                assertTrue(rs.next());
                assertEquals("временная таблица должна исчезнуть", 0, rs.getInt(1));
            }
        }
    }

    @Test
    public void migratedKeyAllowsSameSerialAndSequenceInDifferentNetworksButNotInOne() throws Exception {
        try (Connection conn = openV7Database()) {
            AppDatabase.TELEMETRY_NETWORK_KEY.migrate(asSupportDb(conn));
            try (Statement st = conn.createStatement()) {
                // в v7 ключ был (serial, sequence); теперь та же пара в другой сети допустима
                insertV7Row(st, "'mesh-c'", 1, 1, 80);
                try {
                    insertV7Row(st, "'mesh-c'", 1, 1, 81);
                    fail("дубль в пределах одной сети должен нарушать ключ");
                } catch (SQLException expected) {
                    assertTrue(String.valueOf(expected.getMessage()).toLowerCase().contains("constraint"));
                }
            }
        }
    }

    @Test
    public void migrationObjectDeclaresVersionsAndEntityDefaultNetworkMatchesLegacy() {
        assertEquals(7, AppDatabase.TELEMETRY_NETWORK_KEY.startVersion);
        assertEquals(8, AppDatabase.TELEMETRY_NETWORK_KEY.endVersion);
        assertEquals(TelemetryMigrations.LEGACY_NETWORK_ID, new TelemetryEntity().networkId);
    }

    @Test
    public void migrationChainHasNoGapsUpToCurrentVersion() {
        int version = AppDatabase.FIRST_MIGRATED_VERSION;
        for (Migration m : AppDatabase.MIGRATIONS) {
            assertEquals("разрыв в цепочке миграций перед " + m.endVersion, version, m.startVersion);
            assertEquals(m.startVersion + 1, m.endVersion);
            version = m.endVersion;
        }
        assertEquals("версия БД выше последней миграции: данные пропадут или приложение упадёт",
                AppDatabase.VERSION, version);
        assertFalse(AppDatabase.MIGRATIONS.length == 0);
    }
}
