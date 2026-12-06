package com.example.mobile_embedded_system.data.model;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Проверка кодека LMash по общим векторам протокола из protocol/vectors.
 * Каталог передаётся системным свойством protocolVectors (app/build.gradle.kts).
 */
public class ProtocolVectorsTest {

    private static File vectorsDir() {
        String path = System.getProperty("protocolVectors");
        assertNotNull("Не задано системное свойство protocolVectors", path);
        return new File(path);
    }

    private static File[] jsonFiles(File dir) {
        File[] files = dir.listFiles((d, name) -> name.endsWith(".json"));
        assertNotNull("Нет каталога " + dir, files);
        Arrays.sort(files);
        return files;
    }

    private static String readField(File file, String key) throws IOException {
        String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("\"" + key + "\"\\s*:\\s*\"([^\"]*)\"").matcher(text);
        assertTrue(file.getName() + ": нет поля " + key, matcher.find());
        return matcher.group(1);
    }

    private static byte[] hex(String value) {
        assertEquals(0, value.length() % 2);
        byte[] bytes = new byte[value.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(value.substring(2 * i, 2 * i + 2), 16);
        }
        return bytes;
    }

    @Test
    public void rootVectorsPassWireCheckAndRoundTrip() throws IOException {
        File[] files = jsonFiles(vectorsDir());
        assertTrue("Ожидалось не меньше 4 корневых векторов LMash", files.length >= 4);
        for (File file : files) {
            byte[] wire = hex(readField(file, "wireHex"));
            assertNull(file.getName(), LMashPayload.wireError(wire));
            assertArrayEquals(file.getName(), wire, LMashPayload.fromBytes(wire).toBytes());
        }
    }

    @Test
    public void errorVectorsGiveTheClassFromFile() throws IOException {
        File[] files = jsonFiles(new File(vectorsDir(), "lmash-errors"));
        assertTrue("Ожидалось не меньше 5 векторов ошибок", files.length >= 5);
        for (File file : files) {
            byte[] wire = hex(readField(file, "wireHex"));
            assertEquals(file.getName(), readField(file, "error"), LMashPayload.wireError(wire));
        }
    }
}
