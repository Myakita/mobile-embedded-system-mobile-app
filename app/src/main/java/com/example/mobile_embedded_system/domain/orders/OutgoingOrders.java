package com.example.mobile_embedded_system.domain.orders;

import com.example.mobile_embedded_system.data.local.CommandDao;
import com.example.mobile_embedded_system.data.local.CommandEntity;
import com.example.mobile_embedded_system.data.model.LMashPayload;
import com.example.mobile_embedded_system.transport.MqttTransportManager.IncomingAck;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Исходящие приказы командира: сопоставление ACK с приказом, сроки ответа и журнал. Без Android-зависимостей.
 * Все методы работают с БД синхронно и вызываются на потоке репозитория (он однопоточный, поэтому приём ACK и
 * проверка сроков друг другу не мешают).
 *
 * <p>Правила (protocol/spec/lmash-v1.md, «Подтверждение приказа»): ACK «получено» двигает DISPATCHED в RECEIVED,
 * «принято» в ACKNOWLEDGED, «отклонено» в REJECTED. Приказ ищется по паре (серийный номер отвечающего,
 * {@code ackedSequence}); чужие и неизвестные ACK не меняют ничего и считаются. Срок {@link #ACK_TIMEOUT_MS} от
 * отправки без какого-либо ACK даёт FAILED «нет ответа»; после ACK «получено» боец ждёт решения человека
 * {@link #DECISION_TIMEOUT_MS}, затем FAILED «нет решения бойца».
 */
public final class OutgoingOrders {

    /** Срок ожидания любого ACK после отправки. */
    public static final long ACK_TIMEOUT_MS = 30_000L;
    /** Окно решения человека после ACK «получено». */
    public static final long DECISION_TIMEOUT_MS = 10L * 60L * 1000L;

    public static final String REASON_NO_RESPONSE = "нет ответа";
    public static final String REASON_NO_DECISION = "нет решения бойца";
    public static final String REASON_DEVICE_RESPONSE = "ответ устройства";

    /** Что стало с ответом устройства на CHECK_IN. */
    public enum ResponseOutcome {
        /** Старшая неподтверждённая CHECK_IN переведена в ACKNOWLEDGED. */
        APPLIED,
        /** Ответ принял не командир: засчитывать нечему. */
        NOT_COMMANDER,
        /** К этому устройству нет неподтверждённой CHECK_IN (или статус не удалось изменить). */
        NO_PENDING_CHECK_IN
    }

    /** Что стало с принятым ACK. */
    public enum AckOutcome {
        /** Статус приказа изменён. */
        APPLIED,
        /** ACK принял не командир: обрабатывать его нечему. */
        NOT_COMMANDER,
        /** ACK адресован не этому командиру. */
        NOT_FOR_US,
        /** Приказа с таким адресатом и sequence в журнале нет. */
        UNKNOWN_ORDER,
        /** Приказ уже в конечном статусе или переход назад: повтор или опоздавший ACK. */
        NO_TRANSITION,
        /** Результат ACK не из трёх известных. */
        BAD_RESULT
    }

    /** Серийный номер зарегистрированного устройства бойца по userId; null, если устройства нет. */
    public interface SerialResolver {
        Long serialOf(String networkId, long userId);
    }

    private final CommandDao dao;
    private final SerialResolver serials;
    private final LongSupplier clockMs;
    private final Map<String, Long> receivedAtMs = new HashMap<>();
    private final AtomicLong applied = new AtomicLong();
    private final AtomicLong ignored = new AtomicLong();

    public OutgoingOrders(CommandDao dao, SerialResolver serials, LongSupplier clockMs) {
        this.dao = dao;
        this.serials = serials;
        this.clockMs = clockMs;
    }

    /**
     * Обрабатывает ACK.
     *
     * @param selfUserId userId владельца приложения: ACK обязан быть адресован ему
     * @param commander  владелец приложения командир: другие роли ACK не обрабатывают
     */
    public AckOutcome onAck(IncomingAck ack, long selfUserId, boolean commander) {
        AckOutcome outcome = apply(ack, selfUserId, commander);
        if (outcome == AckOutcome.APPLIED) {
            applied.incrementAndGet();
        } else {
            ignored.incrementAndGet();
        }
        return outcome;
    }

    private AckOutcome apply(IncomingAck ack, long selfUserId, boolean commander) {
        if (!commander) {
            return AckOutcome.NOT_COMMANDER;
        }
        if (ack.getDestinationId() != selfUserId) {
            return AckOutcome.NOT_FOR_US;
        }
        CommandStatus next = statusOf(ack.getResult());
        if (next == null) {
            return AckOutcome.BAD_RESULT;
        }
        CommandEntity order = find(ack);
        if (order == null) {
            return AckOutcome.UNKNOWN_ORDER;
        }
        if (!order.statusValue().canTransitionTo(next)) {
            return AckOutcome.NO_TRANSITION;
        }
        if (dao.updateStatusWithReason(order.id, next.name(), null) <= 0) {
            return AckOutcome.UNKNOWN_ORDER;
        }
        if (next == CommandStatus.RECEIVED) {
            receivedAtMs.put(order.id, clockMs.getAsLong());
        } else {
            receivedAtMs.remove(order.id);
        }
        return AckOutcome.APPLIED;
    }

    private static CommandStatus statusOf(int result) {
        switch (result) {
            case LMashPayload.ACK_RECEIVED:
                return CommandStatus.RECEIVED;
            case LMashPayload.ACK_ACCEPTED:
                return CommandStatus.ACKNOWLEDGED;
            case LMashPayload.ACK_REJECTED:
                return CommandStatus.REJECTED;
            default:
                return null;
        }
    }

    /** Приказ, на который отвечает ACK: тот же sequence и адресат, чьё устройство прислало ответ. */
    private CommandEntity find(IncomingAck ack) {
        List<CommandEntity> candidates = dao.getOutgoingBySequenceSync(ack.getNetworkId(), ack.getAckedSequence());
        if (candidates == null) {
            return null;
        }
        for (CommandEntity candidate : candidates) {
            Long serial = serials.serialOf(ack.getNetworkId(), candidate.destinationSubjectId);
            if (serial != null && serial == ack.getFromSerial()) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * Ответ устройства на CHECK_IN (внеочередная телеметрия от него): засчитывается самой старой неподтверждённой
     * CHECK_IN к этому устройству (protocol/spec/lmash-v1.md, «Подтверждение приказа»).
     *
     * @param fromSerial серийный номер устройства, приславшего телеметрию
     * @param commander  владелец приложения командир: другие роли ответы не обрабатывают
     */
    public ResponseOutcome onCheckInResponse(String networkId, long fromSerial, boolean commander) {
        if (!commander) {
            return ResponseOutcome.NOT_COMMANDER;
        }
        CommandEntity oldest = oldestPendingCheckIn(networkId, fromSerial);
        if (oldest == null) {
            return ResponseOutcome.NO_PENDING_CHECK_IN;
        }
        if (dao.updateStatusWithReason(oldest.id, CommandStatus.ACKNOWLEDGED.name(), REASON_DEVICE_RESPONSE) <= 0) {
            return ResponseOutcome.NO_PENDING_CHECK_IN;
        }
        receivedAtMs.remove(oldest.id);
        return ResponseOutcome.APPLIED;
    }

    /** Самая старая CHECK_IN устройства в DISPATCHED или RECEIVED; null, если таких нет. */
    private CommandEntity oldestPendingCheckIn(String networkId, long fromSerial) {
        CommandEntity oldest = null;
        for (CommandEntity candidate : dao.getByDirectionSync(networkId, CommandEntity.DIRECTION_OUT)) {
            if (!isPendingCheckInFrom(candidate, networkId, fromSerial)) {
                continue;
            }
            if (oldest == null || isEarlier(candidate, oldest)) {
                oldest = candidate;
            }
        }
        return oldest;
    }

    private boolean isPendingCheckInFrom(CommandEntity order, String networkId, long fromSerial) {
        CommandStatus status = order.statusValue();
        boolean pending = status == CommandStatus.DISPATCHED || status == CommandStatus.RECEIVED;
        if (!pending || order.commandType != LMashPayload.CMD_CHECK_IN) {
            return false;
        }
        Long serial = serials.serialOf(networkId, order.destinationSubjectId);
        return serial != null && serial == fromSerial;
    }

    /** Раньше по времени отправки; при равенстве времени — с меньшим sequence. */
    private static boolean isEarlier(CommandEntity a, CommandEntity b) {
        if (a.timestampMs != b.timestampMs) {
            return a.timestampMs < b.timestampMs;
        }
        return a.sequence < b.sequence;
    }

    /**
     * Проверка сроков: приказы без ответа переводятся в FAILED с причиной.
     *
     * @return id приказов, провалившихся в этой проверке
     */
    public List<String> sweep(String networkId) {
        long now = clockMs.getAsLong();
        List<String> failed = new ArrayList<>();
        for (CommandEntity order : dao.getByDirectionSync(networkId, CommandEntity.DIRECTION_OUT)) {
            String reason = expiredReason(order, now);
            if (reason != null && dao.updateStatusWithReason(order.id, CommandStatus.FAILED.name(), reason) > 0) {
                receivedAtMs.remove(order.id);
                failed.add(order.id);
            }
        }
        return failed;
    }

    private String expiredReason(CommandEntity order, long now) {
        CommandStatus status = order.statusValue();
        if (status == CommandStatus.DISPATCHED) {
            return now - order.timestampMs >= ACK_TIMEOUT_MS ? REASON_NO_RESPONSE : null;
        }
        if (status == CommandStatus.RECEIVED) {
            // после перезапуска момент ACK «получено» не помнят: окно человека отсчитывается с первой проверки
            Long since = receivedAtMs.get(order.id);
            if (since == null) {
                receivedAtMs.put(order.id, now);
                return null;
            }
            return now - since >= DECISION_TIMEOUT_MS ? REASON_NO_DECISION : null;
        }
        return null;
    }

    /** Сколько ACK изменили статус приказа. */
    public long getAppliedAckCount() {
        return applied.get();
    }

    /** Сколько ACK проигнорировано (чужие, неизвестные, повторные, от не-командира). */
    public long getIgnoredAckCount() {
        return ignored.get();
    }
}
