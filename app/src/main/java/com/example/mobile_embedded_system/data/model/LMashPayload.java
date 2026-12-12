package com.example.mobile_embedded_system.data.model;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;

/**
 * Парсер и сериализатор бинарного протокола LMash_Payload_t (54 байта, Little-Endian).
 */
public class LMashPayload {

    public static final int PAYLOAD_SIZE = 54;

    public static final int MSG_TELEMETRY = 0;
    public static final int MSG_COMMAND   = 1;

    public static final int CMD_NONE      = 0;
    public static final int CMD_CHECK_IN  = 1;
    public static final int CMD_HOLD      = 2;
    public static final int CMD_RETURN    = 3;
    /** Удалённое стирание; токен лежит в latitudeE7 (младшие 32 бита) и longitudeE7 (старшие 32 бита). */
    public static final int CMD_WIPE      = 4;

    /** Бит flags: сообщение — ACK (подтверждение приказа), см. protocol/spec/lmash-v1.md. */
    public static final int FLAG_ACK = 0x40;
    /** Бит flags: ответ на CHECK_IN. С {@link #FLAG_ACK} в одном сообщении не используется. */
    public static final int FLAG_CHECK_IN_RESPONSE = 0x80;

    /** Результат ACK: человек принял приказ. */
    public static final int ACK_ACCEPTED = 0;
    /** Результат ACK: приказ отклонён (или токен стирания не подошёл). */
    public static final int ACK_REJECTED = 1;
    /** Результат ACK: кадр получен, решения человека ещё нет. */
    public static final int ACK_RECEIVED = 2;

    private int version;
    private int messageType;
    private int commandType;
    private int flags;
    private int ttl;

    private long sequence;
    private long timestamp;

    private long deviceSerial;
    private long userId;
    private long destinationId;

    private short temperatureX100;
    private int pulseBpm;
    private int pressureSys;
    private int pressureDia;

    private int latitudeE7;
    private int longitudeE7;
    private int headingCdeg;
    private int positionQuality;

    public LMashPayload() {
        this.version = 1;
        this.ttl = 4;
    }

    public static LMashPayload fromBytes(byte[] bytes) {
        if (bytes == null || bytes.length < PAYLOAD_SIZE) {
            throw new IllegalArgumentException("Payload array is invalid or smaller than " + PAYLOAD_SIZE + " bytes");
        }

        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        buffer.order(ByteOrder.LITTLE_ENDIAN);

        LMashPayload payload = new LMashPayload();

        payload.version = buffer.get() & 0xFF;
        payload.messageType = buffer.get() & 0xFF;
        payload.commandType = buffer.get() & 0xFF;
        payload.flags = buffer.get() & 0xFF;
        payload.ttl = buffer.get() & 0xFF;

        payload.sequence = buffer.getInt() & 0xFFFFFFFFL;
        payload.timestamp = buffer.getInt() & 0xFFFFFFFFL;

        payload.deviceSerial = buffer.getLong();
        payload.userId = buffer.getLong();
        payload.destinationId = buffer.getLong();

        payload.temperatureX100 = buffer.getShort();
        payload.pulseBpm = buffer.getShort() & 0xFFFF;
        payload.pressureSys = buffer.get() & 0xFF;
        payload.pressureDia = buffer.get() & 0xFF;

        payload.latitudeE7 = buffer.getInt();
        payload.longitudeE7 = buffer.getInt();
        payload.headingCdeg = buffer.getShort() & 0xFFFF;
        payload.positionQuality = buffer.get() & 0xFF;

        return payload;
    }

    /**
     * Проверка открытого кадра перед fromBytes: возвращает класс ошибки или null, если кадр годен.
     * Порядок проверок: длина, версия, тип.
     */
    public static String wireError(byte[] bytes) {
        if (bytes == null || bytes.length != PAYLOAD_SIZE) {
            return "BAD_LENGTH";
        }
        if ((bytes[0] & 0xFF) != 1) {
            return "UNSUPPORTED_VERSION";
        }
        if ((bytes[1] & 0xFF) > MSG_COMMAND) {
            return "UNKNOWN_MESSAGE_TYPE";
        }
        return null;
    }

    public byte[] toBytes() {
        ByteBuffer buffer = ByteBuffer.allocate(PAYLOAD_SIZE);
        buffer.order(ByteOrder.LITTLE_ENDIAN);

        buffer.put((byte) (version & 0xFF));
        buffer.put((byte) (messageType & 0xFF));
        buffer.put((byte) (commandType & 0xFF));
        buffer.put((byte) (flags & 0xFF));
        buffer.put((byte) (ttl & 0xFF));

        buffer.putInt((int) (sequence & 0xFFFFFFFFL));
        buffer.putInt((int) (timestamp & 0xFFFFFFFFL));

        buffer.putLong(deviceSerial);
        buffer.putLong(userId);
        buffer.putLong(destinationId);

        buffer.putShort(temperatureX100);
        buffer.putShort((short) (pulseBpm & 0xFFFF));
        buffer.put((byte) (pressureSys & 0xFF));
        buffer.put((byte) (pressureDia & 0xFF));

        buffer.putInt(latitudeE7);
        buffer.putInt(longitudeE7);
        buffer.putShort((short) (headingCdeg & 0xFFFF));
        buffer.put((byte) (positionQuality & 0xFF));

        return buffer.array();
    }

    public static LMashPayload createCommand(
            long sequence,
            long timestamp,
            long deviceSerial,
            long userId,
            long destinationId,
            int commandType
    ) {
        LMashPayload payload = new LMashPayload();
        payload.version = 1;
        payload.messageType = MSG_COMMAND;
        payload.commandType = commandType;
        payload.flags = 0;
        payload.ttl = 4;
        payload.sequence = sequence;
        payload.timestamp = timestamp;
        payload.deviceSerial = deviceSerial;
        payload.userId = userId;
        payload.destinationId = destinationId;
        return payload;
    }

    /**
     * ACK устройства командиру (protocol/spec/lmash-v1.md, «Подтверждение приказа»): TELEMETRY с битом
     * {@link #FLAG_ACK}, позиция не используется, в latitudeE7 лежит sequence подтверждаемой команды, в
     * longitudeE7 результат.
     *
     * @param sequence         собственный счётчик отправителя
     * @param ackerSerial      серийный номер отвечающего
     * @param ackerUserId      userId отвечающего
     * @param commanderUserId  userId источника команды (поле destinationId)
     * @param ackedSequence    sequence подтверждаемой команды
     * @param result           {@link #ACK_ACCEPTED}, {@link #ACK_REJECTED} или {@link #ACK_RECEIVED}
     */
    public static LMashPayload createAck(
            long sequence,
            long timestamp,
            long ackerSerial,
            long ackerUserId,
            long commanderUserId,
            long ackedSequence,
            int result
    ) {
        LMashPayload payload = new LMashPayload();
        payload.version = 1;
        payload.messageType = MSG_TELEMETRY;
        payload.commandType = CMD_NONE;
        payload.flags = FLAG_ACK;
        payload.ttl = 4;
        payload.sequence = sequence;
        payload.timestamp = timestamp;
        payload.deviceSerial = ackerSerial;
        payload.userId = ackerUserId;
        payload.destinationId = commanderUserId;
        payload.latitudeE7 = (int) (ackedSequence & 0xFFFFFFFFL);
        payload.longitudeE7 = result;
        return payload;
    }

    /**
     * Приказ WIPE: токен получателя раскладывается в поля цели (младшие 32 бита в latitudeE7, старшие в
     * longitudeE7), остальные поля телеметрии равны нулю.
     */
    public static LMashPayload createWipe(
            long sequence,
            long timestamp,
            long deviceSerial,
            long userId,
            long destinationId,
            long wipeToken
    ) {
        LMashPayload payload = createCommand(sequence, timestamp, deviceSerial, userId, destinationId, CMD_WIPE);
        payload.latitudeE7 = (int) wipeToken;
        payload.longitudeE7 = (int) (wipeToken >>> 32);
        return payload;
    }

    /** Собирает 64-битный токен из полей latitudeE7 (младшие 32 бита) и longitudeE7 (старшие 32 бита). */
    public static long wipeTokenOf(int latitudeE7, int longitudeE7) {
        return ((long) longitudeE7 << 32) | (latitudeE7 & 0xFFFFFFFFL);
    }

    /** ACK: телеметрия с битом {@link #FLAG_ACK}. Кадр с обоими битами 0x40 и 0x80 не ACK (нарушение формата). */
    public boolean isAck() {
        return messageType == MSG_TELEMETRY
                && (flags & FLAG_ACK) != 0
                && (flags & FLAG_CHECK_IN_RESPONSE) == 0;
    }

    /** sequence подтверждаемой команды (беззнаковое 32-битное из latitudeE7). Осмысленно только для ACK. */
    public long getAckedSequence() {
        return latitudeE7 & 0xFFFFFFFFL;
    }

    /** Результат ACK (беззнаковое 32-битное из longitudeE7): {@link #ACK_ACCEPTED}, {@link #ACK_REJECTED}, {@link #ACK_RECEIVED}. */
    public long getAckResult() {
        return longitudeE7 & 0xFFFFFFFFL;
    }

    /** Токен WIPE из полей цели. Осмысленно только для команды {@link #CMD_WIPE}. */
    public long getWipeToken() {
        return wipeTokenOf(latitudeE7, longitudeE7);
    }

    public double getTemperatureCelsius() {
        return temperatureX100 / 100.0;
    }

    public double getLatitude() {
        return latitudeE7 / 1e7;
    }

    public double getLongitude() {
        return longitudeE7 / 1e7;
    }

    public double getHeadingDegrees() {
        return headingCdeg / 100.0;
    }

    public String getPressureString() {
        return pressureSys + " / " + pressureDia;
    }

    public boolean isTelemetry() {
        return messageType == MSG_TELEMETRY;
    }

    public boolean isCommand() {
        return messageType == MSG_COMMAND;
    }

    public String getPositionQualityText() {
        switch (positionQuality) {
            case 3:
                return "Хорошее";
            case 2:
                return "Ограниченное";
            case 1:
                return "Низкое";
            case 0:
                return "Недоступно";
            default:
                return "Неизвестно (" + positionQuality + ")";
        }
    }

    public int getVersion() { return version; }
    public void setVersion(int version) { this.version = version; }

    public int getMessageType() { return messageType; }
    public void setMessageType(int messageType) { this.messageType = messageType; }

    public int getCommandType() { return commandType; }
    public void setCommandType(int commandType) { this.commandType = commandType; }

    public int getFlags() { return flags; }
    public void setFlags(int flags) { this.flags = flags; }

    public int getTtl() { return ttl; }
    public void setTtl(int ttl) { this.ttl = ttl; }

    public long getSequence() { return sequence; }
    public void setSequence(long sequence) { this.sequence = sequence; }

    public long getTimestamp() { return timestamp; }
    public void setTimestamp(long timestamp) { this.timestamp = timestamp; }

    public long getDeviceSerial() { return deviceSerial; }
    public void setDeviceSerial(long deviceSerial) { this.deviceSerial = deviceSerial; }

    public long getUserId() { return userId; }
    public void setUserId(long userId) { this.userId = userId; }

    public long getDestinationId() { return destinationId; }
    public void setDestinationId(long destinationId) { this.destinationId = destinationId; }

    public short getTemperatureX100() { return temperatureX100; }
    public void setTemperatureX100(short temperatureX100) { this.temperatureX100 = temperatureX100; }

    public int getPulseBpm() { return pulseBpm; }
    public void setPulseBpm(int pulseBpm) { this.pulseBpm = pulseBpm; }

    public int getPressureSys() { return pressureSys; }
    public void setPressureSys(int pressureSys) { this.pressureSys = pressureSys; }

    public int getPressureDia() { return pressureDia; }
    public void setPressureDia(int pressureDia) { this.pressureDia = pressureDia; }

    public int getLatitudeE7() { return latitudeE7; }
    public void setLatitudeE7(int latitudeE7) { this.latitudeE7 = latitudeE7; }

    public int getLongitudeE7() { return longitudeE7; }
    public void setLongitudeE7(int longitudeE7) { this.longitudeE7 = longitudeE7; }

    public int getHeadingCdeg() { return headingCdeg; }
    public void setHeadingCdeg(int headingCdeg) { this.headingCdeg = headingCdeg; }

    public int getPositionQuality() { return positionQuality; }
    public void setPositionQuality(int positionQuality) { this.positionQuality = positionQuality; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        LMashPayload that = (LMashPayload) o;
        return version == that.version &&
                messageType == that.messageType &&
                commandType == that.commandType &&
                flags == that.flags &&
                ttl == that.ttl &&
                sequence == that.sequence &&
                timestamp == that.timestamp &&
                deviceSerial == that.deviceSerial &&
                userId == that.userId &&
                destinationId == that.destinationId &&
                temperatureX100 == that.temperatureX100 &&
                pulseBpm == that.pulseBpm &&
                pressureSys == that.pressureSys &&
                pressureDia == that.pressureDia &&
                latitudeE7 == that.latitudeE7 &&
                longitudeE7 == that.longitudeE7 &&
                headingCdeg == that.headingCdeg &&
                positionQuality == that.positionQuality;
    }

    @Override
    public int hashCode() {
        return Objects.hash(version, messageType, commandType, flags, ttl, sequence,
                timestamp, deviceSerial, userId, destinationId, temperatureX100, pulseBpm,
                pressureSys, pressureDia, latitudeE7, longitudeE7, headingCdeg, positionQuality);
    }
}