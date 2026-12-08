package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "transfer_sessions")
data class TransferSessionEntity(
    @PrimaryKey val transferId: String,
    val fileName: String,
    val sizeBytes: Long,
    val bytesTransferred: Long,
    val prefixBytes: Long,
    val prefixSha256: String,
    val partialFilePath: String,
    val peerIp: String,
    val peerName: String,
    val direction: String,
    val status: String,
    val updatedAt: Long = System.currentTimeMillis()
)
