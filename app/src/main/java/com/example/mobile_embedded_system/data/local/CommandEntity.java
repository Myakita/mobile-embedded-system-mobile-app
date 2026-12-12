package com.example.mobile_embedded_system.data.local;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

import com.example.mobile_embedded_system.domain.orders.CommandStatus;

/**
 * Сущность отправленных приказов (commands) по ТЗ (DataBase.txt).
 */
@Entity(tableName = "commands")
public class CommandEntity {

    @PrimaryKey
    @NonNull
    @ColumnInfo(name = "id")
    public String id;

    @ColumnInfo(name = "network_id")
    public String networkId;

    @ColumnInfo(name = "source_subject_id")
    public long sourceSubjectId;

    @ColumnInfo(name = "destination_subject_id")
    public long destinationSubjectId;

    @ColumnInfo(name = "command_type")
    public int commandType;

    @ColumnInfo(name = "sequence")
    public long sequence;

    @ColumnInfo(name = "timestamp_ms")
    public long timestampMs;

    /**
     * Имя {@code domain.orders.CommandStatus}. Хранится строкой, поэтому порядок констант enum не важен.
     * Новый приказ начинается с CREATED; строки, существовавшие до версии 9, получили DISPATCHED
     * (они были отправлены, подтверждений тогда не велось).
     */
    @NonNull
    @ColumnInfo(name = "status")
    public String status = CommandStatus.CREATED.name();

    /** {@link #DIRECTION_OUT} (мы отправили) или {@link #DIRECTION_IN} (нам пришёл приказ). */
    @NonNull
    @ColumnInfo(name = "direction")
    public String direction = DIRECTION_OUT;

    /**
     * Причина FAILED («нет ответа», «нет решения бойца») для журнала командира; у остальных статусов null.
     * Колонка появилась в версии 10, у прежних строк пусто.
     */
    @Nullable
    @ColumnInfo(name = "fail_reason")
    public String failReason;

    public static final String DIRECTION_OUT = "OUT";
    public static final String DIRECTION_IN = "IN";

    public CommandEntity(@NonNull String id, String networkId, long sourceSubjectId, long destinationSubjectId, int commandType, long sequence, long timestampMs) {
        this.id = id;
        this.networkId = networkId;
        this.sourceSubjectId = sourceSubjectId;
        this.destinationSubjectId = destinationSubjectId;
        this.commandType = commandType;
        this.sequence = sequence;
        this.timestampMs = timestampMs;
    }

    /** Статус как enum; неизвестное или повреждённое значение считается FAILED, а не роняет экран. */
    public CommandStatus statusValue() {
        try {
            return CommandStatus.valueOf(status);
        } catch (IllegalArgumentException | NullPointerException e) {
            return CommandStatus.FAILED;
        }
    }

    public void setStatusValue(CommandStatus value) {
        this.status = value.name();
    }
}
