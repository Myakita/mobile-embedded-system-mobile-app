package com.example.mobile_embedded_system.security;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.content.ContextWrapper;

import com.example.mobile_embedded_system.data.local.AppDatabase;
import com.example.mobile_embedded_system.data.local.DbPassphraseProvider;
import com.example.mobile_embedded_system.security.WipeManager.Step;
import com.example.mobile_embedded_system.security.WipeManager.WipeReport;

import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Реальная файловая логика {@link AndroidWipeTargets} на временных каталогах. Обращения к Android-классам,
 * которые нельзя создать на JVM (SharedPreferences, NotificationManager, SQLCipher, Keystore), заменены
 * точками подмены самого класса; сами файлы, порядок удаления и проверки «ничего не осталось» настоящие.
 */
public class AndroidWipeTargetsTest {

    private static final String DB = AppDatabase.DB_NAME;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private FakeContext ctx;
    private IdempotentBackend backend;
    private FakeKeyBackend.MemoryBlobStore blobs;
    private NetworkKeyStore keys;
    private File passphraseFile;
    private DbPassphraseProvider passphrase;
    private TestTargets targets;

    @Before
    public void setUp() throws IOException {
        ctx = new FakeContext(tmp.newFolder("app"));
        backend = new IdempotentBackend();
        blobs = new FakeKeyBackend.MemoryBlobStore();
        keys = new NetworkKeyStore(backend, blobs);
        passphraseFile = new File(ctx.noBackupDir, "db_passphrase.bin");
        passphrase = new DbPassphraseProvider(passphraseFile, backend);
        targets = new TestTargets(ctx, keys, passphrase);
    }

    // ---- stopTransports ----

    @Test
    public void stopTransports_callsEveryStopperEvenIfOneFails_andRethrowsTheFirstFailure() {
        List<String> calls = new ArrayList<>();
        IllegalStateException first = new IllegalStateException("mqtt завис");
        IOException second = new IOException("direct завис");
        List<AndroidWipeTargets.TransportStopper> stoppers = Arrays.asList(
                () -> calls.add("one"),
                () -> {
                    calls.add("two");
                    throw first;
                },
                () -> calls.add("three"),
                () -> {
                    calls.add("four");
                    throw second;
                });
        AndroidWipeTargets t = new TestTargets(ctx, keys, passphrase, stoppers);

        try {
            t.stopTransports();
            fail("ожидалась ошибка остановки");
        } catch (Exception e) {
            assertSame(first, e);
            assertEquals(Collections.singletonList(second), Arrays.asList(e.getSuppressed()));
        }
        assertEquals(Arrays.asList("one", "two", "three", "four"), calls);
    }

    @Test
    public void stopTransports_withoutStoppers_isNoOp() throws Exception {
        new AndroidWipeTargets(ctx, null, keys).stopTransports();
    }

    // ---- deleteDatabase ----

    @Test
    public void deleteDatabase_removesMainFileAndAllSidecars_butNotOtherDatabases() throws Exception {
        File dbDir = ctx.dbDir;
        write(new File(dbDir, DB), "main");
        write(new File(dbDir, DB + "-wal"), "wal");
        write(new File(dbDir, DB + "-shm"), "shm");
        write(new File(dbDir, DB + "-journal"), "journal");
        write(new File(dbDir, DB + "-mj1A2B"), "master journal");
        File other = new File(dbDir, "other_db");
        write(other, "not ours");

        targets.deleteDatabase();

        assertEquals("остался только чужой файл", Collections.singletonList(other.getName()), namesIn(dbDir));
    }

    @Test
    public void deleteDatabase_whenNothingExists_isNotAnError() throws Exception {
        targets.deleteDatabase();
        targets.deleteDatabase();
    }

    @Test
    public void deleteDatabase_sidecarsWithoutMainFile_areStillRemoved() throws Exception {
        write(new File(ctx.dbDir, DB + "-wal"), "wal");
        write(new File(ctx.dbDir, DB + "-shm"), "shm");

        targets.deleteDatabase();

        assertTrue(namesIn(ctx.dbDir).isEmpty());
    }

    // ---- deleteKeys ----

    @Test
    public void deleteKeys_removesPassphraseNetworkKeysAndWrapperKey() throws Exception {
        passphrase.getOrCreate();
        keys.importKey("net", 1, CryptoAlgorithm.AES_128_GCM, new byte[16]);
        assertTrue(passphraseFile.exists());
        assertTrue(keys.hasKey("net", 1));

        targets.deleteKeys();

        assertFalse("файл парольной фразы БД", passphraseFile.exists());
        assertFalse("ключ сети", keys.hasKey("net", 1));
        assertTrue("ключ-обёртка в Keystore", backend.destroyed);
    }

    @Test
    public void deleteKeys_makesWipeSecretsUnreadableBecauseTheyShareTheWrapperKey() throws Exception {
        WipeSecretStore secrets = new WipeSecretStore(backend, new FakeKeyBackend.MemoryBlobStore());
        secrets.put(WipeSecretStore.Slot.COMMANDER_KEY, new byte[32]);
        assertTrue(secrets.has(WipeSecretStore.Slot.COMMANDER_KEY));

        targets.deleteKeys();

        try {
            secrets.get(WipeSecretStore.Slot.COMMANDER_KEY);
            fail("после уничтожения ключа-обёртки секрет не должен читаться");
        } catch (CryptoException expected) {
            assertEquals(CryptoErrorCode.UNKNOWN_KEY, expected.getErrorCode());
        }
    }

    @Test
    public void deleteKeys_whenKeyStoreClearFails_passphraseIsStillDeleted_andErrorPropagates() throws Exception {
        passphrase.getOrCreate();
        NetworkKeyStore failing = new NetworkKeyStore(backend, blobs) {
            @Override
            public synchronized void clear() throws CryptoException {
                throw new CryptoException(CryptoErrorCode.UNKNOWN_KEY, "Keystore недоступен");
            }
        };
        AndroidWipeTargets t = new TestTargets(ctx, failing, passphrase);

        try {
            t.deleteKeys();
            fail("ошибка Keystore должна дойти до вызывающего");
        } catch (CryptoException e) {
            assertEquals(CryptoErrorCode.UNKNOWN_KEY, e.getErrorCode());
        }
        assertFalse("парольная фраза удалена несмотря на сбой Keystore", passphraseFile.exists());
    }

    // ---- clearPreferences ----

    @Test
    public void clearPreferences_resetsKnownAndEveryExistingFile_andLeavesDirectoryEmpty() throws Exception {
        write(new File(ctx.prefsDir, "unit_monitor_prefs.xml"), "<map/>");
        write(new File(ctx.prefsDir, "mes_network_key_blobs.xml"), "<map/>");
        write(new File(ctx.prefsDir, "mes_wipe_secrets.xml"), "<map/>");
        write(new File(ctx.prefsDir, "com.example_preferences.xml"), "<map/>");
        write(new File(ctx.prefsDir, "unit_monitor_prefs.xml.bak"), "<map/>");

        targets.clearPreferences();

        Set<String> expected = new HashSet<>(Arrays.asList(
                "unit_monitor_prefs", "mes_network_key_blobs", "mes_wipe_secrets", "com.example_preferences"));
        assertEquals(expected, new HashSet<>(targets.resetPrefs));
        assertTrue("каталог shared_prefs пуст, включая .bak", namesIn(ctx.prefsDir).isEmpty());
    }

    @Test
    public void clearPreferences_withoutPrefsDirectory_stillResetsTheKnownFiles() throws Exception {
        deleteTree(ctx.prefsDir);

        targets.clearPreferences();

        assertEquals(new HashSet<>(Arrays.asList("unit_monitor_prefs", "mes_network_key_blobs", "mes_wipe_secrets")),
                new HashSet<>(targets.resetPrefs));
    }

    @Test
    public void clearPreferences_fileThatResetDidNotRemove_isRemovedByTheSafetyNet() throws Exception {
        write(new File(ctx.prefsDir, "stubborn.xml"), "<map/>");
        targets.stubbornPrefs.add("stubborn");

        targets.clearPreferences();

        assertTrue(namesIn(ctx.prefsDir).isEmpty());
    }

    // ---- deleteExternalFiles ----

    @Test
    public void deleteExternalFiles_removesStandFilesAndTracksRecursively_keepsRootDir() throws Exception {
        write(new File(ctx.externalDir, "stand/broker.properties"), "user=x");
        write(new File(ctx.externalDir, "stand/ca.crt"), "cert");
        write(new File(ctx.externalDir, "tracks/2026/track.gpx"), "<gpx/>");
        write(new File(ctx.externalDir, "loose.txt"), "x");

        targets.deleteExternalFiles();

        assertTrue(ctx.externalDir.isDirectory());
        assertTrue(namesIn(ctx.externalDir).isEmpty());
    }

    @Test
    public void deleteExternalFiles_whenStorageUnavailable_isNotAnError() throws Exception {
        ctx.externalUnavailable = true;

        targets.deleteExternalFiles();
    }

    // ---- clearCaches ----

    @Test
    public void clearCaches_emptiesInternalCodeAndExternalCaches() throws Exception {
        write(new File(ctx.cacheDir, "tiles/1.png"), "x");
        write(new File(ctx.codeCacheDir, "a.dex"), "x");
        write(new File(ctx.externalCacheDir, "http/b"), "x");

        targets.clearCaches();

        assertTrue(namesIn(ctx.cacheDir).isEmpty());
        assertTrue(namesIn(ctx.codeCacheDir).isEmpty());
        assertTrue(namesIn(ctx.externalCacheDir).isEmpty());
    }

    // ---- deleteContents ----

    @Test
    public void deleteContents_doesNotFollowSymbolicLinks() throws Exception {
        File outside = tmp.newFolder("outside");
        File precious = new File(outside, "precious.txt");
        write(precious, "do not delete");
        File dir = tmp.newFolder("victim");
        try {
            Files.createSymbolicLink(new File(dir, "link").toPath(), outside.toPath());
        } catch (UnsupportedOperationException | IOException e) {
            Assume.assumeNoException("символьные ссылки недоступны", e);
        }

        AndroidWipeTargets.deleteContents(dir);

        assertTrue("по ссылке чужие данные не удаляются", precious.exists());
        assertTrue(namesIn(dir).isEmpty());
    }

    @Test
    public void deleteContents_missingDirectory_isNotAnError() throws Exception {
        AndroidWipeTargets.deleteContents(new File(tmp.getRoot(), "no-such-dir"));
    }

    // ---- WipeManager поверх реальных файлов ----

    @Test
    public void wipe_wholeFlow_leavesNothingBehind_andSecondRunIsStillOk() throws Exception {
        populateEverything();

        WipeReport first = new WipeManager(targets).wipe();

        assertTrue("первый запуск: " + first.failedSteps(), first.allOk());
        assertNothingLeft();

        WipeReport second = new WipeManager(targets).wipe();

        assertTrue("повторный запуск: " + second.failedSteps(), second.allOk());
        assertEquals("БД закрыта на каждом запуске", 2, targets.databaseClosed);
        assertEquals("уведомления сняты на каждом запуске", 2, targets.notificationsCancelled);
    }

    @Test
    public void wipe_keystoreFailure_isReportedButFilesAreStillWiped() throws Exception {
        populateEverything();
        NetworkKeyStore failing = new NetworkKeyStore(backend, blobs) {
            @Override
            public synchronized void clear() throws CryptoException {
                throw new CryptoException(CryptoErrorCode.UNKNOWN_KEY, "Keystore недоступен");
            }
        };
        TestTargets failingTargets = new TestTargets(ctx, failing, passphrase);

        WipeReport report = new WipeManager(failingTargets).wipe();

        assertEquals(Collections.singletonList(Step.DELETE_KEYS), report.failedSteps());
        assertTrue(namesIn(ctx.dbDir).isEmpty());
        assertTrue(namesIn(ctx.prefsDir).isEmpty());
        assertTrue(namesIn(ctx.externalDir).isEmpty());
        assertTrue(namesIn(ctx.cacheDir).isEmpty());
        assertFalse(passphraseFile.exists());
        assertEquals(1, failingTargets.notificationsCancelled);
    }

    private void populateEverything() throws Exception {
        write(new File(ctx.dbDir, DB), "main");
        write(new File(ctx.dbDir, DB + "-wal"), "wal");
        write(new File(ctx.dbDir, DB + "-shm"), "shm");
        write(new File(ctx.prefsDir, "unit_monitor_prefs.xml"), "<map/>");
        write(new File(ctx.prefsDir, "mes_network_key_blobs.xml"), "<map/>");
        write(new File(ctx.externalDir, "stand/broker.properties"), "user=x");
        write(new File(ctx.externalDir, "tracks/t.kml"), "<kml/>");
        write(new File(ctx.cacheDir, "tiles/1.png"), "x");
        write(new File(ctx.codeCacheDir, "a.dex"), "x");
        write(new File(ctx.externalCacheDir, "b"), "x");
        passphrase.getOrCreate();
        keys.importKey("net", 7, CryptoAlgorithm.AES_128_GCM, new byte[16]);
    }

    private void assertNothingLeft() {
        assertTrue("БД: " + namesIn(ctx.dbDir), namesIn(ctx.dbDir).isEmpty());
        assertTrue("prefs: " + namesIn(ctx.prefsDir), namesIn(ctx.prefsDir).isEmpty());
        assertTrue("внешние файлы: " + namesIn(ctx.externalDir), namesIn(ctx.externalDir).isEmpty());
        assertTrue("cache", namesIn(ctx.cacheDir).isEmpty());
        assertTrue("code_cache", namesIn(ctx.codeCacheDir).isEmpty());
        assertTrue("external cache", namesIn(ctx.externalCacheDir).isEmpty());
        assertFalse("парольная фраза", passphraseFile.exists());
        assertFalse("ключ сети", keys.hasKey("net", 7));
        assertTrue("ключ-обёртка", backend.destroyed);
    }

    // ---- помощники ----

    private static void write(File file, String content) throws IOException {
        File parent = file.getParentFile();
        if (parent != null) {
            Files.createDirectories(parent.toPath());
        }
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    private static List<String> namesIn(File dir) {
        String[] names = dir.list();
        if (names == null) {
            return new ArrayList<>();
        }
        List<String> list = new ArrayList<>(Arrays.asList(names));
        Collections.sort(list);
        return list;
    }

    private static void deleteTree(File file) throws IOException {
        if (!file.exists()) {
            return;
        }
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteTree(child);
            }
        }
        Files.delete(file.toPath());
    }

    /** Повторное уничтожение ключа-обёртки у реального backend безопасно; у базового фейка падает на null. */
    private static class IdempotentBackend extends FakeKeyBackend {
        @Override
        public void destroy() {
            if (!destroyed) {
                super.destroy();
            }
        }
    }

    /**
     * Подменяет только то, что нельзя создать на JVM. {@code deleteSharedPreferences} эмулируется удалением
     * файла настроек, как это делает Android; «упрямые» имена файл не удаляют.
     */
    private static class TestTargets extends AndroidWipeTargets {
        private final FakeContext fake;
        private final DbPassphraseProvider provider;
        final List<String> resetPrefs = new ArrayList<>();
        final Set<String> stubbornPrefs = new HashSet<>();
        int databaseClosed;
        int notificationsCancelled;

        TestTargets(FakeContext ctx, NetworkKeyStore keys, DbPassphraseProvider provider) {
            this(ctx, keys, provider, Collections.<TransportStopper>emptyList());
        }

        TestTargets(FakeContext ctx, NetworkKeyStore keys, DbPassphraseProvider provider,
                    List<TransportStopper> stoppers) {
            super(ctx, stoppers, keys);
            this.fake = ctx;
            this.provider = provider;
        }

        @Override
        void closeAppDatabase() {
            databaseClosed++;
        }

        @Override
        DbPassphraseProvider passphraseProvider() {
            return provider;
        }

        @Override
        void resetPreferences(String name) {
            resetPrefs.add(name);
            if (!stubbornPrefs.contains(name)) {
                new File(fake.prefsDir, name + ".xml").delete();
            }
        }

        @Override
        void cancelAllNotifications() {
            notificationsCancelled++;
        }
    }

    /** Контекст с каталогами во временной папке; всё, что не переопределено, в тестируемом коде не используется. */
    private static class FakeContext extends ContextWrapper {
        final File dbDir;
        final File prefsDir;
        final File noBackupDir;
        final File externalDir;
        final File cacheDir;
        final File codeCacheDir;
        final File externalCacheDir;
        final File dataDir;
        boolean externalUnavailable;

        FakeContext(File root) throws IOException {
            super(null);
            dataDir = new File(root, "data");
            dbDir = new File(dataDir, "databases");
            prefsDir = new File(dataDir, "shared_prefs");
            noBackupDir = new File(dataDir, "no_backup");
            externalDir = new File(root, "external/files");
            cacheDir = new File(dataDir, "cache");
            codeCacheDir = new File(dataDir, "code_cache");
            externalCacheDir = new File(root, "external/cache");
            for (File dir : Arrays.asList(dbDir, prefsDir, noBackupDir, externalDir, cacheDir, codeCacheDir,
                    externalCacheDir)) {
                Files.createDirectories(dir.toPath());
            }
        }

        @Override
        public Context getApplicationContext() {
            return this;
        }

        @Override
        public File getDataDir() {
            return dataDir;
        }

        @Override
        public File getDatabasePath(String name) {
            return new File(dbDir, name);
        }

        /** Как настоящий Context.deleteDatabase убирает основной файл, -wal и -shm; здесь намеренно только основной. */
        @Override
        public boolean deleteDatabase(String name) {
            return new File(dbDir, name).delete();
        }

        @Override
        public File[] getExternalFilesDirs(String type) {
            return externalUnavailable ? new File[]{null} : new File[]{externalDir, null};
        }

        @Override
        public File getCacheDir() {
            return cacheDir;
        }

        @Override
        public File getCodeCacheDir() {
            return codeCacheDir;
        }

        @Override
        public File[] getExternalCacheDirs() {
            return new File[]{externalCacheDir};
        }
    }
}
