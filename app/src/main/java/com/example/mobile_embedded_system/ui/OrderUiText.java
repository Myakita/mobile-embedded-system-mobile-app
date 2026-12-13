package com.example.mobile_embedded_system.ui;

import com.example.mobile_embedded_system.domain.orders.CommandStatus;
import com.example.mobile_embedded_system.domain.orders.IncomingOrder;
import com.example.mobile_embedded_system.domain.orders.OutgoingOrders;

/**
 * Русские подписи приказов и их статусов. Чистые функции, проверяются на JVM. Командир видит DISPATCHED как
 * «ОТПРАВЛЕНО»: это ответ брокера, а не подтверждение бойца; «ДОСТАВЛЕНО» ему показывает только ACK бойца.
 */
public final class OrderUiText {

    private OrderUiText() {
    }

    public static String kindLabel(IncomingOrder.Kind kind) {
        if (kind == null) {
            return "ПРИКАЗ";
        }
        switch (kind) {
            case ASSIGN_TARGET:
                return UiText.commandLabel("ASSIGN_TARGET");
            case CHECK_IN:
                return UiText.commandLabel("CHECK_IN");
            case HOLD:
                return UiText.commandLabel("HOLD");
            case RETURN:
                return UiText.commandLabel("RETURN");
            default:
                return "НЕИЗВЕСТНЫЙ ПРИКАЗ";
        }
    }

    /**
     * Статус приказа глазами владельца записи: боец и командир читают одни и те же значения по-разному.
     * Командир: DISPATCHED «отправлено» (брокер принял), RECEIVED «доставлено» (ACK бойца: кадр дошёл),
     * REJECTED «отклонён бойцом», FAILED «не доставлено» (причину см. {@link #journalStatusLabel}).
     * Боец: RECEIVED «получен», ACKNOWLEDGED «принят», REJECTED «отклонён».
     */
    public static String statusLabel(CommandStatus status, boolean inbound) {
        if (status == null) {
            return "";
        }
        switch (status) {
            case CREATED:
                return "СОЗДАН";
            case DISPATCHED:
                return "ОТПРАВЛЕНО";
            case RECEIVED:
                return inbound ? "ПОЛУЧЕН" : "ДОСТАВЛЕНО";
            case ACKNOWLEDGED:
                return inbound ? "ПРИНЯТ" : "ПОДТВЕРЖДЁН";
            case FAILED:
                return inbound ? "СБОЙ" : "НЕ ДОСТАВЛЕНО";
            case REJECTED:
                return inbound ? "ОТКЛОНЁН" : "ОТКЛОНЁН БОЙЦОМ";
            default:
                return status.name();
        }
    }

    /**
     * Статус строки журнала командира. Отличается от {@link #statusLabel} двумя случаями: срок «нет решения бойца»
     * вышел после ACK «получено», то есть приказ дошёл, и подпись «не доставлено» была бы неправдой; а принятая
     * по ответу устройства CHECK_IN показывается как «ОТВЕТ УСТРОЙСТВА», а не как подтверждение человеком.
     */
    public static String journalStatusLabel(CommandStatus status, String failReason) {
        if (status == CommandStatus.FAILED && OutgoingOrders.REASON_NO_DECISION.equals(failReason)) {
            return "БЕЗ ОТВЕТА БОЙЦА";
        }
        if (status == CommandStatus.ACKNOWLEDGED && OutgoingOrders.REASON_DEVICE_RESPONSE.equals(failReason)) {
            return "ОТВЕТ УСТРОЙСТВА";
        }
        return statusLabel(status, false);
    }

    /**
     * Причина провала приказа для командира. Известные причины расшифровываются, остальные показываются как есть
     * (пустая строка, если причины нет).
     */
    public static String failReasonText(String failReason) {
        if (failReason == null || failReason.trim().isEmpty()) {
            return "";
        }
        if (OutgoingOrders.REASON_NO_RESPONSE.equals(failReason)) {
            return "Нет ответа: боец не в сети, вне вашей ветки или не подписан.";
        }
        if (OutgoingOrders.REASON_NO_DECISION.equals(failReason)) {
            return "Нет решения бойца: приказ дошёл, но боец не ответил.";
        }
        if (OutgoingOrders.REASON_DEVICE_RESPONSE.equals(failReason)) {
            return "Устройство ответило внеочередной телеметрией.";
        }
        return failReason;
    }
}
