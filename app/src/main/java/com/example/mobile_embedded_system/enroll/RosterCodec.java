package com.example.mobile_embedded_system.enroll;

import com.example.mobile_embedded_system.data.DeviceSerial;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Двоичная запись состава: {@code число записей (uint16) | { userId (int64) | serial (uint32) | relPath
 * (uint16 длина + UTF-8) | роль (uint8) }*}. Общая для содержимого MES2 и для отложенного состава на диске.
 * Здесь только структура; значения полей проверяет {@link RosterEntry#isValidRoster}.
 */
final class RosterCodec {

    private static final int MAX_FIELD_BYTES = 0xFFFF;

    private RosterCodec() {
    }

    /**
     * Структурная ошибка с причиной для {@link EnrollmentCodec.DecodeResult.Error}: слишком много записей
     * ({@code BAD_FIELD}) или неизвестная роль ({@code BAD_ROLE}). Обрыв данных - обычный {@link IOException}.
     */
    static final class FormatException extends IOException {
        final EnrollmentCodec.DecodeResult.Error error;

        FormatException(EnrollmentCodec.DecodeResult.Error error) {
            super(error.name());
            this.error = error;
        }
    }

    static void write(DataOutputStream out, List<RosterEntry> roster) throws IOException {
        if (roster.size() > MAX_FIELD_BYTES) {
            throw new EnrollmentCodec.EncodeException("Слишком длинный состав");
        }
        out.writeShort(roster.size());
        for (RosterEntry entry : roster) {
            if (!DeviceSerial.isValid(entry.getSerial())) {
                throw new EnrollmentCodec.EncodeException("Серийный номер в составе вне диапазона uint32");
            }
            out.writeLong(entry.getUserId());
            out.writeInt((int) entry.getSerial());
            byte[] path = entry.getRelPath().getBytes(StandardCharsets.UTF_8);
            if (path.length > MAX_FIELD_BYTES) {
                throw new EnrollmentCodec.EncodeException("Путь в составе длиннее " + MAX_FIELD_BYTES + " байт");
            }
            out.writeShort(path.length);
            out.write(path);
            out.writeByte(entry.getRole().getCode());
        }
    }

    /** Читает состав. Число записей сверх {@link RosterEntry#MAX_ENTRIES} отвергается до чтения самих записей. */
    static List<RosterEntry> read(DataInputStream in) throws IOException {
        int count = in.readUnsignedShort();
        if (count > RosterEntry.MAX_ENTRIES) {
            throw new FormatException(EnrollmentCodec.DecodeResult.Error.BAD_FIELD);
        }
        List<RosterEntry> roster = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            long userId = in.readLong();
            long serial = in.readInt() & 0xFFFFFFFFL;
            byte[] path = new byte[in.readUnsignedShort()];
            in.readFully(path);
            Role role = Role.fromCode(in.readUnsignedByte());
            if (role == null) {
                throw new FormatException(EnrollmentCodec.DecodeResult.Error.BAD_ROLE);
            }
            roster.add(new RosterEntry(userId, serial, new String(path, StandardCharsets.UTF_8), role));
        }
        return roster;
    }

    static byte[] toBytes(List<RosterEntry> roster) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            write(out, roster);
        } catch (IOException e) {
            throw new IllegalStateException(e); // запись в память не падает
        }
        return bytes.toByteArray();
    }

    /** Состав из байтов, записанных {@link #toBytes}; битые или лишние данные дают пустой список. */
    static List<RosterEntry> fromBytes(byte[] data) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            List<RosterEntry> roster = read(in);
            if (in.available() != 0 || !RosterEntry.isValidRoster(roster)) {
                return Collections.emptyList();
            }
            return roster;
        } catch (IOException e) {
            return Collections.emptyList();
        }
    }
}
