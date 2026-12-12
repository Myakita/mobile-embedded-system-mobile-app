package com.example.mobile_embedded_system.domain.orders;

import java.util.Objects;

/**
 * Выдаёт исходящие sequence команд.
 *
 * <p>Поле sequence в LMash v1 — беззнаковое 32-битное число (protocol/spec/lmash-v1.md, «Номер sequence»):
 * диапазон 0..4294967295, переполнения нет. Первое значение — 1, каждое следующее — сохранённое + 1;
 * пропуски спецификация допускает. Часы в значении не участвуют: окно по времени проверяет ReplayGuard
 * по метке времени кадра. Когда сохранённое значение уже равно 4294967295, выдача отклоняется с
 * {@link Reason#SEQUENCE_EXHAUSTED}. Хранилище, которое не читается, и значение вне диапазона в нём —
 * {@link Reason#SEQUENCE_STORE_ERROR}, нумерация с 1 не начинается.
 *
 * <p>Новое значение записывается в хранилище до возврата из {@link #next}: сбой после использования
 * номера не приведёт к его повторной выдаче. Один экземпляр на хранилище.
 */
public final class CommandSequencer {

    public static final long MAX_SEQUENCE = 0xFFFFFFFFL;

    public enum Reason { SEQUENCE_EXHAUSTED, SEQUENCE_STORE_ERROR }

    public static final class SequenceException extends RuntimeException {
        private final Reason reason;

        public SequenceException(Reason reason, String message) {
            super(message);
            this.reason = reason;
        }

        public SequenceException(Reason reason, String message, Throwable cause) {
            super(message, cause);
            this.reason = reason;
        }

        public Reason getReason() {
            return reason;
        }
    }

    private final SequenceStore store;

    public CommandSequencer(SequenceStore store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    public synchronized long next(String networkId) {
        Objects.requireNonNull(networkId, "networkId");
        long last;
        try {
            last = store.lastOutbound(networkId);
        } catch (RuntimeException e) {
            throw new SequenceException(Reason.SEQUENCE_STORE_ERROR, "sequence store is not readable", e);
        }
        if (last < 0 || last > MAX_SEQUENCE) {
            throw new SequenceException(Reason.SEQUENCE_STORE_ERROR, "sequence out of range in store: " + last);
        }
        if (last == MAX_SEQUENCE) {
            throw new SequenceException(Reason.SEQUENCE_EXHAUSTED, "sequence exhausted");
        }
        long next = last + 1;
        store.setLastOutbound(networkId, next);
        return next;
    }
}
