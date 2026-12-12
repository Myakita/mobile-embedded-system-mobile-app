package com.example.mobile_embedded_system.enroll;

import com.example.mobile_embedded_system.data.local.EnrollmentDao;
import com.example.mobile_embedded_system.data.local.EnrollmentEntity;
import com.example.mobile_embedded_system.domain.orders.SequenceStore;
import com.example.mobile_embedded_system.security.CryptoAlgorithm;
import com.example.mobile_embedded_system.security.CryptoException;
import com.example.mobile_embedded_system.security.NetworkKeyStore;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Единственная точка, через которую устройство подключается к сети: и экран ввода кода, и отладочный
 * провижининг стенда ({@code StandProvisioner}) приходят сюда. Строка о подключении лежит в
 * {@link EnrollmentDao}, сетевой ключ только обёрнутым в {@link NetworkKeyStore}.
 *
 * <p>Все методы СИНХРОННЫЕ и ходят в БД: вызывать только с фонового потока.
 *
 * <p>Правило одной сети: пока подключение не снято {@link #clear()}, повторный {@link #enroll} допустим
 * только для ТОЙ ЖЕ сети (перевыпуск ключа, смена роли). Подключение к другой сети без явного
 * {@code clear()} отклоняется с {@link Failure#NETWORK_MISMATCH}: тихая смена сети оставила бы в
 * хранилище чужие ключи и чужие счётчики повторов.
 */
public final class EnrollmentManager {

    /** Почему подключение не состоялось. После любой из причин строка и хранилище ключей прежние. */
    public enum Failure {
        /** Уже подключены к другой сети; сначала {@link EnrollmentManager#clear()}. */
        NETWORK_MISMATCH,
        /** Профиль не поддержан хранилищем (не AES-GCM) или длина ключа не соответствует профилю. */
        KEY_REJECTED,
        /** Нет записи или ключа. */
        INVALID_INPUT,
        /** Не удалось записать строку подключения (или, уже после записи, сбросить счётчики повторов). */
        STORAGE
    }

    public static final class EnrollmentException extends Exception {
        private final Failure failure;

        public EnrollmentException(Failure failure, String message) {
            super(message);
            this.failure = failure;
        }

        public EnrollmentException(Failure failure, String message, Throwable cause) {
            super(message, cause);
            this.failure = failure;
        }

        public Failure getFailure() {
            return failure;
        }
    }

    private final EnrollmentDao dao;
    private final NetworkKeyStore keys;
    private final SequenceStore sequences;
    private final LongSupplier clockMs;

    public EnrollmentManager(EnrollmentDao dao, NetworkKeyStore keys, SequenceStore sequences) {
        this(dao, keys, sequences, System::currentTimeMillis);
    }

    public EnrollmentManager(EnrollmentDao dao, NetworkKeyStore keys, SequenceStore sequences, LongSupplier clockMs) {
        this.dao = Objects.requireNonNull(dao, "dao");
        this.keys = Objects.requireNonNull(keys, "keys");
        this.sequences = Objects.requireNonNull(sequences, "sequences");
        this.clockMs = Objects.requireNonNull(clockMs, "clockMs");
    }

    /**
     * Сохраняет подключение и импортирует сетевой ключ. Сначала ключ, потом строка: если ключ не принят,
     * ничего не записано; если не записалась строка, только что добавленный ключ убирается.
     * Массив {@code networkKey} зануляется при любом исходе (кроме {@code null}).
     *
     * <p>Повторное подключение к той же сети заменяет строку; если keyId сменился, прежний ключ сети
     * удаляется, чтобы в хранилище не копились старые ключи.
     *
     * <p>После успешного подключения принятые high-water ВСЕЙ сети сбрасываются
     * ({@link SequenceStore#resetInbound}): переподключённый партнёр начинает нумерацию заново. Исходящий
     * счётчик не сбрасывается, он монотонен. При любом отказе до записи счётчики остаются прежними. Если
     * сбросить счётчики не удалось уже после записи строки, бросается {@link Failure#STORAGE}, а строка и
     * ключ остаются новыми (повтор {@code enroll} безопасен).
     *
     * @throws EnrollmentException причина в {@link EnrollmentException#getFailure()}
     */
    public synchronized void enroll(EnrollmentRecord record, byte[] networkKey) throws EnrollmentException {
        if (record == null || networkKey == null) {
            throw new EnrollmentException(Failure.INVALID_INPUT, "Нет записи подключения или ключа");
        }
        try {
            EnrollmentRecord existing = toRecord(dao.get());
            if (existing != null && !existing.getNetworkId().equals(record.getNetworkId())) {
                throw new EnrollmentException(Failure.NETWORK_MISMATCH,
                        "Устройство уже подключено к другой сети; сначала снимите подключение");
            }

            String networkId = record.getNetworkId();
            long keyId = record.getKeyId();
            boolean keyExisted = keys.hasKey(networkId, keyId);
            try {
                keys.importKey(networkId, keyId, record.getKeyAlgorithm(), networkKey);
            } catch (CryptoException e) {
                throw new EnrollmentException(Failure.KEY_REJECTED, "Ключ не принят: " + e.getMessage(), e);
            }
            try {
                dao.save(EnrollmentEntity.fromRecord(record, clockMs.getAsLong()));
            } catch (RuntimeException e) {
                if (!keyExisted) {
                    keys.removeKey(networkId, keyId);
                }
                throw new EnrollmentException(Failure.STORAGE, "Не удалось сохранить подключение", e);
            }
            if (existing != null && existing.getKeyId() != keyId) {
                keys.removeKey(networkId, existing.getKeyId());
            }
            // Только после успешного импорта и записи: отклонённое подключение счётчики не трогает.
            try {
                sequences.resetInbound(networkId);
            } catch (RuntimeException e) {
                throw new EnrollmentException(Failure.STORAGE,
                        "Подключение сохранено, но счётчики повторов не сброшены", e);
            }
        } finally {
            Arrays.fill(networkKey, (byte) 0);
        }
    }

    /**
     * Текущее подключение или null, если его нет (или строка не читается: неизвестная роль или алгоритм,
     * пустой CA). Ключ сети в запись НЕ входит: он лежит только в {@link NetworkKeyStore}, поэтому
     * {@link EnrollmentRecord#getKey()} здесь возвращает массив нулей нужной длины, а
     * {@link EnrollmentRecord#getNonce()} нули: ни тем, ни другим пользоваться нельзя.
     */
    public synchronized EnrollmentRecord current() {
        return toRecord(dao.get());
    }

    public synchronized boolean isEnrolled() {
        return current() != null;
    }

    /**
     * Снимает подключение: удаляет ключ сети текущей строки и саму строку. Идемпотентно. Не заменяет
     * полное стирание данных ({@code WipeManager}): БД, счётчики и остальные ключи остаются.
     */
    public synchronized void clear() {
        EnrollmentRecord existing = toRecord(dao.get());
        if (existing != null) {
            keys.removeKey(existing.getNetworkId(), existing.getKeyId());
        }
        dao.clear();
    }

    /**
     * Обнуляет high-water приёма для перечисленных источников сети, не трогая остальные. {@link #enroll}
     * сам сбрасывает сеть целиком, этот метод нужен только для точечного сброса.
     */
    public synchronized void resetReplayMarks(String networkId, String... sources) {
        Objects.requireNonNull(networkId, "networkId");
        for (String source : sources) {
            sequences.setHighWater(networkId, Objects.requireNonNull(source, "source"), 0L);
        }
    }

    /** Строка БД в запись без ключа; null, если строки нет или она не проходит проверку. */
    private static EnrollmentRecord toRecord(EnrollmentEntity entity) {
        if (entity == null) {
            return null;
        }
        Role role;
        try {
            role = Role.valueOf(entity.role);
        } catch (IllegalArgumentException e) {
            return null;
        }
        CryptoAlgorithm algorithm = CryptoAlgorithm.fromName(entity.algorithm);
        if (algorithm == null) {
            return null;
        }
        try {
            return EnrollmentRecord.from(EnrollmentPayload.builder()
                    .networkId(entity.networkId)
                    .role(role)
                    .userId(entity.userId)
                    .serial(entity.serial)
                    .rootTopic(entity.root)
                    .hierarchyPath(entity.hierarchyPath)
                    .keyId(entity.keyId)
                    .keyAlgorithm(algorithm)
                    .key(new byte[algorithm.getKeySizeBits() / Byte.SIZE])
                    .brokerHost(entity.brokerHost)
                    .brokerPort(entity.brokerPort)
                    .caPem(entity.caPem)
                    .notAfterEpochSec(entity.notAfterEpochSec)
                    .nonce(new byte[EnrollmentPayload.NONCE_LENGTH])
                    .build());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
