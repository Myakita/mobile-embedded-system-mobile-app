package com.example.mobile_embedded_system.enroll;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.security.FakeKeyBackend;
import com.example.mobile_embedded_system.security.NetworkKeyStore;
import com.example.mobile_embedded_system.security.WipeSecretStore;

import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/**
 * Подключение по коду MES2 в менеджере: токен стирания уходит в защищённое хранилище, состав откладывается,
 * снятие подключения их убирает, commanderWipeKey остаётся.
 */
public class EnrollmentManagerMes2Test {

    private Mes2TestKit.Phone phone;

    @Before
    public void setUp() {
        phone = new Mes2TestKit.Phone();
    }

    private static EnrollmentPayload.Builder fighter() {
        return Mes2TestKit.payload(Role.FIGHTER, 1002L, "99881100", "7F10/21A0");
    }

    private static EnrollmentPayload.Builder commander() {
        return Mes2TestKit.payload(Role.COMMANDER, 42L, "430572065", "7F10");
    }

    private static List<RosterEntry> roster() {
        return Arrays.asList(
                new RosterEntry(200L, 1_000_001L, "21A0", Role.COMMANDER),
                new RosterEntry(201L, 1_000_002L, "21A0/3B00", Role.FIGHTER));
    }

    @Test
    public void tokenFromTheCodeIsStoredAndVerified() throws Exception {
        phone.enroll(fighter().wipeToken(0x1122334455667788L).build());

        assertTrue(phone.tokens.verify(0x1122334455667788L));
        assertFalse(phone.tokens.verify(0x1122334455667789L));
        assertEquals("в записи из БД токена нет", 0L, phone.manager.current().getWipeToken());
    }

    @Test
    public void reEnrollWithNewTokenReplacesItAndWithoutTokenRemovesIt() throws Exception {
        phone.enroll(fighter().wipeToken(11L).build());
        phone.enroll(fighter().wipeToken(22L).build());
        assertFalse(phone.tokens.verify(11L));
        assertTrue(phone.tokens.verify(22L));

        // MES1 или стендовая провизия: токена нет, прежний недействителен
        phone.enroll(fighter().version(EnrollmentCodec.VERSION).build());
        assertFalse(phone.tokens.verify(22L));
    }

    @Test
    public void rosterIsKeptAsPendingUntilCleared() throws Exception {
        assertTrue(phone.manager.pendingRoster().isEmpty());

        phone.enroll(commander().roster(roster()).build());

        assertEquals(roster(), phone.manager.pendingRoster());
        phone.manager.clearPendingRoster();
        assertTrue(phone.manager.pendingRoster().isEmpty());
    }

    @Test
    public void reEnrollWithoutRosterDropsThePendingOne() throws Exception {
        phone.enroll(commander().roster(roster()).build());

        phone.enroll(commander().build());

        assertTrue(phone.manager.pendingRoster().isEmpty());
    }

    @Test
    public void clearRemovesTokenAndPendingRosterButKeepsTheCommanderKey() throws Exception {
        long issued = phone.tokens.tokenFor(5L);
        phone.enroll(commander().wipeToken(33L).roster(roster()).build());
        assertTrue(phone.tokens.verify(33L));

        phone.manager.clear();

        assertFalse(phone.tokens.verify(33L));
        assertTrue(phone.manager.pendingRoster().isEmpty());
        assertEquals("ключ командира принадлежит телефону, а не подключению", issued, phone.tokens.tokenFor(5L));
    }

    @Test
    public void withoutSecretsStoreTokenAndRosterAreIgnoredAndEnrollStillWorks() throws Exception {
        NetworkKeyStore keys = new NetworkKeyStore(new FakeKeyBackend(), new FakeKeyBackend.MemoryBlobStore());
        EnrollmentManager manager = new EnrollmentManager(new EnrollmentManagerTest.MemoryDao(), keys,
                new EnrollmentManagerTest.MemorySequences(), () -> Mes2TestKit.NOW_MS);
        EnrollmentPayload payload = commander().wipeToken(5L).roster(roster()).build();

        manager.enroll(EnrollmentRecord.from(payload), payload.getKey());

        assertTrue(manager.isEnrolled());
        assertTrue(manager.pendingRoster().isEmpty());
    }

    @Test
    public void failedSecretWriteIsAStorageFailureButTheEnrollmentStays() {
        phone.secretBlobs.failPuts = true;
        EnrollmentPayload payload = fighter().wipeToken(5L).build();

        EnrollmentManager.EnrollmentException e = assertThrows(EnrollmentManager.EnrollmentException.class,
                () -> phone.manager.enroll(EnrollmentRecord.from(payload), payload.getKey()));

        assertEquals(EnrollmentManager.Failure.STORAGE, e.getFailure());
        assertTrue("строка и ключ уже записаны, повтор enroll безопасен", phone.manager.isEnrolled());
        assertFalse(phone.tokens.verify(5L));
    }

    @Test
    public void corruptPendingRosterReadsAsEmpty() throws Exception {
        phone.secrets.put(WipeSecretStore.Slot.PENDING_ROSTER, new byte[]{0, 5, 1});

        assertTrue(phone.manager.pendingRoster().isEmpty());
    }

    @Test
    public void networkMismatchStillRefusedAndLeavesTokenUntouched() throws Exception {
        phone.enroll(fighter().wipeToken(44L).build());

        EnrollmentPayload other = fighter().networkId("net-b").wipeToken(55L).build();
        assertThrows(EnrollmentManager.EnrollmentException.class,
                () -> phone.manager.enroll(EnrollmentRecord.from(other), other.getKey()));

        assertTrue(phone.tokens.verify(44L));
        assertFalse(phone.tokens.verify(55L));
    }
}
