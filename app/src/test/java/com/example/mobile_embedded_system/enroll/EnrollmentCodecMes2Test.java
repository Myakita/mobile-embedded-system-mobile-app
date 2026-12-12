package com.example.mobile_embedded_system.enroll;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.enroll.EnrollmentCodec.DecodeResult;
import com.example.mobile_embedded_system.enroll.EnrollmentCodec.DecodeResult.Error;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * Код подключения MES2: токен стирания и состав подчинённых внутри того же шифрованного содержимого; MES1
 * читается как прежде. Битые, обрезанные и раздутые списки отвергаются.
 */
public class EnrollmentCodecMes2Test {

    private static final long NOW = Mes2TestKit.NOW_SEC;
    private static final String SECRET = "ABCD-2345-WXYZ";
    private static final String SECRET_CANON = "ABCD2345WXYZ";
    private static final SecureRandom RANDOM = new SecureRandom();

    private static EnrollmentPayload.Builder commander() {
        return Mes2TestKit.payload(Role.COMMANDER, 42L, "430572065", "7F10");
    }

    private static EnrollmentPayload.Builder fighter() {
        return Mes2TestKit.payload(Role.FIGHTER, 1002L, "99881100", "7F10/21A0");
    }

    private static List<RosterEntry> sampleRoster() {
        return Arrays.asList(
                new RosterEntry(200L, 1_000_001L, "21A0", Role.COMMANDER),
                new RosterEntry(201L, 4_294_967_295L, "21A0/3B00", Role.FIGHTER),
                new RosterEntry(202L, 0L, "", Role.FIGHTER));
    }

    private static byte[] rawOf(String code) {
        return Base64.getUrlDecoder().decode(code.substring(5));
    }

    private static String codeOf(String prefix, byte[] raw) {
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    private static void assertError(Error expected, String code) {
        DecodeResult result = EnrollmentCodec.decode(code, SECRET, NOW);
        assertEquals(expected, result.getError());
        assertNull(result.getPayload());
    }

    /** Запечатывает произвольное содержимое как MES2, чтобы получить кривой, но подлинный (тег сходится) код. */
    private static String sealV2(byte[] plain) {
        return EnrollmentCodec.seal(EnrollmentCodec.VERSION_2, plain, SECRET_CANON, RANDOM);
    }

    /** Содержимое MES2 без токена и состава: обрезается до nonce включительно плюс то, что допишет тест. */
    private static byte[] v2Head(EnrollmentPayload p) {
        byte[] full = EnrollmentCodec.serialize(p);
        int tail = 8 + 2; // токен + число записей пустого состава
        return Arrays.copyOf(full, full.length - tail);
    }

    // ---- круг ----

    @Test
    public void mes2RoundTripKeepsTokenAndRosterAndUsesItsOwnPrefix() {
        EnrollmentPayload original = commander().wipeToken(0x8123456789ABCDEFL).roster(sampleRoster()).build();

        String code = EnrollmentCodec.encode(original, SECRET, RANDOM);
        DecodeResult result = EnrollmentCodec.decode(code, SECRET, NOW);

        assertTrue(code.startsWith("MES2."));
        assertEquals(Error.NONE, result.getError());
        assertEquals(original, result.getPayload());
        assertEquals(EnrollmentCodec.VERSION_2, result.getPayload().getVersion());
        assertEquals(0x8123456789ABCDEFL, result.getPayload().getWipeToken());
        assertEquals(sampleRoster(), result.getPayload().getRoster());
    }

    @Test
    public void mes2FighterWithTokenAndNoRoster() {
        EnrollmentPayload original = fighter().wipeToken(-1L).build();

        DecodeResult result = EnrollmentCodec.decode(EnrollmentCodec.encode(original, SECRET, RANDOM), SECRET, NOW);

        assertEquals(Error.NONE, result.getError());
        assertEquals(-1L, result.getPayload().getWipeToken());
        assertTrue(result.getPayload().getRoster().isEmpty());
    }

    @Test
    public void mes2WithoutOptionalFieldsDecodesWithZeroTokenAndEmptyRoster() {
        DecodeResult result = EnrollmentCodec.decode(EnrollmentCodec.encode(fighter().build(), SECRET, RANDOM), SECRET, NOW);

        assertEquals(Error.NONE, result.getError());
        assertEquals(0L, result.getPayload().getWipeToken());
        assertTrue(result.getPayload().getRoster().isEmpty());
    }

    // ---- MES1 не ломается ----

    @Test
    public void mes1StillRoundTripsWithItsPrefixAndHasNoExtraFields() {
        EnrollmentPayload v1 = fighter().version(EnrollmentCodec.VERSION).build();

        String code = EnrollmentCodec.encode(v1, SECRET, RANDOM);
        DecodeResult result = EnrollmentCodec.decode(code, SECRET, NOW);

        assertTrue(code.startsWith("MES1."));
        assertEquals(1, rawOf(code)[0]);
        assertEquals(Error.NONE, result.getError());
        assertEquals(EnrollmentCodec.VERSION, result.getPayload().getVersion());
        assertEquals(0L, result.getPayload().getWipeToken());
        assertTrue(result.getPayload().getRoster().isEmpty());
    }

    @Test
    public void mes1CannotCarryTokenOrRoster() {
        assertThrows(EnrollmentCodec.EncodeException.class, () -> EnrollmentCodec.encode(
                fighter().version(EnrollmentCodec.VERSION).wipeToken(5L).build(), SECRET, RANDOM));
        assertThrows(EnrollmentCodec.EncodeException.class, () -> EnrollmentCodec.encode(
                commander().version(EnrollmentCodec.VERSION).roster(sampleRoster()).build(), SECRET, RANDOM));
    }

    @Test
    public void mes1ContentWithTrailingMes2FieldsIsMalformed() {
        // подлинный MES1, в содержимом которого лежат лишние байты (поля MES2): MES1 их не принимает
        byte[] plain = EnrollmentCodec.serialize(fighter().build());
        String code = EnrollmentCodec.seal(EnrollmentCodec.VERSION, plain, SECRET_CANON, RANDOM);

        assertError(Error.MALFORMED, code);
    }

    @Test
    public void versionByteMustMatchThePrefix() {
        String v1 = EnrollmentCodec.encode(fighter().version(1).build(), SECRET, RANDOM);
        String v2 = EnrollmentCodec.encode(fighter().build(), SECRET, RANDOM);

        assertError(Error.MALFORMED, codeOf("MES2.", rawOf(v1)));
        assertError(Error.MALFORMED, codeOf("MES1.", rawOf(v2)));
        byte[] unknown = rawOf(v2);
        unknown[0] = 3;
        assertError(Error.UNSUPPORTED_VERSION, codeOf("MES2.", unknown));
    }

    // ---- неверный секрет, подмена, срок ----

    @Test
    public void wrongSecretAndTamperingAreRejected() {
        String code = EnrollmentCodec.encode(commander().wipeToken(9L).roster(sampleRoster()).build(), SECRET, RANDOM);

        assertEquals(Error.BAD_PIN_OR_TAMPERED, EnrollmentCodec.decode(code, "ABCD-2345-WXYA", NOW).getError());
        byte[] raw = rawOf(code);
        raw[raw.length - 20] ^= 0x01; // внутри шифртекста, где лежит состав
        assertError(Error.BAD_PIN_OR_TAMPERED, codeOf("MES2.", raw));
    }

    @Test
    public void mes2ExpiresLikeMes1() {
        String code = EnrollmentCodec.encode(fighter().notAfterEpochSec(NOW).build(), SECRET, RANDOM);

        assertEquals(Error.EXPIRED, EnrollmentCodec.decode(code, SECRET, NOW).getError());
        assertEquals(Error.NONE, EnrollmentCodec.decode(code, SECRET, NOW - 1).getError());
    }

    // ---- лишнее, битое, обрезанное ----

    @Test
    public void trailingGarbageAfterTheRosterIsMalformed() {
        byte[] plain = EnrollmentCodec.serialize(commander().roster(sampleRoster()).build());
        byte[] withTail = Arrays.copyOf(plain, plain.length + 1);

        assertError(Error.MALFORMED, sealV2(withTail));
    }

    @Test
    public void rosterTruncatedInsideAnEntryIsMalformed() {
        byte[] plain = EnrollmentCodec.serialize(commander().roster(sampleRoster()).build());

        assertError(Error.MALFORMED, sealV2(Arrays.copyOf(plain, plain.length - 3)));
    }

    @Test
    public void rosterCountLargerThanTheDataIsMalformedAndCountOverTheLimitIsBadField() throws Exception {
        EnrollmentPayload p = commander().build();
        byte[] head = v2Head(p);

        assertError(Error.MALFORMED, sealV2(withRosterCount(head, 3, new byte[0])));
        assertError(Error.BAD_FIELD, sealV2(withRosterCount(head, RosterEntry.MAX_ENTRIES + 1, new byte[0])));
        assertError(Error.BAD_FIELD, sealV2(withRosterCount(head, 0xFFFF, new byte[0])));
    }

    @Test
    public void missingTokenFieldOfMes2IsMalformed() {
        EnrollmentPayload p = commander().build();
        byte[] head = v2Head(p); // без токена и числа записей

        assertError(Error.MALFORMED, sealV2(head));
    }

    @Test
    public void unknownRoleInRosterIsBadRole() {
        byte[] plain = EnrollmentCodec.serialize(commander().roster(sampleRoster()).build());
        plain[plain.length - 1] = 9; // роль последней записи

        assertError(Error.BAD_ROLE, sealV2(plain));
    }

    @Test
    public void tooManyEntriesAreRejectedOnDecode() {
        List<RosterEntry> tooMany = new ArrayList<>();
        for (int i = 0; i < RosterEntry.MAX_ENTRIES + 1; i++) {
            tooMany.add(new RosterEntry(1000L + i, 5000L + i, "n" + i, Role.FIGHTER));
        }

        String code = EnrollmentCodec.encode(commander().roster(tooMany).build(), SECRET, RANDOM);

        assertError(Error.BAD_FIELD, code);
    }

    @Test
    public void exactlyTheLimitOfEntriesIsAccepted() {
        List<RosterEntry> max = new ArrayList<>();
        for (int i = 0; i < RosterEntry.MAX_ENTRIES; i++) {
            max.add(new RosterEntry(1000L + i, 5000L + i, "n" + i, Role.FIGHTER));
        }

        DecodeResult result = EnrollmentCodec.decode(
                EnrollmentCodec.encode(commander().roster(max).build(), SECRET, RANDOM), SECRET, NOW);

        assertEquals(Error.NONE, result.getError());
        assertEquals(max, result.getPayload().getRoster());
    }

    @Test
    public void badRosterEntriesAreBadField() {
        List<List<RosterEntry>> bad = Arrays.asList(
                Arrays.asList(new RosterEntry(0L, 1L, "a", Role.FIGHTER)),
                Arrays.asList(new RosterEntry(-3L, 1L, "a", Role.FIGHTER)),
                Arrays.asList(new RosterEntry(5L, 1L, "../x", Role.FIGHTER)),
                Arrays.asList(new RosterEntry(5L, 1L, "/abs", Role.FIGHTER)),
                Arrays.asList(new RosterEntry(5L, 1L, "a//b", Role.FIGHTER)),
                Arrays.asList(new RosterEntry(5L, 1L, "a b", Role.FIGHTER)),
                Arrays.asList(new RosterEntry(5L, 1L, "a/#", Role.FIGHTER)),
                Arrays.asList(new RosterEntry(5L, 1L, "a/b/c/d/e/f/g/h/i", Role.FIGHTER)),
                Arrays.asList(new RosterEntry(5L, 1L, "a", Role.FIGHTER), new RosterEntry(5L, 2L, "b", Role.FIGHTER)),
                Arrays.asList(new RosterEntry(5L, 1L, "a", Role.FIGHTER), new RosterEntry(6L, 1L, "b", Role.FIGHTER)));

        for (int i = 0; i < bad.size(); i++) {
            String code = EnrollmentCodec.encode(commander().roster(bad.get(i)).build(), SECRET, RANDOM);
            assertError(Error.BAD_FIELD, code);
        }
    }

    @Test
    public void serialOutOfUint32InRosterCannotBeEncoded() {
        List<RosterEntry> roster = Arrays.asList(new RosterEntry(5L, 4_294_967_296L, "a", Role.FIGHTER));

        assertThrows(EnrollmentCodec.EncodeException.class,
                () -> EnrollmentCodec.encode(commander().roster(roster).build(), SECRET, RANDOM));
    }

    @Test
    public void fighterCodeWithARosterIsBadField() {
        String code = EnrollmentCodec.encode(fighter().roster(sampleRoster()).build(), SECRET, RANDOM);

        assertError(Error.BAD_FIELD, code);
    }

    @Test
    public void oversizedRosterDoesNotFitTheCode() {
        String longPath = "a123456789012345678901234567890b/a123456789012345678901234567890b/"
                + "a123456789012345678901234567890b/a123456789012345678901234567890b";
        List<RosterEntry> roster = new ArrayList<>();
        for (int i = 0; i < RosterEntry.MAX_ENTRIES; i++) {
            roster.add(new RosterEntry(1000L + i, 5000L + i, longPath, Role.FIGHTER));
        }

        assertThrows(EnrollmentCodec.EncodeException.class,
                () -> EnrollmentCodec.encode(commander().roster(roster).build(), SECRET, RANDOM));
    }

    @Test
    public void rosterBytesRoundTripAndGarbageGivesEmptyRoster() {
        byte[] bytes = RosterCodec.toBytes(sampleRoster());

        assertEquals(sampleRoster(), RosterCodec.fromBytes(bytes));
        assertTrue(RosterCodec.fromBytes(Arrays.copyOf(bytes, bytes.length - 1)).isEmpty());
        assertTrue(RosterCodec.fromBytes(Arrays.copyOf(bytes, bytes.length + 1)).isEmpty());
        assertArrayEquals(new byte[]{0, 0}, RosterCodec.toBytes(new ArrayList<RosterEntry>()));
    }

    /** Заголовок MES2 + токен 0 + произвольное число записей и их байты. */
    private static byte[] withRosterCount(byte[] head, int count, byte[] entries) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.write(head);
            out.writeLong(0L);
            out.writeShort(count);
            out.write(entries);
        }
        return bytes.toByteArray();
    }
}
