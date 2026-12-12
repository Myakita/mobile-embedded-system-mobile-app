package com.example.mobile_embedded_system.ui;

import com.example.mobile_embedded_system.domain.orders.CommandStatus;
import com.example.mobile_embedded_system.domain.orders.IncomingOrder;

/**
 * Русские подписи приказов и их статусов. Чистые функции, проверяются на JVM. Командир видит DISPATCHED как
 * «ОТПРАВЛЕНО»: это ответ брокера, а не подтверждение бойца.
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

    /** Статус приказа глазами владельца записи: боец и командир читают одни и те же значения по-разному. */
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
                return "ПОЛУЧЕН";
            case ACKNOWLEDGED:
                return inbound ? "ПРИНЯТ" : "ПОДТВЕРЖДЁН";
            case FAILED:
                return "СБОЙ";
            case REJECTED:
                return "ОТКЛОНЁН";
            default:
                return status.name();
        }
    }
}
