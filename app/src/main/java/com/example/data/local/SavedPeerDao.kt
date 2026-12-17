package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SavedPeerDao {
    @Query("SELECT * FROM saved_peers ORDER BY isTrusted DESC, lastSeenAt DESC")
    fun observeAll(): Flow<List<SavedPeerEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(peer: SavedPeerEntity)

    @Query("UPDATE saved_peers SET isTrusted = :trusted WHERE deviceName = :deviceName COLLATE NOCASE")
    suspend fun updateTrustedByName(deviceName: String, trusted: Boolean)

    @Query("DELETE FROM saved_peers WHERE ipAddress = :ipAddress")
    suspend fun deleteByIp(ipAddress: String)

    @Query("DELETE FROM saved_peers")
    suspend fun clearAll()
}
