package com.example.mobile_embedded_system.data.local;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

/**
 * Доступ к единственной строке enrollment. Все методы синхронные: вызывать не с главного потока.
 */
@Dao
public interface EnrollmentDao {

    /** Заменяет строку целиком (повторный enrollment перезаписывает прежний). */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void save(EnrollmentEntity enrollment);

    /** null, если устройство ещё не подключено к сети. */
    @Query("SELECT * FROM enrollment WHERE id = 1")
    EnrollmentEntity get();

    @Query("DELETE FROM enrollment")
    void clear();
}
