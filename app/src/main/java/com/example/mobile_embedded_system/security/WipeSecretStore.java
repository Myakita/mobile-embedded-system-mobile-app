package com.example.mobile_embedded_system.security;

/**
 * Хранилище небольших секретов удалённого стирания и подключения, обёрнутых тем же ключом Keystore, что и ключи сетей
 * ({@link KeyBackend}): {@code commanderWipeKey} командира, токен стирания бойца и ещё не применённый состав из кода
 * MES2. В открытом виде ничего не лежит, на диске только blob.
 *
 * <p>Лежит в отдельном файле настроек ({@link #PREFS_NAME}) под одним ключом-обёрткой с ключами сетей, поэтому
 * локальное «Стереть всё» убирает его без отдельного шага: {@code NetworkKeyStore.clear()} уничтожает ключ-обёртку
 * (оставшиеся blob больше не расшифровать), а {@code AndroidWipeTargets.clearPreferences} удаляет сам файл.
 * Метод {@link #clear()} нужен для точечного сброса и тестов.
 */
public class WipeSecretStore {

    /** Имя файла SharedPreferences; продублировано в {@code AndroidWipeTargets} нарочно, как у ключей сетей. */
    public static final String PREFS_NAME = "mes_wipe_secrets";

    /** Занятые ячейки. Числа менять нельзя: это адреса записей на диске. */
    public enum Slot {
        /** 32 случайных байта командира: источник токенов стирания его бойцов. */
        COMMANDER_KEY(1L),
        /** Токен стирания, выданный этому устройству в коде MES2: 8 байт, uint64 LE. */
        FIGHTER_TOKEN(2L),
        /** Состав из кода MES2, который ещё не внесён в иерархию. */
        PENDING_ROSTER(3L);

        private final long id;

        Slot(long id) {
            this.id = id;
        }
    }

    private static final String NAMESPACE = "mes.wipe";

    private final KeyBackend backend;
    private final KeyBlobStore blobs;

    public WipeSecretStore(KeyBackend backend, KeyBlobStore blobs) {
        this.backend = backend;
        this.blobs = blobs;
    }

    /**
     * @return значение или null, если ячейка пуста
     * @throws CryptoException blob повреждён или ключ-обёртка недоступен; вызывающий решает, что это значит
     */
    public synchronized byte[] get(Slot slot) throws CryptoException {
        byte[] blob = blobs.get(NAMESPACE, slot.id);
        return blob == null ? null : backend.unwrap(blob);
    }

    /**
     * Заменяет значение ячейки. Массив принадлежит вызывающему и не меняется: затирать его - его забота.
     *
     * @throws CryptoException обернуть или записать не удалось: прежнее значение остаётся
     */
    public synchronized void put(Slot slot, byte[] value) throws CryptoException {
        if (!blobs.put(NAMESPACE, slot.id, backend.wrap(value))) {
            throw new CryptoException(CryptoErrorCode.UNSUPPORTED_CRYPTO, "Не удалось сохранить секрет " + slot);
        }
    }

    public synchronized void remove(Slot slot) {
        blobs.remove(NAMESPACE, slot.id);
    }

    public synchronized boolean has(Slot slot) {
        return blobs.get(NAMESPACE, slot.id) != null;
    }

    /** Стирает все ячейки. Ключ-обёртку не трогает: им владеет {@link NetworkKeyStore#clear()}. */
    public synchronized void clear() {
        blobs.clear();
    }
}
