package com.example.mobile_embedded_system.data.model;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ACK и WIPE по общим векторам protocol/vectors: фабрики собирают ровно те байты, что в векторах, разбор
 * возвращает поля, токен раскладывается в latitudeE7 (младшие 32 бита) и longitudeE7 (старшие 32 бита).
 */
public class LMashAckWipeVectorsTest {

    private static String text(String relativePath) throws IOException {
        String dir = System.getProperty("protocolVectors");
        assertNotNull("Не задано системное свойство protocolVectors", dir);
        return new String(Files.readAllBytes(new File(dir, relativePath).toPath()), StandardCharsets.UTF_8);
    }

    private static byte[] wire(String relativePath) throws IOException {
        Matcher m = Pattern.compile("\"wireHex\"\\s*:\\s*\"([0-9a-fA-F]+)\"").matcher(text(relativePath));
        assertTrue(relativePath + ": нет wireHex", m.find());
        String hex = m.group(1);
        byte[] bytes = new byte[hex.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return bytes;
    }

    private static long number(String relativePath, String key) throws IOException {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*(-?\\d+)").matcher(text(relativePath));
        assertTrue(relativePath + ": нет поля " + key, m.find());
        return Long.parseLong(m.group(1));
    }

    private void assertAckVector(String file, int expectedResult) throws IOException {
        byte[] wire = wire(file);
        assertNull(file, LMashPayload.wireError(wire));

        LMashPayload parsed = LMashPayload.fromBytes(wire);
        assertTrue(file, parsed.isAck());
        assertTrue(file, parsed.isTelemetry());
        assertEquals(file, number(file, "latitudeE7"), parsed.getAckedSequence());
        assertEquals(file, expectedResult, parsed.getAckResult());

        LMashPayload built = LMashPayload.createAck(
                number(file, "sequence"), number(file, "timestamp"), number(file, "deviceSerial"),
                number(file, "userId"), number(file, "destinationId"), number(file, "latitudeE7"), expectedResult);
        assertArrayEquals(file + ": фабрика даёт байты вектора", wire, built.toBytes());
        assertEquals(parsed, built);
        assertEquals(LMashPayload.FLAG_ACK, built.getFlags());
        assertEquals(LMashPayload.CMD_NONE, built.getCommandType());
    }

    @Test
    public void ackAcceptedVector() throws IOException {
        assertAckVector("ack-v1.json", LMashPayload.ACK_ACCEPTED);
    }

    @Test
    public void ackReceivedVector() throws IOException {
        assertAckVector("ack-received-v1.json", LMashPayload.ACK_RECEIVED);
    }

    @Test
    public void ackRejectedVector() throws IOException {
        assertAckVector("ack-rejected-v1.json", LMashPayload.ACK_REJECTED);
    }

    @Test
    public void ackConstantsMatchTheSpec() {
        assertEquals(0, LMashPayload.ACK_ACCEPTED);
        assertEquals(1, LMashPayload.ACK_REJECTED);
        assertEquals(2, LMashPayload.ACK_RECEIVED);
        assertEquals(0x40, LMashPayload.FLAG_ACK);
        assertEquals(0x80, LMashPayload.FLAG_CHECK_IN_RESPONSE);
        assertEquals(4, LMashPayload.CMD_WIPE);
    }

    @Test
    public void plainTelemetryAndCheckInResponseAreNotAck() throws IOException {
        assertFalse(LMashPayload.fromBytes(wire("telemetry-v1.json")).isAck());

        LMashPayload checkInResponse = LMashPayload.fromBytes(wire("telemetry-check-in-response-v1.json"));
        assertEquals(LMashPayload.FLAG_CHECK_IN_RESPONSE, checkInResponse.getFlags());
        assertFalse("0x80 не ACK", checkInResponse.isAck());
    }

    @Test
    public void commandWithTheAckBitAndFrameWithBothBitsAreNotAck() throws IOException {
        LMashPayload command = LMashPayload.fromBytes(wire("command-wipe-v1.json"));
        command.setFlags(LMashPayload.FLAG_ACK);
        assertFalse("ACK только у телеметрии", command.isAck());

        LMashPayload both = LMashPayload.createAck(1, 1, 2, 3, 4, 5, LMashPayload.ACK_ACCEPTED);
        both.setFlags(LMashPayload.FLAG_ACK | LMashPayload.FLAG_CHECK_IN_RESPONSE);
        assertFalse("оба бита вместе: нарушение формата", both.isAck());
    }

    @Test
    public void ackedSequenceAndResultAreUnsigned32Bit() {
        LMashPayload ack = LMashPayload.createAck(1, 1, 2, 3, 4, 0xFFFFFFFFL, LMashPayload.ACK_RECEIVED);

        assertEquals(0xFFFFFFFFL, ack.getAckedSequence());
        assertEquals(-1, ack.getLatitudeE7());
        LMashPayload parsed = LMashPayload.fromBytes(ack.toBytes());
        assertEquals(0xFFFFFFFFL, parsed.getAckedSequence());

        parsed.setLongitudeE7(-1);
        assertEquals("результат читается как uint32", 0xFFFFFFFFL, parsed.getAckResult());
    }

    @Test
    public void wipeVectorIsBuiltFromTheTokenAndReadBack() throws IOException {
        String file = "command-wipe-v1.json";
        Matcher tokenField = Pattern.compile("\"token\"\\s*:\\s*(\\d+)").matcher(text("wipe/wipe-token-v1.json"));
        assertTrue("нет token", tokenField.find());
        long token = Long.parseUnsignedLong(tokenField.group(1));
        byte[] wire = wire(file);

        LMashPayload built = LMashPayload.createWipe(number(file, "sequence"), number(file, "timestamp"),
                number(file, "deviceSerial"), number(file, "userId"), number(file, "destinationId"), token);

        assertArrayEquals("токен из wipe-token-v1 лежит в кадре command-wipe-v1", wire, built.toBytes());
        assertTrue(built.isCommand());
        assertEquals(LMashPayload.CMD_WIPE, built.getCommandType());
        assertEquals("младшие 32 бита в latitudeE7", number(file, "latitudeE7"), built.getLatitudeE7());
        assertEquals("старшие 32 бита в longitudeE7", number(file, "longitudeE7"), built.getLongitudeE7());

        LMashPayload parsed = LMashPayload.fromBytes(wire);
        assertEquals(token, parsed.getWipeToken());
        assertEquals(token, LMashPayload.wipeTokenOf(parsed.getLatitudeE7(), parsed.getLongitudeE7()));
        assertFalse("WIPE не ACK", parsed.isAck());
    }

    @Test
    public void tokenLayoutKeepsAllSixtyFourBitsIncludingNegativeHalves() {
        long[] tokens = {0L, 1L, -1L, Long.MIN_VALUE, 0x00000000FFFFFFFFL, 0xFFFFFFFF00000000L, 0x0123456789ABCDEFL};
        for (long token : tokens) {
            LMashPayload wipe = LMashPayload.createWipe(1, 1, 2, 3, 4, token);
            LMashPayload back = LMashPayload.fromBytes(wipe.toBytes());
            assertEquals(Long.toHexString(token), token, back.getWipeToken());
        }
        assertEquals((int) 0x89ABCDEFL, LMashPayload.createWipe(1, 1, 2, 3, 4, 0x0123456789ABCDEFL).getLatitudeE7());
        assertEquals(0x01234567, LMashPayload.createWipe(1, 1, 2, 3, 4, 0x0123456789ABCDEFL).getLongitudeE7());
    }
}
