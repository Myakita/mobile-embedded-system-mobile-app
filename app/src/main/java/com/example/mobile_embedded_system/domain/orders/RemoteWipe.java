package com.example.mobile_embedded_system.domain.orders;

import com.example.mobile_embedded_system.data.model.LMashPayload;
import com.example.mobile_embedded_system.enroll.WipeTokens;
import com.example.mobile_embedded_system.transport.MqttTransportManager.IncomingCommand;

/**
 * Исполнение приказа WIPE на стороне бойца (protocol/spec/lmash-v1.md, «Удалённое стирание»). К моменту вызова
 * команда уже прошла расшифровку ключом сети, проверку адресата, окна времени и повтора; здесь проверяется токен.
 * Токен совпал: ACK «принято», затем стирание. Токена нет или он не совпал: ACK «отклонено», ничего не стирается.
 * Приказ не попадает в список приказов бойца и OrderAuth бойца не требует.
 */
public final class RemoteWipe {

    public enum Outcome {
        /** Токен совпал: ACK отправлен (или не ушёл), стирание запущено. */
        WIPED,
        /** Токена нет или он не совпал: ACK «отклонено», данные целы. */
        REFUSED
    }

    /** Запуск стирания; вызывается строго после попытки отправить ACK. */
    public interface Wiper {
        void wipe();
    }

    private final WipeTokens tokens;
    private final OrderReplies.AckSender acks;
    private final Wiper wiper;

    public RemoteWipe(WipeTokens tokens, OrderReplies.AckSender acks, Wiper wiper) {
        this.tokens = tokens;
        this.acks = acks;
        this.wiper = wiper;
    }

    /** Блокирующий вызов: ждёт отправки ACK (PUBACK брокера), только потом стирает. Не с потока MQTT-обратного вызова. */
    public Outcome handle(IncomingCommand command) {
        long presented = LMashPayload.wipeTokenOf(command.getLatitudeE7(), command.getLongitudeE7());
        if (!tokens.verify(presented)) {
            acks.send(command.getSourceUserId(), command.getSequence(), LMashPayload.ACK_REJECTED);
            return Outcome.REFUSED;
        }
        // ACK уходит до стирания: после него транспорт остановлен и ключи уничтожены. Не ушёл (нет связи): команда
        // подлинная и токен верный, стираем всё равно.
        acks.send(command.getSourceUserId(), command.getSequence(), LMashPayload.ACK_ACCEPTED);
        wiper.wipe();
        return Outcome.WIPED;
    }
}
