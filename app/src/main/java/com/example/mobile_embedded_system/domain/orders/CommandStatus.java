package com.example.mobile_embedded_system.domain.orders;

/**
 * Статус приказа.
 *
 * <p>Поток командира: CREATED -> DISPATCHED (брокер принял публикацию; в интерфейсе это «отправлено»,
 * а не «доставлено») -> ACKNOWLEDGED (устройство ответило) либо FAILED (срок вышел) / REJECTED.
 * Поток бойца: RECEIVED -> ACKNOWLEDGED либо FAILED / REJECTED (подпись, права, повтор).
 *
 * <p>Назад ходить нельзя; ACKNOWLEDGED, FAILED и REJECTED — конечные состояния.
 */
public enum CommandStatus {
    CREATED,
    DISPATCHED,
    RECEIVED,
    ACKNOWLEDGED,
    FAILED,
    REJECTED;

    public boolean isTerminal() {
        return this == ACKNOWLEDGED || this == FAILED || this == REJECTED;
    }

    public boolean canTransitionTo(CommandStatus next) {
        if (next == null) {
            return false;
        }
        switch (this) {
            case CREATED:
                return next == DISPATCHED || next == FAILED || next == REJECTED;
            case DISPATCHED:
            case RECEIVED:
                return next == ACKNOWLEDGED || next == FAILED || next == REJECTED;
            default:
                return false;
        }
    }
}
