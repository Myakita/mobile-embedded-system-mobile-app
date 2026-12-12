package com.example.mobile_embedded_system.security;

import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;

import com.example.mobile_embedded_system.data.local.AppDatabase;
import com.example.mobile_embedded_system.data.local.DbPassphraseProvider;
import com.example.mobile_embedded_system.ui.ThemeManager;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Реализация {@link WipeTargets} поверх Android-API и уже существующих компонентов приложения
 * ({@link AppDatabase}, {@link DbPassphraseProvider}, {@link NetworkKeyStore}).
 * <p>
 * Каждый шаг выполняет всё, что может, даже если часть действий упала, и в конце бросает первую ошибку
 * (остальные идут в suppressed): иначе одна неудавшаяся операция оставила бы на диске то, что можно было стереть.
 * Шаги идемпотентны: отсутствие файла не считается ошибкой, а считается ошибкой файл, который остался после удаления.
 * <p>
 * Не из главного потока: шаги работают с диском и Keystore.
 */
public class AndroidWipeTargets implements WipeTargets {

    /** Остановка одного транспорта (MQTT, прямой канал). Бросать можно: остальные остановщики всё равно будут вызваны. */
    public interface TransportStopper {
        void stop() throws Exception;
    }

    /** Имя файла из {@code PrefsKeyBlobStore}: там константа private, имя продублировано сознательно. */
    static final String KEY_BLOBS_PREFS_NAME = "mes_network_key_blobs";
    /** Токен стирания, commanderWipeKey и отложенный состав ({@link WipeSecretStore}): под тем же ключом-обёрткой. */
    static final String WIPE_SECRETS_PREFS_NAME = WipeSecretStore.PREFS_NAME;
    static final String THEME_PREFS_NAME = ThemeManager.PREFS_NAME;

    private static final String PREFS_DIR_NAME = "shared_prefs";
    private static final String PREFS_FILE_SUFFIX = ".xml";

    private final Context context;
    private final List<TransportStopper> transportStoppers;
    private final NetworkKeyStore keyStore;

    public AndroidWipeTargets(Context context, List<TransportStopper> transportStoppers, NetworkKeyStore keyStore) {
        if (context == null) {
            throw new IllegalArgumentException("context не указан");
        }
        if (keyStore == null) {
            throw new IllegalArgumentException("keyStore не указан");
        }
        Context app = context.getApplicationContext();
        this.context = app != null ? app : context;
        this.transportStoppers = transportStoppers == null
                ? Collections.<TransportStopper>emptyList() : new ArrayList<>(transportStoppers);
        this.keyStore = keyStore;
    }

    @Override
    public void stopTransports() throws Exception {
        List<Exception> failures = new ArrayList<>();
        for (TransportStopper stopper : transportStoppers) {
            try {
                stopper.stop();
            } catch (Exception e) {
                failures.add(e);
            }
        }
        throwFirst(failures);
    }

    @Override
    public void closeDatabase() throws Exception {
        closeAppDatabase();
    }

    @Override
    public void deleteDatabase() throws Exception {
        File dbFile = context.getDatabasePath(AppDatabase.DB_NAME);
        // Результат намеренно не используется: false значит и «ошибка», и «файла нет». Решает проверка ниже.
        context.deleteDatabase(AppDatabase.DB_NAME);
        // deleteDatabase убирает -wal/-shm/-journal, но не обязан убирать -mj*: добиваем и проверяем сами.
        for (File leftover : databaseFiles(dbFile)) {
            leftover.delete();
        }
        List<File> remaining = databaseFiles(dbFile);
        if (!remaining.isEmpty()) {
            throw new IOException("После удаления БД остались файлы: " + remaining);
        }
    }

    @Override
    public void deleteKeys() throws Exception {
        List<Exception> failures = new ArrayList<>();
        try {
            passphraseProvider().delete();
        } catch (Exception e) {
            failures.add(e);
        }
        try {
            // Чистит blob'ы сетей и уничтожает ключ-обёртку в Keystore: уцелевшие копии больше не расшифровать,
            // в том числе blob'ы WipeSecretStore (токен стирания, commanderWipeKey): ключ-обёртка у них общий.
            keyStore.clear();
        } catch (Exception e) {
            failures.add(e);
        }
        throwFirst(failures);
    }

    @Override
    public void clearPreferences() throws Exception {
        List<Exception> failures = new ArrayList<>();
        File prefsDir = sharedPrefsDir();

        Set<String> names = new LinkedHashSet<>();
        names.add(THEME_PREFS_NAME);
        names.add(KEY_BLOBS_PREFS_NAME);
        names.add(WIPE_SECRETS_PREFS_NAME);
        File[] existing = prefsDir.listFiles();
        if (existing != null) {
            for (File file : existing) {
                String fileName = file.getName();
                if (fileName.endsWith(PREFS_FILE_SUFFIX)) {
                    names.add(fileName.substring(0, fileName.length() - PREFS_FILE_SUFFIX.length()));
                }
            }
        }
        for (String name : names) {
            try {
                resetPreferences(name);
            } catch (Exception e) {
                failures.add(e);
            }
        }

        // Страховка: .bak и всё, что не убрал deleteSharedPreferences.
        File[] leftovers = prefsDir.listFiles();
        if (leftovers != null) {
            for (File leftover : leftovers) {
                leftover.delete();
            }
        }
        File[] stillThere = prefsDir.listFiles();
        if (stillThere != null && stillThere.length > 0) {
            failures.add(new IOException("После очистки в " + prefsDir + " остались файлы: " + stillThere.length));
        }
        throwFirst(failures);
    }

    @Override
    public void deleteExternalFiles() throws Exception {
        List<Exception> failures = new ArrayList<>();
        // Весь внешний каталог приложения: stand/ (broker.properties, CA, provision.properties) и tracks/ (GPX/KML).
        File[] dirs = context.getExternalFilesDirs(null);
        if (dirs != null) {
            for (File dir : dirs) {
                collectDeleteContents(dir, failures);
            }
        }
        throwFirst(failures);
    }

    @Override
    public void clearCaches() throws Exception {
        List<Exception> failures = new ArrayList<>();
        collectDeleteContents(context.getCacheDir(), failures);
        collectDeleteContents(context.getCodeCacheDir(), failures);
        File[] externalCaches = context.getExternalCacheDirs();
        if (externalCaches != null) {
            for (File dir : externalCaches) {
                collectDeleteContents(dir, failures);
            }
        }
        throwFirst(failures);
    }

    @Override
    public void cancelNotifications() throws Exception {
        cancelAllNotifications();
    }

    // Точки подмены: на JVM нельзя загрузить SQLCipher/Keystore и создать NotificationManager.

    void closeAppDatabase() {
        AppDatabase.closeInstance();
    }

    DbPassphraseProvider passphraseProvider() {
        return DbPassphraseProvider.forContext(context);
    }

    /** Обнуляет и удаляет один файл SharedPreferences (очистка нужна, чтобы выкинуть и кеш в памяти процесса). */
    void resetPreferences(String name) throws IOException {
        SharedPreferences prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE);
        boolean cleared = prefs.edit().clear().commit();
        boolean deleted = context.deleteSharedPreferences(name);
        if (!cleared || !deleted) {
            // false от deleteSharedPreferences значит и «файла не было»: ошибка, только если файл остался на диске.
            File file = new File(sharedPrefsDir(), name + PREFS_FILE_SUFFIX);
            if (file.exists()) {
                throw new IOException("Не удалось стереть настройки " + name);
            }
        }
    }

    File sharedPrefsDir() {
        return new File(context.getDataDir(), PREFS_DIR_NAME);
    }

    void cancelAllNotifications() {
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.cancelAll();
        }
    }

    // Файловые помощники.

    /** Сам файл БД и его побочные файлы (-wal, -shm, -journal, -mj*), существующие на диске. Другие БД не трогает. */
    static List<File> databaseFiles(File dbFile) {
        List<File> found = new ArrayList<>();
        File dir = dbFile.getParentFile();
        File[] siblings = dir == null ? null : dir.listFiles();
        if (siblings == null) {
            return found;
        }
        String base = dbFile.getName();
        for (File sibling : siblings) {
            String name = sibling.getName();
            if (name.equals(base) || name.startsWith(base + "-")) {
                found.add(sibling);
            }
        }
        return found;
    }

    private static void collectDeleteContents(File dir, List<Exception> failures) {
        if (dir == null) {
            return;
        }
        try {
            deleteContents(dir);
        } catch (IOException e) {
            failures.add(e);
        }
    }

    /**
     * Удаляет всё внутри каталога, сам каталог оставляет. Символьные ссылки удаляются как ссылки, по ним
     * не ходим: иначе ссылка в кеше стёрла бы чужие данные. Нет каталога — не ошибка; если что-то
     * не удалилось, бросает IOException после попытки удалить остальное.
     */
    static void deleteContents(File dir) throws IOException {
        if (!dir.exists()) {
            return;
        }
        File[] children = dir.listFiles();
        if (children == null) {
            if (dir.isDirectory()) {
                throw new IOException("Не удалось прочитать каталог " + dir);
            }
            return;
        }
        List<File> failed = new ArrayList<>();
        for (File child : children) {
            deleteRecursively(child, failed);
        }
        if (!failed.isEmpty()) {
            throw new IOException("Не удалось удалить: " + failed);
        }
    }

    private static void deleteRecursively(File file, List<File> failed) {
        if (!Files.isSymbolicLink(file.toPath()) && file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child, failed);
                }
            }
        }
        if (!file.delete() && file.exists()) {
            failed.add(file);
        }
    }

    private static void throwFirst(List<? extends Exception> failures) throws Exception {
        if (failures.isEmpty()) {
            return;
        }
        Exception first = failures.get(0);
        for (int i = 1; i < failures.size(); i++) {
            first.addSuppressed(failures.get(i));
        }
        throw first;
    }
}
