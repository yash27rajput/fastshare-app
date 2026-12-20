package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TransferHistoryDao {
    @Query("SELECT * FROM transfer_history ORDER BY timestamp DESC, id DESC")
    fun observeAll(): Flow<List<TransferHistoryEntity>>

    @Query("SELECT * FROM transfer_history WHERE transferKey = :transferKey ORDER BY timestamp DESC LIMIT 1")
    suspend fun findByTransferKey(transferKey: String): TransferHistoryEntity?

    @Query(
        """
        SELECT * FROM transfer_history
        WHERE fileName = :fileName
          AND sizeBytes = :sizeBytes
          AND direction = :direction
          AND status = :status
          AND peerIp = :peerIp
          AND timestamp >= :sinceTimestamp
        ORDER BY timestamp DESC
        LIMIT 1
        """
    )
    suspend fun findRecentDuplicate(
        fileName: String,
        sizeBytes: Long,
        direction: String,
        status: String,
        peerIp: String,
        sinceTimestamp: Long
    ): TransferHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: TransferHistoryEntity): Long

    @Query("UPDATE transfer_history SET localFilePath = :localFilePath WHERE transferKey = :transferKey AND transferKey != ''")
    suspend fun updateLocalFilePathByTransferKey(transferKey: String, localFilePath: String): Int

    @Query("UPDATE transfer_history SET fileName = :fileName, localFilePath = :localFilePath, mimeType = :mimeType WHERE id = :id")
    suspend fun updateFileInfoById(id: Long, fileName: String, localFilePath: String?, mimeType: String): Int

    @Query("DELETE FROM transfer_history WHERE id = :id")
    suspend fun deleteById(id: Long): Int

    @Query("DELETE FROM transfer_history")
    suspend fun clearAll()
}
