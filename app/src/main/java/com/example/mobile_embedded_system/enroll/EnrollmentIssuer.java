package com.example.mobile_embedded_system.enroll;

import com.example.mobile_embedded_system.data.DeviceSerial;
import com.example.mobile_embedded_system.domain.UnitHierarchyManager;
import com.example.mobile_embedded_system.security.CryptoException;
import com.example.mobile_embedded_system.security.NetworkKeyStore;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Выпуск кодов подключения MES2 из приложения командира: код бойцу или подкомандиру строится из собственной записи
 * подключения (сеть, ключ, брокер, CA, корневой топик, путь) плюс параметры получателя. Сам выпуск
 * ничего не меняет в приложении и не пишет в БД; боец попадает в дерево и получает устройство отдельным шагом
 * {@link #registerIssued}, чтобы экран мог показать код и только потом внести бойца.
 *
 * <p>Правила: выпускает только командир ({@link Permissions#canIssueEnrollmentCodes}); путь получателя лежит
 * внутри поддерева командира (относительный путь без «..» и без выхода наверх); userId и серийный номер уникальны
 * в сети (дерево, собственные данные и, если задан {@link SerialLookup}, уже закреплённые устройства); бойцу в код
 * кладётся его токен стирания {@code WipeTokens.tokenFor(serial)}; срок 30 минут; секрет генерируется тем же
 * генератором, что и в {@link EnrollmentCodec}. Выпущенный код не логируется.
 *
 * <p>Синхронные методы ходят в БД, Keystore и считают PBKDF2: не на главном потоке.
 */
public final class EnrollmentIssuer {

    /** Почему код не выпущен. Текст исключения - понятное командиру объяснение. */
    public enum Refusal {
        /** Этот телефон не подключён к сети: нечего выпускать. */
        NOT_ENROLLED,
        /** Роль не командир. */
        NOT_COMMANDER,
        BAD_ROLE,
        BAD_USER_ID,
        BAD_SERIAL,
        /** Относительный путь содержит недопустимые символы, пустые или слишком длинные части. */
        BAD_PATH,
        /** Путь пытается выйти за поддерево командира: абсолютный путь, «.» или «..». */
        PATH_OUTSIDE_SUBTREE,
        DUPLICATE_USER,
        DUPLICATE_SERIAL,
        /** Состав задан неверно: для бойца он должен быть пуст, для подкомандира проходит проверку {@link RosterEntry}. */
        BAD_ROSTER,
        /** Токен стирания выдать не удалось (хранилище ключей командира недоступно). */
        WIPE_TOKEN_UNAVAILABLE,
        /** Ключ сети не читается из хранилища. */
        KEY_UNAVAILABLE,
        /** Код не помещается в предел длины (слишком большой CA или состав). */
        TOO_LARGE
    }

    public static final class IssueException extends Exception {
        private final Refusal refusal;

        IssueException(Refusal refusal, String message) {
            super(message);
            this.refusal = refusal;
        }

        public Refusal getRefusal() {
            return refusal;
        }
    }

    /** Занят ли серийный номер в сети (уже закреплён за кем-то). Синхронный запрос к БД. */
    public interface SerialLookup {
        boolean isRegistered(String networkId, long serial);
    }

    private final EnrollmentManager enrollment;
    private final NetworkKeyStore keys;
    private final WipeTokens wipeTokens;
    private final UnitHierarchyManager hierarchy;
    private final SerialLookup serials;
    private final LongSupplier clockMs;
    private final SecureRandom random;

    /**
     * @param serials может быть null: тогда уникальность серийного номера проверит закрепление устройства
     *                ({@link #registerIssued}), а не выпуск
     */
    public EnrollmentIssuer(EnrollmentManager enrollment, NetworkKeyStore keys, WipeTokens wipeTokens,
                            UnitHierarchyManager hierarchy, SerialLookup serials) {
        this(enrollment, keys, wipeTokens, hierarchy, serials, System::currentTimeMillis, new SecureRandom());
    }

    EnrollmentIssuer(EnrollmentManager enrollment, NetworkKeyStore keys, WipeTokens wipeTokens,
                     UnitHierarchyManager hierarchy, SerialLookup serials, LongSupplier clockMs, SecureRandom random) {
        this.enrollment = Objects.requireNonNull(enrollment, "enrollment");
        this.keys = Objects.requireNonNull(keys, "keys");
        this.wipeTokens = Objects.requireNonNull(wipeTokens, "wipeTokens");
        this.hierarchy = Objects.requireNonNull(hierarchy, "hierarchy");
        this.serials = serials;
        this.clockMs = Objects.requireNonNull(clockMs, "clockMs");
        this.random = Objects.requireNonNull(random, "random");
    }

    /** Код бойцу или подкомандиру без состава. См. {@link #issue(long, long, Role, String, List)}. */
    public IssuedCode issue(long userId, long serial, Role role, String relPath) throws IssueException {
        return issue(userId, serial, role, relPath, Collections.<RosterEntry>emptyList());
    }

    /**
     * @param role    {@link Role#FIGHTER} или {@link Role#COMMANDER} (подкомандир)
     * @param relPath путь получателя относительно узла этого командира; пусто - тот же путь
     * @param roster  состав подчинённых подкомандира, пути относительно ЕГО узла; для бойца пусто. Узлы состава
     *                уже есть у выпускающего, поэтому их userId с деревом не сверяются
     * @throws IssueException причина отказа в {@link IssueException#getRefusal()}
     */
    public IssuedCode issue(long userId, long serial, Role role, String relPath, List<RosterEntry> roster)
            throws IssueException {
        EnrollmentRecord own = enrollment.current();
        if (own == null) {
            throw new IssueException(Refusal.NOT_ENROLLED, "Телефон не подключён к сети");
        }
        if (!Permissions.canIssueEnrollmentCodes(own.getRole())) {
            throw new IssueException(Refusal.NOT_COMMANDER, "Выпускать коды может только командир");
        }
        validateRecipient(userId, serial, role, relPath, roster);
        checkUnique(own, userId, serial);

        long wipeToken = 0L;
        if (role == Role.FIGHTER) {
            wipeToken = wipeTokens.tokenFor(serial);
            if (wipeToken == 0L) {
                throw new IssueException(Refusal.WIPE_TOKEN_UNAVAILABLE,
                        "Не удалось получить токен удалённого стирания для бойца");
            }
        }

        String path = HierarchyPaths.join(own.getHierarchyPath(), relPath);
        long notAfterSec = EnrollmentCodec.defaultNotAfter(clockMs.getAsLong() / 1000L);
        byte[] networkKey = exportKey(own);
        try {
            EnrollmentPayload payload = EnrollmentPayload.builder()
                    .version(EnrollmentCodec.VERSION_2)
                    .networkId(own.getNetworkId())
                    .role(role)
                    .userId(userId)
                    .serial(Long.toString(serial))
                    .rootTopic(own.getRootTopic())
                    .hierarchyPath(path)
                    .keyId(own.getKeyId())
                    .keyAlgorithm(own.getKeyAlgorithm())
                    .key(networkKey)
                    .brokerHost(own.getBrokerHost())
                    .brokerPort(own.getBrokerPort())
                    .caPem(own.getCaPem())
                    .notAfterEpochSec(notAfterSec)
                    .nonce(EnrollmentPayload.newNonce(random))
                    .wipeToken(wipeToken)
                    .roster(roster)
                    .build();
            String secret = EnrollmentCodec.generateSecret(random);
            String code = encode(payload, secret);
            return new IssuedCode(code, secret, notAfterSec * 1000L, userId, serial, role, relPath, path);
        } finally {
            Arrays.fill(networkKey, (byte) 0);
        }
    }

    private static void validateRecipient(long userId, long serial, Role role, String relPath,
                                          List<RosterEntry> roster) throws IssueException {
        if (role != Role.FIGHTER && role != Role.COMMANDER) {
            throw new IssueException(Refusal.BAD_ROLE, "Код можно выпустить бойцу или подкомандиру");
        }
        if (userId <= 0) {
            throw new IssueException(Refusal.BAD_USER_ID, "userId должен быть положительным числом");
        }
        if (!DeviceSerial.isValid(serial)) {
            throw new IssueException(Refusal.BAD_SERIAL, "Серийный номер вне диапазона 0..4294967295");
        }
        if (HierarchyPaths.escapesSubtree(relPath)) {
            throw new IssueException(Refusal.PATH_OUTSIDE_SUBTREE,
                    "Путь выходит за поддерево командира: допустим только путь вниз от вашего узла");
        }
        if (!HierarchyPaths.isValidRelative(relPath)) {
            throw new IssueException(Refusal.BAD_PATH,
                    "Путь: до " + HierarchyPaths.MAX_SEGMENTS + " частей из латинских букв, цифр, «_» и «-» через «/»");
        }
        List<RosterEntry> entries = roster == null ? Collections.<RosterEntry>emptyList() : roster;
        if (role == Role.FIGHTER && !entries.isEmpty()) {
            throw new IssueException(Refusal.BAD_ROSTER, "У бойца не бывает подчинённых");
        }
        if (!RosterEntry.isValidRoster(entries)) {
            throw new IssueException(Refusal.BAD_ROSTER, "Состав задан неверно: не более " + RosterEntry.MAX_ENTRIES
                    + " записей, userId и серийные номера без повторов");
        }
        for (RosterEntry entry : entries) {
            if (entry.getUserId() == userId || entry.getSerial() == serial) {
                throw new IssueException(Refusal.BAD_ROSTER, "Получатель не может входить в собственный состав");
            }
        }
    }

    private void checkUnique(EnrollmentRecord own, long userId, long serial) throws IssueException {
        Long ownSerial = DeviceSerial.parse(own.getSerial());
        if (userId == own.getUserId() || hierarchy.findNodeByUserId(userId) != null) {
            throw new IssueException(Refusal.DUPLICATE_USER, "Боец с userId " + userId + " уже есть в сети");
        }
        boolean serialTaken = (ownSerial != null && ownSerial == serial)
                || (serials != null && serials.isRegistered(own.getNetworkId(), serial));
        if (serialTaken) {
            throw new IssueException(Refusal.DUPLICATE_SERIAL, "Серийный номер " + serial + " уже занят в сети");
        }
    }

    private byte[] exportKey(EnrollmentRecord own) throws IssueException {
        try {
            return keys.exportKey(own.getNetworkId(), own.getKeyId());
        } catch (CryptoException e) {
            throw new IssueException(Refusal.KEY_UNAVAILABLE, "Ключ сети недоступен: " + e.getMessage());
        }
    }

    private String encode(EnrollmentPayload payload, String secret) throws IssueException {
        try {
            return EnrollmentCodec.encode(payload, secret, random);
        } catch (EnrollmentCodec.EncodeException e) {
            throw new IssueException(Refusal.TOO_LARGE, "Код не помещается в предел длины: " + e.getMessage());
        }
    }

    /**
     * Вносит выпущенного бойца в дерево (узел под узлом выпустившего командира или под {@code parentNodeId}) и
     * закрепляет за ним устройство. Если устройство не закрепилось, узел убирается. {@code done} вызывается один
     * раз, возможно с другого потока.
     *
     * @param parentNodeId узел-родитель (например, подкомандир, под которым будет боец); null - узел самого командира
     */
    public static void registerIssued(IssuedCode issued, UnitHierarchyManager hierarchy, DeviceRegistrar devices,
                                      Long parentNodeId, Consumer<SubordinateRegistrar.Outcome> done) {
        new SubordinateRegistrar(hierarchy, devices)
                .register(issued.getUserId(), issued.getSerial(), parentNodeId, done);
    }

    /** То же под узлом самого командира. */
    public static void registerIssued(IssuedCode issued, UnitHierarchyManager hierarchy, DeviceRegistrar devices,
                                      Consumer<SubordinateRegistrar.Outcome> done) {
        registerIssued(issued, hierarchy, devices, null, done);
    }
}
