package com.example.mobile_embedded_system.data.local;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

/**
 * Запросы к seq_state. Тексты SELECT/DELETE вынесены в константы, чтобы юнит-тест мог исполнить те же
 * самые запросы на настоящей SQLite (sqlite-jdbc): аннотации Room во время выполнения не видны.
 * Методы синхронные: вызывать не с главного потока.
 */
@Dao
public interface SeqDao {

    String SQL_GET = "SELECT value FROM seq_state WHERE kind = :kind AND network_id = :networkId AND source = :source";

    String SQL_CLEAR = "DELETE FROM seq_state";

    /** Только принятые (kind IN) одной сети: исходящий счётчик (kind OUT) и другие сети остаются. */
    String SQL_CLEAR_INBOUND = "DELETE FROM seq_state WHERE kind = 'IN' AND network_id = :networkId";

    /** null, если строки нет. */
    @Query(SQL_GET)
    Long get(String kind, String networkId, String source);

    /**
     * Записывает значение, заменяя строку с тем же (kind, networkId, source). Монотонность проверяет
     * вызывающий (ReplayGuard), DAO её не навязывает.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void put(SeqEntity entry);

    @Query(SQL_CLEAR)
    void clear();

    @Query(SQL_CLEAR_INBOUND)
    void clearInbound(String networkId);
}
