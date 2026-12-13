package com.example.mobile_embedded_system.data.model;

import com.example.mobile_embedded_system.data.DeviceSerial;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Полная модель конфигурации Edge-терминала по ТЗ (§4, §11, MVP §11.50–11.59).
 */
public class DeviceConfigModel {

    // Границы периода передачи телеметрии по ТЗ §18.1
    public static final int MIN_TELEMETRY_PERIOD_SEC = 5;
    public static final int MAX_TELEMETRY_PERIOD_SEC = 300;

    /** Период по умолчанию: нижняя граница диапазона, чтобы свежая конфигурация проходила проверку устройства. */
    public static final int DEFAULT_TELEMETRY_PERIOD_SEC = MIN_TELEMETRY_PERIOD_SEC;

    // Диапазоны и длины из protocol/spec/config-v1.md («Объект config»): вне них устройство отвечает INVALID
    public static final int MIN_LORA_SF = 7;
    public static final int MAX_LORA_SF = 12;
    public static final int[] LORA_BANDWIDTHS_KHZ = {125, 250, 500};
    public static final int MAX_SSID_BYTES = 32;
    public static final int MAX_APN_BYTES = 64;
    public static final int MAX_MQTT_STRING_BYTES = 128;

    public static boolean isValidTelemetryPeriod(int periodSec) {
        return periodSec >= MIN_TELEMETRY_PERIOD_SEC && periodSec <= MAX_TELEMETRY_PERIOD_SEC;
    }

    public static boolean isValidKeyLength(byte[] keyBytes) {
        return keyBytes != null && (keyBytes.length == 16 || keyBytes.length == 32);
    }

    // Идентификаторы (§11.51)
    private long deviceSerial = 99881100L;
    private long userId = 1001L;
    private long defaultDestinationId = 0L;

    // Датчики и периоды телеметрии (§11.52, §11.53)
    private boolean tempEnabled = true;
    private boolean pulseEnabled = true;
    private boolean pressureEnabled = true;
    private boolean gnssEnabled = true;
    private boolean imuEnabled = true;
    private int telemetryPeriodSec = DEFAULT_TELEMETRY_PERIOD_SEC;

    // Радиоинтерфейс LoRa Mesh (§11.54)
    private boolean loraEnabled = true;
    private int loraFrequencyMhz = 868;
    private int loraSpreadingFactor = 7;
    private int loraBandwidthKhz = 125;
    private int loraTxPowerDbm = 14;

    // Сетевой интерфейс Wi-Fi (§11.55)
    private boolean wifiEnabled = true;
    private String wifiSsid = "TelemetryMesh_AP";
    // Пароль не задаётся по умолчанию: вводится администратором, в коде секретов нет
    private String wifiPassword = "";

    // Сотовый интерфейс LTE (§11.56)
    private boolean lteEnabled = true;
    private String lteApn = "internet";

    // Настройки MQTT (§11.57)
    // Адрес брокера не имеет значения по умолчанию: задаётся в конфигурации
    private String brokerUrl = "";
    private String networkRoot = "mesh-a";
    private String hierarchyPath = "7F10/21A0";

    // Состояние синхронизации (§11.58, §11.59). Конфигурация, которую устройство не подтвердило, — PENDING:
    // APPLIED ставится только ответом устройства (protocol/spec/config-v1.md, AC-03.2/3.3).
    private ConfigSyncState syncState = ConfigSyncState.PENDING;
    private long lastSyncTimestampMs = System.currentTimeMillis();

    // Версия и подтверждение (контракт K-4). 0 = ещё ни одного запроса / ни одного подтверждения.
    /** Версия последнего запроса, отправленного приложением. */
    private long configVersion = 0L;
    /** Версия, которую устройство подтвердило ответом APPLIED. */
    private long appliedVersion = 0L;
    /** id запроса, ответа на который приложение ждёт; null, если ожидания нет. */
    private String pendingRequestId = null;
    /** Причина последней ошибки применения (по-русски) для состояния ERROR; иначе null. */
    private String syncError = null;

    public DeviceConfigModel() {
    }

    public DeviceConfigModel(long deviceSerial, long userId, long defaultDestinationId) {
        this.deviceSerial = deviceSerial;
        this.userId = userId;
        this.defaultDestinationId = defaultDestinationId;
    }

    public long getDeviceSerial() { return deviceSerial; }
    public void setDeviceSerial(long deviceSerial) { this.deviceSerial = deviceSerial; }

    public long getUserId() { return userId; }
    public void setUserId(long userId) { this.userId = userId; }

    public long getDefaultDestinationId() { return defaultDestinationId; }
    public void setDefaultDestinationId(long defaultDestinationId) { this.defaultDestinationId = defaultDestinationId; }

    public boolean isTempEnabled() { return tempEnabled; }
    public void setTempEnabled(boolean tempEnabled) { this.tempEnabled = tempEnabled; }

    public boolean isPulseEnabled() { return pulseEnabled; }
    public void setPulseEnabled(boolean pulseEnabled) { this.pulseEnabled = pulseEnabled; }

    public boolean isPressureEnabled() { return pressureEnabled; }
    public void setPressureEnabled(boolean pressureEnabled) { this.pressureEnabled = pressureEnabled; }

    public boolean isGnssEnabled() { return gnssEnabled; }
    public void setGnssEnabled(boolean gnssEnabled) { this.gnssEnabled = gnssEnabled; }

    public boolean isImuEnabled() { return imuEnabled; }
    public void setImuEnabled(boolean imuEnabled) { this.imuEnabled = imuEnabled; }

    public int getTelemetryPeriodSec() { return telemetryPeriodSec; }
    public void setTelemetryPeriodSec(int telemetryPeriodSec) { this.telemetryPeriodSec = telemetryPeriodSec; }

    public boolean isLoraEnabled() { return loraEnabled; }
    public void setLoraEnabled(boolean loraEnabled) { this.loraEnabled = loraEnabled; }

    public int getLoraFrequencyMhz() { return loraFrequencyMhz; }
    public void setLoraFrequencyMhz(int loraFrequencyMhz) { this.loraFrequencyMhz = loraFrequencyMhz; }

    public int getLoraSpreadingFactor() { return loraSpreadingFactor; }
    public void setLoraSpreadingFactor(int loraSpreadingFactor) { this.loraSpreadingFactor = loraSpreadingFactor; }

    public int getLoraBandwidthKhz() { return loraBandwidthKhz; }
    public void setLoraBandwidthKhz(int loraBandwidthKhz) { this.loraBandwidthKhz = loraBandwidthKhz; }

    public int getLoraTxPowerDbm() { return loraTxPowerDbm; }
    public void setLoraTxPowerDbm(int loraTxPowerDbm) { this.loraTxPowerDbm = loraTxPowerDbm; }

    public boolean isWifiEnabled() { return wifiEnabled; }
    public void setWifiEnabled(boolean wifiEnabled) { this.wifiEnabled = wifiEnabled; }

    public String getWifiSsid() { return wifiSsid; }
    public void setWifiSsid(String wifiSsid) { this.wifiSsid = wifiSsid; }

    public String getWifiPassword() { return wifiPassword; }
    public void setWifiPassword(String wifiPassword) { this.wifiPassword = wifiPassword; }

    public boolean isLteEnabled() { return lteEnabled; }
    public void setLteEnabled(boolean lteEnabled) { this.lteEnabled = lteEnabled; }

    public String getLteApn() { return lteApn; }
    public void setLteApn(String lteApn) { this.lteApn = lteApn; }

    public String getBrokerUrl() { return brokerUrl; }
    public void setBrokerUrl(String brokerUrl) { this.brokerUrl = brokerUrl; }

    public String getNetworkRoot() { return networkRoot; }
    public void setNetworkRoot(String networkRoot) { this.networkRoot = networkRoot; }

    public String getHierarchyPath() { return hierarchyPath; }
    public void setHierarchyPath(String hierarchyPath) { this.hierarchyPath = hierarchyPath; }

    public ConfigSyncState getSyncState() { return syncState; }
    public void setSyncState(ConfigSyncState syncState) { this.syncState = syncState; }

    public long getLastSyncTimestampMs() { return lastSyncTimestampMs; }
    public void setLastSyncTimestampMs(long lastSyncTimestampMs) { this.lastSyncTimestampMs = lastSyncTimestampMs; }

    public long getConfigVersion() { return configVersion; }
    public void setConfigVersion(long configVersion) { this.configVersion = configVersion; }

    public long getAppliedVersion() { return appliedVersion; }
    public void setAppliedVersion(long appliedVersion) { this.appliedVersion = appliedVersion; }

    public String getPendingRequestId() { return pendingRequestId; }
    public void setPendingRequestId(String pendingRequestId) { this.pendingRequestId = pendingRequestId; }

    public String getSyncError() { return syncError; }
    public void setSyncError(String syncError) { this.syncError = syncError; }

    /**
     * Проверка значений по протоколу (config-v1): то, что устройство иначе отклонило бы как INVALID.
     *
     * @return причина по-русски или null, если конфигурацию можно отправлять
     */
    public String validationError() {
        if (!DeviceSerial.isValid(deviceSerial)) {
            return "Серийный номер устройства должен быть числом от 0 до " + DeviceSerial.MAX;
        }
        if (!isValidTelemetryPeriod(telemetryPeriodSec)) {
            return "Период передачи телеметрии должен быть от " + MIN_TELEMETRY_PERIOD_SEC + " до "
                    + MAX_TELEMETRY_PERIOD_SEC + " секунд";
        }
        if (loraSpreadingFactor < MIN_LORA_SF || loraSpreadingFactor > MAX_LORA_SF) {
            return "Коэффициент расширения LoRa (SF) должен быть от " + MIN_LORA_SF + " до " + MAX_LORA_SF;
        }
        boolean bandwidthOk = false;
        for (int bw : LORA_BANDWIDTHS_KHZ) {
            bandwidthOk |= bw == loraBandwidthKhz;
        }
        if (!bandwidthOk) {
            return "Полоса LoRa должна быть 125, 250 или 500 кГц";
        }
        if (utf8Length(wifiSsid) > MAX_SSID_BYTES) {
            return "Имя сети Wi-Fi длиннее " + MAX_SSID_BYTES + " байт";
        }
        if (utf8Length(lteApn) > MAX_APN_BYTES) {
            return "APN длиннее " + MAX_APN_BYTES + " байт";
        }
        if (utf8Length(brokerUrl) > MAX_MQTT_STRING_BYTES || utf8Length(networkRoot) > MAX_MQTT_STRING_BYTES
                || utf8Length(hierarchyPath) > MAX_MQTT_STRING_BYTES) {
            return "Адрес брокера, корень и путь MQTT не должны быть длиннее " + MAX_MQTT_STRING_BYTES + " байт";
        }
        return null;
    }

    private static int utf8Length(String s) {
        return s == null ? 0 : s.getBytes(StandardCharsets.UTF_8).length;
    }

    /**
     * Сериализация параметров конфигурации в JSON для передачи на Edge-терминал.
     */
    public String toJson() {
        return String.format(Locale.US,
                "{\"deviceSerial\":%d,\"userId\":%d,\"defaultDst\":%d,\"sensors\":{\"temp\":%b,\"pulse\":%b,\"press\":%b,\"gnss\":%b,\"imu\":%b,\"period\":%d},\"lora\":{\"enable\":%b,\"freq\":%d,\"sf\":%d,\"bw\":%d,\"txPwr\":%d},\"wifi\":{\"enable\":%b,\"ssid\":\"%s\"},\"lte\":{\"enable\":%b,\"apn\":\"%s\"},\"mqtt\":{\"broker\":\"%s\",\"root\":\"%s\",\"path\":\"%s\"}}",
                deviceSerial, userId, defaultDestinationId,
                tempEnabled, pulseEnabled, pressureEnabled, gnssEnabled, imuEnabled, telemetryPeriodSec,
                loraEnabled, loraFrequencyMhz, loraSpreadingFactor, loraBandwidthKhz, loraTxPowerDbm,
                wifiEnabled, escapeJson(wifiSsid),
                lteEnabled, escapeJson(lteApn),
                escapeJson(brokerUrl),
                escapeJson(networkRoot),
                escapeJson(hierarchyPath)
        );
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < ' ') {
                        sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                    break;
            }
        }
        return sb.toString();
    }
}
