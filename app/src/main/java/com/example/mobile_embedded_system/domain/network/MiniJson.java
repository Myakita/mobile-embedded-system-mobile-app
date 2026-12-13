package com.example.mobile_embedded_system.domain.network;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Минимальный строгий разбор JSON без Android-зависимостей (org.json в JVM-тестах заглушка). Нужен для ответов
 * конфигурации и для проверки набора ключей запроса. Значения: объект {@code Map<String,Object>} (порядок ключей
 * сохраняется), массив {@code List<Object>}, строка, {@code Long} для целых, {@code Double} для остальных чисел,
 * {@code Boolean}, {@link #NULL} для null. Любое отклонение от JSON (хвост после значения, запятая в конце,
 * неэкранированный управляющий символ) даёт {@link IllegalArgumentException}.
 */
final class MiniJson {

    /** Значение JSON null (настоящий null оставлен для «нет ключа»). */
    static final Object NULL = new Object() {
        @Override public String toString() {
            return "null";
        }
    };

    private static final int MAX_DEPTH = 32;

    private final String s;
    private int pos;

    private MiniJson(String s) {
        this.s = s;
    }

    static Object parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("нет текста");
        }
        MiniJson p = new MiniJson(text);
        p.skipWs();
        Object value = p.value(0);
        p.skipWs();
        if (p.pos != p.s.length()) {
            throw p.error("лишние символы после значения");
        }
        return value;
    }

    private IllegalArgumentException error(String what) {
        return new IllegalArgumentException("JSON: " + what + " (позиция " + pos + ")");
    }

    private void skipWs() {
        while (pos < s.length()) {
            char c = s.charAt(pos);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                pos++;
            } else {
                break;
            }
        }
    }

    private Object value(int depth) {
        if (depth > MAX_DEPTH) {
            throw error("слишком глубокая вложенность");
        }
        if (pos >= s.length()) {
            throw error("неожиданный конец текста");
        }
        char c = s.charAt(pos);
        switch (c) {
            case '{':
                return object(depth);
            case '[':
                return array(depth);
            case '"':
                return string();
            case 't':
                return literal("true", Boolean.TRUE);
            case 'f':
                return literal("false", Boolean.FALSE);
            case 'n':
                return literal("null", NULL);
            default:
                if (c == '-' || (c >= '0' && c <= '9')) {
                    return number();
                }
                throw error("неожиданный символ '" + c + "'");
        }
    }

    private Object literal(String word, Object result) {
        if (!s.startsWith(word, pos)) {
            throw error("ожидалось " + word);
        }
        pos += word.length();
        return result;
    }

    private Map<String, Object> object(int depth) {
        Map<String, Object> map = new LinkedHashMap<>();
        pos++; // {
        skipWs();
        if (peek() == '}') {
            pos++;
            return map;
        }
        while (true) {
            skipWs();
            if (peek() != '"') {
                throw error("ожидался ключ-строка");
            }
            String key = string();
            skipWs();
            if (peek() != ':') {
                throw error("ожидалось ':'");
            }
            pos++;
            skipWs();
            map.put(key, value(depth + 1));
            skipWs();
            char c = peek();
            pos++;
            if (c == '}') {
                return map;
            }
            if (c != ',') {
                throw error("ожидалось ',' или '}'");
            }
        }
    }

    private List<Object> array(int depth) {
        List<Object> list = new ArrayList<>();
        pos++; // [
        skipWs();
        if (peek() == ']') {
            pos++;
            return list;
        }
        while (true) {
            skipWs();
            list.add(value(depth + 1));
            skipWs();
            char c = peek();
            pos++;
            if (c == ']') {
                return list;
            }
            if (c != ',') {
                throw error("ожидалось ',' или ']'");
            }
        }
    }

    /** Текущий символ; на конце текста бросает исключение. */
    private char peek() {
        if (pos >= s.length()) {
            throw error("неожиданный конец текста");
        }
        return s.charAt(pos);
    }

    private String string() {
        pos++; // открывающая кавычка
        StringBuilder sb = new StringBuilder();
        while (true) {
            if (pos >= s.length()) {
                throw error("строка не закрыта");
            }
            char c = s.charAt(pos++);
            if (c == '"') {
                return sb.toString();
            }
            if (c < ' ') {
                throw error("управляющий символ в строке");
            }
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            if (pos >= s.length()) {
                throw error("строка не закрыта");
            }
            char e = s.charAt(pos++);
            switch (e) {
                case '"': sb.append('"'); break;
                case '\\': sb.append('\\'); break;
                case '/': sb.append('/'); break;
                case 'b': sb.append('\b'); break;
                case 'f': sb.append('\f'); break;
                case 'n': sb.append('\n'); break;
                case 'r': sb.append('\r'); break;
                case 't': sb.append('\t'); break;
                case 'u':
                    if (pos + 4 > s.length()) {
                        throw error("обрезанная \\u-последовательность");
                    }
                    int code = 0;
                    for (int i = 0; i < 4; i++) {
                        int d = Character.digit(s.charAt(pos + i), 16);
                        if (d < 0) {
                            throw error("неверная \\u-последовательность");
                        }
                        code = code * 16 + d;
                    }
                    pos += 4;
                    sb.append((char) code);
                    break;
                default:
                    throw error("неверная escape-последовательность");
            }
        }
    }

    private Object number() {
        int start = pos;
        if (s.charAt(pos) == '-') {
            pos++;
        }
        int digitsStart = pos;
        while (pos < s.length() && Character.isDigit(s.charAt(pos)) && s.charAt(pos) < 128) {
            pos++;
        }
        if (pos == digitsStart) {
            throw error("ожидалась цифра");
        }
        if (s.charAt(digitsStart) == '0' && pos - digitsStart > 1) {
            throw error("ведущий ноль");
        }
        boolean integer = true;
        if (pos < s.length() && s.charAt(pos) == '.') {
            integer = false;
            pos++;
            int fracStart = pos;
            while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                pos++;
            }
            if (pos == fracStart) {
                throw error("ожидалась цифра после точки");
            }
        }
        if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
            integer = false;
            pos++;
            if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) {
                pos++;
            }
            int expStart = pos;
            while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                pos++;
            }
            if (pos == expStart) {
                throw error("ожидалась цифра порядка");
            }
        }
        String text = s.substring(start, pos);
        try {
            return integer ? (Object) Long.valueOf(text) : (Object) Double.valueOf(text);
        } catch (NumberFormatException e) {
            // целое вне диапазона long: числом для нас не считается
            throw error("число вне диапазона");
        }
    }
}
