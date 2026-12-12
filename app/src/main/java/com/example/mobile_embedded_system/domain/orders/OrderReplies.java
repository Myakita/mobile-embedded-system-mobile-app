package com.example.mobile_embedded_system.domain.orders;

import com.example.mobile_embedded_system.data.local.CommandDao;
import com.example.mobile_embedded_system.data.local.CommandEntity;
import com.example.mobile_embedded_system.data.model.LMashPayload;
import com.example.mobile_embedded_system.transport.MqttTransportManager.IncomingCommand;

/**
 * Ответы бойца командиру: автоматический ACK «получено» при приёме приказа и ACK «принято» / «отклонено» по
 * решению человека. Статус в журнале бойца меняется первым, ACK уходит только если статус действительно
 * изменился (повторное нажатие не шлёт повторный ACK). Без Android-зависимостей; работает на потоке репозитория.
 */
public final class OrderReplies {

    /** Отправка ACK по сети: userId командира, sequence подтверждаемой команды, результат. true: брокер принял. */
    public interface AckSender {
        boolean send(long commanderUserId, long ackedSequence, int result);
    }

    private final CommandDao dao;
    private final AckSender sender;

    public OrderReplies(CommandDao dao, AckSender sender) {
        this.dao = dao;
        this.sender = sender;
    }

    /** Приказ принят устройством: ACK «получено» (решения человека ещё нет). */
    public boolean onReceived(IncomingCommand command) {
        return sender.send(command.getSourceUserId(), command.getSequence(), LMashPayload.ACK_RECEIVED);
    }

    /** «Принял»: RECEIVED -> ACKNOWLEDGED и ACK «принято». @return true, если статус изменился. */
    public boolean accept(String orderId) {
        return answer(orderId, CommandStatus.ACKNOWLEDGED, LMashPayload.ACK_ACCEPTED);
    }

    /** «Не могу»: RECEIVED -> REJECTED и ACK «отклонено». @return true, если статус изменился. */
    public boolean reject(String orderId) {
        return answer(orderId, CommandStatus.REJECTED, LMashPayload.ACK_REJECTED);
    }

    private boolean answer(String orderId, CommandStatus next, int result) {
        CommandEntity order = dao.getByIdSync(orderId);
        if (order == null || !CommandEntity.DIRECTION_IN.equals(order.direction)
                || !order.statusValue().canTransitionTo(next)) {
            return false;
        }
        if (dao.updateStatus(orderId, next.name()) <= 0) {
            return false;
        }
        // командир — источник приказа: его userId лежит в sourceSubjectId входящей записи
        sender.send(order.sourceSubjectId, order.sequence, result);
        return true;
    }
}
