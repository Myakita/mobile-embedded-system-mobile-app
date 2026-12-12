package com.example.mobile_embedded_system.data.local;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

import com.example.mobile_embedded_system.enroll.EnrollmentRecord;

/**
 * Единственная строка о подключении (enrollment) этого устройства к сети: кто мы, куда подключаться,
 * чьему CA верить. Сырого ключа сети здесь нет и быть не должно: он хранится только обёрнутым в
 * {@code NetworkKeyStore} и адресуется парой (networkId, keyId). Строка одна: {@link #SINGLE_ROW_ID}.
 * <p>
 * Чувствительна ли запись: роль и привязка к иерархии, поэтому вся БД шифруется (см. {@link AppDatabase}).
 */
@Entity(tableName = "enrollment")
public class EnrollmentEntity {

    /** Фиксированный первичный ключ единственной строки. */
    public static final int SINGLE_ROW_ID = 1;

    @PrimaryKey
    @ColumnInfo(name = "id")
    public int id = SINGLE_ROW_ID;

    @NonNull
    @ColumnInfo(name = "network_id")
    public String networkId = "";

    /** Имя {@code enroll.Role}. */
    @NonNull
    @ColumnInfo(name = "role")
    public String role = "";

    @ColumnInfo(name = "user_id")
    public long userId;

    @NonNull
    @ColumnInfo(name = "serial")
    public String serial = "";

    /** Корневой топик сети (поле root кода подключения). */
    @NonNull
    @ColumnInfo(name = "root")
    public String root = "";

    @NonNull
    @ColumnInfo(name = "hierarchy_path")
    public String hierarchyPath = "";

    @ColumnInfo(name = "key_id")
    public long keyId;

    /** Имя {@code security.CryptoAlgorithm} (name(), не отображаемое имя). */
    @NonNull
    @ColumnInfo(name = "algorithm")
    public String algorithm = "";

    @NonNull
    @ColumnInfo(name = "broker_host")
    public String brokerHost = "";

    @ColumnInfo(name = "broker_port")
    public int brokerPort;

    @NonNull
    @ColumnInfo(name = "ca_pem")
    public byte[] caPem = new byte[0];

    @ColumnInfo(name = "not_after_epoch_sec")
    public long notAfterEpochSec;

    @ColumnInfo(name = "enrolled_at_ms")
    public long enrolledAtMs;

    /** Снимок проверенной записи без ключа сети. */
    public static EnrollmentEntity fromRecord(EnrollmentRecord record, long enrolledAtMs) {
        EnrollmentEntity e = new EnrollmentEntity();
        e.networkId = record.getNetworkId();
        e.role = record.getRole().name();
        e.userId = record.getUserId();
        e.serial = record.getSerial();
        e.root = record.getRootTopic();
        e.hierarchyPath = record.getHierarchyPath();
        e.keyId = record.getKeyId();
        e.algorithm = record.getKeyAlgorithm().name();
        e.brokerHost = record.getBrokerHost();
        e.brokerPort = record.getBrokerPort();
        e.caPem = record.getCaPem();
        e.notAfterEpochSec = record.getNotAfterEpochSec();
        e.enrolledAtMs = enrolledAtMs;
        return e;
    }
}
