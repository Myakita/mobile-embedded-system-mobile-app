package com.example.mobile_embedded_system.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

public class DirectEndpointTest {

    @Test
    public void hostAndPortAreParsed() {
        DirectEndpoint endpoint = DirectEndpoint.parse("192.168.4.1:9000");
        assertEquals("192.168.4.1", endpoint.getHost());
        assertEquals(9000, endpoint.getPort());
    }

    @Test
    public void hostOnlyUsesDefaultEdgePort() {
        DirectEndpoint endpoint = DirectEndpoint.parse("192.168.4.1");
        assertEquals("192.168.4.1", endpoint.getHost());
        assertEquals(DirectConnectionManager.DEFAULT_EDGE_PORT, endpoint.getPort());
    }

    @Test
    public void emptyOrNullIsRejected() {
        assertEquals("Введите адрес Edge-терминала", rejectionMessage(""));
        assertEquals("Введите адрес Edge-терминала", rejectionMessage(null));
    }

    @Test
    public void whitespaceInsideIsRejected() {
        assertEquals("Адрес не должен содержать пробелов", rejectionMessage("192.168.4.1 :9000"));
    }

    @Test
    public void emptyHostIsRejected() {
        assertEquals("Не указан хост", rejectionMessage(":9000"));
    }

    @Test
    public void twoColonsAreRejected() {
        assertEquals("Адрес должен быть вида host:port", rejectionMessage("192.168.4.1:9000:1"));
    }

    @Test
    public void nonNumericPortIsRejected() {
        assertEquals("Порт должен быть числом", rejectionMessage("192.168.4.1:abc"));
        assertEquals("Порт должен быть числом", rejectionMessage("192.168.4.1:"));
        assertEquals("Порт должен быть числом", rejectionMessage("192.168.4.1:+9000"));
    }

    @Test
    public void portOutOfRangeIsRejected() {
        assertEquals("Порт должен быть от 1 до 65535", rejectionMessage("192.168.4.1:0"));
        assertEquals("Порт должен быть от 1 до 65535", rejectionMessage("192.168.4.1:65536"));
        assertEquals("Порт должен быть от 1 до 65535", rejectionMessage("192.168.4.1:99999999999"));
    }

    @Test
    public void portBoundariesAreAccepted() {
        assertEquals(1, DirectEndpoint.parse("192.168.4.1:1").getPort());
        assertEquals(65535, DirectEndpoint.parse("192.168.4.1:65535").getPort());
    }

    private static String rejectionMessage(String text) {
        try {
            DirectEndpoint.parse(text);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        fail("адрес принят, хотя должен быть отклонён: " + text);
        return null;
    }
}
