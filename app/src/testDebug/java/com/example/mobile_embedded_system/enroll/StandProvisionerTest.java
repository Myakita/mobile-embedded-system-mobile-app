package com.example.mobile_embedded_system.enroll;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.security.CryptoAlgorithm;
import com.example.mobile_embedded_system.security.FakeKeyBackend;
import com.example.mobile_embedded_system.security.NetworkKeyStore;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Properties;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Отладочный провижининг: разбор provision.properties (в том виде, как его пишет emulator/stand/lib.sh)
 * и путь файл -> EnrollmentManager. Лежит в testDebug: класса с разбором в release нет.
 */
public class StandProvisionerTest {

    private static final long NOW = 1_800_000_000L;
    private static final String KEY_HEX = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f";
    private static final byte[] NONCE = new byte[16];
    private static final byte[] CA = "-----BEGIN CERTIFICATE-----".getBytes(StandardCharsets.US_ASCII);

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private EnrollmentManagerTest.MemoryDao dao;
    private NetworkKeyStore keys;
    private EnrollmentManager manager;

    @Before
    public void setUp() {
        dao = new EnrollmentManagerTest.MemoryDao();
        keys = new NetworkKeyStore(new FakeKeyBackend(), new FakeKeyBackend.MemoryBlobStore());
        manager = new EnrollmentManager(dao, keys, new EnrollmentManagerTest.MemorySequences());
    }

    private static Properties stand() {
        Properties p = new Properties();
        p.setProperty("role", "commander");
        p.setProperty("networkId", "mesh-a");
        p.setProperty("userId", "1000");
        p.setProperty("serial", "2055410180");
        p.setProperty("root", "mesh-a");
        p.setProperty("hierarchyPath", "7F10/21A0");
        p.setProperty("keyId", "1");
        p.setProperty("algorithm", "AES_256_GCM");
        p.setProperty("keyHex", KEY_HEX);
        p.setProperty("brokerHost", "10.0.2.2");
        p.setProperty("brokerPort", "8883");
        p.setProperty("binding", "lenient");
        return p;
    }

    private static StandProvisioner.Parsed parse(Properties p) {
        return StandProvisioner.parse(p, CA, NOW, NONCE);
    }

    private static String reasonOf(Properties p) {
        return assertThrows(IllegalArgumentException.class, () -> parse(p)).getMessage();
    }

    private File writeStandDir(Properties p, boolean withCa) throws Exception {
        File dir = tmp.newFolder();
        StringBuilder text = new StringBuilder();
        for (String name : p.stringPropertyNames()) {
            text.append(name).append('=').append(p.getProperty(name)).append('\n');
        }
        Files.write(new File(dir, StandProvisioner.FILE_NAME).toPath(), text.toString().getBytes(StandardCharsets.UTF_8));
        if (withCa) {
            Files.write(new File(dir, "ca.crt").toPath(), CA);
        }
        return dir;
    }

    private StandProvisioner.Result provision(File dir) {
        return StandProvisioner.provision(dir, manager, NOW, NONCE);
    }

    private static byte[] hex(String text) {
        byte[] out = new byte[text.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(text.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }

    private static byte[] encryptWith(byte[] rawKey, byte[] plaintext) throws Exception {
        byte[] iv = new byte[12];
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(rawKey, "AES"), new GCMParameterSpec(128, iv));
        byte[] cipherText = cipher.doFinal(plaintext);
        byte[] out = new byte[1 + iv.length + cipherText.length];
        out[0] = (byte) iv.length;
        System.arraycopy(iv, 0, out, 1, iv.length);
        System.arraycopy(cipherText, 0, out, 1 + iv.length, cipherText.length);
        return out;
    }

    // ---- разбор ----

    @Test
    public void parsesTheFileTheStandWrites() {
        StandProvisioner.Parsed parsed = parse(stand());

        EnrollmentRecord record = parsed.record;
        assertEquals(Role.COMMANDER, record.getRole());
        assertEquals("mesh-a", record.getNetworkId());
        assertEquals(1000L, record.getUserId());
        assertEquals("2055410180", record.getSerial());
        assertEquals("mesh-a", record.getRootTopic());
        assertEquals("7F10/21A0", record.getHierarchyPath());
        assertEquals(1L, record.getKeyId());
        assertEquals(CryptoAlgorithm.AES_256_GCM, record.getKeyAlgorithm());
        assertEquals("10.0.2.2", record.getBrokerHost());
        assertEquals(8883, record.getBrokerPort());
        assertArrayEquals(CA, record.getCaPem());
        assertEquals(NOW + StandProvisioner.VALIDITY_SEC, record.getNotAfterEpochSec());
        assertArrayEquals(hex(KEY_HEX), parsed.key);
        assertTrue(parsed.lenientBinding);
    }

    @Test
    public void roleAndBindingAreCaseInsensitiveAndBindingDefaultsToStrict() {
        Properties p = stand();
        p.setProperty("role", "FIGHTER");
        p.setProperty("binding", "Strict");
        assertEquals(Role.FIGHTER, parse(p).record.getRole());
        assertFalse(parse(p).lenientBinding);

        p.remove("binding");
        assertFalse(parse(p).lenientBinding);

        p.setProperty("binding", "LENIENT");
        assertTrue(parse(p).lenientBinding);
    }

    @Test
    public void hierarchyPathIsOptional() {
        Properties p = stand();
        p.remove("hierarchyPath");

        assertEquals("", parse(p).record.getHierarchyPath());
    }

    @Test
    public void everyRequiredKeyIsNamedWhenMissing() {
        for (String name : new String[]{"role", "networkId", "userId", "serial", "root", "keyId", "algorithm",
                "keyHex", "brokerHost", "brokerPort"}) {
            Properties p = stand();
            p.remove(name);
            assertTrue(name + " -> " + reasonOf(p), reasonOf(p).contains(name));
        }
    }

    @Test
    public void unknownBindingIsRefusedRatherThanTreatedAsStrictOrLenient() {
        Properties p = stand();
        p.setProperty("binding", "maybe");

        assertTrue(reasonOf(p).contains("binding"));
    }

    @Test
    public void badRoleAlgorithmPortAndUserAreRefused() {
        Properties p = stand();
        p.setProperty("role", "general");
        assertTrue(reasonOf(p).contains("role"));

        p = stand();
        p.setProperty("algorithm", "ROT13");
        assertTrue(reasonOf(p).contains("algorithm"));

        for (String port : new String[]{"0", "65536", "4294976179", "abc"}) {
            p = stand();
            p.setProperty("brokerPort", port);
            assertTrue(port, reasonOf(p).contains("brokerPort"));
        }

        // userId 0 не проходит общую проверку полей записи
        Properties zeroUser = stand();
        zeroUser.setProperty("userId", "0");
        assertThrows(IllegalArgumentException.class, () -> parse(zeroUser));
    }

    @Test
    public void malformedKeyIsRefusedAndNeverEchoed() {
        String[] bad = {
                KEY_HEX.substring(1),                  // нечётная длина
                "zz" + KEY_HEX.substring(2),           // не hex
                KEY_HEX.substring(0, 32)               // 16 байт для AES-256
        };
        for (String value : bad) {
            Properties p = stand();
            p.setProperty("keyHex", value);
            String reason = reasonOf(p);
            assertTrue(reason, reason.contains("keyHex"));
            assertFalse("ключ не должен попадать в сообщение", reason.contains(value));
        }
    }

    // ---- путь файл -> EnrollmentManager ----

    @Test
    public void noFileMeansAbsentAndTouchesNothing() throws Exception {
        StandProvisioner.Result result = provision(tmp.newFolder());

        assertEquals(StandProvisioner.Status.ABSENT, result.getStatus());
        assertFalse(result.isLenientBinding());
        assertFalse(manager.isEnrolled());
    }

    @Test
    public void validFileEnrollsThroughTheManagerAndKeyIsUsable() throws Exception {
        StandProvisioner.Result result = provision(writeStandDir(stand(), true));

        assertEquals(result.toString(), StandProvisioner.Status.PROVISIONED, result.getStatus());
        assertTrue("binding=lenient должен дойти до вызывающего", result.isLenientBinding());
        EnrollmentRecord current = manager.current();
        assertEquals("mesh-a", current.getNetworkId());
        assertEquals(Role.COMMANDER, current.getRole());
        assertEquals(1000L, current.getUserId());
        assertArrayEquals(CA, current.getCaPem());
        byte[] plaintext = {4, 5, 6};
        assertArrayEquals(plaintext, keys.decrypt("mesh-a", 1L, encryptWith(hex(KEY_HEX), plaintext), new byte[0]));
    }

    @Test
    public void strictFileDoesNotAskForLenientBinding() throws Exception {
        Properties p = stand();
        p.setProperty("binding", "strict");

        StandProvisioner.Result result = provision(writeStandDir(p, true));

        assertEquals(StandProvisioner.Status.PROVISIONED, result.getStatus());
        assertFalse(result.isLenientBinding());
    }

    @Test
    public void provisioningTheSameFileTwiceIsIdempotent() throws Exception {
        File dir = writeStandDir(stand(), true);

        assertEquals(StandProvisioner.Status.PROVISIONED, provision(dir).getStatus());
        assertEquals(StandProvisioner.Status.PROVISIONED, provision(dir).getStatus());

        assertEquals("mesh-a", manager.current().getNetworkId());
        assertTrue(keys.hasKey("mesh-a", 1L));
    }

    @Test
    public void fileWithoutCaIsInvalidAndEnrollsNothing() throws Exception {
        StandProvisioner.Result result = provision(writeStandDir(stand(), false));

        assertEquals(StandProvisioner.Status.INVALID, result.getStatus());
        assertTrue(result.getReason(), result.getReason().contains("ca.crt"));
        assertFalse(result.isLenientBinding());
        assertFalse(manager.isEnrolled());
        assertFalse(keys.hasKey("mesh-a", 1L));
    }

    @Test
    public void brokenFileIsInvalidAndEnrollsNothing() throws Exception {
        Properties p = stand();
        p.setProperty("keyHex", "not-hex");

        StandProvisioner.Result result = provision(writeStandDir(p, true));

        assertEquals(StandProvisioner.Status.INVALID, result.getStatus());
        assertFalse(result.isLenientBinding());
        assertNull(dao.row);
        assertFalse(keys.hasKey("mesh-a", 1L));
    }

    @Test
    public void provisioningAnotherNetworkOverAnEnrolledOneIsInvalidAndKeepsTheFirst() throws Exception {
        assertEquals(StandProvisioner.Status.PROVISIONED, provision(writeStandDir(stand(), true)).getStatus());
        Properties other = stand();
        other.setProperty("networkId", "mesh-b");

        StandProvisioner.Result result = provision(writeStandDir(other, true));

        assertEquals(StandProvisioner.Status.INVALID, result.getStatus());
        assertTrue(result.getReason(), result.getReason().contains("NETWORK_MISMATCH"));
        assertEquals("mesh-a", manager.current().getNetworkId());
        assertFalse(keys.hasKey("mesh-b", 1L));
    }
}
