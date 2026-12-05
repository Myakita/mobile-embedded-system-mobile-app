package com.example.mobile_embedded_system.data.local;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import java.util.List;

@Dao
public interface SubjectDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insert(SubjectEntity subject);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertAll(List<SubjectEntity> subjects);

    @Query("SELECT * FROM subjects")
    List<SubjectEntity> getAllSubjectsSync();

    @androidx.room.Transaction
    default void replaceNetwork(String networkId, List<SubjectEntity> subjects) {
        deleteForNetwork(networkId);
        insertAll(subjects);
    }

    @Query("DELETE FROM subjects")
    void deleteAll();

    @Query("SELECT * FROM subjects WHERE network_id = :networkId")
    LiveData<List<SubjectEntity>> getSubjectsForNetwork(String networkId);

    @Query("SELECT * FROM subjects WHERE network_id = :networkId")
    List<SubjectEntity> getSubjectsForNetworkSync(String networkId);

    @Query("SELECT * FROM subjects WHERE network_id = :networkId AND id = :id LIMIT 1")
    SubjectEntity getSubjectByIdSync(String networkId, String id);

    @Query("SELECT * FROM subjects WHERE network_id = :networkId AND user_id = :userId LIMIT 1")
    SubjectEntity getSubjectByUserIdSync(String networkId, long userId);

    @Query("DELETE FROM subjects WHERE network_id = :networkId")
    void deleteForNetwork(String networkId);
}
