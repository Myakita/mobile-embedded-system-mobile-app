package com.example.mobile_embedded_system.domain.orders;

import com.example.mobile_embedded_system.data.local.CommandEntity;
import com.example.mobile_embedded_system.data.model.LMashPayload;
import com.example.mobile_embedded_system.transport.MqttTransportManager;

import java.util.UUID;

/**
 * Приказ, принятый бойцом. Неизменяемая модель для экрана приказов: что приказано, от кого, куда (если есть
 * цель) и в каком статусе. Координаты в БД не хранятся (колонок для них нет), поэтому после перезапуска
 * процесса приказ из журнала восстанавливается без цели ({@link #hasTarget()} = false).
 *
 * <p>Назначение цели идёт по проводу как HOLD с ненулевой точкой (так устроен {@code TacticalCommand});
 * HOLD с точкой 0/0 — это просто «стоять».
 */
public final class IncomingOrder {

    public enum Kind { ASSIGN_TARGET, CHECK_IN, HOLD, RETURN, UNKNOWN }

    private final String id;
    private final Kind kind;
    private final long sourceUserId;
    private final double latitude;
    private final double longitude;
    private final boolean hasTarget;
    private final long receivedAtMs;
    private final CommandStatus status;

    public IncomingOrder(String id, Kind kind, long sourceUserId, double latitude, double longitude,
                         boolean hasTarget, long receivedAtMs, CommandStatus status) {
        this.id = id;
        this.kind = kind;
        this.sourceUserId = sourceUserId;
        this.latitude = latitude;
        this.longitude = longitude;
        this.hasTarget = hasTarget;
        this.receivedAtMs = receivedAtMs;
        this.status = status;
    }

    /** Вид приказа по {@code LMashPayload.CMD_*} и точке (см. описание класса). */
    public static Kind kindOf(int commandType, int latitudeE7, int longitudeE7) {
        switch (commandType) {
            case LMashPayload.CMD_CHECK_IN:
                return Kind.CHECK_IN;
            case LMashPayload.CMD_RETURN:
                return Kind.RETURN;
            case LMashPayload.CMD_HOLD:
                return (latitudeE7 != 0 || longitudeE7 != 0) ? Kind.ASSIGN_TARGET : Kind.HOLD;
            default:
                return Kind.UNKNOWN;
        }
    }

    /** Запись журнала для принятой команды: направление IN, статус RECEIVED. */
    public static CommandEntity toEntity(MqttTransportManager.IncomingCommand command, long selfUserId, long nowMs) {
        CommandEntity entity = new CommandEntity(UUID.randomUUID().toString(), command.getNetworkId(),
                command.getSourceUserId(), selfUserId, command.getCommandType(), command.getSequence(), nowMs);
        entity.direction = CommandEntity.DIRECTION_IN;
        entity.setStatusValue(CommandStatus.RECEIVED);
        return entity;
    }

    /** Приказ для экрана по свежепринятой команде (с целью, если она есть). */
    public static IncomingOrder from(CommandEntity entity, MqttTransportManager.IncomingCommand command) {
        Kind kind = kindOf(command.getCommandType(), command.getLatitudeE7(), command.getLongitudeE7());
        boolean target = kind == Kind.ASSIGN_TARGET;
        return new IncomingOrder(entity.id, kind, entity.sourceSubjectId,
                target ? command.getLatitude() : 0.0, target ? command.getLongitude() : 0.0,
                target, entity.timestampMs, entity.statusValue());
    }

    /** Приказ из журнала (после перезапуска): цели нет, вид по типу команды. */
    public static IncomingOrder fromJournal(CommandEntity entity) {
        return new IncomingOrder(entity.id, kindOf(entity.commandType, 0, 0), entity.sourceSubjectId,
                0.0, 0.0, false, entity.timestampMs, entity.statusValue());
    }

    public IncomingOrder withStatus(CommandStatus newStatus) {
        return new IncomingOrder(id, kind, sourceUserId, latitude, longitude, hasTarget, receivedAtMs, newStatus);
    }

    public String getId() { return id; }
    public Kind getKind() { return kind; }
    public long getSourceUserId() { return sourceUserId; }
    public double getLatitude() { return latitude; }
    public double getLongitude() { return longitude; }
    public boolean hasTarget() { return hasTarget; }
    public long getReceivedAtMs() { return receivedAtMs; }
    public CommandStatus getStatus() { return status; }

    /** Ждёт ответа бойца («Принял»). */
    public boolean isPending() {
        return status == CommandStatus.RECEIVED;
    }
}
