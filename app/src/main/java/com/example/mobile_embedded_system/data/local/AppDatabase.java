package com.example.mobile_embedded_system.data.local;

import android.content.Context;

import androidx.annotation.Nullable;
import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;
import androidx.sqlite.db.SupportSQLiteOpenHelper;

import com.example.mobile_embedded_system.security.CryptoException;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

@Database(
        entities = {
                TelemetryEntity.class,
                DeviceConfigEntity.class,
                NetworkEntity.class,
                SubjectEntity.class,
                DeviceEntity.class,
                CommandEntity.class,
                EnrollmentEntity.class,
                SeqEntity.class
        },
        version = AppDatabase.VERSION,
        exportSchema = false
)
public abstract class AppDatabase extends RoomDatabase {

    public static final int VERSION = 11;

    public static final String DB_NAME = "unit_monitor_db";

    /** Первая версия, с которой есть цепочка миграций; более старые БД пересоздаются. */
    static final int FIRST_MIGRATED_VERSION = 6;

    /** Первые 16 байт файла незашифрованной SQLite: "SQLite format 3" и нулевой байт. */
    private static final byte[] PLAINTEXT_HEADER = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);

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

    /** enrollment, seq_state; статус и направление приказов. */
    static final Migration ENROLLMENT_AND_SEQUENCES = new Migration(8, 9) {
        @Override public void migrate(SupportSQLiteDatabase db) {
            for (String sql : TelemetryMigrations.migrate8to9()) {
                db.execSQL(sql);
            }
        }
    };

    /** commands.fail_reason: причина провала приказа для журнала командира. */
    static final Migration COMMAND_FAIL_REASON = new Migration(9, 10) {
        @Override public void migrate(SupportSQLiteDatabase db) {
            for (String sql : TelemetryMigrations.migrate9to10()) {
                db.execSQL(sql);
            }
        }
    };

    /** device_configs: версия, подтверждённая версия, id ожидаемого запроса и причина ошибки (контракт K-4). */
    static final Migration DEVICE_CONFIG_VERSIONS = new Migration(10, 11) {
        @Override public void migrate(SupportSQLiteDatabase db) {
            for (String sql : TelemetryMigrations.migrate10to11()) {
                db.execSQL(sql);
            }
        }
    };

    /**
     * Все миграции по порядку. Новая версия схемы без записи здесь приводит к исключению при
     * открытии БД (тихого стирания данных нет); цепочку без разрывов проверяет юнит-тест.
     */
    static final Migration[] MIGRATIONS = {NETWORK_SUBJECT_IDS, TELEMETRY_NETWORK_KEY, ENROLLMENT_AND_SEQUENCES,
            COMMAND_FAIL_REASON, DEVICE_CONFIG_VERSIONS};

    private static volatile AppDatabase INSTANCE;

    public abstract TelemetryDao telemetryDao();
    public abstract DeviceConfigDao deviceConfigDao();
    public abstract NetworkDao networkDao();
    public abstract SubjectDao subjectDao();
    public abstract DeviceDao deviceDao();
    public abstract CommandDao commandDao();
    public abstract EnrollmentDao enrollmentDao();
    public abstract SeqDao seqDao();

    /**
     * Общая БД приложения, зашифрованная SQLCipher. Первый вызов может обращаться к Keystore и к файловой
     * системе (создание парольной фразы, стирание старого открытого файла БД): не вызывать на главном потоке,
     * если экземпляр ещё не создан. Если фразу создать или развернуть нельзя, БД не открывается
     * (исключение), на открытый вариант откатов нет.
     */
    public static AppDatabase getInstance(Context context) {
        if (INSTANCE == null) {
            synchronized (AppDatabase.class) {
                if (INSTANCE == null) {
                    Context app = context.getApplicationContext();
                    INSTANCE = build(app, DB_NAME, encryptedFactory(app));
                }
            }
        }
        return INSTANCE;
    }

    /**
     * Строит БД с цепочкой миграций, но без шифрования и без общего экземпляра: для тестов и
     * вспомогательных конструкций. {@code name == null} даёт БД в памяти; {@code factory == null} даёт
     * штатную (не шифрующую) реализацию Room.
     */
    public static AppDatabase build(Context context, @Nullable String name,
                                    @Nullable SupportSQLiteOpenHelper.Factory factory) {
        RoomDatabase.Builder<AppDatabase> builder = name == null
                ? Room.inMemoryDatabaseBuilder(context, AppDatabase.class)
                : Room.databaseBuilder(context, AppDatabase.class, name);
        if (factory != null) {
            builder.openHelperFactory(factory);
        }
        return builder.addMigrations(MIGRATIONS)
                // Только допотопные версии 1-5, для которых миграций никогда не было. Для 6 и новее
                // пропущенная миграция должна падать громко, а не стирать данные.
                .fallbackToDestructiveMigrationFrom(1, 2, 3, 4, 5)
                .build();
    }

    /** Закрывает общий экземпляр и забывает его (стирание данных: после этого можно удалять файл БД). */
    public static void closeInstance() {
        synchronized (AppDatabase.class) {
            if (INSTANCE != null) {
                INSTANCE.close();
                INSTANCE = null;
            }
        }
    }

    /**
     * Готовит фабрику SQLCipher: приводит диск в порядок (см. {@link #prepareEncrypted}) и загружает
     * нативную библиотеку. На JVM-тестах не вызывается: нативный код там не загрузится.
     */
    private static SupportSQLiteOpenHelper.Factory encryptedFactory(Context app) {
        File dbFile = app.getDatabasePath(DB_NAME);
        byte[] passphrase;
        try {
            passphrase = prepareEncrypted(dbFile, DbPassphraseProvider.forContext(app),
                    () -> app.deleteDatabase(DB_NAME));
        } catch (CryptoException e) {
            throw new IllegalStateException("Не удалось получить парольную фразу БД", e);
        }
        return SqlCipher.factory(passphrase);
    }

    /**
     * Что нужно сделать с диском до открытия зашифрованной БД; возвращает парольную фразу.
     * Решение «до выпуска»: старую открытую БД не переносим, а стираем. Стираются: (1) файл, начинающийся
     * с заголовка открытой SQLite; (2) любой файл БД, для которого парольной фразы ещё нет (его всё равно
     * нечем открыть). Удаление идёт ДО создания фразы: сбой между шагами не оставит БД, у которой
     * фраза уже есть, а прочитать её нельзя.
     */
    static byte[] prepareEncrypted(File dbFile, DbPassphraseProvider provider, Runnable deleteDatabase)
            throws CryptoException {
        boolean hadPassphrase = provider.isProvisioned();
        if (dbFile.exists() && (!hadPassphrase || isPlaintextDatabase(dbFile))) {
            deleteDatabase.run();
        }
        return provider.getOrCreate();
    }

    /** true, если первые 16 байт совпадают с заголовком открытой SQLite ("SQLite format 3" + 0x00). */
    static boolean isPlaintextHeader(byte[] firstBytes) {
        return firstBytes != null
                && firstBytes.length >= PLAINTEXT_HEADER.length
                && Arrays.equals(Arrays.copyOf(firstBytes, PLAINTEXT_HEADER.length), PLAINTEXT_HEADER);
    }

    /** Файл существует и начинается с заголовка открытой SQLite; нечитаемый или короткий файл — false. */
    static boolean isPlaintextDatabase(File file) {
        byte[] head = new byte[PLAINTEXT_HEADER.length];
        try (FileInputStream in = new FileInputStream(file)) {
            int off = 0;
            while (off < head.length) {
                int n = in.read(head, off, head.length - off);
                if (n < 0) {
                    return false;
                }
                off += n;
            }
        } catch (IOException e) {
            return false;
        }
        return isPlaintextHeader(head);
    }

    /** Отдельный класс, чтобы проверка AppDatabase на JVM не трогала классы SQLCipher. */
    private static final class SqlCipher {
        static SupportSQLiteOpenHelper.Factory factory(byte[] passphrase) {
            System.loadLibrary("sqlcipher");
            return new net.zetetic.database.sqlcipher.SupportOpenHelperFactory(passphrase);
        }
    }
}
