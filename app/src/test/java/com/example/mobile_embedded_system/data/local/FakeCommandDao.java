package com.example.mobile_embedded_system.data.local;

import androidx.lifecycle.LiveData;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** In-memory {@link CommandDao} для тестов приказов: те же правила выборки, что в запросах Room. */
public final class FakeCommandDao implements CommandDao {

    public final Map<String, CommandEntity> rows = new LinkedHashMap<>();

    @Override
    public void insert(CommandEntity command) {
        rows.put(command.id, command);
    }

    @Override
    public LiveData<List<CommandEntity>> getCommandsForNetwork(String networkId) {
        return null;
    }

    @Override
    public List<CommandEntity> getCommandsForNetworkSync(String networkId) {
        List<CommandEntity> out = new ArrayList<>();
        for (CommandEntity c : rows.values()) {
            if (networkId.equals(c.networkId)) out.add(c);
        }
        return out;
    }

    @Override
    public List<CommandEntity> getAllCommandsSync() {
        return new ArrayList<>(rows.values());
    }

    @Override
    public CommandEntity getByIdSync(String id) {
        return rows.get(id);
    }

    @Override
    public List<CommandEntity> getByDirectionSync(String networkId, String direction) {
        List<CommandEntity> out = new ArrayList<>();
        for (CommandEntity c : rows.values()) {
            if (networkId.equals(c.networkId) && direction.equals(c.direction)) out.add(c);
        }
        return out;
    }

    @Override
    public int updateStatus(String id, String status) {
        CommandEntity c = rows.get(id);
        if (c == null) return 0;
        c.status = status;
        return 1;
    }

    @Override
    public int updateStatusWithReason(String id, String status, String reason) {
        CommandEntity c = rows.get(id);
        if (c == null) return 0;
        c.status = status;
        c.failReason = reason;
        return 1;
    }

    @Override
    public List<CommandEntity> getOutgoingBySequenceSync(String networkId, long sequence) {
        List<CommandEntity> out = new ArrayList<>();
        for (CommandEntity c : rows.values()) {
            if (networkId.equals(c.networkId) && CommandEntity.DIRECTION_OUT.equals(c.direction)
                    && c.sequence == sequence) out.add(c);
        }
        return out;
    }

    /** Исходящий приказ командира в заданном статусе. */
    public CommandEntity addOutgoing(String id, String networkId, long destinationUserId, int commandType,
                                     long sequence, long timestampMs,
                                     com.example.mobile_embedded_system.domain.orders.CommandStatus status) {
        CommandEntity c = new CommandEntity(id, networkId, 1001L, destinationUserId, commandType, sequence, timestampMs);
        c.setStatusValue(status);
        c.direction = CommandEntity.DIRECTION_OUT;
        insert(c);
        return c;
    }

    /** Входящий приказ бойца (источник: userId командира). */
    public CommandEntity addIncoming(String id, String networkId, long sourceUserId, int commandType,
                                     long sequence, long timestampMs,
                                     com.example.mobile_embedded_system.domain.orders.CommandStatus status) {
        CommandEntity c = new CommandEntity(id, networkId, sourceUserId, 2000L, commandType, sequence, timestampMs);
        c.setStatusValue(status);
        c.direction = CommandEntity.DIRECTION_IN;
        insert(c);
        return c;
    }
}
