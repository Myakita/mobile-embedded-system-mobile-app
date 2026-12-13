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

    /**
     * Миграция 8 -> 9: таблицы enrollment и seq_state, статус и направление у приказов. Существующие
     * строки telemetry_records и commands не трогаются; старые приказы получают status = DISPATCHED
     * (они уходили в сеть) и direction = OUT (входящих приказов до версии 9 не хранили). Тексты таблиц
     * должны совпадать с {@link EnrollmentEntity}, {@link SeqEntity} и {@link CommandEntity}: DEFAULT
     * в колонках commands нужен только для ALTER (SQLite не добавит NOT NULL без значения по умолчанию),
     * в сущности он намеренно не объявлен, поэтому проверка схемы Room его не сравнивает.
     */
    static String[] migrate8to9() {
        return new String[]{
                "CREATE TABLE IF NOT EXISTS enrollment ("
                        + "id INTEGER NOT NULL, "
                        + "network_id TEXT NOT NULL, "
                        + "role TEXT NOT NULL, "
                        + "user_id INTEGER NOT NULL, "
                        + "serial TEXT NOT NULL, "
                        + "root TEXT NOT NULL, "
                        + "hierarchy_path TEXT NOT NULL, "
                        + "key_id INTEGER NOT NULL, "
                        + "algorithm TEXT NOT NULL, "
                        + "broker_host TEXT NOT NULL, "
                        + "broker_port INTEGER NOT NULL, "
                        + "ca_pem BLOB NOT NULL, "
                        + "not_after_epoch_sec INTEGER NOT NULL, "
                        + "enrolled_at_ms INTEGER NOT NULL, "
                        + "PRIMARY KEY(id))",
                "CREATE TABLE IF NOT EXISTS seq_state ("
                        + "kind TEXT NOT NULL, "
                        + "network_id TEXT NOT NULL, "
                        + "source TEXT NOT NULL, "
                        + "value INTEGER NOT NULL, "
                        + "PRIMARY KEY(kind, network_id, source))",
                "ALTER TABLE commands ADD COLUMN status TEXT NOT NULL DEFAULT 'DISPATCHED'",
                "ALTER TABLE commands ADD COLUMN direction TEXT NOT NULL DEFAULT 'OUT'"
        };
    }

    /**
     * Миграция 9 -> 10: причина провала приказа ({@code commands.fail_reason}, «нет ответа», «нет решения
     * бойца»). Колонка допускает NULL без значения по умолчанию, как {@link CommandEntity#failReason}; старые
     * строки остаются с пустой причиной.
     */
    static String[] migrate9to10() {
        return new String[]{
                "ALTER TABLE commands ADD COLUMN fail_reason TEXT"
        };
    }

    /**
     * Миграция 10 -> 11: версия конфигурации и подтверждение устройства (контракт K-4, protocol/spec/config-v1.md).
     * {@code config_version} и {@code applied_version} получают DEFAULT 0 только ради ALTER (SQLite не добавит
     * NOT NULL без значения по умолчанию), в сущности он не объявлен. Раньше приложение ставило APPLIED сразу при
     * сохранении, подтверждения от устройства не было ни у одной строки, поэтому такие строки возвращаются в
     * PENDING: «Применено» теперь значит «устройство ответило APPLIED».
     */
    static String[] migrate10to11() {
        return new String[]{
                "ALTER TABLE device_configs ADD COLUMN config_version INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE device_configs ADD COLUMN applied_version INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE device_configs ADD COLUMN pending_request_id TEXT",
                "ALTER TABLE device_configs ADD COLUMN sync_error TEXT",
                "UPDATE device_configs SET sync_state = 'PENDING' WHERE sync_state = 'APPLIED'"
        };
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
