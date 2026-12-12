package com.example.mobile_embedded_system.domain.orders;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.example.mobile_embedded_system.data.local.CommandEntity;
import com.example.mobile_embedded_system.data.local.FakeCommandDao;
import com.example.mobile_embedded_system.data.model.LMashPayload;

import org.junit.Test;

import java.util.List;

/** Журнал приказов командира: только исходящие, новые первыми, с адресатом, подписью, статусом и причиной. */
public class OrderJournalEntryTest {

    @Test
    public void captionsNameEveryOrderType() {
        assertEquals("Запрос связи", OrderJournalEntry.captionOf(LMashPayload.CMD_CHECK_IN));
        assertEquals("Цель / стоять", OrderJournalEntry.captionOf(LMashPayload.CMD_HOLD));
        assertEquals("Вернуться на базу", OrderJournalEntry.captionOf(LMashPayload.CMD_RETURN));
        assertEquals("Стереть данные удалённо", OrderJournalEntry.captionOf(LMashPayload.CMD_WIPE));
        assertEquals("Приказ (тип 9)", OrderJournalEntry.captionOf(9));
    }

    @Test
    public void entryCarriesAddresseeStatusReasonAndTime() {
        CommandEntity failed = new FakeCommandDao().addOutgoing("o1", "mesh-a", 2000L, LMashPayload.CMD_WIPE, 77L,
                1_700_000_000_000L, CommandStatus.FAILED);
        failed.failReason = OutgoingOrders.REASON_NO_RESPONSE;

        OrderJournalEntry entry = OrderJournalEntry.from(failed, 0xA0L);

        assertEquals("o1", entry.getId());
        assertEquals(2000L, entry.getDestinationUserId());
        assertEquals(0xA0L, entry.getDestinationSerial());
        assertEquals(LMashPayload.CMD_WIPE, entry.getCommandType());
        assertEquals("Стереть данные удалённо", entry.getCaption());
        assertEquals(CommandStatus.FAILED, entry.getStatus());
        assertEquals("нет ответа", entry.getFailReason());
        assertEquals(77L, entry.getSequence());
        assertEquals(1_700_000_000_000L, entry.getTimestampMs());
    }

    @Test
    public void outgoingKeepsOnlyOutboundRowsNewestFirstAndResolvesSerials() {
        FakeCommandDao dao = new FakeCommandDao();
        dao.addOutgoing("old", "mesh-a", 2000L, LMashPayload.CMD_HOLD, 1, 1_000L, CommandStatus.ACKNOWLEDGED);
        dao.addOutgoing("new", "mesh-a", 2001L, LMashPayload.CMD_RETURN, 2, 3_000L, CommandStatus.DISPATCHED);
        dao.addIncoming("in", "mesh-a", 1001L, LMashPayload.CMD_HOLD, 3, 2_000L, CommandStatus.RECEIVED);

        List<OrderJournalEntry> journal = OrderJournalEntry.outgoing(dao.getAllCommandsSync(), userId -> userId * 10);

        assertEquals(2, journal.size());
        assertEquals("new", journal.get(0).getId());
        assertEquals(20010L, journal.get(0).getDestinationSerial());
        assertEquals("old", journal.get(1).getId());
        assertNull(journal.get(1).getFailReason());
    }

    @Test
    public void nullRowsGiveAnEmptyJournalAndMissingResolverGivesZeroSerial() {
        assertEquals(0, OrderJournalEntry.outgoing(null, null).size());

        FakeCommandDao dao = new FakeCommandDao();
        dao.addOutgoing("o1", "mesh-a", 2000L, LMashPayload.CMD_HOLD, 1, 1_000L, CommandStatus.DISPATCHED);
        assertEquals(0L, OrderJournalEntry.outgoing(dao.getAllCommandsSync(), null).get(0).getDestinationSerial());
    }
}
