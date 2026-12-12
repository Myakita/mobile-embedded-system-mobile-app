package com.example.mobile_embedded_system.data.local;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;

/**
 * Постоянное состояние sequence. kind = {@link #KIND_IN}: наибольший принятый sequence от источника
 * (source) в сети; kind = {@link #KIND_OUT}: последний выданный нами sequence в сети (source пуст).
 * Значения переживают перезапуск приложения: иначе повтор старой команды после рестарта проходил бы.
 */
@Entity(
        tableName = "seq_state",
        primaryKeys = {"kind", "network_id", "source"}
)
public class SeqEntity {

    public static final String KIND_IN = "IN";
    public static final String KIND_OUT = "OUT";

    @NonNull
    @ColumnInfo(name = "kind")
    public String kind = KIND_IN;

    @NonNull
    @ColumnInfo(name = "network_id")
    public String networkId = "";

    @NonNull
    @ColumnInfo(name = "source")
    public String source = "";

    @ColumnInfo(name = "value")
    public long value;
}
