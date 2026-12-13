package com.example.mobile_embedded_system.data.model;

import com.example.mobile_embedded_system.security.CryptoErrorCode;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Диагностическая модель статистики пакетного обмена и MQTT по ТЗ (§21, MVP §1.98–1.101).
 */
public class PacketDiagnosticsModel {

    // Счётчики пакетов (§1.100)
    private final AtomicLong totalPacketsReceived = new AtomicLong(0L);
    private final AtomicLong telemetryPacketsCount = new AtomicLong(0L);
    private final AtomicLong commandPacketsCount = new AtomicLong(0L);
    private final AtomicLong duplicatesDroppedCount = new AtomicLong(0L);
    private final AtomicLong decryptionErrorsCount = new AtomicLong(0L);
    private final AtomicLong malformedPacketsCount = new AtomicLong(0L);
    private final AtomicLong bindingMismatchErrorsCount = new AtomicLong(0L);
    private final AtomicLong directWifiPacketsCount = new AtomicLong(0L);

    // Ошибки шифрования по классам; общий decryptionErrorsCount считается отдельно (§14, MVP §12.66)
    private final Map<CryptoErrorCode, AtomicLong> cryptoErrorCounts = new EnumMap<>(CryptoErrorCode.class);

    // Состояние соединения (§1.99, AC-07)
    private String brokerUrl = "";
    private String connectionState = "ОТКЛЮЧЕНО";
    private long lastReconnectTimestampMs = System.currentTimeMillis();
    private String activeSubscriptionTopic = "mesh-a/7F10/21A0/#";

    public PacketDiagnosticsModel() {
        for (CryptoErrorCode code : CryptoErrorCode.values()) {
            cryptoErrorCounts.put(code, new AtomicLong(0L));
        }
    }

    public void incrementTotalPackets() { totalPacketsReceived.incrementAndGet(); }
    public void incrementTelemetryPackets() { telemetryPacketsCount.incrementAndGet(); }
    public void incrementCommandPackets() { commandPacketsCount.incrementAndGet(); }
    public void incrementDuplicatesDropped() { duplicatesDroppedCount.incrementAndGet(); }
    public void incrementDecryptionErrors() { decryptionErrorsCount.incrementAndGet(); }

    /** Считает ошибку шифрования: общий счётчик и счётчик своего класса. */
    public void recordCryptoError(CryptoErrorCode code) {
        decryptionErrorsCount.incrementAndGet();
        if (code != null) {
            cryptoErrorCounts.get(code).incrementAndGet();
        }
    }

    public void incrementMalformedPackets() { malformedPacketsCount.incrementAndGet(); }
    public void incrementBindingMismatchErrors() { bindingMismatchErrorsCount.incrementAndGet(); }
    public void incrementDirectWifiPackets() { directWifiPacketsCount.incrementAndGet(); }

    public void resetCounters() {
        totalPacketsReceived.set(0L);
        telemetryPacketsCount.set(0L);
        commandPacketsCount.set(0L);
        duplicatesDroppedCount.set(0L);
        decryptionErrorsCount.set(0L);
        malformedPacketsCount.set(0L);
        bindingMismatchErrorsCount.set(0L);
        directWifiPacketsCount.set(0L);
        for (AtomicLong counter : cryptoErrorCounts.values()) {
            counter.set(0L);
        }
    }

    public long getTotalPacketsReceived() { return totalPacketsReceived.get(); }
    public long getTelemetryPacketsCount() { return telemetryPacketsCount.get(); }
    public long getCommandPacketsCount() { return commandPacketsCount.get(); }
    public long getDuplicatesDroppedCount() { return duplicatesDroppedCount.get(); }
    public long getDecryptionErrorsCount() { return decryptionErrorsCount.get(); }
    public long getCryptoErrorCount(CryptoErrorCode code) { return cryptoErrorCounts.get(code).get(); }
    public long getMalformedPacketsCount() { return malformedPacketsCount.get(); }
    public long getBindingMismatchErrorsCount() { return bindingMismatchErrorsCount.get(); }
    public long getDirectWifiPacketsCount() { return directWifiPacketsCount.get(); }

    public String getBrokerUrl() { return brokerUrl; }
    public void setBrokerUrl(String brokerUrl) { this.brokerUrl = brokerUrl; }

    public String getConnectionState() { return connectionState; }
    public void setConnectionState(String connectionState) { this.connectionState = connectionState; }

    public long getLastReconnectTimestampMs() { return lastReconnectTimestampMs; }
    public void setLastReconnectTimestampMs(long lastReconnectTimestampMs) { this.lastReconnectTimestampMs = lastReconnectTimestampMs; }

    public String getActiveSubscriptionTopic() { return activeSubscriptionTopic; }
    public void setActiveSubscriptionTopic(String activeSubscriptionTopic) { this.activeSubscriptionTopic = activeSubscriptionTopic; }
}
