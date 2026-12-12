package com.example.mobile_embedded_system.data.local;

import com.example.mobile_embedded_system.domain.orders.SequenceStore;

import java.util.Objects;

/**
 * {@link SequenceStore} поверх {@link SeqDao}: значения лежат в зашифрованной БД и переживают рестарт.
 * <p>
 * Все методы СИНХРОННЫЕ и обращаются к БД: вызывать только с фонового потока (Room падает на главном).
 * Класс сам ничего не кеширует, поэтому после перезапуска процесса видно ровно то, что записано.
 * Потокобезопасность составных операций (проверить, затем записать) обеспечивает вызывающий:
 * {@code ReplayGuard} синхронизирован.
 */
public final class RoomSequenceStore implements SequenceStore {

    /** Исходящий счётчик не зависит от источника: колонка source входит в PK, поэтому в ней пустая строка, не NULL. */
    static final String OUTBOUND_SOURCE = "";

    private final SeqDao dao;

    public RoomSequenceStore(SeqDao dao) {
        this.dao = Objects.requireNonNull(dao, "dao");
    }

    @Override
    public long highWater(String networkId, String source) {
        Objects.requireNonNull(networkId, "networkId");
        Objects.requireNonNull(source, "source");
        return read(SeqEntity.KIND_IN, networkId, source);
    }

    @Override
    public void setHighWater(String networkId, String source, long seq) {
        Objects.requireNonNull(networkId, "networkId");
        Objects.requireNonNull(source, "source");
        write(SeqEntity.KIND_IN, networkId, source, seq);
    }

    @Override
    public long lastOutbound(String networkId) {
        Objects.requireNonNull(networkId, "networkId");
        return read(SeqEntity.KIND_OUT, networkId, OUTBOUND_SOURCE);
    }

    @Override
    public void setLastOutbound(String networkId, long seq) {
        Objects.requireNonNull(networkId, "networkId");
        write(SeqEntity.KIND_OUT, networkId, OUTBOUND_SOURCE, seq);
    }

    /** Удаляет строки kind IN этой сети одним запросом; OUT и другие сети не затрагиваются. */
    @Override
    public void resetInbound(String networkId) {
        Objects.requireNonNull(networkId, "networkId");
        dao.clearInbound(networkId);
    }

    private long read(String kind, String networkId, String source) {
        Long value = dao.get(kind, networkId, source);
        return value == null ? 0L : value;
    }

    private void write(String kind, String networkId, String source, long seq) {
        if (seq < 0) {
            throw new IllegalArgumentException("sequence must not be negative: " + seq);
        }
        SeqEntity entry = new SeqEntity();
        entry.kind = kind;
        entry.networkId = networkId;
        entry.source = source;
        entry.value = seq;
        dao.put(entry);
    }
}
