package com.example.data.repository

import android.content.Context
import android.util.Log
import com.example.data.local.FastShareDatabase
import com.example.data.local.SavedPeerDao
import com.example.data.local.SavedPeerEntity
import com.example.data.local.TransferHistoryDao
import com.example.data.local.TransferHistoryEntity
import com.example.data.local.TransferSessionDao
import com.example.data.local.TransferSessionEntity
import com.example.reliability.DiagnosticCategory
import com.example.reliability.DiagnosticSeverity
import com.example.reliability.FastShareDiagnostics
import kotlinx.coroutines.CancellationException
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
        private const val MAX_PENDING_PATH_UPDATES = 1024

        @Volatile
        private var sharedInstance: TransferHistoryRepository? = null

        fun getInstance(context: Context): TransferHistoryRepository {
            return sharedInstance ?: synchronized(this) {
                sharedInstance ?: run {
                    val db = FastShareDatabase.getInstance(context.applicationContext)
                    TransferHistoryRepository(
                        dao = db.transferHistoryDao(),
                        sessionDao = db.transferSessionDao(),
                        savedPeerDao = db.savedPeerDao()
                    ).also { sharedInstance = it }
                }
            }
        }
    }

    private val recordMutex = Mutex()
    private val pendingPathUpdates = LinkedHashMap<String, String>()

    val historyFlow: Flow<List<TransferHistoryEntity>> = dao.observeAll()
    val savedPeersFlow: Flow<List<SavedPeerEntity>> = savedPeerDao?.observeAll() ?: emptyFlow()

    suspend fun recordTransfer(entry: TransferHistoryEntity): Long = recordMutex.withLock {
        try {
            if (entry.transferKey.isNotBlank()) {
                val pendingPath = pendingPathUpdates.remove(entry.transferKey)
                val existing = dao.findByTransferKey(entry.transferKey)
                if (existing != null) {
                    val mergedPath = pendingPath
                        ?: entry.localFilePath?.takeIf { it.isNotBlank() }
                        ?: existing.localFilePath
                    val mergedSpeed = if (entry.speedBytesPerSec > 0L) {
                        entry.speedBytesPerSec
                    } else {
                        existing.speedBytesPerSec
                    }
                    val merged = entry.copy(
                        id = existing.id,
                        localFilePath = mergedPath,
                        speedBytesPerSec = mergedSpeed
                    )
                    return@withLock dao.insert(merged)
                }
                val resolvedEntry = if (pendingPath != null) {
                    entry.copy(localFilePath = pendingPath)
                } else {
                    entry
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
                val mergedPath = entry.localFilePath?.takeIf { it.isNotBlank() }
                    ?: recentDup.localFilePath
                val mergedSpeed = if (entry.speedBytesPerSec > 0L) {
                    entry.speedBytesPerSec
                } else {
                    recentDup.speedBytesPerSec
                }
                val needsUpdate = mergedPath != recentDup.localFilePath ||
                    mergedSpeed != recentDup.speedBytesPerSec
                if (needsUpdate) {
                    return@withLock dao.insert(
                        recentDup.copy(
                            localFilePath = mergedPath,
                            speedBytesPerSec = mergedSpeed
                        )
                    )
                }
                return@withLock recentDup.id
            }

            dao.insert(entry)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            recordDbError("DB_RECORD_FAILED", "Failed to persist transfer history entry", e)
            -1L
        }
    }

    suspend fun updateLocalFilePath(transferKey: String, localFilePath: String): Boolean = recordMutex.withLock {
        if (transferKey.isBlank() || localFilePath.isBlank()) return@withLock false
        try {
            val existing = dao.findByTransferKey(transferKey)
            if (existing != null) {
                dao.updateLocalFilePathByTransferKey(transferKey, localFilePath) > 0
            } else {
                if (pendingPathUpdates.size >= MAX_PENDING_PATH_UPDATES) {
                    val oldestKey = pendingPathUpdates.entries.firstOrNull()?.key
                    if (oldestKey != null) pendingPathUpdates.remove(oldestKey)
                }
                pendingPathUpdates[transferKey] = localFilePath
                true
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            recordDbError("DB_PATH_UPDATE_FAILED", "Failed to update localFilePath", e)
            false
        }
    }

    suspend fun updateFileInfo(
        id: Long,
        newFileName: String,
        newLocalPath: String?,
        newMimeType: String
    ): Boolean = recordMutex.withLock {
        try {
            dao.updateFileInfoById(id, newFileName, newLocalPath, newMimeType) > 0
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            recordDbError("DB_RENAME_FAILED", "Failed to update renamed file info id=$id", e)
            false
        }
    }

    suspend fun deleteEntry(id: Long): Boolean = recordMutex.withLock {
        try {
            dao.deleteById(id) > 0
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            recordDbError("DB_DELETE_FAILED", "Failed to delete history entry id=$id", e)
            false
        }
    }

    suspend fun clearHistory(): Boolean = recordMutex.withLock {
        try {
            pendingPathUpdates.clear()
            dao.clearAll()
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            recordDbError("DB_CLEAR_FAILED", "Failed to clear transfer history", e)
            false
        }
    }

    suspend fun saveTransferSession(session: TransferSessionEntity) {
        val sDao = sessionDao ?: return
        try {
            sDao.upsert(session)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            recordDbError("DB_SESSION_SAVE_FAILED", "Failed to save transfer session", e)
        }
    }

    suspend fun updateTransferSessionProgress(
        transferId: String,
        bytesTransferred: Long,
        updatedAt: Long = System.currentTimeMillis()
    ) {
        val sDao = sessionDao ?: return
        try {
            sDao.updateProgress(transferId, bytesTransferred, updatedAt)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            recordDbError("DB_SESSION_PROGRESS_FAILED", "Failed to update transfer session progress", e)
        }
    }

    suspend fun getTransferSession(transferId: String): TransferSessionEntity? {
        val sDao = sessionDao ?: return null
        return try {
            sDao.getById(transferId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            recordDbError("DB_SESSION_READ_FAILED", "Failed to read transfer session", e)
            null
        }
    }

    suspend fun getResumableSessions(): List<TransferSessionEntity> {
        val sDao = sessionDao ?: return emptyList()
        return try {
            sDao.getResumableSessions()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            recordDbError("DB_SESSION_QUERY_FAILED", "Failed to query resumable sessions", e)
            emptyList()
        }
    }

    suspend fun removeTransferSession(transferId: String) {
        val sDao = sessionDao ?: return
        try {
            sDao.deleteById(transferId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            recordDbError("DB_SESSION_DELETE_FAILED", "Failed to delete transfer session", e)
        }
    }

    suspend fun cleanupStaleSessions(cutoffTimestamp: Long) {
        val sDao = sessionDao ?: return
        try {
            // DAO query explicitly excludes active IN_PROGRESS sessions.
            sDao.deleteStaleSessions(cutoffTimestamp)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            recordDbError("DB_SESSION_CLEANUP_FAILED", "Failed to clean up stale transfer sessions", e)
        }
    }

    suspend fun recordSavedPeer(peer: SavedPeerEntity) {
        val pDao = savedPeerDao ?: return
        try {
            pDao.upsert(peer)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            recordDbError("DB_PEER_SAVE_FAILED", "Failed to save peer history", e)
        }
    }

    suspend fun setSavedPeerTrusted(
        deviceName: String,
        trusted: Boolean,
        peerId: String? = null,
        peerIp: String? = null
    ) {
        val pDao = savedPeerDao ?: return
        val normalized = SettingsRepository.normalizePeerName(deviceName)
        try {
            when {
                !peerId.isNullOrBlank() -> pDao.updateTrustedByPeerId(peerId, trusted)
                !peerIp.isNullOrBlank() && normalized.isNotBlank() ->
                    pDao.updateTrustedByNameAndIp(normalized, peerIp.trim(), trusted)
                normalized.isNotBlank() -> {
                    val matches = pDao.findByName(normalized)
                    // Only toggle trust by bare name when unambiguous (single saved peer).
                    if (matches.size == 1) {
                        pDao.updateTrustedByPeerId(matches.first().peerId, trusted)
                    } else if (matches.size > 1) {
                        FastShareDiagnostics.record(
                            DiagnosticCategory.CONNECTIVITY,
                            DiagnosticSeverity.WARN,
                            "PEER_TRUST_AMBIGUOUS",
                            "Skipped bare-name trust update because multiple peers share the same name"
                        )
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            recordDbError("DB_PEER_TRUST_FAILED", "Failed to update peer trust flag", e)
        }
    }

    suspend fun removeSavedPeer(ipAddress: String) {
        val pDao = savedPeerDao ?: return
        try {
            pDao.deleteByIp(ipAddress)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            recordDbError("DB_PEER_REMOVE_FAILED", "Failed to remove saved peer", e)
        }
    }

    private fun recordDbError(code: String, message: String, error: Exception) {
        Log.e(TAG, message, error)
        FastShareDiagnostics.record(
            DiagnosticCategory.STORAGE,
            DiagnosticSeverity.ERROR,
            code,
            "$message (${error.javaClass.simpleName})"
        )
    }
}
