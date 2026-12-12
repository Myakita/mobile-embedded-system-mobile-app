package com.example.mobile_embedded_system.domain.orders;

import com.example.mobile_embedded_system.data.local.CommandEntity;
import com.example.mobile_embedded_system.data.model.LMashPayload;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.LongUnaryOperator;

/**
 * Строка журнала приказов командира (исходящие приказы и их итог по ACK). Неизменяемая модель для экрана:
 * кому, какой приказ, в каком статусе, почему провалился и когда отдан.
 *
 * <p>Координат цели в БД нет, поэтому {@code HOLD} в журнале одинаково подписан и для «стоять», и для «идти к
 * точке» (по проводу это один тип команды, см. {@code IncomingOrder}).
 */
public final class OrderJournalEntry {

    private final String id;
    private final long destinationUserId;
    private final long destinationSerial;
    private final int commandType;
    private final String caption;
    private final CommandStatus status;
    private final String failReason;
    private final long sequence;
    private final long timestampMs;

    public OrderJournalEntry(String id, long destinationUserId, long destinationSerial, int commandType,
                             String caption, CommandStatus status, String failReason, long sequence,
                             long timestampMs) {
        this.id = id;
        this.destinationUserId = destinationUserId;
        this.destinationSerial = destinationSerial;
        this.commandType = commandType;
        this.caption = caption;
        this.status = status;
        this.failReason = failReason;
        this.sequence = sequence;
        this.timestampMs = timestampMs;
    }

    /** Подпись типа приказа (по {@code LMashPayload.CMD_*}). */
    public static String captionOf(int commandType) {
        switch (commandType) {
            case LMashPayload.CMD_CHECK_IN:
                return "Запрос связи";
            case LMashPayload.CMD_HOLD:
                return "Цель / стоять";
            case LMashPayload.CMD_RETURN:
                return "Вернуться на базу";
            case LMashPayload.CMD_WIPE:
                return "Стереть данные удалённо";
            default:
                return "Приказ (тип " + commandType + ")";
        }
    }

    /**
     * Строка журнала из записи БД.
     *
     * @param destinationSerial серийный номер устройства адресата; 0, если он неизвестен
     */
    public static OrderJournalEntry from(CommandEntity entity, long destinationSerial) {
        return new OrderJournalEntry(entity.id, entity.destinationSubjectId, destinationSerial, entity.commandType,
                captionOf(entity.commandType), entity.statusValue(), entity.failReason, entity.sequence,
                entity.timestampMs);
    }

    /**
     * Журнал командира из записей БД: только исходящие приказы, новые первыми.
     *
     * @param serialOf серийный номер устройства по userId адресата; 0, если неизвестен
     */
    public static List<OrderJournalEntry> outgoing(List<CommandEntity> rows, LongUnaryOperator serialOf) {
        if (rows == null) {
            return Collections.emptyList();
        }
        List<OrderJournalEntry> result = new ArrayList<>();
        for (CommandEntity row : rows) {
            if (CommandEntity.DIRECTION_OUT.equals(row.direction)) {
                result.add(from(row, serialOf == null ? 0L : serialOf.applyAsLong(row.destinationSubjectId)));
            }
        }
        Collections.sort(result, (a, b) -> Long.compare(b.timestampMs, a.timestampMs));
        return result;
    }

    public String getId() { return id; }
    /** userId адресата. */
    public long getDestinationUserId() { return destinationUserId; }
    /** Серийный номер устройства адресата; 0, если он неизвестен. */
    public long getDestinationSerial() { return destinationSerial; }
    /** Одно из {@code LMashPayload.CMD_*}. */
    public int getCommandType() { return commandType; }
    public String getCaption() { return caption; }
    public CommandStatus getStatus() { return status; }
    /** Причина FAILED («нет ответа», «нет решения бойца»); null у остальных статусов. */
    public String getFailReason() { return failReason; }
    /** sequence приказа: по нему приходит ACK. */
    public long getSequence() { return sequence; }
    /** Время отдачи приказа, мс. */
    public long getTimestampMs() { return timestampMs; }
}
