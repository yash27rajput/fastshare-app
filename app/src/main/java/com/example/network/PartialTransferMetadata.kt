package com.example.network

import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

data class PartialTransferMeta(
    val transferId: String,
    val fileName: String,
    val sizeBytes: Long,
    val prefixBytes: Long,
    val prefixSha256: String,
    val createdAt: Long
)

/**
 * Manages verified partial transfer metadata (.meta sidecars alongside .part files).
 * Prevents resuming into mismatched, truncated, or corrupted partial files.
 */
object PartialTransferMetadata {
    private const val TAG = "PartialTransferMeta"
    const val PREFIX_HASH_MAX_BYTES = 256L * 1024L

    fun metaFileFor(partialDir: File, safeId: String): File {
        return NetworkUtils.ensureFileInsideDir(partialDir, File(partialDir, "$safeId.meta"))
    }

    fun partFileFor(partialDir: File, safeId: String): File {
        return NetworkUtils.ensureFileInsideDir(partialDir, File(partialDir, "$safeId.part"))
    }

    fun writeMetadata(
        metaFile: File,
        transferId: String,
        fileName: String,
        sizeBytes: Long,
        prefixBytes: Long,
        prefixSha256: String,
        createdAt: Long = System.currentTimeMillis()
    ) {
        try {
            val json = JSONObject().apply {
                put("transferId", transferId)
                put("fileName", fileName)
                put("sizeBytes", sizeBytes)
                put("prefixBytes", prefixBytes)
                put("prefixSha256", prefixSha256)
                put("createdAt", createdAt)
            }
            metaFile.writeText(json.toString(), StandardCharsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to write partial transfer metadata", e)
        }
    }

    fun readMetadata(metaFile: File): PartialTransferMeta? {
        if (!metaFile.exists() || !metaFile.isFile) return null
        return try {
            val json = JSONObject(metaFile.readText(StandardCharsets.UTF_8))
            val transferId = json.optString("transferId", "")
            val fileName = json.optString("fileName", "")
            val sizeBytes = json.optLong("sizeBytes", -1L)
            val prefixBytes = json.optLong("prefixBytes", -1L)
            val prefixSha256 = json.optString("prefixSha256", "")
            val createdAt = json.optLong("createdAt", 0L)
            if (transferId.isBlank() || fileName.isBlank() || sizeBytes <= 0L ||
                prefixBytes <= 0L || prefixSha256.length != 64
            ) {
                null
            } else {
                PartialTransferMeta(
                    transferId = transferId,
                    fileName = fileName,
                    sizeBytes = sizeBytes,
                    prefixBytes = prefixBytes,
                    prefixSha256 = prefixSha256,
                    createdAt = createdAt
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse partial transfer metadata", e)
            null
        }
    }

    fun computePrefixSha256(file: File, maxBytes: Long = PREFIX_HASH_MAX_BYTES): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        var hashed = 0L
        FileInputStream(file).use { fis ->
            while (hashed < maxBytes) {
                val toRead = minOf(buf.size.toLong(), maxBytes - hashed).toInt()
                val read = fis.read(buf, 0, toRead)
                if (read <= 0) break
                digest.update(buf, 0, read)
                hashed += read
            }
        }
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        return hashed to hex
    }

    /**
     * Validates a candidate .part file against its .meta sidecar and expected file identity.
     * Returns the verified byte offset to resume from, or 0L if invalid/corrupted/mismatched.
     */
    fun validatePartialForResume(
        partialDir: File,
        safeId: String,
        expectedFileName: String,
        expectedSizeBytes: Long
    ): Long {
        val partFile = try {
            partFileFor(partialDir, safeId)
        } catch (_: SecurityException) {
            return 0L
        }
        val metaFile = try {
            metaFileFor(partialDir, safeId)
        } catch (_: SecurityException) {
            return 0L
        }

        if (!partFile.exists() || !partFile.isFile) {
            metaFile.delete()
            return 0L
        }

        val currentLen = partFile.length()
        if (currentLen <= 0L || currentLen >= expectedSizeBytes) {
            return 0L
        }

        val meta = readMetadata(metaFile) ?: return 0L
        if (meta.fileName != expectedFileName || meta.sizeBytes != expectedSizeBytes) {
            Log.w(TAG, "Partial file identity mismatch for id=$safeId; restarting from byte 0")
            return 0L
        }
        if (currentLen < meta.prefixBytes) {
            Log.w(TAG, "Partial file shorter than verified prefix for id=$safeId; restarting")
            return 0L
        }

        return try {
            val (actualPrefixBytes, actualPrefixHash) = computePrefixSha256(partFile, meta.prefixBytes)
            val hashMatches = actualPrefixBytes == meta.prefixBytes &&
                MessageDigest.isEqual(
                    actualPrefixHash.toByteArray(StandardCharsets.UTF_8),
                    meta.prefixSha256.toByteArray(StandardCharsets.UTF_8)
                )
            if (hashMatches) {
                currentLen
            } else {
                Log.w(TAG, "Partial file prefix SHA-256 corrupted for id=$safeId; discarding")
                0L
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed verifying partial file for id=$safeId", e)
            0L
        }
    }

    fun deletePartialAndMeta(partialDir: File, safeId: String) {
        try {
            partFileFor(partialDir, safeId).delete()
        } catch (_: Exception) {
        }
        try {
            metaFileFor(partialDir, safeId).delete()
        } catch (_: Exception) {
        }
    }

    /**
     * Safely deletes abandoned temporary .part and .meta files older than retentionMs
     * strictly inside the .partial directory. Never touches completed files.
     */
    fun cleanupAbandonedPartials(
        partialDir: File,
        retentionMs: Long,
        activeIds: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        if (!partialDir.exists() || !partialDir.isDirectory) return 0
        var deletedCount = 0
        val cutoff = nowMs - retentionMs
        try {
            partialDir.listFiles()?.forEach { file ->
                if (!file.isFile) return@forEach
                val name = file.name
                if (!name.endsWith(".part") && !name.endsWith(".meta")) return@forEach
                val baseId = name.substringBeforeLast('.')
                if (baseId in activeIds) return@forEach
                if (file.lastModified() < cutoff) {
                    if (file.delete()) deletedCount++
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed cleaning abandoned partial files", e)
        }
        return deletedCount
    }
}
