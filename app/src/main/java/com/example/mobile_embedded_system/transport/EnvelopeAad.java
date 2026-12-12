package com.example.mobile_embedded_system.transport;

import com.example.mobile_embedded_system.security.CryptoErrorCode;
import com.example.mobile_embedded_system.security.CryptoException;
import com.example.mobile_embedded_system.security.KeyStoreManager;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Сборка и разбор конверта MQTT-кадров с привязкой к топику (protocol/spec/envelope-v1.md, «Привязка AAD»).
 *
 * <p>Конверт: {@code [flag][keyId LE 8][ivLen][iv][шифротекст + тег]}. Флаг {@code 0x01}: AAD пуст (так шифрует
 * прямой канал, и так же принимается MQTT-кадр старого отправителя). Флаг {@code 0x03}: AAD = байты конверта 0..9
 * ({@code flag}, {@code keyId}, {@code ivLen}) ‖ UTF-8 «хвост топика», пять последних уровней
 * {@code <message_type>/to/<DEST16>/from/<SRC16>}. Кадр, переадресованный в другой топик, не сходится по тегу.
 * Хвост не зависит от пути иерархии. MQTT-отправитель всегда шлёт {@code 0x03}.
 */
final class EnvelopeAad {

    /** Конверт с пустым AAD. */
    static final byte FLAG_PLAIN = 0x01;
    /** Конверт, AAD которого привязан к заголовку и хвосту топика. */
    static final byte FLAG_BOUND = 0x03;

    /** {@code flag} + {@code keyId}. */
    static final int KEY_HEADER_SIZE = 1 + Long.BYTES;
    /** {@code flag} + {@code keyId} + {@code ivLen}: то, что входит в AAD. */
    static final int AAD_HEADER_SIZE = KEY_HEADER_SIZE + 1;
    /** Длина IV всех профилей конверта v1. */
    static final int IV_LENGTH = 12;

    private static final int TAIL_LEVELS = 5;
    private static final byte[] NO_AAD = new byte[0];

    private EnvelopeAad() {
    }

    /**
     * Пять последних уровней топика или null, если в нём меньше пяти уровней (такой кадр под привязку не подходит).
     */
    static String topicTail(String topic) {
        if (topic == null) {
            return null;
        }
        String[] levels = topic.split("/", -1);
        if (levels.length < TAIL_LEVELS) {
            return null;
        }
        StringBuilder tail = new StringBuilder();
        for (int i = levels.length - TAIL_LEVELS; i < levels.length; i++) {
            if (tail.length() > 0) {
                tail.append('/');
            }
            tail.append(levels[i]);
        }
        return tail.toString();
    }

    /** AAD для флага {@code 0x03}: первые десять байт конверта и хвост топика в UTF-8. */
    static byte[] boundAad(byte[] header10, String topicTail) {
        byte[] tail = topicTail.getBytes(StandardCharsets.UTF_8);
        byte[] aad = new byte[AAD_HEADER_SIZE + tail.length];
        System.arraycopy(header10, 0, aad, 0, AAD_HEADER_SIZE);
        System.arraycopy(tail, 0, aad, AAD_HEADER_SIZE, tail.length);
        return aad;
    }

    /**
     * Шифрует кадр ключом (networkId, keyId) и собирает конверт {@code 0x03} для этого топика.
     *
     * @throws IllegalArgumentException в топике меньше пяти уровней
     * @throws CryptoException          ключа нет или шифрование не удалось
     */
    static byte[] seal(KeyStoreManager keys, String networkId, long keyId, byte[] plaintext, String topic)
            throws CryptoException {
        String tail = topicTail(topic);
        if (tail == null) {
            throw new IllegalArgumentException("в топике меньше пяти уровней: " + topic);
        }
        ByteBuffer header = ByteBuffer.allocate(AAD_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN);
        header.put(FLAG_BOUND).putLong(keyId).put((byte) IV_LENGTH);
        byte[] encrypted = keys.encrypt(networkId, keyId, plaintext, boundAad(header.array(), tail));
        if (encrypted.length < 1 || (encrypted[0] & 0xFF) != IV_LENGTH) {
            // AAD уже посчитан с ivLen = 12: другой IV дал бы конверт, который никто не расшифрует
            throw new CryptoException(CryptoErrorCode.UNSUPPORTED_CRYPTO, "Длина IV профиля не равна " + IV_LENGTH);
        }
        ByteBuffer envelope = ByteBuffer.allocate(KEY_HEADER_SIZE + encrypted.length).order(ByteOrder.LITTLE_ENDIAN);
        envelope.put(FLAG_BOUND).putLong(keyId).put(encrypted);
        return envelope.array();
    }

    /** keyId из заголовка конверта (байты 1..8, little-endian). Длина проверена вызывающим. */
    static long keyIdOf(byte[] envelope) {
        return ByteBuffer.wrap(envelope, 1, Long.BYTES).order(ByteOrder.LITTLE_ENDIAN).getLong();
    }

    /**
     * Разбирает и расшифровывает конверт по паре (networkId, keyId из заголовка). Флаг {@code 0x01}: пустой AAD;
     * {@code 0x03}: AAD по заголовку и хвосту реального топика.
     *
     * @throws CryptoException DECRYPTION_FAILED: короткий конверт или неизвестный флаг; AUTHENTICATION_FAILED:
     *                         тег не сошёлся (в том числе кадр пришёл не в тот топик); прочие коды от хранилища ключей
     */
    static byte[] open(KeyStoreManager keys, String networkId, byte[] envelope, String topic) throws CryptoException {
        if (envelope == null || envelope.length < AAD_HEADER_SIZE) {
            throw new CryptoException(CryptoErrorCode.DECRYPTION_FAILED, "Конверт короче заголовка");
        }
        byte flag = envelope[0];
        byte[] aad;
        if (flag == FLAG_PLAIN) {
            aad = NO_AAD;
        } else if (flag == FLAG_BOUND) {
            String tail = topicTail(topic);
            if (tail == null) {
                throw new CryptoException(CryptoErrorCode.AUTHENTICATION_FAILED, "У топика нет хвоста для привязки AAD");
            }
            aad = boundAad(envelope, tail);
        } else {
            throw new CryptoException(CryptoErrorCode.DECRYPTION_FAILED, "Неизвестный флаг конверта: " + (flag & 0xFF));
        }
        byte[] body = new byte[envelope.length - KEY_HEADER_SIZE];
        System.arraycopy(envelope, KEY_HEADER_SIZE, body, 0, body.length);
        return keys.decrypt(networkId, keyIdOf(envelope), body, aad);
    }
}
