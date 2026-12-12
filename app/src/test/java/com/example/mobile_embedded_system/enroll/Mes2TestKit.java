package com.example.mobile_embedded_system.enroll;

import com.example.mobile_embedded_system.data.DeviceOpResult;
import com.example.mobile_embedded_system.security.CryptoAlgorithm;
import com.example.mobile_embedded_system.security.FakeKeyBackend;
import com.example.mobile_embedded_system.security.NetworkKeyStore;
import com.example.mobile_embedded_system.security.WipeSecretStore;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Общие заготовки тестов MES2: один «телефон» целиком (БД, ключи, секреты) и фейковая регистрация устройств. */
final class Mes2TestKit {

    static final String NET = "net-a";
    static final long NOW_MS = 1_800_000_000_000L;
    static final long NOW_SEC = NOW_MS / 1000L;
    static final long KEY_ID = 7L;

    private Mes2TestKit() {
    }

    static byte[] key(int length, int seed) {
        byte[] key = new byte[length];
        for (int i = 0; i < length; i++) {
            key[i] = (byte) (seed + i);
        }
        return key;
    }

    /** Содержимое MES2 с типичными значениями; ключ сети key(32, 1). */
    static EnrollmentPayload.Builder payload(Role role, long userId, String serial, String path) {
        return EnrollmentPayload.builder()
                .version(EnrollmentCodec.VERSION_2)
                .networkId(NET)
                .role(role)
                .userId(userId)
                .serial(serial)
                .rootTopic("mesh-a")
                .hierarchyPath(path)
                .keyId(KEY_ID)
                .keyAlgorithm(CryptoAlgorithm.AES_256_GCM)
                .key(key(32, 1))
                .brokerHost("broker.example.org")
                .brokerPort(8883)
                .caPem("-----BEGIN CERTIFICATE-----".getBytes(StandardCharsets.US_ASCII))
                .notAfterEpochSec(NOW_SEC + 1800)
                .nonce(key(16, 100));
    }

    /** Один телефон: своя БД подключения, ключи сетей, хранилище секретов и менеджер подключения. */
    static final class Phone {
        final EnrollmentManagerTest.MemoryDao dao = new EnrollmentManagerTest.MemoryDao();
        final EnrollmentManagerTest.MemorySequences sequences = new EnrollmentManagerTest.MemorySequences();
        final FakeKeyBackend backend = new FakeKeyBackend();
        final NetworkKeyStore keys = new NetworkKeyStore(backend, new FakeKeyBackend.MemoryBlobStore());
        final FakeKeyBackend.MemoryBlobStore secretBlobs = new FakeKeyBackend.MemoryBlobStore();
        final WipeSecretStore secrets = new WipeSecretStore(backend, secretBlobs);
        final EnrollmentManager manager = new EnrollmentManager(dao, keys, sequences, () -> NOW_MS, secrets);
        final EnrollmentWipeTokens tokens = new EnrollmentWipeTokens(secrets);

        void enroll(EnrollmentPayload payload) throws Exception {
            manager.enroll(EnrollmentRecord.from(payload), payload.getKey());
        }
    }

    /** Закрепление устройств в памяти; отказывает на заданных серийных номерах как занятых. */
    static final class FakeDeviceRegistrar implements DeviceRegistrar {
        final Map<Long, String> subjectBySerial = new HashMap<>();
        final List<String> networks = new ArrayList<>();
        final Set<Long> busySerials = new HashSet<>();

        @Override
        public void register(String networkId, long serial, String subjectId, Consumer<DeviceOpResult> done) {
            networks.add(networkId);
            if (busySerials.contains(serial)) {
                done.accept(DeviceOpResult.duplicateSerial("other"));
                return;
            }
            subjectBySerial.put(serial, subjectId);
            done.accept(DeviceOpResult.of(DeviceOpResult.Status.OK));
        }
    }
}
