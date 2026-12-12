package com.example.mobile_embedded_system.data.local;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import java.util.List;

@Dao
public interface CommandDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insert(CommandEntity command);

    @Query("SELECT * FROM commands WHERE network_id = :networkId ORDER BY timestamp_ms DESC")
    LiveData<List<CommandEntity>> getCommandsForNetwork(String networkId);

    @Query("SELECT * FROM commands WHERE network_id = :networkId ORDER BY timestamp_ms DESC")
    List<CommandEntity> getCommandsForNetworkSync(String networkId);

    @Query("SELECT * FROM commands ORDER BY timestamp_ms DESC")
    List<CommandEntity> getAllCommandsSync();

    @Query("SELECT * FROM commands WHERE id = :id")
    CommandEntity getByIdSync(String id);

    /** Приказы одного направления ("OUT" / "IN") в сети, новые первыми. */
    @Query("SELECT * FROM commands WHERE network_id = :networkId AND direction = :direction ORDER BY timestamp_ms DESC")
    List<CommandEntity> getByDirectionSync(String networkId, String direction);

    /**
     * Меняет статус без проверки допустимости перехода: правила переходов в
     * {@code CommandStatus.canTransitionTo}, их соблюдает репозиторий.
     * @return число изменённых строк (0, если приказа с таким id нет)
     */
    @Query("UPDATE commands SET status = :status WHERE id = :id")
    int updateStatus(String id, String status);

    /**
     * Меняет статус и причину ({@code fail_reason}, null очищает её). Правила переходов, как и у
     * {@link #updateStatus}, соблюдает вызывающий.
     * @return число изменённых строк
     */
    @Query("UPDATE commands SET status = :status, fail_reason = :reason WHERE id = :id")
    int updateStatusWithReason(String id, String status, String reason);

    /**
     * Исходящие приказы сети с этим sequence (по нему ACK сопоставляется с приказом). Номер выдаёт общий
     * счётчик сети, поэтому строка обычно одна; несколько адресатов одного номера не бывает, но вызывающий
     * всё равно сверяет адресата.
     */
    @Query("SELECT * FROM commands WHERE network_id = :networkId AND direction = 'OUT' AND sequence = :sequence")
    List<CommandEntity> getOutgoingBySequenceSync(String networkId, long sequence);
}
