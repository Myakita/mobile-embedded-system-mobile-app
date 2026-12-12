package com.example.mobile_embedded_system.data.local;

import android.content.Context;

import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

@Database(
        entities = {
                TelemetryEntity.class,
                DeviceConfigEntity.class,
                NetworkEntity.class,
                SubjectEntity.class,
                DeviceEntity.class,
                CommandEntity.class
        },
        version = AppDatabase.VERSION,
        exportSchema = false
)
public abstract class AppDatabase extends RoomDatabase {

    public static final int VERSION = 8;

    /** Первая версия, с которой есть цепочка миграций; более старые БД пересоздаются. */
    static final int FIRST_MIGRATED_VERSION = 6;

    static final Migration NETWORK_SUBJECT_IDS = new Migration(6, 7) {
        @Override public void migrate(SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE subjects_new (id TEXT NOT NULL, network_id TEXT NOT NULL, "
                    + "user_id INTEGER, name TEXT, parent_id TEXT, node_type TEXT, hierarchy_path TEXT, "
                    + "PRIMARY KEY(network_id,id))");
            db.execSQL("INSERT INTO subjects_new SELECT id,COALESCE(network_id,''),user_id,name,"
                    + "parent_id,node_type,hierarchy_path FROM subjects");
            db.execSQL("DROP TABLE subjects");
            db.execSQL("ALTER TABLE subjects_new RENAME TO subjects");
            db.execSQL("CREATE UNIQUE INDEX index_subjects_network_id_user_id ON subjects(network_id,user_id)");
        }
    };

    /** telemetry_records: ключ (network_id, device_serial, sequence) вместо (device_serial, sequence). */
    static final Migration TELEMETRY_NETWORK_KEY = new Migration(7, 8) {
        @Override public void migrate(SupportSQLiteDatabase db) {
            for (String sql : TelemetryMigrations.migrate7to8()) {
                db.execSQL(sql);
            }
        }
    };

    /**
     * Все миграции по порядку. Новая версия схемы без записи здесь приводит к исключению при
     * открытии БД (тихого стирания данных нет); цепочку без разрывов проверяет юнит-тест.
     */
    static final Migration[] MIGRATIONS = {NETWORK_SUBJECT_IDS, TELEMETRY_NETWORK_KEY};

    private static volatile AppDatabase INSTANCE;

    public abstract TelemetryDao telemetryDao();
    public abstract DeviceConfigDao deviceConfigDao();
    public abstract NetworkDao networkDao();
    public abstract SubjectDao subjectDao();
    public abstract DeviceDao deviceDao();
    public abstract CommandDao commandDao();

    public static AppDatabase getInstance(Context context) {
        if (INSTANCE == null) {
            synchronized (AppDatabase.class) {
                if (INSTANCE == null) {
                    INSTANCE = Room.databaseBuilder(
                            context.getApplicationContext(),
                            AppDatabase.class,
                            "unit_monitor_db"
                    ).addMigrations(MIGRATIONS)
                    // Только допотопные версии 1-5, для которых миграций никогда не было. Для 6 и новее
                    // пропущенная миграция должна падать громко, а не стирать данные.
                    .fallbackToDestructiveMigrationFrom(1, 2, 3, 4, 5)
                    .build();
                }
            }
        }
        return INSTANCE;
    }
}
