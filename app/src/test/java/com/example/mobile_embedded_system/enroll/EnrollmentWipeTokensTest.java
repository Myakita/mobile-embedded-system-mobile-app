package com.example.mobile_embedded_system.enroll;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.security.FakeKeyBackend;
import com.example.mobile_embedded_system.security.WipeSecretStore;

import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Токены удалённого стирания: общий вектор протокола, хранение у бойца, ключ командира.
 */
public class EnrollmentWipeTokensTest {

    private FakeKeyBackend backend;
    private FakeKeyBackend.MemoryBlobStore blobs;
    private WipeSecretStore store;
    private EnrollmentWipeTokens tokens;

    @Before
    public void setUp() {
        backend = new FakeKeyBackend();
        blobs = new FakeKeyBackend.MemoryBlobStore();
        store = new WipeSecretStore(backend, blobs);
        tokens = new EnrollmentWipeTokens(store);
    }

    private static String vectorText() throws Exception {
        String dir = System.getProperty("protocolVectors");
        assertNotNull("Не задано системное свойство protocolVectors", dir);
        return new String(Files.readAllBytes(new File(dir, "wipe/wipe-token-v1.json").toPath()), StandardCharsets.UTF_8);
    }

    private static String quoted(String text, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*\"([^\"]*)\"").matcher(text);
        assertTrue("нет поля " + key, m.find());
        return m.group(1);
    }

    private static String number(String text, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*(\\d+)").matcher(text);
        assertTrue("нет поля " + key, m.find());
        return m.group(1);
    }

    private static byte[] unhex(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }

    // ---- вектор протокола ----

    @Test
    public void computeMatchesTheSharedProtocolVector() throws Exception {
        String text = vectorText();
        byte[] key = unhex(quoted(text, "commanderWipeKeyHex"));
        long serial = Long.parseLong(number(text, "serial"));
        long expected = Long.parseUnsignedLong(number(text, "token"));

        long token = EnrollmentWipeTokens.compute(key, serial);

        assertEquals(Long.toUnsignedString(expected), Long.toUnsignedString(token));
        // и побайтно: tokenHex - это те же 8 байт в порядке HMAC, как uint64 LE
        byte[] hmacHead = unhex(quoted(text, "tokenHex"));
        long fromHex = 0;
        for (int i = 7; i >= 0; i--) {
            fromHex = (fromHex << 8) | (hmacHead[i] & 0xFF);
        }
        assertEquals(fromHex, token);
    }

    @Test
    public void tokenForUsesTheStoredCommanderKeyAndMatchesTheVector() throws Exception {
        String text = vectorText();
        store.put(WipeSecretStore.Slot.COMMANDER_KEY, unhex(quoted(text, "commanderWipeKeyHex")));

        long token = tokens.tokenFor(Long.parseLong(number(text, "serial")));

        assertEquals(number(text, "token"), Long.toUnsignedString(token));
    }

    // ---- сторона командира ----

    @Test
    public void commanderKeyIsCreatedOnceWith32RandomBytesAndTokensAreStable() throws Exception {
        assertFalse(store.has(WipeSecretStore.Slot.COMMANDER_KEY));

        long first = tokens.tokenFor(555L);

        assertTrue(store.has(WipeSecretStore.Slot.COMMANDER_KEY));
        assertEquals(32, store.get(WipeSecretStore.Slot.COMMANDER_KEY).length);
        assertNotEquals(0L, first);
        assertEquals("тот же серийный номер даёт тот же токен", first, tokens.tokenFor(555L));
        assertNotEquals("другой серийный номер даёт другой токен", first, tokens.tokenFor(556L));
        // ключ пережил «перезапуск»: новый объект над тем же хранилищем даёт тот же токен
        assertEquals(first, new EnrollmentWipeTokens(store).tokenFor(555L));
    }

    @Test
    public void twoCommandersGiveDifferentTokensForTheSameSerial() {
        EnrollmentWipeTokens other = new EnrollmentWipeTokens(
                new WipeSecretStore(new FakeKeyBackend(), new FakeKeyBackend.MemoryBlobStore()));

        assertNotEquals(tokens.tokenFor(555L), other.tokenFor(555L));
    }

    @Test
    public void commanderKeyIsNotStoredInTheClear() throws Exception {
        tokens.tokenFor(1L);
        byte[] raw = store.get(WipeSecretStore.Slot.COMMANDER_KEY);
        byte[] blob = blobs.get("mes.wipe", 1L);

        assertNotNull(blob);
        assertEquals("в blob нет открытого ключа", -1, indexOf(blob, raw));
    }

    @Test
    public void tokenForGivesZeroWhenTheWrapperKeyIsGone() {
        tokens.tokenFor(1L);
        backend.destroy();

        assertEquals(0L, tokens.tokenFor(1L));
    }

    // ---- сторона бойца ----

    @Test
    public void verifyWithoutTokenIsFalse() {
        assertFalse(tokens.verify(0L));
        assertFalse(tokens.verify(12345L));
    }

    @Test
    public void verifyAcceptsOnlyTheSavedToken() throws Exception {
        long token = 0xFEDCBA9876543210L;
        tokens.saveFighterToken(token);

        assertTrue(tokens.verify(token));
        assertFalse(tokens.verify(token + 1));
        assertFalse(tokens.verify(token ^ 0x8000000000000000L));
        assertFalse("ноль не является токеном", tokens.verify(0L));
    }

    @Test
    public void savingZeroOrClearingRemovesTheToken() throws Exception {
        tokens.saveFighterToken(77L);
        tokens.saveFighterToken(0L);
        assertFalse(tokens.verify(77L));

        tokens.saveFighterToken(88L);
        tokens.clearFighterToken();
        assertFalse(tokens.verify(88L));
    }

    @Test
    public void verifyIsFalseWhenStorageIsCorruptOrWrapperKeyIsGone() throws Exception {
        tokens.saveFighterToken(99L);
        backend.destroy();

        assertFalse(tokens.verify(99L));
    }

    @Test
    public void commanderTokenForAFighterVerifiesOnTheFightersSide() throws Exception {
        long serial = 99881100L;
        long issued = tokens.tokenFor(serial);
        EnrollmentWipeTokens fighterSide = new EnrollmentWipeTokens(
                new WipeSecretStore(new FakeKeyBackend(), new FakeKeyBackend.MemoryBlobStore()));
        fighterSide.saveFighterToken(issued);

        assertTrue(fighterSide.verify(tokens.tokenFor(serial)));
        assertFalse("токен другого бойца не подходит", fighterSide.verify(tokens.tokenFor(serial + 1)));
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
