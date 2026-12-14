package com.example.mobile_embedded_system.enroll;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.domain.HierarchyNode;
import com.example.mobile_embedded_system.domain.UnitHierarchyManager;
import com.example.mobile_embedded_system.enroll.EnrollmentCodec.DecodeResult;
import com.example.mobile_embedded_system.enroll.EnrollmentIssuer.Refusal;

import org.junit.Before;
import org.junit.Test;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Выпуск кодов командиром: код подключает второй телефон с ролью, путём и токеном, секрет отдельно, отказы на
 * неправильные пути, повторы и права, регистрация выпущенного в дереве.
 */
public class EnrollmentIssuerTest {

    private static final long FIGHTER_SERIAL = 99_881_100L;
    private static final SecureRandom RANDOM = new SecureRandom();

    private Mes2TestKit.Phone commander;
    private UnitHierarchyManager hierarchy;
    private EnrollmentIssuer issuer;

    @Before
    public void setUp() throws Exception {
        commander = new Mes2TestKit.Phone();
        commander.enroll(Mes2TestKit.payload(Role.COMMANDER, 42L, "430572065", "7F10").build());
        hierarchy = UnitHierarchyManager.detached(null, null);
        hierarchy.attachSelf(42L, Mes2TestKit.NET);
        issuer = newIssuer(null);
    }

    private EnrollmentIssuer newIssuer(EnrollmentIssuer.SerialLookup serials) {
        return new EnrollmentIssuer(commander.manager, commander.keys, commander.tokens, hierarchy, serials,
                () -> Mes2TestKit.NOW_MS, RANDOM);
    }

    private static void assertRefused(Refusal expected, ThrowingIssue call) {
        EnrollmentIssuer.IssueException e = assertThrows(EnrollmentIssuer.IssueException.class, call::run);
        assertEquals(expected, e.getRefusal());
        assertFalse("причина должна быть понятна человеку", e.getMessage().isEmpty());
    }

    private interface ThrowingIssue {
        void run() throws Exception;
    }

    // ---- код подключает второй телефон ----

    @Test
    public void issuedFighterCodeEnrollsASecondPhoneWithRolePathAndWipeToken() throws Exception {
        IssuedCode issued = issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, "21A0");

        assertTrue(issued.getCode().startsWith("MES2."));
        assertTrue(issued.getSecret().matches("[A-Z2-7]{4}-[A-Z2-7]{4}-[A-Z2-7]{4}"));
        assertEquals("7F10/21A0", issued.getPath());
        assertEquals("21A0", issued.getRelPath());
        assertEquals(Mes2TestKit.NOW_MS + 30 * 60 * 1000L, issued.getExpiresAtMs());

        DecodeResult decoded = EnrollmentCodec.decode(issued.getCode(), issued.getSecret(), Mes2TestKit.NOW_SEC);
        assertTrue(decoded.isOk());
        EnrollmentPayload payload = decoded.getPayload();
        assertEquals(Role.FIGHTER, payload.getRole());
        assertEquals(1002L, payload.getUserId());
        assertEquals(Long.toString(FIGHTER_SERIAL), payload.getSerial());
        assertEquals("7F10/21A0", payload.getHierarchyPath());
        assertEquals(Mes2TestKit.NET, payload.getNetworkId());
        assertEquals("mesh-a", payload.getRootTopic());
        assertEquals("broker.example.org", payload.getBrokerHost());
        assertEquals(8883, payload.getBrokerPort());
        assertEquals(Mes2TestKit.KEY_ID, payload.getKeyId());
        assertArrayEquals(Mes2TestKit.key(32, 1), payload.getKey());
        assertEquals(commander.tokens.tokenFor(FIGHTER_SERIAL), payload.getWipeToken());
        assertNotEquals(0L, payload.getWipeToken());
        assertTrue(payload.getRoster().isEmpty());

        Mes2TestKit.Phone fighter = new Mes2TestKit.Phone();
        fighter.manager.enroll(EnrollmentRecord.from(payload), payload.getKey());

        EnrollmentRecord record = fighter.manager.current();
        assertEquals(Role.FIGHTER, record.getRole());
        assertEquals(1002L, record.getUserId());
        assertEquals("7F10/21A0", record.getHierarchyPath());
        assertTrue("боец принимает токен, выданный командиром",
                fighter.tokens.verify(commander.tokens.tokenFor(FIGHTER_SERIAL)));
        assertFalse(fighter.tokens.verify(commander.tokens.tokenFor(FIGHTER_SERIAL + 1)));
        // ключ тот же: зашифрованное у командира читается у бойца
        byte[] aad = {1, 2, 3};
        byte[] sealed = commander.keys.encrypt(Mes2TestKit.NET, Mes2TestKit.KEY_ID, new byte[]{9, 8, 7}, aad);
        assertArrayEquals(new byte[]{9, 8, 7}, fighter.keys.decrypt(Mes2TestKit.NET, Mes2TestKit.KEY_ID, sealed, aad));
    }

    @Test
    public void emptyRelPathPutsTheRecipientAtTheCommandersOwnPath() throws Exception {
        IssuedCode issued = issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, "");

        assertEquals("7F10", issued.getPath());
    }

    @Test
    public void subcommanderGetsCommanderRoleNoWipeTokenAndTheRoster() throws Exception {
        List<RosterEntry> roster = Arrays.asList(
                new RosterEntry(300L, 2_000_001L, "3B00", Role.FIGHTER),
                new RosterEntry(301L, 2_000_002L, "3B00/01", Role.FIGHTER));

        IssuedCode issued = issuer.issue(200L, 1_000_001L, Role.COMMANDER, "21A0", roster);

        DecodeResult decoded = EnrollmentCodec.decode(issued.getCode(), issued.getSecret(), Mes2TestKit.NOW_SEC);
        assertTrue(decoded.isOk());
        assertEquals(Role.COMMANDER, decoded.getPayload().getRole());
        assertEquals(0L, decoded.getPayload().getWipeToken());
        assertEquals(roster, decoded.getPayload().getRoster());

        Mes2TestKit.Phone sub = new Mes2TestKit.Phone();
        sub.manager.enroll(EnrollmentRecord.from(decoded.getPayload()), decoded.getPayload().getKey());
        assertEquals(roster, sub.manager.pendingRoster());
        assertTrue("подкомандир сам может выпускать коды", Permissions.canIssueEnrollmentCodes(
                sub.manager.current().getRole()));
    }

    @Test
    public void secretIsSeparateFromTheCodeAndNothingLeaksIntoToString() throws Exception {
        IssuedCode issued = issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, "21A0");

        assertFalse(issued.getCode().contains(issued.getSecret().replace("-", "")));
        assertFalse(issued.toString().contains(issued.getCode()));
        assertFalse(issued.toString().contains(issued.getSecret()));
        // и сам код без секрета ничего не отдаёт
        assertEquals(EnrollmentCodec.DecodeResult.Error.BAD_PIN_OR_TAMPERED,
                EnrollmentCodec.decode(issued.getCode(), "AAAA-AAAA-AAAA", Mes2TestKit.NOW_SEC).getError());
    }

    @Test
    public void everyIssueHasItsOwnSecretAndNonce() throws Exception {
        IssuedCode a = issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, "21A0");
        IssuedCode b = issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, "21A0");

        assertNotEquals(a.getSecret(), b.getSecret());
        assertNotEquals(a.getCode(), b.getCode());
        assertFalse(Arrays.equals(
                EnrollmentCodec.decode(a.getCode(), a.getSecret(), Mes2TestKit.NOW_SEC).getPayload().getNonce(),
                EnrollmentCodec.decode(b.getCode(), b.getSecret(), Mes2TestKit.NOW_SEC).getPayload().getNonce()));
    }

    @Test
    public void expiredCodeIsRejectedByTheReceiver() throws Exception {
        IssuedCode issued = issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, "21A0");
        long expiresSec = issued.getExpiresAtMs() / 1000L;

        assertEquals(EnrollmentCodec.DecodeResult.Error.NONE,
                EnrollmentCodec.decode(issued.getCode(), issued.getSecret(), expiresSec - 1).getError());
        assertEquals(EnrollmentCodec.DecodeResult.Error.EXPIRED,
                EnrollmentCodec.decode(issued.getCode(), issued.getSecret(), expiresSec).getError());
    }

    // ---- права ----

    @Test
    public void fighterCannotIssue() throws Exception {
        Mes2TestKit.Phone fighterPhone = new Mes2TestKit.Phone();
        fighterPhone.enroll(Mes2TestKit.payload(Role.FIGHTER, 1002L, "99881100", "7F10/21A0").build());
        EnrollmentIssuer asFighter = new EnrollmentIssuer(fighterPhone.manager, fighterPhone.keys,
                fighterPhone.tokens, hierarchy, null, () -> Mes2TestKit.NOW_MS, RANDOM);

        assertRefused(Refusal.NOT_COMMANDER, () -> asFighter.issue(1003L, 5L, Role.FIGHTER, "x"));
    }

    @Test
    public void notEnrolledPhoneCannotIssue() {
        Mes2TestKit.Phone blank = new Mes2TestKit.Phone();
        EnrollmentIssuer none = new EnrollmentIssuer(blank.manager, blank.keys, blank.tokens, hierarchy, null,
                () -> Mes2TestKit.NOW_MS, RANDOM);

        assertRefused(Refusal.NOT_ENROLLED, () -> none.issue(1003L, 5L, Role.FIGHTER, "x"));
    }

    // ---- путь ----

    @Test
    public void pathOutsideTheSubtreeIsRefused() {
        for (String path : new String[]{"..", "../x", "a/../../x", "/abs", ".", "a/./b"}) {
            assertRefused(Refusal.PATH_OUTSIDE_SUBTREE, () -> issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, path));
        }
        assertRefused(Refusal.BAD_PATH, () -> issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, null));
    }

    @Test
    public void malformedPathIsRefusedWithAnotherReason() {
        for (String path : new String[]{"a b", "a//b", "a/", "a/+", "a/#", "я", "a/b/c/d/e/f/g/h/i"}) {
            assertRefused(Refusal.BAD_PATH, () -> issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, path));
        }
    }

    // ---- параметры и уникальность ----

    @Test
    public void badRoleUserIdAndSerialAreRefused() {
        assertRefused(Refusal.BAD_ROLE, () -> issuer.issue(1002L, FIGHTER_SERIAL, null, "a"));
        assertRefused(Refusal.BAD_USER_ID, () -> issuer.issue(0L, FIGHTER_SERIAL, Role.FIGHTER, "a"));
        assertRefused(Refusal.BAD_USER_ID, () -> issuer.issue(-1L, FIGHTER_SERIAL, Role.FIGHTER, "a"));
        assertRefused(Refusal.BAD_SERIAL, () -> issuer.issue(1002L, -1L, Role.FIGHTER, "a"));
        assertRefused(Refusal.BAD_SERIAL, () -> issuer.issue(1002L, 4_294_967_296L, Role.FIGHTER, "a"));
    }

    @Test
    public void userIdMustBeUniqueInTheNetwork() throws Exception {
        assertRefused(Refusal.DUPLICATE_USER, () -> issuer.issue(42L, FIGHTER_SERIAL, Role.FIGHTER, "a"));

        hierarchy.addNode("Боец", HierarchyNode.NodeType.SOLDIER, hierarchy.findNodeByUserId(42L).getId(), 1002L);
        assertRefused(Refusal.DUPLICATE_USER, () -> issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, "a"));
    }

    @Test
    public void serialMustBeUniqueInTheNetwork() {
        assertRefused(Refusal.DUPLICATE_SERIAL, () -> issuer.issue(1002L, 430_572_065L, Role.FIGHTER, "a"));

        EnrollmentIssuer withLookup = newIssuer((networkId, serial) ->
                Mes2TestKit.NET.equals(networkId) && serial == 777L);
        assertRefused(Refusal.DUPLICATE_SERIAL, () -> withLookup.issue(1002L, 777L, Role.FIGHTER, "a"));
        // другой номер проходит
        assertNotNull(assertDoesNotThrow(() -> withLookup.issue(1002L, 778L, Role.FIGHTER, "a")));
    }

    @Test
    public void rosterRules() {
        List<RosterEntry> one = Arrays.asList(new RosterEntry(300L, 2_000_001L, "a", Role.FIGHTER));
        assertRefused(Refusal.BAD_ROSTER, () -> issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, "a", one));
        // получатель внутри собственного состава
        List<RosterEntry> self = Arrays.asList(new RosterEntry(200L, 5L, "a", Role.FIGHTER));
        assertRefused(Refusal.BAD_ROSTER, () -> issuer.issue(200L, 1_000_001L, Role.COMMANDER, "a", self));
        // повтор userId в составе
        List<RosterEntry> dup = Arrays.asList(
                new RosterEntry(300L, 1L, "a", Role.FIGHTER), new RosterEntry(300L, 2L, "b", Role.FIGHTER));
        assertRefused(Refusal.BAD_ROSTER, () -> issuer.issue(200L, 1_000_001L, Role.COMMANDER, "a", dup));
        // путь в составе вне поддерева
        List<RosterEntry> escape = Arrays.asList(new RosterEntry(300L, 1L, "../x", Role.FIGHTER));
        assertRefused(Refusal.BAD_ROSTER, () -> issuer.issue(200L, 1_000_001L, Role.COMMANDER, "a", escape));
    }

    // ---- сбои хранилищ ----

    @Test
    public void unavailableWipeTokenRefusesAFighterButNotASubcommander() throws Exception {
        WipeTokens broken = new WipeTokens() {
            @Override
            public boolean verify(long presented) {
                return false;
            }

            @Override
            public long tokenFor(long serial) {
                return 0L;
            }
        };
        EnrollmentIssuer noTokens = new EnrollmentIssuer(commander.manager, commander.keys, broken, hierarchy, null,
                () -> Mes2TestKit.NOW_MS, RANDOM);

        assertRefused(Refusal.WIPE_TOKEN_UNAVAILABLE, () -> noTokens.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, "a"));
        assertNotNull(noTokens.issue(200L, 1_000_001L, Role.COMMANDER, "a"));
    }

    @Test
    public void missingNetworkKeyIsRefused() {
        commander.keys.removeKey(Mes2TestKit.NET, Mes2TestKit.KEY_ID);

        assertRefused(Refusal.KEY_UNAVAILABLE, () -> issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, "a"));
    }

    @Test
    public void codeThatDoesNotFitIsRefused() throws Exception {
        Mes2TestKit.Phone bigCa = new Mes2TestKit.Phone();
        byte[] pem = new byte[3500];
        Arrays.fill(pem, (byte) 'A');
        bigCa.enroll(Mes2TestKit.payload(Role.COMMANDER, 42L, "430572065", "7F10").caPem(pem).build());
        EnrollmentIssuer big = new EnrollmentIssuer(bigCa.manager, bigCa.keys, bigCa.tokens, hierarchy, null,
                () -> Mes2TestKit.NOW_MS, RANDOM);

        assertRefused(Refusal.TOO_LARGE, () -> big.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, "a"));
    }

    @Test
    public void issuingDoesNotChangeTheTree() throws Exception {
        int before = hierarchy.getAllUnitUserIds().size();

        issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, "21A0");

        assertEquals(before, hierarchy.getAllUnitUserIds().size());
        assertNull(hierarchy.findNodeByUserId(1002L));
    }

    // ---- registerIssued ----

    @Test
    public void registerIssuedAddsTheFighterUnderTheCommanderAndBindsTheDevice() throws Exception {
        IssuedCode issued = issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, "21A0");
        Mes2TestKit.FakeDeviceRegistrar devices = new Mes2TestKit.FakeDeviceRegistrar();
        AtomicReference<SubordinateRegistrar.Outcome> out = new AtomicReference<>();

        EnrollmentIssuer.registerIssued(issued, hierarchy, devices, out::set);

        assertEquals(SubordinateRegistrar.Status.ADDED, out.get().getStatus());
        HierarchyNode node = hierarchy.findNodeByUserId(1002L);
        assertNotNull(node);
        assertEquals(HierarchyNode.NodeType.SOLDIER, node.getType());
        assertEquals(Long.valueOf(hierarchy.findNodeByUserId(42L).getId()), node.getParentId());
        assertEquals(String.valueOf(node.getId()), devices.subjectBySerial.get(FIGHTER_SERIAL));
        assertEquals(Mes2TestKit.NET, devices.networks.get(0));
        assertTrue("командир может командовать выпущенным бойцом", hierarchy.isSubordinate(42L, 1002L));
    }

    @Test
    public void registerIssuedRollsTheNodeBackWhenTheDeviceIsRefused() throws Exception {
        IssuedCode issued = issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, "21A0");
        Mes2TestKit.FakeDeviceRegistrar devices = new Mes2TestKit.FakeDeviceRegistrar();
        devices.busySerials.add(FIGHTER_SERIAL);
        AtomicReference<SubordinateRegistrar.Outcome> out = new AtomicReference<>();

        EnrollmentIssuer.registerIssued(issued, hierarchy, devices, out::set);

        assertEquals(SubordinateRegistrar.Status.DEVICE_REFUSED, out.get().getStatus());
        assertEquals(com.example.mobile_embedded_system.data.DeviceOpResult.Status.DUPLICATE_SERIAL,
                out.get().getDevice().status);
        assertNull("боец без устройства в дереве не остаётся", hierarchy.findNodeByUserId(1002L));
    }

    @Test
    public void registerIssuedTwiceReportsUserExistsAndDoesNotTouchDevices() throws Exception {
        IssuedCode issued = issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, "21A0");
        Mes2TestKit.FakeDeviceRegistrar devices = new Mes2TestKit.FakeDeviceRegistrar();
        EnrollmentIssuer.registerIssued(issued, hierarchy, devices, o -> { });
        AtomicReference<SubordinateRegistrar.Outcome> out = new AtomicReference<>();

        EnrollmentIssuer.registerIssued(issued, hierarchy, devices, out::set);

        assertEquals(SubordinateRegistrar.Status.USER_EXISTS, out.get().getStatus());
        assertEquals(1, devices.networks.size());
    }

    @Test
    public void registerIssuedWithoutEditRightIsNotAllowed() throws Exception {
        IssuedCode issued = issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, "21A0");
        hierarchy.setEditPermission(() -> false);
        Mes2TestKit.FakeDeviceRegistrar devices = new Mes2TestKit.FakeDeviceRegistrar();
        AtomicReference<SubordinateRegistrar.Outcome> out = new AtomicReference<>();

        EnrollmentIssuer.registerIssued(issued, hierarchy, devices, out::set);

        assertEquals(SubordinateRegistrar.Status.NOT_ALLOWED, out.get().getStatus());
        assertTrue(devices.networks.isEmpty());
        assertNull(hierarchy.findNodeByUserId(1002L));
    }

    @Test
    public void registerIssuedCanPlaceTheFighterUnderASubcommander() throws Exception {
        Mes2TestKit.FakeDeviceRegistrar devices = new Mes2TestKit.FakeDeviceRegistrar();
        EnrollmentIssuer.registerIssued(issuer.issue(200L, 1_000_001L, Role.COMMANDER, "21A0"),
                hierarchy, devices, o -> { });
        long subNode = hierarchy.findNodeByUserId(200L).getId();

        EnrollmentIssuer.registerIssued(issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, "21A0/3B00"),
                hierarchy, devices, subNode, o -> { });

        assertEquals(Long.valueOf(subNode), hierarchy.findNodeByUserId(1002L).getParentId());
        assertTrue(hierarchy.isSubordinate(200L, 1002L));
        assertTrue(hierarchy.isSubordinate(42L, 1002L));
    }

    @Test
    public void registerIssuedBeforeTheOwnerNodeExistsReportsNoParent() throws Exception {
        IssuedCode issued = issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, "21A0");
        UnitHierarchyManager empty = UnitHierarchyManager.detached(null, null);
        AtomicReference<SubordinateRegistrar.Outcome> out = new AtomicReference<>();

        EnrollmentIssuer.registerIssued(issued, empty, new Mes2TestKit.FakeDeviceRegistrar(), out::set);

        assertEquals(SubordinateRegistrar.Status.NO_PARENT, out.get().getStatus());
    }

    @Test
    public void registerIssuedInANetworkWithoutTheOwnerNodeCreatesItAndAddsTheFighter() throws Exception {
        // D-2: в только что созданной сети узла владельца нет; код бойцу всё равно должен внести его в состав
        hierarchy.removeNode(hierarchy.findNodeByUserId(42L).getId());
        assertNull(hierarchy.findNodeByUserId(42L));
        IssuedCode issued = issuer.issue(1002L, FIGHTER_SERIAL, Role.FIGHTER, "21A0");
        AtomicReference<SubordinateRegistrar.Outcome> out = new AtomicReference<>();

        EnrollmentIssuer.registerIssued(issued, hierarchy, new Mes2TestKit.FakeDeviceRegistrar(), out::set);

        assertEquals(SubordinateRegistrar.Status.ADDED, out.get().getStatus());
        assertNotNull(hierarchy.findNodeByUserId(42L));
        assertTrue(hierarchy.isSubordinate(42L, 1002L));
    }

    // JUnit 4.13 не имеет assertDoesNotThrow: маленькая замена с возвращаемым значением
    private interface ThrowingSupplier<T> {
        T get() throws Exception;
    }

    private static <T> T assertDoesNotThrow(ThrowingSupplier<T> supplier) {
        try {
            return supplier.get();
        } catch (Exception e) {
            throw new AssertionError("не должно было бросать: " + e, e);
        }
    }
}
