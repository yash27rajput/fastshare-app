package com.example.data.repository

import android.util.Log
import com.example.data.local.SavedPeerDao
import com.example.data.local.SavedPeerEntity
import com.example.data.local.TransferHistoryDao
import com.example.data.local.TransferHistoryEntity
import com.example.data.local.TransferSessionDao
import com.example.data.local.TransferSessionEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class TransferHistoryRepository(
    private val dao: TransferHistoryDao,
    private val sessionDao: TransferSessionDao? = null,
    private val savedPeerDao: SavedPeerDao? = null
) {
    companion object {
        private const val TAG = "TransferHistoryRepo"
        private const val DEDUP_WINDOW_MS = 3_000L
        private const val MAX_PENDING_PATH_UPDATES = 64
    }

    private val recordMutex = Mutex()
    private val pendingPathUpdates = LinkedHashMap<String, String>()

    val historyFlow: Flow<List<TransferHistoryEntity>> = dao.observeAll()
    val savedPeersFlow: Flow<List<SavedPeerEntity>> = savedPeerDao?.observeAll() ?: emptyFlow()

    suspend fun recordTransfer(entry: TransferHistoryEntity): Long = recordMutex.withLock {
        try {
            if (entry.transferKey.isNotBlank()) {
                val pendingPath = pendingPathUpdates.remove(entry.transferKey)
                val resolvedEntry = if (pendingPath != null) {
                    entry.copy(localFilePath = pendingPath)
                } else {
                    entry
                }
                val existing = dao.findByTransferKey(resolvedEntry.transferKey)
                if (existing != null) {
                    return@withLock dao.insert(resolvedEntry.copy(id = existing.id))
                }
                return@withLock dao.insert(resolvedEntry)
            }

            val since = (entry.timestamp - DEDUP_WINDOW_MS).coerceAtLeast(0L)
            val recentDup = dao.findRecentDuplicate(
                fileName = entry.fileName,
                sizeBytes = entry.sizeBytes,
                direction = entry.direction,
                status = entry.status,
                peerIp = entry.peerIp,
                sinceTimestamp = since
            )
            if (recentDup != null) {
                return@withLock recentDup.id
            }

            dao.insert(entry)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to persist transfer history entry", e)
            -1L
        }
    }

    suspend fun updateLocalFilePath(transferKey: String, localFilePath: String) = recordMutex.withLock {
        if (transferKey.isBlank() || localFilePath.isBlank()) return@withLock
        try {
            val existing = dao.findByTransferKey(transferKey)
            if (existing != null) {
                dao.updateLocalFilePathByTransferKey(transferKey, localFilePath)
            } else {
                if (pendingPathUpdates.size >= MAX_PENDING_PATH_UPDATES) {
                    val oldestKey = pendingPathUpdates.entries.firstOrNull()?.key
                    if (oldestKey != null) pendingPathUpdates.remove(oldestKey)
                }
                pendingPathUpdates[transferKey] = localFilePath
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update localFilePath for transferKey=$transferKey", e)
        }
    }

    suspend fun updateFileInfo(id: Long, newFileName: String, newLocalPath: String?) = recordMutex.withLock {
        try {
            dao.updateFileInfoById(id, newFileName, newLocalPath)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update renamed file info id=$id", e)
        }
    }

    suspend fun deleteEntry(id: Long) {
        try {
            dao.deleteById(id)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete history entry id=$id", e)
        }
    }

    suspend fun clearHistory() {
        try {
            dao.clearAll()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear transfer history", e)
        }
    }

    suspend fun saveTransferSession(session: TransferSessionEntity) {
        val sDao = sessionDao ?: return
        try {
            sDao.upsert(session)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save transfer session", e)
        }
    }

    suspend fun getTransferSession(transferId: String): TransferSessionEntity? {
        val sDao = sessionDao ?: return null
        return try {
            sDao.getById(transferId)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read transfer session", e)
            null
        }
    }

    suspend fun getResumableSessions(): List<TransferSessionEntity> {
        val sDao = sessionDao ?: return emptyList()
        return try {
            sDao.getResumableSessions()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to query resumable sessions", e)
            emptyList()
        }
    }

    suspend fun removeTransferSession(transferId: String) {
        val sDao = sessionDao ?: return
        try {
            sDao.deleteById(transferId)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete transfer session", e)
        }
    }

    suspend fun cleanupStaleSessions(cutoffTimestamp: Long) {
        val sDao = sessionDao ?: return
        try {
            sDao.deleteStaleSessions(cutoffTimestamp)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clean up stale transfer sessions", e)
        }
    }

    suspend fun recordSavedPeer(peer: SavedPeerEntity) {
        val pDao = savedPeerDao ?: return
        try {
            pDao.upsert(peer)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save peer history", e)
        }
    }

    suspend fun setSavedPeerTrusted(deviceName: String, trusted: Boolean) {
        val pDao = savedPeerDao ?: return
        try {
            pDao.updateTrustedByName(deviceName.trim(), trusted)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update peer trust flag", e)
        }
    }

    suspend fun removeSavedPeer(ipAddress: String) {
        val pDao = savedPeerDao ?: return
        try {
            pDao.deleteByIp(ipAddress)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to remove saved peer", e)
        }
    }

    suspend fun clearSavedPeers() {
        val pDao = savedPeerDao ?: return
        try {
            pDao.clearAll()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear saved peers", e)
        }
    }
}
