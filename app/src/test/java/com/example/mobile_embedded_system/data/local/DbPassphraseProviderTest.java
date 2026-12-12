package com.example.mobile_embedded_system.data.local;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.security.CryptoErrorCode;
import com.example.mobile_embedded_system.security.CryptoException;
import com.example.mobile_embedded_system.security.FakeKeyBackend;
import com.example.mobile_embedded_system.security.KeyBackend;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;

/**
 * Парольная фраза БД: создаётся один раз, на диске лежит только обёрнутой, переживает «рестарт»,
 * а испорченный файл или потерянный ключ-обёртка дают ошибку, а не тихую новую фразу.
 */
public class DbPassphraseProviderTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File file;
    private FakeKeyBackend backend;

    @Before
    public void setUp() throws Exception {
        file = new File(tmp.newFolder("no_backup"), DbPassphraseProvider.FILE_NAME);
        backend = new FakeKeyBackend();
    }

    @Test
    public void firstCallCreates32BytesAndPersistsThem() throws Exception {
        DbPassphraseProvider provider = new DbPassphraseProvider(file, backend);
        assertFalse(provider.isProvisioned());

        byte[] passphrase = provider.getOrCreate();

        assertEquals(DbPassphraseProvider.PASSPHRASE_BYTES, passphrase.length);
        assertTrue(provider.isProvisioned());
        assertTrue(file.isFile());
    }

    @Test
    public void fileContainsOnlyWrappedPassphraseNotThePlainBytes() throws Exception {
        byte[] passphrase = new DbPassphraseProvider(file, backend).getOrCreate();

        byte[] onDisk = Files.readAllBytes(file.toPath());

        assertTrue("blob = IV + шифротекст + тег, длиннее самой фразы", onDisk.length > passphrase.length);
        assertFalse("открытая фраза не должна лежать в файле", contains(onDisk, passphrase));
        assertArrayEquals("blob разворачивается backend'ом в ту же фразу", passphrase, backend.unwrap(onDisk));
    }

    @Test
    public void secondProviderOverTheSameFileReturnsTheSamePassphrase() throws Exception {
        byte[] first = new DbPassphraseProvider(file, backend).getOrCreate();

        byte[] afterRestart = new DbPassphraseProvider(file, backend).getOrCreate();

        assertArrayEquals(first, afterRestart);
        assertEquals("повторно ничего не оборачивалось", 1, backend.wrapCalls);
    }

    @Test
    public void differentInstallationsGetDifferentPassphrases() throws Exception {
        byte[] a = new DbPassphraseProvider(file, backend).getOrCreate();
        File other = new File(tmp.newFolder("other_no_backup"), DbPassphraseProvider.FILE_NAME);
        byte[] b = new DbPassphraseProvider(other, new FakeKeyBackend()).getOrCreate();

        assertFalse(Arrays.equals(a, b));
    }

    @Test
    public void corruptedBlobFailsLoudlyAndDoesNotCreateNewPassphrase() throws Exception {
        new DbPassphraseProvider(file, backend).getOrCreate();
        byte[] blob = Files.readAllBytes(file.toPath());
        blob[blob.length - 1] ^= 0x01;
        Files.write(file.toPath(), blob);

        DbPassphraseProvider provider = new DbPassphraseProvider(file, backend);
        CryptoException e = assertThrows(CryptoException.class, provider::getOrCreate);

        assertEquals(CryptoErrorCode.AUTHENTICATION_FAILED, e.getErrorCode());
        assertArrayEquals("файл не перезаписан молча", blob, Files.readAllBytes(file.toPath()));
        assertEquals(1, backend.wrapCalls);
    }

    @Test
    public void lostWrapperKeyFailsLoudly() throws Exception {
        DbPassphraseProvider provider = new DbPassphraseProvider(file, backend);
        provider.getOrCreate();
        backend.destroy();

        CryptoException e = assertThrows(CryptoException.class, provider::getOrCreate);

        assertEquals(CryptoErrorCode.UNKNOWN_KEY, e.getErrorCode());
    }

    @Test
    public void wrongLengthPassphraseInsideValidBlobIsRejected() throws Exception {
        Files.write(file.toPath(), backend.wrap(new byte[16]));

        DbPassphraseProvider provider = new DbPassphraseProvider(file, backend);
        CryptoException e = assertThrows(CryptoException.class, provider::getOrCreate);

        assertEquals(CryptoErrorCode.DECRYPTION_FAILED, e.getErrorCode());
    }

    @Test
    public void passphraseIsNotReturnedWhenItCouldNotBeSaved() throws Exception {
        File dir = tmp.newFolder("missing_parent");
        File blocked = new File(new File(dir, "no_such_dir"), DbPassphraseProvider.FILE_NAME);
        DbPassphraseProvider provider = new DbPassphraseProvider(blocked, backend);

        CryptoException e = assertThrows(CryptoException.class, provider::getOrCreate);

        assertEquals(CryptoErrorCode.UNSUPPORTED_CRYPTO, e.getErrorCode());
        assertFalse("ничего не записано", provider.isProvisioned());
    }

    @Test
    public void backendFailureLeavesNoFileBehind() throws Exception {
        KeyBackend failing = new KeyBackend() {
            @Override public byte[] wrap(byte[] raw) throws CryptoException {
                throw new CryptoException(CryptoErrorCode.UNSUPPORTED_CRYPTO, "keystore недоступен");
            }
            @Override public byte[] unwrap(byte[] blob) {
                return null;
            }
            @Override public void destroy() {
            }
        };
        DbPassphraseProvider provider = new DbPassphraseProvider(file, failing);

        assertThrows(CryptoException.class, provider::getOrCreate);

        assertFalse(provider.isProvisioned());
        assertFalse(file.exists());
    }

    @Test
    public void deleteRemovesFileSoNextCallMakesAFreshPassphrase() throws Exception {
        DbPassphraseProvider provider = new DbPassphraseProvider(file, backend);
        byte[] first = provider.getOrCreate();

        provider.delete();
        assertFalse(provider.isProvisioned());
        byte[] second = provider.getOrCreate();

        assertNotEquals(Arrays.toString(first), Arrays.toString(second));
    }

    private static boolean contains(byte[] haystack, byte[] needle) {
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            if (Arrays.equals(Arrays.copyOfRange(haystack, i, i + needle.length), needle)) {
                return true;
            }
        }
        return false;
    }
}
