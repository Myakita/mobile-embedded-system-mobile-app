package com.example.mobile_embedded_system.enroll;

import com.example.mobile_embedded_system.security.CryptoAlgorithm;

/**
 * Проверенная запись о подключении: то, что приложение сохраняет после успешного разбора кода.
 * Строится только из содержимого, прошедшего проверку полей, поэтому остальной код может
 * доверять её значениям. Версия кода в запись не входит: после разбора она неважна.
 */
public final class EnrollmentRecord {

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

    private EnrollmentRecord(EnrollmentPayload p) {
        this.networkId = p.getNetworkId();
        this.role = p.getRole();
        this.userId = p.getUserId();
        this.serial = p.getSerial();
        this.rootTopic = p.getRootTopic();
        this.hierarchyPath = p.getHierarchyPath();
        this.keyId = p.getKeyId();
        this.keyAlgorithm = p.getKeyAlgorithm();
        this.key = p.getKey();
        this.brokerHost = p.getBrokerHost();
        this.brokerPort = p.getBrokerPort();
        this.caPem = p.getCaPem();
        this.notAfterEpochSec = p.getNotAfterEpochSec();
        this.nonce = p.getNonce();
    }

    /**
     * @throws IllegalArgumentException если поля содержимого не проходят проверку
     *                                  (срок проверяется при разборе кода, здесь не повторяется)
     */
    public static EnrollmentRecord from(EnrollmentPayload payload) {
        EnrollmentCodec.DecodeResult.Error error = EnrollmentCodec.validateFields(payload);
        if (error != EnrollmentCodec.DecodeResult.Error.NONE) {
            throw new IllegalArgumentException("Недопустимое содержимое enrollment: " + error);
        }
        return new EnrollmentRecord(payload);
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

    /** Идентификатор кода: по нему можно помнить, какой код уже использован на этом устройстве. */
    public byte[] getNonce() {
        return nonce.clone();
    }

    /** Ключ и CA в toString не попадают намеренно. */
    @Override
    public String toString() {
        return "EnrollmentRecord{networkId=" + networkId + ", role=" + role + ", userId=" + userId + "}";
    }
}
