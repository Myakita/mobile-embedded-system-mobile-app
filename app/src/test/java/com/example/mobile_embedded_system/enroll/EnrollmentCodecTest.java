package com.example.mobile_embedded_system.enroll;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.enroll.EnrollmentCodec.DecodeResult;
import com.example.mobile_embedded_system.enroll.EnrollmentCodec.DecodeResult.Error;
import com.example.mobile_embedded_system.security.CryptoAlgorithm;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;

/**
 * Код подключения: круг с секретом, отказы на неверный секрет и секрет не того вида (в том числе
 * цифровой PIN), подмену, срок, роль, версию, размер. PBKDF2 на 120000 итераций намеренно дорогой,
 * поэтому тесты не плодят лишних разборов.
 */
public class EnrollmentCodecTest {

    private static final long NOW = 1_800_000_000L;
    /** Секрет в том виде, в каком его показывают человеку. */
    private static final String SECRET = "ABCD-2345-WXYZ";
    /** Тот же секрет в каноническом виде, который идёт в PBKDF2. */
    private static final String SECRET_CANON = "ABCD2345WXYZ";
    private static final String OTHER_SECRET = "ABCD-2345-WXYA";
    private static final SecureRandom RANDOM = new SecureRandom();

    private static byte[] filled(int length, int seed) {
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) (seed + i);
        }
        return bytes;
    }

    private static byte[] pem(int length) {
        byte[] bytes = new byte[length];
        Arrays.fill(bytes, (byte) 'A');
        return bytes;
    }

    private static EnrollmentPayload.Builder base() {
        return EnrollmentPayload.builder()
                .networkId("net-alpha")
                .role(Role.FIGHTER)
                .userId(42L)
                .serial("430572065")
                .rootTopic("mesh-a")
                .hierarchyPath("7F10/21A0")
                .keyId(7L)
                .keyAlgorithm(CryptoAlgorithm.AES_256_GCM)
                .key(filled(32, 1))
                .brokerHost("broker.example.org")
                .brokerPort(8883)
                .caPem(pem(1024))
                .notAfterEpochSec(NOW + 600)
                .nonce(filled(16, 100));
    }

    private static byte[] rawOf(String code) {
        return Base64.getUrlDecoder().decode(code.substring(EnrollmentCodec.PREFIX.length()));
    }

    private static String codeOf(byte[] raw) {
        return EnrollmentCodec.PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    private static void assertDecodeError(Error expected, String code, String secret) {
        DecodeResult result = EnrollmentCodec.decode(code, secret, NOW);
        assertEquals(expected, result.getError());
        assertNull(result.getPayload());
    }

    // ---- секрет: генерация и нормализация ----

    @Test
    public void generatedSecretsAreWellFormedUniqueAndUseWholeAlphabet() {
        Set<String> seen = new HashSet<>();
        Set<Character> symbols = new HashSet<>();

        for (int i = 0; i < 300; i++) {
            String secret = EnrollmentCodec.generateSecret(RANDOM);
            assertTrue("формат: " + secret, secret.matches("[A-Z2-7]{4}-[A-Z2-7]{4}-[A-Z2-7]{4}"));
            assertTrue(EnrollmentCodec.isSecretValid(secret));
            seen.add(secret);
            for (char c : secret.toCharArray()) {
                if (c != '-') {
                    symbols.add(c);
                }
            }
        }

        // 60 бит: совпадение среди 300 значений невозможно на практике
        assertEquals("секреты повторяются", 300, seen.size());
        // 3600 символов равномерно по 32 знакам: пропуск любого знака означает смещение генератора
        assertEquals("в секретах встретились не все 32 знака Base32", 32, symbols.size());
    }

    @Test
    public void generatedSecretWorksEndToEnd() {
        String secret = EnrollmentCodec.generateSecret(RANDOM);
        EnrollmentPayload original = base().build();

        DecodeResult result = EnrollmentCodec.decode(EnrollmentCodec.encode(original, secret, RANDOM), secret, NOW);

        assertEquals(Error.NONE, result.getError());
        assertEquals(original, result.getPayload());
    }

    @Test
    public void normalizeSecretStripsSeparatorsAndUpperCasesAscii() {
        assertEquals(SECRET_CANON, EnrollmentCodec.normalizeSecret(SECRET));
        assertEquals(SECRET_CANON, EnrollmentCodec.normalizeSecret("abcd-2345-wxyz"));
        assertEquals(SECRET_CANON, EnrollmentCodec.normalizeSecret("abcd2345wxyz"));
        assertEquals(SECRET_CANON, EnrollmentCodec.normalizeSecret("  abcd 2345 wxyz\n"));
        assertEquals(SECRET_CANON, EnrollmentCodec.normalizeSecret(SECRET_CANON));
    }

    @Test
    public void normalizeSecretRejectsAnythingThatIsNotTwelveBase32Chars() {
        String[] bad = {
                null, "", "   ",
                "123456", "12345678",                // PIN
                "123456789012",                      // 12 знаков, но 0, 1, 8, 9 не Base32
                "ABCD-2345-WXY",                     // 11
                "ABCD-2345-WXYZA",                   // 13
                "ABCD-2345-WXY0",                    // 0 не Base32
                "ABCD-2345-WXY1",                    // 1 не Base32
                "ABCD-2345-WXY8",                    // 8 не Base32
                "ABCD-2345-WXY=",                    // паддинг не часть секрета
                "ABCD_2345_WXYZ",                    // чужой разделитель
                "ſBCD-2345-WXYZ",               // «ſ» Unicode поднимает до «S», здесь так нельзя
                "ABCD-2345-WXYZ-ABCD-2345-WXYZ-ABCD-2345-WXYZ-ABCD-2345-WXYZ-ABCD-2345-WXYZ", // длинный мусор
        };

        for (String input : bad) {
            assertNull("секрет '" + input + "'", EnrollmentCodec.normalizeSecret(input));
            assertFalse(EnrollmentCodec.isSecretValid(input));
        }
    }

    // ---- круг и свойства кода ----

    @Test
    public void roundTripKeepsEveryFieldForBothRoles() {
        for (Role role : Role.values()) {
            EnrollmentPayload original = base().role(role).build();
            String code = EnrollmentCodec.encode(original, SECRET, RANDOM);

            DecodeResult result = EnrollmentCodec.decode(code, SECRET, NOW);

            assertEquals(Error.NONE, result.getError());
            assertTrue(result.isOk());
            assertEquals(original, result.getPayload());
        }
    }

    @Test
    public void roundTripKeepsNonAsciiTextAndEmptyHierarchyPath() {
        EnrollmentPayload original = base().networkId("сеть-1").hierarchyPath("").build();

        DecodeResult result = EnrollmentCodec.decode(EnrollmentCodec.encode(original, SECRET, RANDOM), SECRET, NOW);

        assertEquals(Error.NONE, result.getError());
        assertEquals("сеть-1", result.getPayload().getNetworkId());
        assertEquals("", result.getPayload().getHierarchyPath());
    }

    @Test
    public void codeCarriesPrefixAndDoesNotRevealPlaintext() {
        String code = EnrollmentCodec.encode(base().build(), SECRET, RANDOM);

        assertTrue(code.startsWith("MES1."));
        assertTrue(code.matches("MES1\\.[A-Za-z0-9_-]+"));
        String raw = new String(rawOf(code), StandardCharsets.ISO_8859_1);
        assertFalse("сетевой id не должен лежать открытым текстом", raw.contains("net-alpha"));
    }

    @Test
    public void sameContentGivesDifferentCodesBecauseOfRandomSaltAndIv() {
        EnrollmentPayload payload = base().build();

        assertNotEquals(EnrollmentCodec.encode(payload, SECRET, RANDOM), EnrollmentCodec.encode(payload, SECRET, RANDOM));
    }

    @Test
    public void codeWithSurroundingWhitespaceIsAccepted() {
        String code = EnrollmentCodec.encode(base().build(), SECRET, RANDOM);

        assertEquals(Error.NONE, EnrollmentCodec.decode("  " + code + "\n", SECRET, NOW).getError());
    }

    // ---- секрет при разборе и сборке ----

    @Test
    public void secretTypedInAnyCommonFormIsAccepted() {
        String code = EnrollmentCodec.encode(base().build(), SECRET, RANDOM);

        for (String typed : new String[]{"abcd-2345-wxyz", "ABCD2345WXYZ", "abcd2345wxyz", " Abcd 2345 wXyz \n"}) {
            DecodeResult result = EnrollmentCodec.decode(code, typed, NOW);
            assertEquals("ввод '" + typed + "'", Error.NONE, result.getError());
        }
    }

    @Test
    public void encodeNormalizesSecretSoAnySpellingOpensTheSameCode() {
        EnrollmentPayload payload = base().build();

        String code = EnrollmentCodec.encode(payload, "abcd2345wxyz", RANDOM);

        assertEquals(payload, EnrollmentCodec.decode(code, SECRET, NOW).getPayload());
    }

    @Test
    public void wrongSecretIsRejected() {
        String code = EnrollmentCodec.encode(base().build(), SECRET, RANDOM);

        // валидный по виду, но другой; второй отличается одним последним символом
        assertDecodeError(Error.BAD_PIN_OR_TAMPERED, code, EnrollmentCodec.generateSecret(RANDOM));
        assertDecodeError(Error.BAD_PIN_OR_TAMPERED, code, OTHER_SECRET);
    }

    @Test
    public void pinLikeSecretIsRejectedAtDecodeWithoutTryingToDecrypt() {
        String code = EnrollmentCodec.encode(base().build(), SECRET, RANDOM);

        assertDecodeError(Error.BAD_FIELD, code, "123456");
        assertDecodeError(Error.BAD_FIELD, code, "12345678");
        assertDecodeError(Error.BAD_FIELD, code, "123456789012");
    }

    @Test
    public void secretOfWrongShapeIsBadFieldAtDecode() {
        String code = EnrollmentCodec.encode(base().build(), SECRET, RANDOM);

        assertDecodeError(Error.BAD_FIELD, code, null);
        assertDecodeError(Error.BAD_FIELD, code, "");
        assertDecodeError(Error.BAD_FIELD, code, "ABCD-2345-WXY");
        assertDecodeError(Error.BAD_FIELD, code, "ABCD-2345-WXYZA");
        assertDecodeError(Error.BAD_FIELD, code, "ABCD-2345-WXY0");
    }

    @Test
    public void encodeRefusesPinsAndMalformedSecrets() {
        EnrollmentPayload payload = base().build();

        for (String bad : new String[]{null, "", "123456", "12345678", "123456789012", "ABCD-2345-WXY",
                "ABCD-2345-WXYZA", "ABCD-2345-WXY1", "٢٣٤٥٦٧٢٣٤٥٦٧"}) {
            assertThrows("секрет '" + bad + "'", EnrollmentCodec.EncodeException.class,
                    () -> EnrollmentCodec.encode(payload, bad, RANDOM));
        }
    }

    @Test
    public void encodeExceptionReportsBadField() {
        EnrollmentCodec.EncodeException e = assertThrows(EnrollmentCodec.EncodeException.class,
                () -> EnrollmentCodec.encode(base().build(), "1", RANDOM));

        assertEquals(Error.BAD_FIELD, e.getError());
    }

    // ---- подмена, обрезка, мусор ----

    @Test
    public void singleFlippedBitAnywhereIsRejected() {
        String code = EnrollmentCodec.encode(base().build(), SECRET, RANDOM);
        byte[] raw = rawOf(code);
        // версия, соль (начало и конец), IV (начало и конец), шифртекст (начало, середина, конец), тег
        int[] positions = {0, 1, 16, 17, 28, 29, raw.length / 2, raw.length - 17, raw.length - 16, raw.length - 1};

        for (int position : positions) {
            for (int mask : new int[]{0x01, 0x80}) {
                byte[] tampered = raw.clone();
                tampered[position] ^= (byte) mask;
                Error expected = position == 0 ? Error.UNSUPPORTED_VERSION : Error.BAD_PIN_OR_TAMPERED;
                assertDecodeError(expected, codeOf(tampered), SECRET);
            }
        }
    }

    @Test
    public void truncatedCodeIsRejected() {
        String code = EnrollmentCodec.encode(base().build(), SECRET, RANDOM);

        // обрезан хвост шифртекста: структура читается, тег не сходится
        assertDecodeError(Error.BAD_PIN_OR_TAMPERED, code.substring(0, code.length() - 4), SECRET);
        // короче заголовка с тегом
        assertDecodeError(Error.MALFORMED, code.substring(0, EnrollmentCodec.PREFIX.length() + 20), SECRET);
        // обрезка до длины, которой Base64 без паддинга не бывает (остаток 1 по модулю 4)
        int bodyLength = code.length() - EnrollmentCodec.PREFIX.length();
        int cut = bodyLength - 1;
        while (cut % 4 != 1) {
            cut--;
        }
        assertDecodeError(Error.MALFORMED, code.substring(0, EnrollmentCodec.PREFIX.length() + cut), SECRET);
    }

    @Test
    public void garbageIsMalformed() {
        assertDecodeError(Error.MALFORMED, null, SECRET);
        assertDecodeError(Error.MALFORMED, "", SECRET);
        assertDecodeError(Error.MALFORMED, "MES1.", SECRET);
        assertDecodeError(Error.MALFORMED, "MES1.@@@@not-base64!!", SECRET);
        assertDecodeError(Error.MALFORMED, "hello world", SECRET);
    }

    @Test
    public void codeWithoutPrefixIsMalformed() {
        String code = EnrollmentCodec.encode(base().build(), SECRET, RANDOM);

        assertDecodeError(Error.MALFORMED, code.substring(EnrollmentCodec.PREFIX.length()), SECRET);
        assertDecodeError(Error.MALFORMED, "MES2." + code.substring(EnrollmentCodec.PREFIX.length()), SECRET);
    }

    // ---- срок ----

    @Test
    public void expiryBoundaryNotAfterEqualsNowIsExpired() {
        String code = EnrollmentCodec.encode(base().notAfterEpochSec(NOW).build(), SECRET, RANDOM);

        assertEquals(Error.NONE, EnrollmentCodec.decode(code, SECRET, NOW - 1).getError());
        assertEquals(Error.EXPIRED, EnrollmentCodec.decode(code, SECRET, NOW).getError());
        assertEquals(Error.EXPIRED, EnrollmentCodec.decode(code, SECRET, NOW + 1).getError());
    }

    @Test
    public void defaultValidityIsThirtyMinutesAndCodeExpiresExactlyThen() {
        assertEquals(1800L, EnrollmentCodec.DEFAULT_VALIDITY_SEC);
        assertEquals(NOW + 1800L, EnrollmentCodec.defaultNotAfter(NOW));

        String code = EnrollmentCodec.encode(
                base().notAfterEpochSec(EnrollmentCodec.defaultNotAfter(NOW)).build(), SECRET, RANDOM);

        assertEquals(Error.NONE, EnrollmentCodec.decode(code, SECRET, NOW + 1799).getError());
        assertEquals(Error.EXPIRED, EnrollmentCodec.decode(code, SECRET, NOW + 1800).getError());
    }

    // ---- содержимое ----

    @Test
    public void unknownRoleByteIsRejected() {
        byte[] plain = EnrollmentCodec.serialize(base().build());

        for (int badRole : new int[]{0, 3, 99, 255}) {
            plain[0] = (byte) badRole;
            String code = EnrollmentCodec.seal(EnrollmentCodec.VERSION, plain, SECRET_CANON, RANDOM);
            assertDecodeError(Error.BAD_ROLE, code, SECRET);
        }
    }

    @Test
    public void foreignVersionIsRejectedBeforeDecrypting() {
        byte[] raw = rawOf(EnrollmentCodec.encode(base().build(), SECRET, RANDOM));

        for (int version : new int[]{0, 3, 255}) {
            raw[0] = (byte) version;
            assertDecodeError(Error.UNSUPPORTED_VERSION, codeOf(raw), SECRET);
        }
    }

    @Test
    public void encodeRefusesToWriteForeignVersion() {
        assertThrows(EnrollmentCodec.EncodeException.class,
                () -> EnrollmentCodec.encode(base().version(3).build(), SECRET, RANDOM));
    }

    @Test
    public void semanticallyBadFieldsAreRejected() {
        EnrollmentPayload[] bad = {
                base().userId(0L).build(),
                base().userId(-5L).build(),
                base().networkId("").build(),
                base().networkId("   ").build(),
                base().serial("").build(),
                base().rootTopic("").build(),
                base().brokerHost("").build(),
                base().brokerPort(0).build(),
                base().brokerPort(65536).build(),
                base().caPem(new byte[0]).build(),
                base().keyAlgorithm(CryptoAlgorithm.AES_256_GCM).key(filled(16, 1)).build(),
                base().keyAlgorithm(CryptoAlgorithm.AES_128_GCM).key(filled(32, 1)).build(),
                base().key(new byte[0]).build(),
        };

        for (int i = 0; i < bad.length; i++) {
            String code = EnrollmentCodec.encode(bad[i], SECRET, RANDOM);
            DecodeResult result = EnrollmentCodec.decode(code, SECRET, NOW);
            assertEquals("случай #" + i, Error.BAD_FIELD, result.getError());
            assertNull(result.getPayload());
        }
    }

    @Test
    public void keyLengthMustMatchAlgorithmButBothSizesWork() {
        EnrollmentPayload aes128 = base().keyAlgorithm(CryptoAlgorithm.AES_128_GCM).key(filled(16, 9)).build();

        DecodeResult result = EnrollmentCodec.decode(EnrollmentCodec.encode(aes128, SECRET, RANDOM), SECRET, NOW);

        assertEquals(Error.NONE, result.getError());
        assertEquals(CryptoAlgorithm.AES_128_GCM, result.getPayload().getKeyAlgorithm());
        assertArrayEquals(filled(16, 9), result.getPayload().getKey());
    }

    @Test
    public void unknownAlgorithmNameIsBadField() {
        byte[] plain = EnrollmentCodec.serialize(base().build());
        byte[] name = "AES_256_GCM".getBytes(StandardCharsets.UTF_8);
        byte[] corrupted = plain.clone();
        int at = indexOf(corrupted, name);
        corrupted[at] = (byte) 'X';

        assertDecodeError(Error.BAD_FIELD,
                EnrollmentCodec.seal(EnrollmentCodec.VERSION, corrupted, SECRET_CANON, RANDOM), SECRET);
    }

    // ---- размер ----

    @Test
    public void typicalCodeWithOneKilobyteCaStaysUnderOneAndAHalfKilobytes() {
        String code = EnrollmentCodec.encode(base().caPem(pem(1024)).build(), SECRET, RANDOM);

        assertTrue("двоичный размер: " + rawOf(code).length, rawOf(code).length < 1536);
        assertTrue("длина текста: " + code.length(), code.length() <= EnrollmentCodec.MAX_CODE_CHARS);
    }

    @Test
    public void oversizeIsRejectedBothWays() {
        EnrollmentPayload huge = base().caPem(pem(EnrollmentCodec.MAX_CODE_CHARS)).build();
        assertThrows(EnrollmentCodec.EncodeException.class, () -> EnrollmentCodec.encode(huge, SECRET, RANDOM));

        EnrollmentPayload overField = base().caPem(pem(70_000)).build();
        assertThrows(EnrollmentCodec.EncodeException.class, () -> EnrollmentCodec.encode(overField, SECRET, RANDOM));

        // чужой слишком длинный текст отсекается до PBKDF2 как MALFORMED, а не как «версия 0»
        char[] filler = new char[EnrollmentCodec.MAX_CODE_CHARS];
        Arrays.fill(filler, 'A');
        assertDecodeError(Error.MALFORMED, EnrollmentCodec.PREFIX + new String(filler), SECRET);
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
        throw new AssertionError("не найдено в сериализованном содержимом");
    }
}
