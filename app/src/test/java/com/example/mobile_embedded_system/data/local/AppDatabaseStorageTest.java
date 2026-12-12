package com.example.mobile_embedded_system.data.local;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.security.FakeKeyBackend;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Подготовка диска перед открытием зашифрованной БД: старый открытый файл стирается (решение «до выпуска»:
 * не переносим, а стираем), зашифрованный файл с живой парольной фразой не трогается.
 */
public class AppDatabaseStorageTest {

    private static final byte[] PLAINTEXT_HEADER = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File dbFile;
    private File keyFile;
    private DbPassphraseProvider provider;
    private AtomicInteger deletions;
    private Runnable deleteDatabase;

    @Before
    public void setUp() throws Exception {
        dbFile = new File(tmp.newFolder("databases"), AppDatabase.DB_NAME);
        keyFile = new File(tmp.newFolder("no_backup"), DbPassphraseProvider.FILE_NAME);
        provider = new DbPassphraseProvider(keyFile, new FakeKeyBackend());
        deletions = new AtomicInteger();
        // как Context.deleteDatabase: удаляет файл БД
        deleteDatabase = () -> {
            deletions.incrementAndGet();
            dbFile.delete();
        };
    }

    private static byte[] withHeader(byte[] header) {
        byte[] file = new byte[4096];
        System.arraycopy(header, 0, file, 0, Math.min(header.length, 16));
        return file;
    }

    // ---- заголовок ----

    @Test
    public void plaintextHeaderIsRecognisedExactly() {
        assertTrue(AppDatabase.isPlaintextHeader(PLAINTEXT_HEADER));
        assertTrue("лишние байты после заголовка не мешают", AppDatabase.isPlaintextHeader(withHeader(PLAINTEXT_HEADER)));
    }

    @Test
    public void nearMissesAndEncryptedBytesAreNotPlaintext() {
        assertFalse(AppDatabase.isPlaintextHeader(null));
        assertFalse(AppDatabase.isPlaintextHeader(new byte[0]));
        assertFalse("короче 16 байт", AppDatabase.isPlaintextHeader(Arrays.copyOf(PLAINTEXT_HEADER, 15)));

        byte[] noTerminator = PLAINTEXT_HEADER.clone();
        noTerminator[15] = 'X';
        assertFalse("без нулевого байта", AppDatabase.isPlaintextHeader(noTerminator));

        byte[] lowerCase = "sqlite format 3\0".getBytes(StandardCharsets.US_ASCII);
        assertFalse(AppDatabase.isPlaintextHeader(lowerCase));

        byte[] ciphertext = new byte[32];
        new java.util.Random(7).nextBytes(ciphertext);
        assertFalse("зашифрованный файл SQLCipher начинается случайными байтами", AppDatabase.isPlaintextHeader(ciphertext));
    }

    @Test
    public void fileCheckReadsRealFileHeader() throws Exception {
        Files.write(dbFile.toPath(), withHeader(PLAINTEXT_HEADER));
        assertTrue(AppDatabase.isPlaintextDatabase(dbFile));

        Files.write(dbFile.toPath(), new byte[]{1, 2, 3});
        assertFalse("файл короче заголовка", AppDatabase.isPlaintextDatabase(dbFile));

        Files.write(dbFile.toPath(), new byte[0]);
        assertFalse("пустой файл", AppDatabase.isPlaintextDatabase(dbFile));

        assertFalse("несуществующий файл", AppDatabase.isPlaintextDatabase(new File(dbFile.getParentFile(), "none")));
    }

    // ---- подготовка диска ----

    @Test
    public void plaintextDatabaseIsDeletedBeforeEncryptedOneIsCreated() throws Exception {
        provider.getOrCreate(); // фраза уже есть, но файл БД открытый (например, остался от старой версии)
        Files.write(dbFile.toPath(), withHeader(PLAINTEXT_HEADER));

        byte[] passphrase = AppDatabase.prepareEncrypted(dbFile, provider, deleteDatabase);

        assertEquals(1, deletions.get());
        assertFalse("открытый файл удалён", dbFile.exists());
        assertEquals(DbPassphraseProvider.PASSPHRASE_BYTES, passphrase.length);
    }

    @Test
    public void firstRunWithLegacyPlaintextDatabaseWipesItAndCreatesPassphrase() throws Exception {
        Files.write(dbFile.toPath(), withHeader(PLAINTEXT_HEADER));
        assertFalse(provider.isProvisioned());

        AppDatabase.prepareEncrypted(dbFile, provider, deleteDatabase);

        assertFalse(dbFile.exists());
        assertTrue("фраза создана после стирания", provider.isProvisioned());
    }

    @Test
    public void encryptedDatabaseWithExistingPassphraseIsKept() throws Exception {
        byte[] existing = provider.getOrCreate();
        byte[] ciphertextLike = new byte[4096];
        new java.util.Random(11).nextBytes(ciphertextLike);
        ciphertextLike[0] = 0x00; // заведомо не заголовок открытой SQLite
        Files.write(dbFile.toPath(), ciphertextLike);

        byte[] passphrase = AppDatabase.prepareEncrypted(dbFile, provider, deleteDatabase);

        assertEquals("зашифрованную БД со своей фразой не стираем", 0, deletions.get());
        assertTrue(dbFile.exists());
        assertTrue("фраза та же, что была", Arrays.equals(existing, passphrase));
    }

    @Test
    public void databaseWithoutPassphraseIsWipedBecauseNothingCanOpenIt() throws Exception {
        byte[] ciphertextLike = new byte[4096];
        new java.util.Random(13).nextBytes(ciphertextLike);
        ciphertextLike[0] = 0x00;
        Files.write(dbFile.toPath(), ciphertextLike);
        assertFalse(provider.isProvisioned());

        AppDatabase.prepareEncrypted(dbFile, provider, deleteDatabase);

        assertEquals(1, deletions.get());
        assertFalse(dbFile.exists());
        assertTrue(provider.isProvisioned());
    }

    @Test
    public void freshInstallJustCreatesPassphraseAndDeletesNothing() throws Exception {
        byte[] passphrase = AppDatabase.prepareEncrypted(dbFile, provider, deleteDatabase);

        assertEquals(0, deletions.get());
        assertEquals(DbPassphraseProvider.PASSPHRASE_BYTES, passphrase.length);
        assertTrue(provider.isProvisioned());
    }

    @Test
    public void secondLaunchAfterWipeKeepsTheNewDatabase() throws Exception {
        Files.write(dbFile.toPath(), withHeader(PLAINTEXT_HEADER));
        byte[] first = AppDatabase.prepareEncrypted(dbFile, provider, deleteDatabase);
        // SQLCipher создал зашифрованный файл
        byte[] ciphertextLike = new byte[4096];
        new java.util.Random(17).nextBytes(ciphertextLike);
        ciphertextLike[0] = 0x00;
        Files.write(dbFile.toPath(), ciphertextLike);

        byte[] second = AppDatabase.prepareEncrypted(dbFile, provider, deleteDatabase);

        assertEquals("стирание произошло один раз, на первом запуске", 1, deletions.get());
        assertTrue(dbFile.exists());
        assertTrue(Arrays.equals(first, second));
    }
}
