package com.example.mobile_embedded_system.enroll;

import com.example.mobile_embedded_system.security.CryptoAlgorithm;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Кодек кода подключения (enrollment): «MES1.» или «MES2.» + Base64 (url-safe, без паддинга) от
 * {@code версия(1) | соль(16) | IV(12) | шифртекст + GCM-тег}. Версия определяется префиксом и обязана совпасть
 * с байтом версии (он идёт в AAD). MES2 = содержимое MES1 + {@code wipeToken(int64)} + состав подчинённых
 * ({@link RosterCodec}); поля идут ПОСЛЕ nonce, так что начало содержимого у обеих версий одинаково. В MES1 эти
 * поля обязаны быть пустыми.
 * <p>
 * Ключ шифрования: PBKDF2WithHmacSHA256 от секрета (120000 итераций, 256 бит), шифр AES-256-GCM,
 * заголовок (версия | соль | IV) идёт как AAD. Внутри шифртекста компактная бинарная
 * сериализация (DataOutputStream, поля с префиксом длины), без JSON.
 * <p>
 * Секрет не вводится человеком «от себя», а генерируется стороной командира
 * ({@link #generateSecret}): 12 символов RFC 4648 Base32 (A-Z, 2-7), то есть 60 бит энтропии,
 * вид {@code XXXX-XXXX-XXXX}. Именно эти 60 бит, а не 120000 итераций, и есть реальная защита
 * сетевого ключа внутри перехваченного кода: итерации лишь удорожают каждую попытку перебора
 * в 120000 раз. Цифровой PIN из 6-8 знаков (около 20-27 бит) перебирается офлайн за минуты или
 * часы, поэтому такой секрет не принимается ни при сборке, ни при разборе кода.
 * <p>
 * Модель угроз. Секрет передаётся другим каналом и является единственным подтверждением
 * подлинности; обращаться с ним нужно как с паролем (не хранить рядом с кодом, не слать тем же
 * каналом). Перехваченный код без секрета бесполезен (содержимое не прочесть и не подделать),
 * но перехваченный код плюс угаданный или подсмотренный секрет отдаёт сетевой ключ целиком, а
 * знающий секрет может выпустить любой код. Поэтому срок жизни кода короткий
 * ({@link #DEFAULT_VALIDITY_SEC}, см. {@link #defaultNotAfter}). Одноразовость кода офлайн
 * обеспечить нельзя: nonce в содержимом лишь позволяет принимающей стороне запомнить уже
 * использованный код, но другой телефон, получивший копию кода и секрет, ничего об этом не знает.
 */
public final class EnrollmentCodec {

    /** Версия 1 (MES1): без токена стирания и состава. */
    public static final int VERSION = 1;
    /** Версия 2 (MES2): с необязательными {@code wipeToken} и {@code roster}. */
    public static final int VERSION_2 = 2;
    public static final String PREFIX = "MES1.";
    public static final String PREFIX_V2 = "MES2.";
    /** Верхняя граница длины кода: больше не поместится в QR, а PBKDF2 на мусоре считать незачем. */
    public static final int MAX_CODE_CHARS = 4096;
    /** Срок жизни кода по умолчанию: 30 минут. Дольше держать код с сетевым ключом незачем. */
    public static final long DEFAULT_VALIDITY_SEC = 1800L;
    /** Число символов секрета без разделителей: 12 x 5 бит = 60 бит. */
    public static final int SECRET_CHARS = 12;

    static final int SALT_LENGTH = 16;
    static final int IV_LENGTH = 12;
    static final int HEADER_LENGTH = 1 + SALT_LENGTH + IV_LENGTH;
    static final int TAG_BYTES = 16;

    private static final int PBKDF2_ITERATIONS = 120_000;
    private static final int DERIVED_KEY_BITS = 256;
    private static final int MAX_FIELD_BYTES = 0xFFFF;
    private static final String SECRET_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final int SECRET_GROUP = 4;
    /** Отсекает мусор до разбора по символам: настоящий секрет с разделителями короче. */
    private static final int MAX_SECRET_INPUT_CHARS = 64;
    private static final Pattern SECRET = Pattern.compile("[A-Z2-7]{" + SECRET_CHARS + "}");

    private EnrollmentCodec() {
    }

    /**
     * Ошибка сборки кода: секрет не в формате Base32 из 12 символов, неподдерживаемая версия,
     * слишком большое поле или код.
     */
    public static final class EncodeException extends IllegalArgumentException {
        public EncodeException(String message) {
            super(message);
        }

        /** Для кодирования это всегда {@link DecodeResult.Error#BAD_FIELD}. */
        public DecodeResult.Error getError() {
            return DecodeResult.Error.BAD_FIELD;
        }
    }

    /** Результат разбора: либо содержимое (error == NONE), либо причина отказа. */
    public static final class DecodeResult {

        public enum Error {
            NONE,
            MALFORMED,
            UNSUPPORTED_VERSION,
            /**
             * Неверный секрет или код изменён: AES-GCM их не различает. Имя осталось от PIN,
             * чтобы не ломать вызывающий код. Секрет не того вида (не 12 символов Base32)
             * даёт {@link #BAD_FIELD} ещё до расшифровки.
             */
            BAD_PIN_OR_TAMPERED,
            EXPIRED,
            BAD_ROLE,
            BAD_FIELD
        }

        private final Error error;
        private final EnrollmentPayload payload;

        private DecodeResult(Error error, EnrollmentPayload payload) {
            this.error = error;
            this.payload = payload;
        }

        static DecodeResult ok(EnrollmentPayload payload) {
            return new DecodeResult(Error.NONE, payload);
        }

        static DecodeResult failure(Error error) {
            return new DecodeResult(error, null);
        }

        public Error getError() {
            return error;
        }

        public boolean isOk() {
            return error == Error.NONE;
        }

        /** @return содержимое, если error == NONE, иначе null */
        public EnrollmentPayload getPayload() {
            return payload;
        }
    }

    /**
     * Новый секрет: 12 равномерно выбранных символов Base32 (60 бит) в виде {@code XXXX-XXXX-XXXX}.
     * Каждый символ берётся через {@code nextInt(32)}, без смещения.
     */
    public static String generateSecret(SecureRandom random) {
        StringBuilder secret = new StringBuilder(SECRET_CHARS + SECRET_CHARS / SECRET_GROUP - 1);
        for (int i = 0; i < SECRET_CHARS; i++) {
            if (i > 0 && i % SECRET_GROUP == 0) {
                secret.append('-');
            }
            secret.append(SECRET_ALPHABET.charAt(random.nextInt(SECRET_ALPHABET.length())));
        }
        return secret.toString();
    }

    /**
     * Приводит введённый секрет к каноническому виду: убирает пробелы и дефисы, строчные
     * латинские буквы делает заглавными. Регистр меняется только у ASCII, чтобы посторонние
     * символы (например, «ſ», которое Unicode превращает в «S») не проходили как Base32.
     *
     * @return 12 символов A-Z2-7 без разделителей или null, если вход не секрет
     */
    public static String normalizeSecret(String input) {
        if (input == null || input.length() > MAX_SECRET_INPUT_CHARS) {
            return null;
        }
        StringBuilder out = new StringBuilder(SECRET_CHARS);
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '-' || Character.isWhitespace(c)) {
                continue;
            }
            out.append(c >= 'a' && c <= 'z' ? (char) (c - 'a' + 'A') : c);
        }
        String normalized = out.toString();
        return SECRET.matcher(normalized).matches() ? normalized : null;
    }

    public static boolean isSecretValid(String secret) {
        return normalizeSecret(secret) != null;
    }

    /** Момент окончания действия кода, выпущенного в {@code nowEpochSec}: now + 30 минут. */
    public static long defaultNotAfter(long nowEpochSec) {
        return nowEpochSec + DEFAULT_VALIDITY_SEC;
    }

    /**
     * Секрет принимается в любом виде, который понимает {@link #normalizeSecret}.
     *
     * @throws EncodeException если секрет не 12 символов Base32, версия не поддерживается,
     *                         nonce не 16 байт или поле/код слишком велики
     */
    public static String encode(EnrollmentPayload payload, String secret, SecureRandom random) {
        String key = normalizeSecret(secret);
        if (key == null) {
            throw new EncodeException("Секрет должен состоять из 12 символов Base32 (A-Z, 2-7)");
        }
        int version = payload.getVersion();
        if (version != VERSION && version != VERSION_2) {
            throw new EncodeException("Неподдерживаемая версия: " + version);
        }
        if (version == VERSION && (payload.getWipeToken() != 0 || !payload.getRoster().isEmpty())) {
            throw new EncodeException("Токен стирания и состав возможны только в коде MES2");
        }
        if (payload.getNonce().length != EnrollmentPayload.NONCE_LENGTH) {
            throw new EncodeException("nonce должен быть 16 байт");
        }
        byte[] plain = serialize(payload);
        try {
            int rawLength = HEADER_LENGTH + plain.length + TAG_BYTES;
            if (PREFIX.length() + (rawLength * 4 + 2) / 3 > MAX_CODE_CHARS) {
                throw new EncodeException("Код слишком велик");
            }
            return seal(version, plain, key, random);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    /**
     * Разбирает и проверяет код. {@code nowEpochSec} передаётся снаружи, чтобы функция оставалась
     * детерминированной. Код с notAfter == now уже просрочен. Секрет нормализуется как в
     * {@link #normalizeSecret}; не 12 символов Base32 (в том числе цифровой PIN) даёт
     * {@link DecodeResult.Error#BAD_FIELD} без дорогого PBKDF2.
     */
    public static DecodeResult decode(String code, String secret, long nowEpochSec) {
        if (code == null) {
            return DecodeResult.failure(DecodeResult.Error.MALFORMED);
        }
        String text = code.trim();
        int prefixVersion = prefixVersion(text);
        if (prefixVersion == 0 || text.length() > MAX_CODE_CHARS) {
            return DecodeResult.failure(DecodeResult.Error.MALFORMED);
        }
        byte[] raw;
        try {
            raw = Base64.getUrlDecoder().decode(text.substring(PREFIX.length()));
        } catch (IllegalArgumentException e) {
            return DecodeResult.failure(DecodeResult.Error.MALFORMED);
        }
        if (raw.length < HEADER_LENGTH + TAG_BYTES) {
            return DecodeResult.failure(DecodeResult.Error.MALFORMED);
        }
        int rawVersion = raw[0] & 0xFF;
        if (rawVersion != prefixVersion) {
            // известная версия под чужим префиксом - склейка кода, неизвестная - чужой формат
            boolean known = rawVersion == VERSION || rawVersion == VERSION_2;
            return DecodeResult.failure(known ? DecodeResult.Error.MALFORMED : DecodeResult.Error.UNSUPPORTED_VERSION);
        }
        String key = normalizeSecret(secret);
        if (key == null) {
            return DecodeResult.failure(DecodeResult.Error.BAD_FIELD);
        }
        byte[] plain;
        try {
            plain = open(raw, key);
        } catch (GeneralSecurityException e) {
            return DecodeResult.failure(DecodeResult.Error.BAD_PIN_OR_TAMPERED);
        }
        try {
            EnrollmentPayload payload = parse(plain, rawVersion);
            DecodeResult.Error invalid = validateFields(payload);
            if (invalid != DecodeResult.Error.NONE) {
                return DecodeResult.failure(invalid);
            }
            if (payload.getNotAfterEpochSec() <= nowEpochSec) {
                return DecodeResult.failure(DecodeResult.Error.EXPIRED);
            }
            return DecodeResult.ok(payload);
        } catch (Reject r) {
            return DecodeResult.failure(r.error);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    /** 1 для «MES1.», 2 для «MES2.», иначе 0. Длины префиксов одинаковы. */
    private static int prefixVersion(String text) {
        if (text.startsWith(PREFIX)) {
            return VERSION;
        }
        return text.startsWith(PREFIX_V2) ? VERSION_2 : 0;
    }

    private static String prefixOf(int version) {
        return version == VERSION_2 ? PREFIX_V2 : PREFIX;
    }

    /**
     * Проверка значений полей (не срока). Общая для разбора кода и для построения
     * {@link EnrollmentRecord}.
     */
    static DecodeResult.Error validateFields(EnrollmentPayload p) {
        int version = p.getVersion();
        if (version != VERSION && version != VERSION_2) {
            return DecodeResult.Error.UNSUPPORTED_VERSION;
        }
        boolean ok = p.getUserId() > 0
                && !p.getNetworkId().trim().isEmpty()
                && !p.getSerial().trim().isEmpty()
                && !p.getRootTopic().trim().isEmpty()
                && !p.getBrokerHost().trim().isEmpty()
                && p.getBrokerPort() >= 1 && p.getBrokerPort() <= 65535
                && p.getCaPem().length > 0
                && p.getKey().length * 8 == p.getKeyAlgorithm().getKeySizeBits()
                && p.getNonce().length == EnrollmentPayload.NONCE_LENGTH;
        if (!ok) {
            return DecodeResult.Error.BAD_FIELD;
        }
        boolean v2Fields = p.getWipeToken() != 0 || !p.getRoster().isEmpty();
        if (version == VERSION && v2Fields) {
            return DecodeResult.Error.BAD_FIELD;
        }
        // состав у бойца бессмыслен: подчинённых у него нет
        boolean rosterOk = RosterEntry.isValidRoster(p.getRoster())
                && (p.getRoster().isEmpty() || p.getRole() == Role.COMMANDER);
        return rosterOk ? DecodeResult.Error.NONE : DecodeResult.Error.BAD_FIELD;
    }

    // ---- сериализация ----

    /** Внутренний сигнал «разбор остановлен с такой причиной». */
    private static final class Reject extends Exception {
        final DecodeResult.Error error;

        Reject(DecodeResult.Error error) {
            super(error.name(), null, false, false);
            this.error = error;
        }
    }

    static byte[] serialize(EnrollmentPayload p) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeByte(p.getRole().getCode());
            out.writeLong(p.getUserId());
            writeString(out, p.getNetworkId());
            writeString(out, p.getSerial());
            writeString(out, p.getRootTopic());
            writeString(out, p.getHierarchyPath());
            out.writeLong(p.getKeyId());
            writeString(out, p.getKeyAlgorithm().name());
            writeBytes(out, p.getKey());
            writeString(out, p.getBrokerHost());
            out.writeInt(p.getBrokerPort());
            writeBytes(out, p.getCaPem());
            out.writeLong(p.getNotAfterEpochSec());
            out.write(p.getNonce());
            if (p.getVersion() == VERSION_2) {
                out.writeLong(p.getWipeToken());
                RosterCodec.write(out, p.getRoster());
            }
        } catch (IOException e) {
            throw new IllegalStateException(e); // запись в память не падает
        }
        return bytes.toByteArray();
    }

    private static void writeString(DataOutputStream out, String value) throws IOException {
        writeBytes(out, value.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeBytes(DataOutputStream out, byte[] value) throws IOException {
        if (value.length > MAX_FIELD_BYTES) {
            throw new EncodeException("Поле длиннее " + MAX_FIELD_BYTES + " байт");
        }
        out.writeShort(value.length);
        out.write(value);
    }

    private static EnrollmentPayload parse(byte[] plain, int version) throws Reject {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(plain))) {
            Role role = Role.fromCode(in.readUnsignedByte());
            if (role == null) {
                throw new Reject(DecodeResult.Error.BAD_ROLE);
            }
            long userId = in.readLong();
            String networkId = readString(in);
            String serial = readString(in);
            String rootTopic = readString(in);
            String hierarchyPath = readString(in);
            long keyId = in.readLong();
            CryptoAlgorithm algorithm = CryptoAlgorithm.fromName(readString(in));
            if (algorithm == null) {
                throw new Reject(DecodeResult.Error.BAD_FIELD);
            }
            byte[] key = readBytes(in);
            String brokerHost = readString(in);
            int brokerPort = in.readInt();
            byte[] caPem = readBytes(in);
            long notAfter = in.readLong();
            byte[] nonce = new byte[EnrollmentPayload.NONCE_LENGTH];
            in.readFully(nonce);
            long wipeToken = 0L;
            List<RosterEntry> roster = Collections.emptyList();
            if (version == VERSION_2) {
                wipeToken = in.readLong();
                roster = RosterCodec.read(in);
            }
            if (in.available() != 0) {
                throw new Reject(DecodeResult.Error.MALFORMED);
            }
            return EnrollmentPayload.builder()
                    .version(version)
                    .networkId(networkId)
                    .role(role)
                    .userId(userId)
                    .serial(serial)
                    .rootTopic(rootTopic)
                    .hierarchyPath(hierarchyPath)
                    .keyId(keyId)
                    .keyAlgorithm(algorithm)
                    .key(key)
                    .brokerHost(brokerHost)
                    .brokerPort(brokerPort)
                    .caPem(caPem)
                    .notAfterEpochSec(notAfter)
                    .nonce(nonce)
                    .wipeToken(wipeToken)
                    .roster(roster)
                    .build();
        } catch (RosterCodec.FormatException e) {
            throw new Reject(e.error);
        } catch (IOException e) {
            throw new Reject(DecodeResult.Error.MALFORMED);
        }
    }

    private static String readString(DataInputStream in) throws IOException {
        return new String(readBytes(in), StandardCharsets.UTF_8);
    }

    private static byte[] readBytes(DataInputStream in) throws IOException {
        byte[] value = new byte[in.readUnsignedShort()];
        in.readFully(value);
        return value;
    }

    // ---- шифрование ----

    /**
     * Шифрует готовое содержимое и собирает код. Отдельно от {@link #encode}, чтобы тесты
     * могли запечатать содержимое, которое обычным путём не получить (неизвестная роль).
     * {@code secret} должен быть уже нормализован ({@link #normalizeSecret}): здесь он идёт в PBKDF2 как есть.
     */
    static String seal(int version, byte[] plain, String secret, SecureRandom random) {
        byte[] header = new byte[HEADER_LENGTH];
        byte[] salt = new byte[SALT_LENGTH];
        byte[] iv = new byte[IV_LENGTH];
        random.nextBytes(salt);
        random.nextBytes(iv);
        header[0] = (byte) version;
        System.arraycopy(salt, 0, header, 1, SALT_LENGTH);
        System.arraycopy(iv, 0, header, 1 + SALT_LENGTH, IV_LENGTH);
        try {
            byte[] encrypted = crypt(Cipher.ENCRYPT_MODE, secret, salt, iv, header, plain);
            byte[] raw = new byte[HEADER_LENGTH + encrypted.length];
            System.arraycopy(header, 0, raw, 0, HEADER_LENGTH);
            System.arraycopy(encrypted, 0, raw, HEADER_LENGTH, encrypted.length);
            return prefixOf(version) + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-GCM/PBKDF2 недоступны", e);
        }
    }

    private static byte[] open(byte[] raw, String secret) throws GeneralSecurityException {
        byte[] header = Arrays.copyOfRange(raw, 0, HEADER_LENGTH);
        byte[] salt = Arrays.copyOfRange(raw, 1, 1 + SALT_LENGTH);
        byte[] iv = Arrays.copyOfRange(raw, 1 + SALT_LENGTH, HEADER_LENGTH);
        byte[] body = Arrays.copyOfRange(raw, HEADER_LENGTH, raw.length);
        return crypt(Cipher.DECRYPT_MODE, secret, salt, iv, header, body);
    }

    /** {@code secret} здесь уже в каноническом виде (см. {@link #normalizeSecret}). */
    private static byte[] crypt(int mode, String secret, byte[] salt, byte[] iv, byte[] aad, byte[] input)
            throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(secret.toCharArray(), salt, PBKDF2_ITERATIONS, DERIVED_KEY_BITS);
        byte[] keyBytes;
        try {
            keyBytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(keyBytes, "AES"), new GCMParameterSpec(TAG_BYTES * 8, iv));
            cipher.updateAAD(aad);
            return cipher.doFinal(input);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }
}
