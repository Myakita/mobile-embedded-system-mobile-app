package com.example.mobile_embedded_system.security;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Before;
import org.junit.Test;

/**
 * Секреты стирания лежат только обёрнутыми; ячейки независимы; уничтожение ключа-обёртки делает их нечитаемыми.
 */
public class WipeSecretStoreTest {

    private FakeKeyBackend backend;
    private FakeKeyBackend.MemoryBlobStore blobs;
    private WipeSecretStore store;

    @Before
    public void setUp() {
        backend = new FakeKeyBackend();
        blobs = new FakeKeyBackend.MemoryBlobStore();
        store = new WipeSecretStore(backend, blobs);
    }

    @Test
    public void emptySlotReadsAsNull() throws Exception {
        assertNull(store.get(WipeSecretStore.Slot.COMMANDER_KEY));
        assertFalse(store.has(WipeSecretStore.Slot.COMMANDER_KEY));
    }

    @Test
    public void slotsAreIndependentAndRoundTrip() throws Exception {
        store.put(WipeSecretStore.Slot.COMMANDER_KEY, new byte[]{1, 2, 3});
        store.put(WipeSecretStore.Slot.FIGHTER_TOKEN, new byte[]{9, 9});

        assertArrayEquals(new byte[]{1, 2, 3}, store.get(WipeSecretStore.Slot.COMMANDER_KEY));
        assertArrayEquals(new byte[]{9, 9}, store.get(WipeSecretStore.Slot.FIGHTER_TOKEN));
        assertNull(store.get(WipeSecretStore.Slot.PENDING_ROSTER));

        store.remove(WipeSecretStore.Slot.FIGHTER_TOKEN);
        assertNull(store.get(WipeSecretStore.Slot.FIGHTER_TOKEN));
        assertTrue(store.has(WipeSecretStore.Slot.COMMANDER_KEY));
    }

    @Test
    public void onlyTheWrappedBlobIsStored() throws Exception {
        byte[] secret = new byte[32];
        java.util.Arrays.fill(secret, (byte) 0x5A);

        store.put(WipeSecretStore.Slot.COMMANDER_KEY, secret);

        assertEquals(1, blobs.size());
        assertEquals(1, backend.wrapCalls);
        assertFalse(java.util.Arrays.equals(secret, blobs.get("mes.wipe", 1L)));
    }

    @Test
    public void failedWriteIsReportedAndKeepsThePreviousValue() throws Exception {
        store.put(WipeSecretStore.Slot.FIGHTER_TOKEN, new byte[]{1});
        blobs.failPuts = true;

        try {
            store.put(WipeSecretStore.Slot.FIGHTER_TOKEN, new byte[]{2});
            fail("сбой записи должен дойти до вызывающего");
        } catch (CryptoException expected) {
            assertEquals(CryptoErrorCode.UNSUPPORTED_CRYPTO, expected.getErrorCode());
        }
        blobs.failPuts = false;
        assertArrayEquals(new byte[]{1}, store.get(WipeSecretStore.Slot.FIGHTER_TOKEN));
    }

    @Test
    public void destroyedWrapperKeyMakesSecretsUnreadable() throws Exception {
        store.put(WipeSecretStore.Slot.COMMANDER_KEY, new byte[]{1});
        backend.destroy();

        try {
            store.get(WipeSecretStore.Slot.COMMANDER_KEY);
            fail("ключ-обёртка уничтожен: секрет читаться не должен");
        } catch (CryptoException expected) {
            assertEquals(CryptoErrorCode.UNKNOWN_KEY, expected.getErrorCode());
        }
    }

    @Test
    public void clearRemovesEverything() throws Exception {
        store.put(WipeSecretStore.Slot.COMMANDER_KEY, new byte[]{1});
        store.put(WipeSecretStore.Slot.PENDING_ROSTER, new byte[]{2});

        store.clear();

        assertEquals(0, blobs.size());
        assertNull(store.get(WipeSecretStore.Slot.PENDING_ROSTER));
    }
}
