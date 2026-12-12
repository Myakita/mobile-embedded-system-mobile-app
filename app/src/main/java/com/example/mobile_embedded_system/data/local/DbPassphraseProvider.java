package com.example.mobile_embedded_system.data.local;

import android.content.Context;

import com.example.mobile_embedded_system.security.CryptoErrorCode;
import com.example.mobile_embedded_system.security.CryptoException;
import com.example.mobile_embedded_system.security.KeyBackend;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Парольная фраза шифрования БД (SQLCipher): 32 случайных байта, созданных один раз. Хранятся только
 * обёрнутыми через {@link KeyBackend} (ключ-обёртка живёт в AndroidKeyStore) в файле каталога
 * {@code noBackupFilesDir}, поэтому ни в резервную копию, ни в открытом виде на диск не попадают.
 * <p>
 * Если файл есть, но развернуть его нечем (ключ-обёртка удалён, blob повреждён), создаётся
 * CryptoException, а НЕ новая фраза: тихая подмена оставила бы прежнюю БД нечитаемой и скрыла бы
 * причину. Что делать с такой БД (стирание), решает вызывающий.
 * <p>
 * Файловый ввод-вывод и обращение к Keystore: вызывать не с главного потока.
 */
public final class DbPassphraseProvider {

    public static final int PASSPHRASE_BYTES = 32;

    static final String FILE_NAME = "db_passphrase.bin";

    private final File file;
    private final KeyBackend backend;
    private final SecureRandom random;

    public DbPassphraseProvider(File file, KeyBackend backend) {
        this(file, backend, new SecureRandom());
    }

    DbPassphraseProvider(File file, KeyBackend backend, SecureRandom random) {
        this.file = file;
        this.backend = backend;
        this.random = random;
    }

    /** Production-вариант: файл в noBackupFilesDir, обёртка AndroidKeyStore. */
    public static DbPassphraseProvider forContext(Context context) {
        return new DbPassphraseProvider(new File(context.getNoBackupFilesDir(), FILE_NAME),
                new KeyBackend.AndroidKeyBackend());
    }

    /** true, если фраза уже создана и записана. */
    public boolean isProvisioned() {
        return file.isFile() && file.length() > 0;
    }

    /**
     * Возвращает фразу, при первом вызове создаёт и ДОСТОВЕРНО сохраняет её, и только потом отдаёт:
     * фраза, которой нет на диске, оставила бы только что созданную БД навсегда нечитаемой.
     * Массив принадлежит вызывающему (SQLCipher-фабрика держит его всё время жизни БД: не затирать).
     */
    public synchronized byte[] getOrCreate() throws CryptoException {
        if (isProvisioned()) {
            byte[] blob = readFile();
            byte[] passphrase = backend.unwrap(blob);
            if (passphrase == null || passphrase.length != PASSPHRASE_BYTES) {
                if (passphrase != null) {
                    Arrays.fill(passphrase, (byte) 0);
                }
                throw new CryptoException(CryptoErrorCode.DECRYPTION_FAILED,
                        "Файл парольной фразы БД повреждён: неверная длина");
            }
            return passphrase;
        }
        byte[] passphrase = new byte[PASSPHRASE_BYTES];
        random.nextBytes(passphrase);
        boolean saved = false;
        try {
            writeFileAtomically(backend.wrap(passphrase));
            saved = true;
            return passphrase;
        } finally {
            if (!saved) {
                Arrays.fill(passphrase, (byte) 0);
            }
        }
    }

    /** Удаляет файл фразы (стирание данных). Сам ключ-обёртку удаляет вызывающий через backend.destroy(). */
    public synchronized void delete() {
        File tmp = tmpFile();
        if (file.exists() && !file.delete()) {
            file.deleteOnExit();
        }
        if (tmp.exists()) {
            tmp.delete();
        }
    }

    private File tmpFile() {
        return new File(file.getParentFile(), file.getName() + ".tmp");
    }

    private byte[] readFile() throws CryptoException {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] data = new byte[(int) file.length()];
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n < 0) {
                    break;
                }
                off += n;
            }
            if (off != data.length) {
                throw new CryptoException(CryptoErrorCode.DECRYPTION_FAILED, "Файл парольной фразы БД прочитан не полностью");
            }
            return data;
        } catch (IOException e) {
            throw new CryptoException(CryptoErrorCode.DECRYPTION_FAILED, "Не удалось прочитать файл парольной фразы БД", e);
        }
    }

    private void writeFileAtomically(byte[] blob) throws CryptoException {
        File tmp = tmpFile();
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(blob);
                out.getFD().sync();
            }
            if (!tmp.renameTo(file)) {
                throw new IOException("rename не удался");
            }
        } catch (IOException e) {
            tmp.delete();
            throw new CryptoException(CryptoErrorCode.UNSUPPORTED_CRYPTO, "Не удалось сохранить парольную фразу БД", e);
        }
    }
}
