package com.example.network

import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

data class PartialTransferMeta(
    val transferId: String,
    val fileName: String,
    val sizeBytes: Long,
    val prefixBytes: Long,
    val prefixSha256: String,
    val createdAt: Long,
    val verifiedBytes: Long = 0L,
    val tailOffset: Long = 0L,
    val tailBytes: Long = 0L,
    val tailSha256: String = "",
    val peerIp: String = "",
    val senderDeviceId: String = ""
)

data class TailHashResult(
    val offset: Long,
    val length: Long,
    val sha256: String
)

/**
 * Manages verified partial transfer metadata (.meta sidecars alongside .part files).
 * Uses atomic writes and prefix + tail SHA-256 checkpoints so transfers never resume
 * blindly onto corrupted, truncated, or unverified trailing bytes.
 */
object PartialTransferMetadata {
    private const val TAG = "PartialTransferMeta"
    const val PREFIX_HASH_MAX_BYTES = 256L * 1024L
    const val TAIL_HASH_MAX_BYTES = 64L * 1024L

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
        createdAt: Long = System.currentTimeMillis(),
        verifiedBytes: Long = 0L,
        tailOffset: Long = 0L,
        tailBytes: Long = 0L,
        tailSha256: String = "",
        peerIp: String = "",
        senderDeviceId: String = ""
    ) {
        val parent = metaFile.parentFile
        val tmpFile = if (parent != null) File(parent, "${metaFile.name}.tmp") else null
        try {
            val json = JSONObject().apply {
                put("transferId", transferId)
                put("fileName", fileName)
                put("sizeBytes", sizeBytes)
                put("prefixBytes", prefixBytes)
                put("prefixSha256", prefixSha256)
                put("createdAt", createdAt)
                if (verifiedBytes > 0L) {
                    put("verifiedBytes", verifiedBytes)
                }
                if (tailBytes > 0L && tailSha256.length == 64) {
                    put("tailOffset", tailOffset)
                    put("tailBytes", tailBytes)
                    put("tailSha256", tailSha256)
                }
                if (peerIp.isNotBlank()) {
                    put("peerIp", peerIp)
                }
                if (senderDeviceId.isNotBlank()) {
                    put("senderDeviceId", senderDeviceId)
                }
            }
            val payloadBytes = json.toString().toByteArray(StandardCharsets.UTF_8)
            if (tmpFile != null) {
                java.io.FileOutputStream(tmpFile).use { fos ->
                    fos.write(payloadBytes)
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
                if (!tmpFile.renameTo(metaFile)) {
                    java.io.FileOutputStream(metaFile).use { fos ->
                        fos.write(payloadBytes)
                        fos.flush()
                        runCatching { fos.fd.sync() }
                    }
                    tmpFile.delete()
                }
            } else {
                java.io.FileOutputStream(metaFile).use { fos ->
                    fos.write(payloadBytes)
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
            }
        } catch (e: Exception) {
            tmpFile?.delete()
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
            val verifiedBytes = json.optLong("verifiedBytes", 0L)
            val tailOffset = json.optLong("tailOffset", 0L)
            val tailBytes = json.optLong("tailBytes", 0L)
            val tailSha256 = json.optString("tailSha256", "")
            val peerIp = json.optString("peerIp", "")
            val senderDeviceId = json.optString("senderDeviceId", "")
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
                    createdAt = createdAt,
                    verifiedBytes = verifiedBytes,
                    tailOffset = tailOffset,
                    tailBytes = tailBytes,
                    tailSha256 = tailSha256,
                    peerIp = peerIp,
                    senderDeviceId = senderDeviceId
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

    fun computeTailSha256(
        file: File,
        verifiedLength: Long,
        maxBytes: Long = TAIL_HASH_MAX_BYTES
    ): TailHashResult? {
        if (verifiedLength <= 0L || !file.exists() || file.length() < verifiedLength) return null
        val tailLen = minOf(verifiedLength, maxBytes)
        val tailOffset = (verifiedLength - tailLen).coerceAtLeast(0L)
        return computeRangeSha256(file, tailOffset, tailLen)
    }

    fun computeRangeSha256(file: File, offset: Long, length: Long): TailHashResult? {
        if (offset < 0L || length <= 0L || !file.exists() || file.length() < offset + length) return null
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        var hashed = 0L
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(offset)
            while (hashed < length) {
                val toRead = minOf(buf.size.toLong(), length - hashed).toInt()
                val read = raf.read(buf, 0, toRead)
                if (read <= 0) break
                digest.update(buf, 0, read)
                hashed += read
            }
        }
        if (hashed != length) return null
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        return TailHashResult(offset = offset, length = hashed, sha256 = hex)
    }

    /**
     * Validates a candidate .part file against its .meta sidecar and expected file identity.
     * Verifies prefix SHA-256 and, when checkpointed, verifiedBytes + tail SHA-256.
     * If unverified trailing bytes exist beyond a valid verifiedBytes checkpoint, truncates
     * safely back to verifiedBytes so the receiver never appends onto unverified data.
     * Returns the verified byte offset to resume from, or 0L if invalid/corrupted/mismatched.
     */
    fun validatePartialForResume(
        partialDir: File,
        safeId: String,
        expectedFileName: String,
        expectedSizeBytes: Long,
        expectedPeerIp: String = "",
        expectedSenderDeviceId: String = ""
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
        // Reject resume when a different sender IP or stable sender device ID attempts to hijack the partial
        if (meta.senderDeviceId.isNotBlank() && expectedSenderDeviceId.isNotBlank() &&
            meta.senderDeviceId != expectedSenderDeviceId
        ) {
            Log.w(TAG, "Partial sender device ID mismatch for id=$safeId; restarting from byte 0")
            return 0L
        }
        if (meta.peerIp.isNotBlank() && expectedPeerIp.isNotBlank() &&
            meta.peerIp != expectedPeerIp &&
            (meta.senderDeviceId.isBlank() || meta.senderDeviceId != expectedSenderDeviceId)
        ) {
            Log.w(TAG, "Partial peer IP mismatch for id=$safeId; restarting from byte 0")
            return 0L
        }
        if (currentLen < meta.prefixBytes) {
            Log.w(TAG, "Partial file shorter than verified prefix for id=$safeId; restarting")
            return 0L
        }

        val targetOffset = if (meta.verifiedBytes > 0L) {
            if (meta.verifiedBytes >= expectedSizeBytes || meta.verifiedBytes < meta.prefixBytes) {
                Log.w(TAG, "Partial metadata verifiedBytes out of bounds for id=$safeId; restarting")
                return 0L
            }
            if (currentLen < meta.verifiedBytes) {
                Log.w(TAG, "Partial file truncated below verifiedBytes checkpoint for id=$safeId; restarting")
                return 0L
            }
            meta.verifiedBytes
        } else {
            currentLen
        }

        return try {
            val (actualPrefixBytes, actualPrefixHash) = computePrefixSha256(partFile, meta.prefixBytes)
            val prefixMatches = actualPrefixBytes == meta.prefixBytes &&
                MessageDigest.isEqual(
                    actualPrefixHash.toByteArray(StandardCharsets.UTF_8),
                    meta.prefixSha256.toByteArray(StandardCharsets.UTF_8)
                )
            if (!prefixMatches) {
                Log.w(TAG, "Partial file prefix SHA-256 corrupted for id=$safeId; discarding")
                return 0L
            }

            if (meta.tailBytes > 0L && meta.tailSha256.length == 64) {
                if (meta.tailOffset < 0L || meta.tailOffset + meta.tailBytes != targetOffset) {
                    Log.w(TAG, "Partial tail range mismatch for id=$safeId; discarding")
                    return 0L
                }
                val actualTail = computeRangeSha256(partFile, meta.tailOffset, meta.tailBytes)
                val tailMatches = actualTail != null &&
                    MessageDigest.isEqual(
                        actualTail.sha256.toByteArray(StandardCharsets.UTF_8),
                        meta.tailSha256.toByteArray(StandardCharsets.UTF_8)
                    )
                if (!tailMatches) {
                    Log.w(TAG, "Partial file tail SHA-256 corrupted for id=$safeId; discarding")
                    return 0L
                }
            }

            if (currentLen > targetOffset) {
                // Trim unverified trailing bytes written after the last checkpoint before resuming
                RandomAccessFile(partFile, "rw").use { raf ->
                    raf.setLength(targetOffset)
                }
                if (partFile.length() != targetOffset) {
                    return 0L
                }
            }

            targetOffset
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
            val metaFile = metaFileFor(partialDir, safeId)
            metaFile.delete()
            File(partialDir, "${metaFile.name}.tmp").delete()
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
            val grouped = mutableMapOf<String, MutableList<File>>()
            partialDir.listFiles()?.forEach { file ->
                if (!file.isFile) return@forEach
                val name = file.name
                if (!name.endsWith(".part") && !name.endsWith(".meta") && !name.endsWith(".meta.tmp")) {
                    return@forEach
                }
                val baseId = name
                    .removeSuffix(".meta.tmp")
                    .removeSuffix(".meta")
                    .removeSuffix(".part")
                if (baseId.isBlank() || baseId in activeIds) return@forEach
                grouped.getOrPut(baseId) { mutableListOf() }.add(file)
            }
            grouped.forEach { (baseId, files) ->
                val metaFile = files.firstOrNull { it.name.endsWith(".meta") }
                val metaTimestamp = metaFile?.let { readMetadata(it)?.createdAt }?.takeIf { it > 0L }
                val effectiveTimestamp = metaTimestamp ?: files.maxOfOrNull { it.lastModified() } ?: 0L
                if (effectiveTimestamp < cutoff) {
                    files.forEach { file ->
                        if (file.delete()) deletedCount++
                    }
                    Log.d(TAG, "Cleaned abandoned partial id=$baseId")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed cleaning abandoned partial files", e)
        }
        return deletedCount
    }
}
