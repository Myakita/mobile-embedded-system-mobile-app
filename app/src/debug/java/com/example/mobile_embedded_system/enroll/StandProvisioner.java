package com.example.mobile_embedded_system.enroll;

import android.content.Context;

import com.example.mobile_embedded_system.security.CryptoAlgorithm;
import com.example.mobile_embedded_system.transport.StandBrokerConfig;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Locale;
import java.util.Properties;

/**
 * Отладочный провижининг стенда: если рядом с {@code broker.properties} лежит
 * {@code provision.properties}, приложение подключается к сети само, тем же путём, что и экран ввода кода
 * ({@link EnrollmentManager#enroll}). Одноимённый класс в {@code src/release} имеет тот же публичный API,
 * но всегда отвечает {@link Status#ABSENT} и файлов не касается: в release провижининга нет.
 *
 * <p>Ключи файла: role (commander|fighter), networkId, userId, serial, root, hierarchyPath (необязателен),
 * keyId, algorithm, keyHex, brokerHost, brokerPort, binding (lenient|strict, по умолчанию strict).
 * CA берётся из {@code ca.crt} в том же каталоге. Файл создаёт стенд ({@code emulator/stand/lib.sh}).
 *
 * <p>Метод синхронный и ходит в БД: вызывать не с главного потока.
 */
public final class StandProvisioner {

    public static final String FILE_NAME = "provision.properties";

    /** Срок действия записи стенда: 30 дней. Срок кода подключения здесь не нужен, но поле записи обязательно. */
    static final long VALIDITY_SEC = 30L * 24 * 60 * 60;

    public enum Status { PROVISIONED, ABSENT, INVALID }

    public static final class Result {
        private final Status status;
        private final String reason;
        private final boolean lenientBinding;

        private Result(Status status, String reason, boolean lenientBinding) {
            this.status = status;
            this.reason = reason;
            this.lenientBinding = lenientBinding;
        }

        public Status getStatus() {
            return status;
        }

        /** Причина для {@link Status#INVALID}; для остальных пустая строка. Ключ в причину не попадает. */
        public String getReason() {
            return reason;
        }

        /**
         * Попросил ли стенд {@code binding=lenient}. Истина только при {@link Status#PROVISIONED}: тогда
         * вызывающий ставит {@code TelemetryRepository.BindingPolicy.LENIENT}. Иначе привязка строгая.
         */
        public boolean isLenientBinding() {
            return lenientBinding;
        }

        @Override
        public String toString() {
            return "StandProvisioner.Result{" + status + (reason.isEmpty() ? "" : ", " + reason) + "}";
        }
    }

    /** Разобранный файл: запись, ключ сети (вызывающий отдаёт его в enroll, тот зануляет) и флаг привязки. */
    static final class Parsed {
        final EnrollmentRecord record;
        final byte[] key;
        final boolean lenientBinding;

        Parsed(EnrollmentRecord record, byte[] key, boolean lenientBinding) {
            this.record = record;
            this.key = key;
            this.lenientBinding = lenientBinding;
        }
    }

    private StandProvisioner() {
    }

    /**
     * Читает {@code <externalFilesDir>/stand/provision.properties} и подключает устройство.
     * ABSENT: файла нет (обычное устройство или стенд без провижининга). INVALID: файл есть, но подключение
     * не состоялось; приложение остаётся неподключённым, на стенд тихо не откатывается.
     */
    public static Result provisionIfPresent(Context context, EnrollmentManager manager) {
        File base = context.getExternalFilesDir(null);
        if (base == null) {
            return new Result(Status.ABSENT, "", false);
        }
        return provision(new File(base, StandBrokerConfig.DIR_NAME), manager,
                System.currentTimeMillis() / 1000L, EnrollmentPayload.newNonce(new SecureRandom()));
    }

    /** То же над каталогом {@code dir}; время и nonce снаружи, чтобы тест был детерминированным. */
    static Result provision(File dir, EnrollmentManager manager, long nowEpochSec, byte[] nonce) {
        File file = new File(dir, FILE_NAME);
        if (!file.isFile()) {
            return new Result(Status.ABSENT, "", false);
        }
        Properties properties = new Properties();
        try (InputStream in = new FileInputStream(file)) {
            properties.load(in);
        } catch (IOException | IllegalArgumentException e) {
            return invalid(FILE_NAME + " не читается: " + e.getMessage());
        }
        File caFile = new File(dir, StandBrokerConfig.CA_FILE);
        if (!caFile.isFile()) {
            return invalid(FILE_NAME + " есть, а " + StandBrokerConfig.CA_FILE + " рядом нет");
        }
        byte[] caPem;
        try {
            caPem = Files.readAllBytes(caFile.toPath());
        } catch (IOException e) {
            return invalid(StandBrokerConfig.CA_FILE + " не читается: " + e.getMessage());
        }

        Parsed parsed;
        try {
            parsed = parse(properties, caPem, nowEpochSec, nonce);
        } catch (IllegalArgumentException e) {
            return invalid(e.getMessage());
        }
        try {
            manager.enroll(parsed.record, parsed.key);
        } catch (EnrollmentManager.EnrollmentException e) {
            return invalid("подключение отклонено (" + e.getFailure() + "): " + e.getMessage());
        }
        return new Result(Status.PROVISIONED, "", parsed.lenientBinding);
    }

    private static Result invalid(String reason) {
        return new Result(Status.INVALID, reason, false);
    }

    /**
     * Чистый разбор содержимого файла.
     *
     * @throws IllegalArgumentException поле отсутствует или неверно; сообщение называет поле, но не значение ключа
     */
    static Parsed parse(Properties properties, byte[] caPem, long nowEpochSec, byte[] nonce) {
        Role role = parseRole(required(properties, "role"));
        long userId = parseLong(required(properties, "userId"), "userId");
        long keyId = parseLong(required(properties, "keyId"), "keyId");
        long portValue = parseLong(required(properties, "brokerPort"), "brokerPort");
        if (portValue < 1 || portValue > 65535) {
            throw new IllegalArgumentException(FILE_NAME + ": brokerPort должен быть 1-65535, а не " + portValue);
        }
        int port = (int) portValue;
        CryptoAlgorithm algorithm = CryptoAlgorithm.fromName(required(properties, "algorithm"));
        if (algorithm == null) {
            throw new IllegalArgumentException(FILE_NAME + ": неизвестный algorithm");
        }
        boolean lenient = parseBinding(properties.getProperty("binding"));
        String networkId = required(properties, "networkId");
        String serial = required(properties, "serial");
        String root = required(properties, "root");
        String brokerHost = required(properties, "brokerHost");
        String hierarchy = properties.getProperty("hierarchyPath");
        byte[] key = decodeHex(required(properties, "keyHex"));
        boolean ok = false;
        try {
            if (key.length * Byte.SIZE != algorithm.getKeySizeBits()) {
                throw new IllegalArgumentException(FILE_NAME + ": длина keyHex не соответствует algorithm "
                        + algorithm.getName());
            }
            EnrollmentRecord record;
            try {
                record = EnrollmentRecord.from(EnrollmentPayload.builder()
                        .networkId(networkId)
                        .role(role)
                        .userId(userId)
                        .serial(serial)
                        .rootTopic(root)
                        .hierarchyPath(hierarchy == null ? "" : hierarchy.trim())
                        .keyId(keyId)
                        .keyAlgorithm(algorithm)
                        .key(key)
                        .brokerHost(brokerHost)
                        .brokerPort(port)
                        .caPem(caPem)
                        .notAfterEpochSec(Math.addExact(nowEpochSec, VALIDITY_SEC))
                        .nonce(nonce)
                        .build());
            } catch (IllegalArgumentException | NullPointerException | ArithmeticException e) {
                throw new IllegalArgumentException(FILE_NAME + ": недопустимые значения (" + e.getMessage() + ")");
            }
            ok = true;
            return new Parsed(record, key, lenient);
        } finally {
            if (!ok) {
                Arrays.fill(key, (byte) 0);
            }
        }
    }

    private static String required(Properties properties, String name) {
        String value = properties.getProperty(name);
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(FILE_NAME + ": не задан " + name);
        }
        return value.trim();
    }

    private static Role parseRole(String value) {
        try {
            return Role.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(FILE_NAME + ": role должна быть commander или fighter, а не '" + value + "'");
        }
    }

    private static long parseLong(String value, String name) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(FILE_NAME + ": " + name + " не число: '" + value + "'");
        }
    }

    /** true для lenient; отсутствие значения означает strict. */
    private static boolean parseBinding(String value) {
        if (value == null || value.trim().isEmpty() || "strict".equalsIgnoreCase(value.trim())) {
            return false;
        }
        if ("lenient".equalsIgnoreCase(value.trim())) {
            return true;
        }
        throw new IllegalArgumentException(FILE_NAME + ": binding должен быть lenient или strict, а не '" + value.trim() + "'");
    }

    /** Значение в сообщение не попадает: это ключ. */
    private static byte[] decodeHex(String hex) {
        if (hex.length() % 2 != 0) {
            throw new IllegalArgumentException(FILE_NAME + ": keyHex нечётной длины");
        }
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int high = Character.digit(hex.charAt(2 * i), 16);
            int low = Character.digit(hex.charAt(2 * i + 1), 16);
            if (high < 0 || low < 0) {
                Arrays.fill(out, (byte) 0);
                throw new IllegalArgumentException(FILE_NAME + ": keyHex содержит не шестнадцатеричные символы");
            }
            out[i] = (byte) (high << 4 | low);
        }
        return out;
    }
}
