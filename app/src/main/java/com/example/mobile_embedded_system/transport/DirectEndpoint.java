package com.example.mobile_embedded_system.transport;

/**
 * Адрес Edge-терминала для прямого Wi-Fi: {@code host:port} или только {@code host} (тогда порт
 * {@link DirectConnectionManager#DEFAULT_EDGE_PORT}). Текст оператора разбирается здесь, а не в диалоге,
 * чтобы правила разбора проверял юнит-тест.
 */
public final class DirectEndpoint {

    private static final int MIN_PORT = 1;
    private static final int MAX_PORT = 65535;

    private final String host;
    private final int port;

    private DirectEndpoint(String host, int port) {
        this.host = host;
        this.port = port;
    }

    /**
     * @throws IllegalArgumentException с текстом для оператора, если адрес не разобрать
     */
    public static DirectEndpoint parse(String text) {
        if (text == null || text.isEmpty()) {
            throw new IllegalArgumentException("Введите адрес Edge-терминала");
        }
        if (containsWhitespace(text)) {
            throw new IllegalArgumentException("Адрес не должен содержать пробелов");
        }
        int colon = text.indexOf(':');
        if (colon < 0) {
            return new DirectEndpoint(text, DirectConnectionManager.DEFAULT_EDGE_PORT);
        }
        if (text.indexOf(':', colon + 1) >= 0) {
            throw new IllegalArgumentException("Адрес должен быть вида host:port");
        }
        String host = text.substring(0, colon);
        if (host.isEmpty()) {
            throw new IllegalArgumentException("Не указан хост");
        }
        return new DirectEndpoint(host, parsePort(text.substring(colon + 1)));
    }

    public String getHost() {
        return host;
    }

    public int getPort() {
        return port;
    }

    private static boolean containsWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static int parsePort(String text) {
        if (!text.matches("[0-9]+")) {
            throw new IllegalArgumentException("Порт должен быть числом");
        }
        int port;
        try {
            port = Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Порт должен быть от 1 до 65535");
        }
        if (port < MIN_PORT || port > MAX_PORT) {
            throw new IllegalArgumentException("Порт должен быть от 1 до 65535");
        }
        return port;
    }
}
