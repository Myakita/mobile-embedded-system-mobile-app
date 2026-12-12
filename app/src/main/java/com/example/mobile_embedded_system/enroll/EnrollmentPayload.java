package com.example.mobile_embedded_system.enroll;

import com.example.mobile_embedded_system.security.CryptoAlgorithm;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Содержимое кода подключения (enrollment) до проверки. Неизменяемый носитель данных:
 * семантику (userId &gt; 0, длина ключа, срок и т.д.) проверяет {@link EnrollmentCodec} при разборе,
 * а валидное содержимое переходит в {@link EnrollmentRecord}.
 * <p>
 * Поля {@code wipeToken} и {@code roster} есть только в версии 2 (MES2): токен удалённого стирания бойца
 * (0 = нет) и состав подчинённых командира (пусто = нет). В версии 1 они обязаны быть пустыми.
 */
public final class EnrollmentPayload {

    public static final int NONCE_LENGTH = 16;

    private final int version;
    private final String networkId;
    private final Role role;
    private final long userId;
    private final String serial;
    private final String rootTopic;
    private final String hierarchyPath;
    private final long keyId;
    private final CryptoAlgorithm keyAlgorithm;
    private final byte[] key;
    private final String brokerHost;
    private final int brokerPort;
    private final byte[] caPem;
    private final long notAfterEpochSec;
    private final byte[] nonce;
    private final long wipeToken;
    private final List<RosterEntry> roster;

    private EnrollmentPayload(Builder b) {
        this.version = b.version;
        this.networkId = Objects.requireNonNull(b.networkId, "networkId");
        this.role = Objects.requireNonNull(b.role, "role");
        this.userId = b.userId;
        this.serial = Objects.requireNonNull(b.serial, "serial");
        this.rootTopic = Objects.requireNonNull(b.rootTopic, "rootTopic");
        this.hierarchyPath = Objects.requireNonNull(b.hierarchyPath, "hierarchyPath");
        this.keyId = b.keyId;
        this.keyAlgorithm = Objects.requireNonNull(b.keyAlgorithm, "keyAlgorithm");
        this.key = Objects.requireNonNull(b.key, "key").clone();
        this.brokerHost = Objects.requireNonNull(b.brokerHost, "brokerHost");
        this.brokerPort = b.brokerPort;
        this.caPem = Objects.requireNonNull(b.caPem, "caPem").clone();
        this.notAfterEpochSec = b.notAfterEpochSec;
        this.nonce = Objects.requireNonNull(b.nonce, "nonce").clone();
        this.wipeToken = b.wipeToken;
        this.roster = b.roster == null ? Collections.<RosterEntry>emptyList()
                : Collections.unmodifiableList(new ArrayList<>(b.roster));
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Случайный одноразовый идентификатор кода (16 байт). */
    public static byte[] newNonce(SecureRandom random) {
        byte[] nonce = new byte[NONCE_LENGTH];
        random.nextBytes(nonce);
        return nonce;
    }

    public int getVersion() {
        return version;
    }

    public String getNetworkId() {
        return networkId;
    }

    public Role getRole() {
        return role;
    }

    public long getUserId() {
        return userId;
    }

    public String getSerial() {
        return serial;
    }

    public String getRootTopic() {
        return rootTopic;
    }

    public String getHierarchyPath() {
        return hierarchyPath;
    }

    public long getKeyId() {
        return keyId;
    }

    public CryptoAlgorithm getKeyAlgorithm() {
        return keyAlgorithm;
    }

    public byte[] getKey() {
        return key.clone();
    }

    public String getBrokerHost() {
        return brokerHost;
    }

    public int getBrokerPort() {
        return brokerPort;
    }

    public byte[] getCaPem() {
        return caPem.clone();
    }

    public long getNotAfterEpochSec() {
        return notAfterEpochSec;
    }

    public byte[] getNonce() {
        return nonce.clone();
    }

    /** Токен удалённого стирания получателя кода (uint64); 0 - токена нет. Только MES2. */
    public long getWipeToken() {
        return wipeToken;
    }

    /** Состав подчинённых для командира (неизменяемый список, возможно пустой). Только MES2. */
    public List<RosterEntry> getRoster() {
        return roster;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        EnrollmentPayload p = (EnrollmentPayload) o;
        return version == p.version &&
                userId == p.userId &&
                keyId == p.keyId &&
                brokerPort == p.brokerPort &&
                notAfterEpochSec == p.notAfterEpochSec &&
                wipeToken == p.wipeToken &&
                roster.equals(p.roster) &&
                role == p.role &&
                keyAlgorithm == p.keyAlgorithm &&
                networkId.equals(p.networkId) &&
                serial.equals(p.serial) &&
                rootTopic.equals(p.rootTopic) &&
                hierarchyPath.equals(p.hierarchyPath) &&
                brokerHost.equals(p.brokerHost) &&
                Arrays.equals(key, p.key) &&
                Arrays.equals(caPem, p.caPem) &&
                Arrays.equals(nonce, p.nonce);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(version, networkId, role, userId, serial, rootTopic, hierarchyPath,
                keyId, keyAlgorithm, brokerHost, brokerPort, notAfterEpochSec, wipeToken, roster);
        result = 31 * result + Arrays.hashCode(key);
        result = 31 * result + Arrays.hashCode(caPem);
        result = 31 * result + Arrays.hashCode(nonce);
        return result;
    }

    /** Ключ и CA в toString не попадают намеренно. */
    @Override
    public String toString() {
        return "EnrollmentPayload{networkId=" + networkId + ", role=" + role + ", userId=" + userId + "}";
    }

    public static final class Builder {
        private int version = EnrollmentCodec.VERSION;
        private String networkId;
        private Role role;
        private long userId;
        private String serial;
        private String rootTopic;
        private String hierarchyPath;
        private long keyId;
        private CryptoAlgorithm keyAlgorithm;
        private byte[] key;
        private String brokerHost;
        private int brokerPort;
        private byte[] caPem;
        private long notAfterEpochSec;
        private byte[] nonce;
        private long wipeToken;
        private List<RosterEntry> roster;

        private Builder() {
        }

        public Builder version(int v) {
            this.version = v;
            return this;
        }

        public Builder networkId(String v) {
            this.networkId = v;
            return this;
        }

        public Builder role(Role v) {
            this.role = v;
            return this;
        }

        public Builder userId(long v) {
            this.userId = v;
            return this;
        }

        public Builder serial(String v) {
            this.serial = v;
            return this;
        }

        public Builder rootTopic(String v) {
            this.rootTopic = v;
            return this;
        }

        public Builder hierarchyPath(String v) {
            this.hierarchyPath = v;
            return this;
        }

        public Builder keyId(long v) {
            this.keyId = v;
            return this;
        }

        public Builder keyAlgorithm(CryptoAlgorithm v) {
            this.keyAlgorithm = v;
            return this;
        }

        public Builder key(byte[] v) {
            this.key = v;
            return this;
        }

        public Builder brokerHost(String v) {
            this.brokerHost = v;
            return this;
        }

        public Builder brokerPort(int v) {
            this.brokerPort = v;
            return this;
        }

        public Builder caPem(byte[] v) {
            this.caPem = v;
            return this;
        }

        public Builder notAfterEpochSec(long v) {
            this.notAfterEpochSec = v;
            return this;
        }

        public Builder nonce(byte[] v) {
            this.nonce = v;
            return this;
        }

        /** Токен удалённого стирания (только MES2); 0 - нет. */
        public Builder wipeToken(long v) {
            this.wipeToken = v;
            return this;
        }

        /** Состав подчинённых (только MES2); null - пусто. */
        public Builder roster(List<RosterEntry> v) {
            this.roster = v;
            return this;
        }

        /** @throws NullPointerException если не задано обязательное поле */
        public EnrollmentPayload build() {
            return new EnrollmentPayload(this);
        }
    }
}
