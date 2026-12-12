package com.example.mobile_embedded_system.data.local;

/**
 * SQL миграции 7 -> 8: первичный ключ telemetry_records становится (network_id, device_serial, sequence).
 * <p>
 * Список отделён от Room-класса {@link androidx.room.migration.Migration}, чтобы тексты можно было
 * проверить юнит-тестом на JVM. Схема новой таблицы должна совпадать с тем, что Room ожидает от
 * {@link TelemetryEntity} (имена, типы, NOT NULL, порядок ключа, индексы), иначе приложение упадёт
 * при открытии БД проверкой схемы.
 */
final class TelemetryMigrations {

    /** Сеть, в которую попадают старые строки без network_id: единственная сеть до появления мультисетей. */
    static final String LEGACY_NETWORK_ID = "mesh-a";

    /** Колонки telemetry_records в порядке объявления в {@link TelemetryEntity}. */
    static final String[] COLUMNS = {
            "network_id", "device_serial", "sequence", "user_id", "destination_id", "timestamp",
            "temperature_celsius", "pulse_bpm", "pressure_sys", "pressure_dia",
            "latitude", "longitude", "heading_degrees", "position_quality", "received_at_ms"
    };

    private TelemetryMigrations() {
    }

    static String[] migrate7to8() {
        String columnList = String.join(", ", COLUMNS);
        StringBuilder select = new StringBuilder();
        for (int i = 0; i < COLUMNS.length; i++) {
            if (i > 0) {
                select.append(", ");
            }
            if ("network_id".equals(COLUMNS[i])) {
                // В старых строках network_id мог быть NULL или пустым; в ключе он обязателен.
                select.append("COALESCE(NULLIF(network_id, ''), '").append(LEGACY_NETWORK_ID).append("')");
            } else {
                select.append(COLUMNS[i]);
            }
        }
        return new String[]{
                "CREATE TABLE telemetry_records_new ("
                        + "network_id TEXT NOT NULL, "
                        + "device_serial INTEGER NOT NULL, "
                        + "sequence INTEGER NOT NULL, "
                        + "user_id INTEGER NOT NULL, "
                        + "destination_id INTEGER NOT NULL, "
                        + "timestamp INTEGER NOT NULL, "
                        + "temperature_celsius REAL NOT NULL, "
                        + "pulse_bpm INTEGER NOT NULL, "
                        + "pressure_sys INTEGER NOT NULL, "
                        + "pressure_dia INTEGER NOT NULL, "
                        + "latitude REAL NOT NULL, "
                        + "longitude REAL NOT NULL, "
                        + "heading_degrees REAL NOT NULL, "
                        + "position_quality INTEGER NOT NULL, "
                        + "received_at_ms INTEGER NOT NULL, "
                        + "PRIMARY KEY(network_id, device_serial, sequence))",
                "INSERT OR IGNORE INTO telemetry_records_new (" + columnList + ") SELECT "
                        + select + " FROM telemetry_records",
                "DROP TABLE telemetry_records",
                "ALTER TABLE telemetry_records_new RENAME TO telemetry_records",
                "CREATE INDEX IF NOT EXISTS index_telemetry_records_user_id_timestamp "
                        + "ON telemetry_records (user_id, timestamp)",
                "CREATE INDEX IF NOT EXISTS index_telemetry_records_network_id "
                        + "ON telemetry_records (network_id)"
        };
    }
}
