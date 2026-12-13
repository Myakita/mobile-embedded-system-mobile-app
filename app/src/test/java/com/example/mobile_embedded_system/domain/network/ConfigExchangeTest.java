package com.example.mobile_embedded_system.domain.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.example.mobile_embedded_system.data.model.ConfigSyncState;
import com.example.mobile_embedded_system.data.model.DeviceConfigModel;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeSet;

/**
 * Контракт K-4 на стороне приложения: набор ключей запроса совпадает со спецификацией (config-v1), версия и серийные
 * номера в нём верны, ответ разбирается строго, а «Применено» возможно только по ответу на ожидаемый запрос.
 */
public class ConfigExchangeTest {

    private static final String ID = "3f2b8c1e-0a4d-4e8b-9c11-5d6e7f8a9b0c";
    private static final long CLIENT = 2055410180L;     // 000000007A831204
    private static final long DEVICE = 99881100L;       // 0000000005F4108C

    /** Ключи объекта config из таблицы config-v1.md, «Объект config», пути через точку. */
    private static final String[] SPEC_CONFIG_PATHS = {
            "deviceSerial", "userId", "defaultDst",
            "sensors.temp", "sensors.pulse", "sensors.press", "sensors.gnss", "sensors.imu", "sensors.period",
            "lora.enable", "lora.freq", "lora.sf", "lora.bw", "lora.txPwr",
            "wifi.enable", "wifi.ssid",
            "lte.enable", "lte.apn",
            "mqtt.broker", "mqtt.root", "mqtt.path"};

    private static DeviceConfigModel config() {
        DeviceConfigModel config = new DeviceConfigModel(DEVICE, 1002L, 1001L);
        config.setTelemetryPeriodSec(60);
        return config;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseObject(String json) {
        return (Map<String, Object>) MiniJson.parse(json);
    }

    private static void collectLeafPaths(String prefix, Map<String, Object> map, TreeSet<String> out) {
        for (Map.Entry<String, Object> e : map.entrySet()) {
            String path = prefix.isEmpty() ? e.getKey() : prefix + "." + e.getKey();
            if (e.getValue() instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> nested = (Map<String, Object>) e.getValue();
                collectLeafPaths(path, nested, out);
            } else {
                out.add(path);
            }
        }
    }

    // ---- запрос ----------------------------------------------------------------------------------

    @Test
    public void requestHasExactlyTheKeysOfTheSpec() {
        Map<String, Object> request = parseObject(ConfigExchange.buildRequest(ID, CLIENT, DEVICE, 4L, config()));

        assertEquals(new TreeSet<>(Arrays.asList("id", "from", "to", "op", "version", "config")),
                new TreeSet<>(request.keySet()));

        @SuppressWarnings("unchecked")
        Map<String, Object> cfg = (Map<String, Object>) request.get("config");
        TreeSet<String> actual = new TreeSet<>();
        collectLeafPaths("", cfg, actual);
        assertEquals("набор ключей config: ровно как в config-v1.md, лишнего нет (лишний ключ - INVALID на устройстве)",
                new TreeSet<>(Arrays.asList(SPEC_CONFIG_PATHS)), actual);
    }

    @Test
    public void requestFieldsCarryHex16SerialsVersionAndOp() {
        Map<String, Object> request = parseObject(ConfigExchange.buildRequest(ID, CLIENT, DEVICE, 4L, config()));

        assertEquals(ID, request.get("id"));
        assertEquals("from - серийный номер командира, 16 hex в верхнем регистре", "000000007A831204", request.get("from"));
        assertEquals("to - серийный номер устройства", "0000000005F4108C", request.get("to"));
        assertEquals("config", request.get("op"));
        assertEquals("версия - целое, не строка", Long.valueOf(4L), request.get("version"));
        @SuppressWarnings("unchecked")
        Map<String, Object> cfg = (Map<String, Object>) request.get("config");
        assertEquals("deviceSerial внутри равен серийному номеру в to", Long.valueOf(DEVICE), cfg.get("deviceSerial"));
        @SuppressWarnings("unchecked")
        Map<String, Object> sensors = (Map<String, Object>) cfg.get("sensors");
        assertEquals(Long.valueOf(60L), sensors.get("period"));
        assertEquals(Boolean.TRUE, sensors.get("temp"));
    }

    @Test
    public void wifiPasswordNeverLeavesTheApp() {
        DeviceConfigModel config = config();
        config.setWifiPassword("s3cret-password");

        String request = ConfigExchange.buildRequest(ID, CLIENT, DEVICE, 1L, config);

        assertFalse("пароля нет в контракте", request.contains("s3cret-password"));
        assertFalse(request.contains("assword"));
    }

    @Test
    public void typicalRequestFitsInTheLimitAndBytesAreUtf8OfTheText() {
        DeviceConfigModel config = config();
        config.setWifiSsid("Сеть-Ж");   // многобайтовые символы считаются в байтах
        String text = ConfigExchange.buildRequest(ID, CLIENT, DEVICE, 4294967295L, config);
        byte[] bytes = ConfigExchange.buildRequestBytes(ID, CLIENT, DEVICE, 4294967295L, config);

        assertTrue(bytes.length <= ConfigExchange.MAX_BODY_BYTES);
        assertEquals(text, new String(bytes, StandardCharsets.UTF_8));
    }

    @Test
    public void bodyLargerThan1024BytesIsRefused() {
        DeviceConfigModel config = config();
        // 128 управляющих символов на поле укладываются в лимит поля (128 байт), но в JSON каждый даёт 6 байт
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 128; i++) {
            sb.append('\u0001');
        }
        config.setBrokerUrl(sb.toString());
        config.setNetworkRoot(sb.toString());
        config.setHierarchyPath(sb.toString());
        assertNull("поля сами в пределах длины", config.validationError());

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> ConfigExchange.buildRequest(ID, CLIENT, DEVICE, 1L, config));
        assertTrue("в причине назван предел: " + e.getMessage(), e.getMessage().contains("1024"));
    }

    @Test
    public void versionOutsideTheSpecRangeIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> ConfigExchange.buildRequest(ID, CLIENT, DEVICE, 0L, config()));
        assertThrows(IllegalArgumentException.class,
                () -> ConfigExchange.buildRequest(ID, CLIENT, DEVICE, 4294967296L, config()));
        // границы допустимы
        assertNotNull(ConfigExchange.buildRequest(ID, CLIENT, DEVICE, 1L, config()));
        assertNotNull(ConfigExchange.buildRequest(ID, CLIENT, DEVICE, 4294967295L, config()));
    }

    @Test
    public void valuesOutsideTheProtocolRangesAreRefusedBeforeSending() {
        DeviceConfigModel period = config();
        period.setTelemetryPeriodSec(4);
        assertThrows(IllegalArgumentException.class, () -> ConfigExchange.buildRequest(ID, CLIENT, DEVICE, 1L, period));
        period.setTelemetryPeriodSec(301);
        assertThrows(IllegalArgumentException.class, () -> ConfigExchange.buildRequest(ID, CLIENT, DEVICE, 1L, period));

        DeviceConfigModel sf = config();
        sf.setLoraSpreadingFactor(13);
        assertThrows(IllegalArgumentException.class, () -> ConfigExchange.buildRequest(ID, CLIENT, DEVICE, 1L, sf));
        sf.setLoraSpreadingFactor(6);
        assertThrows(IllegalArgumentException.class, () -> ConfigExchange.buildRequest(ID, CLIENT, DEVICE, 1L, sf));

        DeviceConfigModel bw = config();
        bw.setLoraBandwidthKhz(100);
        assertThrows(IllegalArgumentException.class, () -> ConfigExchange.buildRequest(ID, CLIENT, DEVICE, 1L, bw));
        for (int ok : new int[]{125, 250, 500}) {
            bw.setLoraBandwidthKhz(ok);
            assertNotNull(ConfigExchange.buildRequest(ID, CLIENT, DEVICE, 1L, bw));
        }

        DeviceConfigModel ssid = config();
        StringBuilder longSsid = new StringBuilder();
        for (int i = 0; i < 33; i++) {
            longSsid.append('a');
        }
        ssid.setWifiSsid(longSsid.toString());
        assertThrows(IllegalArgumentException.class, () -> ConfigExchange.buildRequest(ID, CLIENT, DEVICE, 1L, ssid));
    }

    @Test
    public void defaultConfigIsValidForTheDevice() {
        // свежая конфигурация (значения по умолчанию) не должна упираться в INVALID на устройстве
        assertNull(new DeviceConfigModel().validationError());
    }

    @Test
    public void addresseeMustMatchTheSerialInsideTheConfig() {
        assertThrows(IllegalArgumentException.class,
                () -> ConfigExchange.buildRequest(ID, CLIENT, DEVICE + 1, 1L, config()));
    }

    @Test
    public void requestIdMustBeAUuid() {
        assertThrows(IllegalArgumentException.class, () -> ConfigExchange.buildRequest("not-a-uuid", CLIENT, DEVICE, 1L, config()));
        assertThrows(IllegalArgumentException.class, () -> ConfigExchange.buildRequest(null, CLIENT, DEVICE, 1L, config()));
    }

    // ---- ответ ----------------------------------------------------------------------------------

    @Test
    public void appliedReplyIsParsed() {
        ConfigExchange.Reply reply = ConfigExchange.parseReply("{\"id\":\"" + ID + "\",\"status\":\"APPLIED\",\"version\":4}");

        assertNotNull(reply);
        assertEquals(ID, reply.id);
        assertTrue(reply.applied);
        assertEquals(4L, reply.version);
        assertNull(reply.error);
    }

    @Test
    public void errorReplyKeepsTheClassAndTheDeviceVersion() {
        ConfigExchange.Reply reply = ConfigExchange.parseReply(
                "{\"id\":\"" + ID + "\",\"status\":\"ERROR\",\"version\":3,\"error\":\"VERSION_CONFLICT\"}");

        assertNotNull(reply);
        assertFalse(reply.applied);
        assertEquals(3L, reply.version);
        assertEquals("VERSION_CONFLICT", reply.error);
    }

    @Test
    public void replyKeyOrderAndWhitespaceDoNotMatter() {
        ConfigExchange.Reply reply = ConfigExchange.parseReply(
                "  {\n \"version\" : 7 , \"status\":\"APPLIED\", \"id\":\"" + ID + "\"}\n");

        assertNotNull(reply);
        assertEquals(7L, reply.version);
    }

    @Test
    public void malformedRepliesAreRejected() {
        String[] garbage = {
                "", "   ", "{", "}", "[]", "null", "42", "\"text\"", "{\"id\":\"" + ID + "\"}",
                "{\"id\":\"" + ID + "\",\"status\":\"APPLIED\"}",                         // нет version
                "{\"status\":\"APPLIED\",\"version\":4}",                                  // нет id
                "{\"id\":\"" + ID + "\",\"version\":4}",                                   // нет status
                "{\"id\":\"" + ID + "\",\"status\":\"DONE\",\"version\":4}",               // неизвестный status
                "{\"id\":\"" + ID + "\",\"status\":\"applied\",\"version\":4}",            // регистр важен
                "{\"id\":\"" + ID + "\",\"status\":\"APPLIED\",\"version\":\"4\"}",        // версия не число
                "{\"id\":\"" + ID + "\",\"status\":\"APPLIED\",\"version\":4.5}",          // версия не целая
                "{\"id\":\"" + ID + "\",\"status\":\"APPLIED\",\"version\":-1}",
                "{\"id\":\"" + ID + "\",\"status\":\"APPLIED\",\"version\":4294967296}",
                "{\"id\":\"\",\"status\":\"APPLIED\",\"version\":4}",                      // пустой id
                "{\"id\":7,\"status\":\"APPLIED\",\"version\":4}",                         // id не строка
                "{\"id\":\"" + ID + "\",\"status\":\"APPLIED\",\"version\":4} trailing",   // хвост после JSON
                "{\"id\":\"" + ID + "\",\"status\":\"APPLIED\",\"version\":4,}",           // запятая в конце
                "{\"id\":\"" + ID + "\",\"status\":\"APPLIED\",\"version\":4",             // обрыв
        };
        for (String text : garbage) {
            assertNull("не ответ: " + text, ConfigExchange.parseReply(text));
        }
        assertNull(ConfigExchange.parseReply((String) null));
        assertNull(ConfigExchange.parseReply((byte[]) null));
        assertNull(ConfigExchange.parseReply(new byte[0]));
        assertNull("двоичный мусор", ConfigExchange.parseReply(new byte[]{(byte) 0xFF, 0x00, 0x7B, (byte) 0x80}));
    }

    @Test
    public void ourOwnRequestEchoedByTheBrokerIsNotAReply() {
        String request = ConfigExchange.buildRequest(ID, CLIENT, DEVICE, 4L, config());

        assertNull("у запроса нет status: его нельзя принять за ответ", ConfigExchange.parseReply(request));
    }

    @Test
    public void oversizedReplyIsNotEvenParsed() {
        StringBuilder big = new StringBuilder("{\"id\":\"" + ID + "\",\"status\":\"APPLIED\",\"version\":4,\"pad\":\"");
        for (int i = 0; i < 5000; i++) {
            big.append('x');
        }
        big.append("\"}");

        assertNull(ConfigExchange.parseReply(big.toString()));
    }

    // ---- решение по ответу -------------------------------------------------------------------------

    @Test
    public void appliedOnlyOnTheMatchingRequestId() {
        ConfigExchange.Reply applied = ConfigExchange.parseReply("{\"id\":\"" + ID + "\",\"status\":\"APPLIED\",\"version\":4}");

        ConfigExchange.Decision decision = ConfigExchange.decide(ID, 4L, applied);

        assertNotNull(decision);
        assertEquals(ConfigSyncState.APPLIED, decision.state);
        assertEquals(4L, decision.deviceVersion);
    }

    @Test
    public void appliedWithHigherVersionForTheSameIdIsStillConfirmed() {
        ConfigExchange.Reply applied = ConfigExchange.parseReply("{\"id\":\"" + ID + "\",\"status\":\"APPLIED\",\"version\":9}");

        ConfigExchange.Decision decision = ConfigExchange.decide(ID, 4L, applied);

        assertNotNull(decision);
        assertEquals(ConfigSyncState.APPLIED, decision.state);
        assertEquals(9L, decision.deviceVersion);
    }

    @Test
    public void appliedWithLowerVersionIsNotAConfirmation() {
        ConfigExchange.Reply applied = ConfigExchange.parseReply("{\"id\":\"" + ID + "\",\"status\":\"APPLIED\",\"version\":3}");

        assertNull(ConfigExchange.decide(ID, 4L, applied));
    }

    @Test
    public void replyForAnUnknownIdIsIgnored() {
        ConfigExchange.Reply other = ConfigExchange.parseReply(
                "{\"id\":\"aaaaaaaa-0a4d-4e8b-9c11-5d6e7f8a9b0c\",\"status\":\"APPLIED\",\"version\":4}");
        ConfigExchange.Reply otherError = ConfigExchange.parseReply(
                "{\"id\":\"aaaaaaaa-0a4d-4e8b-9c11-5d6e7f8a9b0c\",\"status\":\"ERROR\",\"version\":4,\"error\":\"INVALID\"}");

        assertNull("APPLIED с чужим id не подтверждает", ConfigExchange.decide(ID, 4L, other));
        assertNull("ERROR с чужим id не ломает ожидание", ConfigExchange.decide(ID, 4L, otherError));
    }

    @Test
    public void nothingPendingMeansEveryReplyIsIgnored() {
        ConfigExchange.Reply applied = ConfigExchange.parseReply("{\"id\":\"" + ID + "\",\"status\":\"APPLIED\",\"version\":4}");

        assertNull(ConfigExchange.decide(null, 4L, applied));
        assertNull(ConfigExchange.decide("", 4L, applied));
        assertNull(ConfigExchange.decide(ID, 4L, null));
    }

    @Test
    public void errorReplyForThePendingRequestGivesErrorWithAPlainRussianReason() {
        ConfigExchange.Reply denied = ConfigExchange.parseReply(
                "{\"id\":\"" + ID + "\",\"status\":\"ERROR\",\"version\":3,\"error\":\"DENIED\"}");

        ConfigExchange.Decision decision = ConfigExchange.decide(ID, 4L, denied);

        assertNotNull(decision);
        assertEquals(ConfigSyncState.ERROR, decision.state);
        assertEquals("DENIED", decision.errorClass);
        assertTrue(decision.errorText.contains("администратором"));
    }

    @Test
    public void everyErrorClassOfTheSpecHasItsOwnRussianText() {
        String conflict = ConfigExchange.errorText(ConfigExchange.ERR_VERSION_CONFLICT);
        String invalid = ConfigExchange.errorText(ConfigExchange.ERR_INVALID);
        String denied = ConfigExchange.errorText(ConfigExchange.ERR_DENIED);
        String storage = ConfigExchange.errorText(ConfigExchange.ERR_STORAGE);

        assertTrue(conflict.contains("новая версия") || conflict.contains("новее") || conflict.contains("более новая"));
        assertTrue(invalid.contains("недопустим"));
        assertTrue(denied.contains("администратором"));
        assertTrue(storage.contains("хранилища"));
        assertEquals("тексты различаются", 4, new TreeSet<>(Arrays.asList(conflict, invalid, denied, storage)).size());
        for (String text : new String[]{conflict, invalid, denied, storage}) {
            assertFalse("класс в тексте не светится латиницей-константой: " + text, text.matches(".*[A-Z]{4,}.*"));
        }
    }

    @Test
    public void unknownOrMissingErrorClassIsStillReportedAsAnError() {
        assertTrue(ConfigExchange.errorText("SOMETHING_NEW").contains("SOMETHING_NEW"));
        assertFalse(ConfigExchange.errorText(null).isEmpty());
        assertFalse(ConfigExchange.errorText("").isEmpty());

        ConfigExchange.Reply noClass = ConfigExchange.parseReply("{\"id\":\"" + ID + "\",\"status\":\"ERROR\",\"version\":3}");
        ConfigExchange.Decision decision = ConfigExchange.decide(ID, 4L, noClass);
        assertNotNull("ERROR без класса всё равно ERROR, а не тихий APPLIED", decision);
        assertEquals(ConfigSyncState.ERROR, decision.state);
    }
}
