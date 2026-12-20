package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "saved_peers",
    indices = [Index(value = ["ipAddress"])]
)
data class SavedPeerEntity(
    val ipAddress: String,
    val deviceName: String,
    val deviceModel: String = "",
    val tcpPort: Int = 9090,
    val httpPort: Int = 8080,
    val protocolLabel: String = "Wi-Fi",
    val isTrusted: Boolean = false,
    val lastSeenAt: Long = System.currentTimeMillis(),
    @PrimaryKey val peerId: String = ipAddress
)
