package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Transfer history row.
 * Note: `transferKey` uses a non-unique index because legacy rows from MIGRATION_1_2 contain `''`
 * and Room's `@Index` annotation cannot express partial unique indexes (`WHERE transferKey != ''`).
 * Uniqueness for non-empty keys is enforced inside the shared `TransferHistoryRepository` mutex.
 */
@Entity(
    tableName = "transfer_history",
    indices = [Index(value = ["transferKey"])]
)
data class TransferHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val fileName: String,
    val sizeBytes: Long,
    val speedBytesPerSec: Long,
    val direction: String,
    val status: String,
    val peerName: String,
    val peerIp: String,
    val protocol: String,
    val localFilePath: String?,
    val mimeType: String,
    val timestamp: Long = System.currentTimeMillis(),
    val transferKey: String = ""
)
