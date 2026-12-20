package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface TransferSessionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(session: TransferSessionEntity)

    @Query("SELECT * FROM transfer_sessions WHERE transferId = :transferId LIMIT 1")
    suspend fun getById(transferId: String): TransferSessionEntity?

    @Query("SELECT * FROM transfer_sessions WHERE status IN ('IN_PROGRESS', 'INTERRUPTED', 'PAUSED') ORDER BY updatedAt DESC")
    suspend fun getResumableSessions(): List<TransferSessionEntity>

    @Query("UPDATE transfer_sessions SET bytesTransferred = :bytesTransferred, updatedAt = :updatedAt WHERE transferId = :transferId")
    suspend fun updateProgress(transferId: String, bytesTransferred: Long, updatedAt: Long)

    @Query("DELETE FROM transfer_sessions WHERE transferId = :transferId")
    suspend fun deleteById(transferId: String)

    @Query("DELETE FROM transfer_sessions WHERE updatedAt < :cutoffTimestamp AND status != 'IN_PROGRESS'")
    suspend fun deleteStaleSessions(cutoffTimestamp: Long)

    @Query("DELETE FROM transfer_sessions")
    suspend fun clearAll()
}
