package com.example.mobile_embedded_system.domain.orders;

import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Защита от повтора и устаревших команд.
 *
 * <p>{@link #check} ничего не пишет: решение принимает вызывающий (подпись, права и т.д.). Только после
 * принятия команды вызывается {@link #commit}, поэтому поддельный или отклонённый кадр состояние не портит.
 * High-water ведётся отдельно для каждой пары (networkId, source) и лежит в {@link SequenceStore}.
 * sequence — беззнаковое 32-битное число (0..4294967295), нулевое значение считается повтором.
 */
public final class ReplayGuard {

    public enum Verdict { ACCEPT, STALE, REPLAY }

    public static final long DEFAULT_WINDOW_MS = 60_000L;

    private final SequenceStore store;
    private final LongSupplier clockMs;
    private final long windowMs;

    public ReplayGuard(SequenceStore store, LongSupplier clockMs) {
        this(store, clockMs, DEFAULT_WINDOW_MS);
    }

    public ReplayGuard(SequenceStore store, LongSupplier clockMs, long windowMs) {
        if (windowMs <= 0) {
            throw new IllegalArgumentException("windowMs must be positive");
        }
        this.store = Objects.requireNonNull(store, "store");
        this.clockMs = Objects.requireNonNull(clockMs, "clockMs");
        this.windowMs = windowMs;
    }

    /**
     * STALE — время кадра отличается от текущего на окно или больше (в прошлое и в будущее);
     * REPLAY — sequence не больше high-water источника; иначе ACCEPT.
     */
    public synchronized Verdict check(String networkId, String source, long sequence, long timestampMs) {
        requireKey(networkId, source);
        long delta;
        try {
            delta = Math.subtractExact(timestampMs, clockMs.getAsLong());
        } catch (ArithmeticException overflow) {
            return Verdict.STALE;
        }
        if (delta == Long.MIN_VALUE || Math.abs(delta) >= windowMs) {
            return Verdict.STALE;
        }
        if (sequence <= store.highWater(networkId, source)) {
            return Verdict.REPLAY;
        }
        return Verdict.ACCEPT;
    }

    /** Фиксирует sequence принятой команды. High-water никогда не уменьшается. */
    public synchronized void commit(String networkId, String source, long sequence) {
        requireKey(networkId, source);
        if (sequence > store.highWater(networkId, source)) {
            store.setHighWater(networkId, source, sequence);
        }
    }

    /**
     * Сброс счётчика ОДНОГО источника. Enrollment этим методом не пользуется: он не знает источников сети и
     * сбрасывает всю сеть разом через {@link SequenceStore#resetInbound}. Здесь нужен, когда источник известен.
     */
    public synchronized void reset(String networkId, String source) {
        requireKey(networkId, source);
        store.setHighWater(networkId, source, 0L);
    }

    private static void requireKey(String networkId, String source) {
        Objects.requireNonNull(networkId, "networkId");
        Objects.requireNonNull(source, "source");
    }
}
