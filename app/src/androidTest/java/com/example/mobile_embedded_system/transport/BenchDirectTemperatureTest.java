package com.example.mobile_embedded_system.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

@RunWith(AndroidJUnit4.class)
public class BenchDirectTemperatureTest {
    @Test
    public void fragmentedAndCoalescedFramesOnDirectThermometer() throws Exception {
        String argument = InstrumentationRegistry.getArguments().getString("benchDirectPort");
        assumeTrue("Pass the loopback forwarding port as benchDirectPort", argument != null);
        int port = Integer.parseInt(argument);
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 3000);
            socket.setSoTimeout(3000);
            DataInputStream input = new DataInputStream(socket.getInputStream());
            DataOutputStream output = new DataOutputStream(socket.getOutputStream());

            byte[] sample = frame(request("sample"));
            output.write(sample, 0, 1);
            output.flush();
            output.write(sample, 1, 8);
            output.flush();
            output.write(sample, 9, sample.length - 9);
            output.flush();
            JSONObject value = reply(input);
            assertEquals(21.5, value.getDouble("celsius"), 0.001);
            assertEquals(5, value.getInt("seconds"));

            byte[] period = frame(request("period").put("version", 1).put("seconds", 9));
            byte[] rest = frame(request("RETURN"));
            ByteArrayOutputStream batch = new ByteArrayOutputStream();
            batch.write(period);
            batch.write(rest);
            output.write(batch.toByteArray());
            output.flush();

            JSONObject configured = reply(input);
            assertEquals("applied", configured.getString("status"));
            assertEquals(1, configured.getInt("version"));
            assertEquals(9, configured.getInt("seconds"));
            assertTrue(reply(input).getBoolean("returned"));
        }
    }

    private static JSONObject request(String operation) throws Exception {
        return new JSONObject().put("id", UUID.randomUUID().toString()).put("op", operation)
                .put("from", "bench-app").put("to", "temperature");
    }

    private static byte[] frame(JSONObject request) throws Exception {
        byte[] payload = request.toString().getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream framed = new DataOutputStream(bytes)) {
            framed.writeShort(payload.length);
            framed.write(payload);
        }
        return bytes.toByteArray();
    }

    private static JSONObject reply(DataInputStream input) throws Exception {
        int length = input.readUnsignedShort();
        assertTrue("Unexpected response length", length > 0 && length <= 1024);
        byte[] payload = new byte[length];
        input.readFully(payload);
        return new JSONObject(new String(payload, StandardCharsets.UTF_8));
    }
}
