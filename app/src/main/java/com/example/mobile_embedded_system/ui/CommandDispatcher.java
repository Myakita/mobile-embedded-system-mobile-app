package com.example.mobile_embedded_system.ui;

import com.example.mobile_embedded_system.domain.TacticalCommand;
import com.example.mobile_embedded_system.domain.orders.CommandStatus;

/**
 * Общее ядро отправки приказа: применить к имитатору (в режиме имитатора), попробовать передать в
 * эфир и записать в журнал приказов только принятый приказ. Журнал не должен содержать приказов,
 * которых экран не принял («НЕТ СВЯЗИ»), иначе история расходится с тем, что видит оператор.
 * Без Android-зависимостей, поэтому проверяется на JVM.
 *
 * <p>Статус записи: ушёл в эфир — DISPATCHED («отправлено», брокер принял публикацию, а не «доставлено»);
 * принят имитатором без эфира — ACKNOWLEDGED (имитатор исполняет приказ и отвечает сразу). Вызывается на
 * потоке репозитория: отправка читает и пишет БД (sequence), на главном потоке ей нечего делать.
 */
final class CommandDispatcher {

    interface Link {
        /** @return true, если приказ действительно ушёл в MQTT или Direct. */
        boolean transmit(TacticalCommand command);
    }

    interface Journal {
        void store(long targetUserId, int commandType, CommandStatus status, boolean sentOverAir);
    }

    private final Link link;
    private final Journal journal;
    private final String noLinkReason;

    CommandDispatcher(Link link, Journal journal, String noLinkReason) {
        this.link = link;
        this.journal = journal;
        this.noLinkReason = noLinkReason;
    }

    /**
     * @param mock       включён режим имитатора: приказ принят независимо от транспорта
     * @param mockEffect действие над генератором; выполняется только при mock
     */
    TelemetryViewModel.DispatchResult dispatch(TacticalCommand command, long targetUserId, int commandType,
                                               boolean mock, Runnable mockEffect) {
        if (mock && mockEffect != null) {
            mockEffect.run();
        }
        boolean sent = link.transmit(command);
        if (!(mock || sent)) {
            return TelemetryViewModel.DispatchResult.rejected(noLinkReason);
        }
        journal.store(targetUserId, commandType, sent ? CommandStatus.DISPATCHED : CommandStatus.ACKNOWLEDGED, sent);
        return TelemetryViewModel.DispatchResult.accepted(sent);
    }
}
