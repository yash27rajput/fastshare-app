package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface SavedPeerDao {
    @Query("SELECT * FROM saved_peers ORDER BY isTrusted DESC, lastSeenAt DESC")
    fun observeAll(): Flow<List<SavedPeerEntity>>

    @Query("SELECT * FROM saved_peers WHERE peerId = :peerId LIMIT 1")
    suspend fun findById(peerId: String): SavedPeerEntity?

    @Query("SELECT * FROM saved_peers WHERE ipAddress = :ipAddress ORDER BY lastSeenAt DESC LIMIT 1")
    suspend fun findByIp(ipAddress: String): SavedPeerEntity?

    @Query("SELECT * FROM saved_peers WHERE deviceName = :deviceName COLLATE NOCASE")
    suspend fun findByName(deviceName: String): List<SavedPeerEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(peer: SavedPeerEntity): Long

    @Query(
        """
        UPDATE saved_peers
        SET ipAddress = :ipAddress,
            deviceName = :deviceName,
            deviceModel = :deviceModel,
            tcpPort = :tcpPort,
            httpPort = :httpPort,
            protocolLabel = :protocolLabel,
            lastSeenAt = :lastSeenAt
        WHERE peerId = :peerId
        """
    )
    suspend fun updateMetadata(
        peerId: String,
        ipAddress: String,
        deviceName: String,
        deviceModel: String,
        tcpPort: Int,
        httpPort: Int,
        protocolLabel: String,
        lastSeenAt: Long
    )

    @Transaction
    suspend fun upsert(peer: SavedPeerEntity) {
        val existingById = findById(peer.peerId)
        val existing = existingById ?: findByIp(peer.ipAddress)
        if (existing != null) {
            updateMetadata(
                peerId = existing.peerId,
                ipAddress = peer.ipAddress,
                deviceName = peer.deviceName.ifBlank { existing.deviceName },
                deviceModel = peer.deviceModel.ifBlank { existing.deviceModel },
                tcpPort = peer.tcpPort,
                httpPort = peer.httpPort,
                protocolLabel = peer.protocolLabel.ifBlank { existing.protocolLabel },
                lastSeenAt = maxOf(existing.lastSeenAt, peer.lastSeenAt)
            )
            // Never reset an already-trusted peer back to untrusted on metadata refresh.
            if (!existing.isTrusted && peer.isTrusted) {
                updateTrustedByPeerId(existing.peerId, true)
            }
        } else {
            insertIgnore(peer)
        }
    }

    @Query("UPDATE saved_peers SET isTrusted = :trusted WHERE peerId = :peerId")
    suspend fun updateTrustedByPeerId(peerId: String, trusted: Boolean)

    @Query("UPDATE saved_peers SET isTrusted = :trusted WHERE deviceName = :deviceName COLLATE NOCASE AND ipAddress = :ipAddress")
    suspend fun updateTrustedByNameAndIp(deviceName: String, ipAddress: String, trusted: Boolean)

    @Query("DELETE FROM saved_peers WHERE ipAddress = :ipAddress OR peerId = :ipAddress")
    suspend fun deleteByIp(ipAddress: String)

    @Query("DELETE FROM saved_peers")
    suspend fun clearAll()
}
