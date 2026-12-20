package com.example.data.local

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.example.model.SelectedFileItem
import com.example.network.NetworkUtils
import com.example.network.PartialTransferMetadata
import com.example.reliability.DiagnosticCategory
import com.example.reliability.DiagnosticSeverity
import com.example.reliability.FastShareDiagnostics
import java.io.File
import java.util.Locale

enum class FileCategory {
    ALL,
    IMAGES,
    VIDEOS,
    AUDIO,
    DOCUMENTS,
    APK,
    OTHER
}

enum class FileSortOrder {
    DATE_DESC,
    NAME_ASC,
    SIZE_DESC
}

data class StorageStatus(
    val availableBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val tempPartialBytes: Long = 0L,
    val isLowStorage: Boolean = false
)

data class RenameFileResult(
    val success: Boolean,
    val newName: String,
    val newPath: String? = null,
    val errorReason: String? = null
)

object FileManagerHelper {

    private const val LOW_STORAGE_THRESHOLD_BYTES = 500L * 1024L * 1024L
    private const val DEFAULT_AUTO_CLEANUP_AGE_MS = 24L * 60L * 60L * 1000L

    fun classify(fileName: String, mimeType: String?): FileCategory {
        val resolvedMime = NetworkUtils.resolveMimeTypeForFileName(fileName, mimeType)
            .lowercase(Locale.US)
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return when {
            ext == "apk" || resolvedMime == "application/vnd.android.package-archive" -> FileCategory.APK
            resolvedMime.startsWith("image/") ||
                ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "svg") ->
                FileCategory.IMAGES
            resolvedMime.startsWith("video/") ||
                ext in setOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v") ->
                FileCategory.VIDEOS
            resolvedMime.startsWith("audio/") ||
                ext in setOf("mp3", "wav", "ogg", "flac", "m4a", "aac", "opus") ->
                FileCategory.AUDIO
            resolvedMime.startsWith("text/") ||
                resolvedMime == "application/pdf" ||
                resolvedMime.contains("document") ||
                resolvedMime.contains("spreadsheet") ||
                resolvedMime.contains("presentation") ||
                resolvedMime == "application/msword" ||
                resolvedMime == "application/vnd.ms-excel" ||
                resolvedMime == "application/vnd.ms-powerpoint" ||
                resolvedMime == "application/json" ||
                ext in setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "rtf", "md") ->
                FileCategory.DOCUMENTS
            else -> FileCategory.OTHER
        }
    }

    fun filterAndSort(
        entries: List<TransferHistoryEntity>,
        category: FileCategory,
        sortOrder: FileSortOrder
    ): List<TransferHistoryEntity> {
        val filtered = if (category == FileCategory.ALL) {
            entries
        } else {
            entries.filter { classify(it.fileName, it.mimeType) == category }
        }
        return when (sortOrder) {
            FileSortOrder.DATE_DESC -> filtered.sortedWith(
                compareByDescending<TransferHistoryEntity> { it.timestamp }.thenByDescending { it.id }
            )
            FileSortOrder.NAME_ASC -> filtered.sortedBy { it.fileName.lowercase(Locale.US) }
            FileSortOrder.SIZE_DESC -> filtered.sortedWith(
                compareByDescending<TransferHistoryEntity> { it.sizeBytes }.thenByDescending { it.timestamp }
            )
        }
    }

    fun receivedRootDir(context: Context): File {
        return File(context.filesDir, "ReceivedFiles")
    }

    fun partialDir(context: Context): File {
        return File(receivedRootDir(context), ".partial")
    }

    fun getStorageStatus(context: Context): StorageStatus {
        return try {
            val targetDir = receivedRootDir(context).apply { if (!exists()) mkdirs() }
            val stat = StatFs(targetDir.absolutePath)
            val available = stat.availableBytes.coerceAtLeast(0L)
            val total = stat.totalBytes.coerceAtLeast(0L)
            val partialBytes = computeTempPartialBytes(context)
            StorageStatus(
                availableBytes = available,
                totalBytes = total,
                tempPartialBytes = partialBytes,
                isLowStorage = total > 0L && available < LOW_STORAGE_THRESHOLD_BYTES
            )
        } catch (_: Exception) {
            StorageStatus()
        }
    }

    fun computeTempPartialBytes(context: Context): Long {
        var total = 0L
        val pDir = partialDir(context)
        if (pDir.exists() && pDir.isDirectory) {
            pDir.listFiles()?.forEach { file ->
                if (file.isFile) total += file.length().coerceAtLeast(0L)
            }
        }
        val cacheShareDir = File(context.cacheDir, "fastshare_temp")
        if (cacheShareDir.exists() && cacheShareDir.isDirectory) {
            cacheShareDir.listFiles()?.forEach { file ->
                if (file.isFile) total += file.length().coerceAtLeast(0L)
            }
        }
        return total
    }

    /**
     * Cleans only application-owned temporary `.partial` / cache files while preserving
     * any active transfer IDs. Never deletes completed received files.
     */
    fun cleanupAppTempFiles(
        context: Context,
        activeTransferIds: Set<String> = emptySet(),
        retentionMs: Long = 0L
    ): Int {
        var removed = 0
        val pDir = partialDir(context)
        if (pDir.exists() && pDir.isDirectory) {
            removed += PartialTransferMetadata.cleanupAbandonedPartials(
                partialDir = pDir,
                retentionMs = retentionMs,
                activeIds = activeTransferIds
            )
        }
        val cacheShareDir = File(context.cacheDir, "fastshare_temp")
        if (cacheShareDir.exists() && cacheShareDir.isDirectory) {
            val cutoff = System.currentTimeMillis() - retentionMs
            cacheShareDir.listFiles()?.forEach { file ->
                if (file.isFile && (retentionMs <= 0L || file.lastModified() < cutoff)) {
                    if (file.delete()) removed++
                }
            }
        }
        if (removed > 0) {
            FastShareDiagnostics.record(
                DiagnosticCategory.STORAGE,
                DiagnosticSeverity.INFO,
                "TEMP_CLEANED",
                "Removed $removed app temporary file(s)"
            )
        }
        return removed
    }

    fun cleanupStalePartialsOnStartup(
        context: Context,
        activeTransferIds: Set<String> = emptySet()
    ): Int {
        return cleanupAppTempFiles(
            context = context,
            activeTransferIds = activeTransferIds,
            retentionMs = DEFAULT_AUTO_CLEANUP_AGE_MS
        )
    }

    fun doesEntryFileExist(context: Context, localFilePath: String?): Boolean {
        val raw = localFilePath?.trim().orEmpty()
        if (raw.isBlank()) return false
        return if (raw.startsWith("content://") || raw.startsWith("file://")) {
            val uri = raw.toUri()
            try {
                if ("file".equals(uri.scheme, ignoreCase = true)) {
                    val f = uri.path?.let { File(it) }
                    f != null && f.exists() && f.isFile
                } else {
                    try {
                        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { return true }
                    } catch (_: java.io.FileNotFoundException) {
                        return false
                    } catch (_: SecurityException) {
                        return false
                    } catch (_: Exception) {
                        // Fall back to lightweight query for virtual providers
                    }
                    context.contentResolver.query(
                        uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME),
                        null,
                        null,
                        null
                    )?.use { cursor -> cursor.moveToFirst() } ?: false
                }
            } catch (_: Exception) {
                false
            }
        } else {
            val file = File(raw)
            file.exists() && file.isFile
        }
    }

    fun shareEntry(context: Context, entry: TransferHistoryEntity): Boolean {
        val rawPath = entry.localFilePath?.trim().orEmpty()
        if (rawPath.isBlank() || !doesEntryFileExist(context, rawPath)) return false

        val shareUri: Uri = try {
            if (rawPath.startsWith("content://")) {
                rawPath.toUri()
            } else {
                val receivedRoot = receivedRootDir(context)
                val partialRoot = partialDir(context).canonicalPath
                val rawFile = if (rawPath.startsWith("file://")) {
                    rawPath.toUri().path?.let { File(it) } ?: return false
                } else {
                    File(rawPath)
                }
                val file = NetworkUtils.ensureFileInsideDir(receivedRoot, rawFile)
                val canonicalFile = file.canonicalPath
                if (!file.exists() || !file.isFile ||
                    canonicalFile == partialRoot ||
                    canonicalFile.startsWith(partialRoot + File.separator)
                ) {
                    return false
                }
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            }
        } catch (e: Exception) {
            FastShareDiagnostics.record(
                DiagnosticCategory.STORAGE,
                DiagnosticSeverity.WARN,
                "SHARE_URI_FAILED",
                "Could not build share URI for ${entry.fileName}: ${e.javaClass.simpleName}"
            )
            return false
        }

        val resolvedMime = NetworkUtils.resolveMimeTypeForFileName(entry.fileName, entry.mimeType)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = resolvedMime
            putExtra(Intent.EXTRA_STREAM, shareUri)
            putExtra(Intent.EXTRA_TITLE, entry.fileName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            val chooser = Intent.createChooser(sendIntent, entry.fileName).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(chooser)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun renameEntryFile(
        context: Context,
        entry: TransferHistoryEntity,
        desiredNewName: String
    ): RenameFileResult {
        val rawPath = entry.localFilePath?.trim().orEmpty()
        if (rawPath.isBlank() || !doesEntryFileExist(context, rawPath)) {
            return RenameFileResult(false, entry.fileName, null, "File not found on storage")
        }

        val oldExt = if (!entry.fileName.startsWith(".") && entry.fileName.contains('.')) {
            entry.fileName.substringAfterLast('.', "")
        } else {
            ""
        }
        val trimmedInput = desiredNewName.trim()
        if (trimmedInput.isBlank()) {
            return RenameFileResult(false, entry.fileName, null, "File name cannot be empty")
        }
        val inputExt = if (trimmedInput.contains('.') && !trimmedInput.startsWith(".")) {
            trimmedInput.substringAfterLast('.', "")
        } else {
            ""
        }
        val hasRealExtension = inputExt.equals(oldExt, ignoreCase = true) ||
            (inputExt.length in 2..5 && inputExt.all { it.isLetter() })
        val withExt = if (oldExt.isNotBlank() && !hasRealExtension) {
            "$trimmedInput.$oldExt"
        } else {
            trimmedInput
        }
        val cleanNewName = NetworkUtils.sanitizeFileName(withExt)
        if (cleanNewName == entry.fileName) {
            return RenameFileResult(true, cleanNewName, rawPath, null)
        }

        if (rawPath.startsWith("content://")) {
            val uri = rawPath.toUri()
            // 1. SAF DocumentsContract rename (custom folder URIs) — surface real SAF errors instead of swallowing.
            if (DocumentsContract.isDocumentUri(context, uri)) {
                return try {
                    val renamedUri = DocumentsContract.renameDocument(
                        context.contentResolver,
                        uri,
                        cleanNewName
                    )
                    if (renamedUri != null) {
                        val actualName = queryDisplayName(context, renamedUri) ?: cleanNewName
                        RenameFileResult(true, actualName, renamedUri.toString(), null)
                    } else {
                        RenameFileResult(false, entry.fileName, rawPath, "Storage provider denied rename")
                    }
                } catch (e: Exception) {
                    RenameFileResult(false, entry.fileName, rawPath, e.message ?: "Rename failed")
                }
            }

            // 2. MediaStore DISPLAY_NAME update (Downloads/FastShare etc.)
            return try {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, cleanNewName)
                }
                val rows = context.contentResolver.update(uri, values, null, null)
                if (rows > 0) {
                    val actualName = queryDisplayName(context, uri) ?: cleanNewName
                    RenameFileResult(true, actualName, uri.toString(), null)
                } else {
                    RenameFileResult(false, entry.fileName, rawPath, "Storage provider denied rename")
                }
            } catch (e: Exception) {
                RenameFileResult(false, entry.fileName, rawPath, e.message ?: "Rename failed")
            }
        }

        // Local file inside app-owned ReceivedFiles directory
        val rootDir = receivedRootDir(context)
        val sourceFile = if (rawPath.startsWith("file://")) {
            rawPath.toUri().path?.let { File(it) }
        } else {
            File(rawPath)
        } ?: return RenameFileResult(false, entry.fileName, rawPath, "Invalid local path")

        return try {
            val checkedSource = NetworkUtils.ensureFileInsideDir(rootDir, sourceFile)
            if (!checkedSource.exists()) {
                return RenameFileResult(false, entry.fileName, rawPath, "File not found on storage")
            }
            val parent = checkedSource.parentFile ?: rootDir
            val destFile = NetworkUtils.ensureFileInsideDir(parent, File(parent, cleanNewName))
            if (destFile.exists()) {
                return RenameFileResult(false, entry.fileName, rawPath, "A file with this name already exists")
            }
            if (checkedSource.renameTo(destFile)) {
                RenameFileResult(true, cleanNewName, destFile.absolutePath, null)
            } else {
                RenameFileResult(false, entry.fileName, rawPath, "Rename failed")
            }
        } catch (se: SecurityException) {
            RenameFileResult(false, entry.fileName, rawPath, se.message ?: "Protected storage path")
        } catch (e: Exception) {
            RenameFileResult(false, entry.fileName, rawPath, e.message ?: "Rename failed")
        }
    }

    fun deleteEntryFile(context: Context, entry: TransferHistoryEntity): Boolean {
        val rawPath = entry.localFilePath?.trim().orEmpty()
        if (rawPath.isBlank()) return false

        if (rawPath.startsWith("content://")) {
            val uri = rawPath.toUri()
            try {
                if (DocumentsContract.isDocumentUri(context, uri) &&
                    DocumentsContract.deleteDocument(context.contentResolver, uri)
                ) {
                    return true
                }
            } catch (_: Exception) {
            }
            return try {
                context.contentResolver.delete(uri, null, null) > 0
            } catch (_: Exception) {
                false
            }
        }

        val rootDir = receivedRootDir(context)
        val target = if (rawPath.startsWith("file://")) {
            rawPath.toUri().path?.let { File(it) } ?: return false
        } else {
            File(rawPath)
        }
        return try {
            val safeFile = NetworkUtils.ensureFileInsideDir(rootDir, target)
            if (!safeFile.exists()) true else safeFile.delete()
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Detects duplicate file selections or previously transferred files with identical name & size
     * so the user gets a clear warning before transferring duplicates.
     */
    fun findDuplicateSelectedFiles(
        selectedFiles: List<SelectedFileItem>,
        history: List<TransferHistoryEntity>,
        direction: String? = null,
        peerIp: String? = null
    ): List<String> {
        if (selectedFiles.isEmpty()) return emptyList()
        val duplicates = linkedSetOf<String>()
        val seenInSelection = mutableSetOf<String>()
        val completedKeys = history
            .asSequence()
            .filter { entry ->
                entry.status == "DONE" &&
                    (direction == null || entry.direction == direction) &&
                    (peerIp == null || entry.peerIp == peerIp)
            }
            .map { "${it.fileName.lowercase(Locale.US)}|${it.sizeBytes}" }
            .toSet()

        for (item in selectedFiles) {
            val key = "${item.displayName.lowercase(Locale.US)}|${item.sizeBytes}"
            if (!seenInSelection.add(key) || key in completedKeys) {
                duplicates.add(item.displayName)
            }
        }
        return duplicates.toList()
    }

    fun buildDisplayLocation(localFilePath: String?, isGujarati: Boolean): String {
        val raw = localFilePath?.trim().orEmpty()
        return when {
            raw.isBlank() -> if (isGujarati) "મૂળ ફાઇલ (મોકલેલ)" else "Original source"
            raw.startsWith("content://com.android.externalstorage") ->
                if (isGujarati) "કસ્ટમ ફોલ્ડર (SAF)" else "Custom Folder (SAF)"
            raw.startsWith("content://media/") -> {
                val lower = raw.lowercase(Locale.US)
                when {
                    lower.contains("/images/") -> if (isGujarati) "Pictures (MediaStore)" else "Pictures (MediaStore)"
                    lower.contains("/video/") -> if (isGujarati) "Movies (MediaStore)" else "Movies (MediaStore)"
                    lower.contains("/audio/") -> if (isGujarati) "Music (MediaStore)" else "Music (MediaStore)"
                    else -> "Downloads/FastShare"
                }
            }
            raw.startsWith("content://") ->
                if (isGujarati) "ડિવાઇસ સ્ટોરેજ (Content URI)" else "Device Storage (Content URI)"
            else -> raw
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    fun isLowStorageForTransfer(context: Context, requiredBytes: Long): Boolean {
        if (requiredBytes <= 0L) return false
        val rootDir = receivedRootDir(context).apply { if (!exists()) mkdirs() }
        return !NetworkUtils.hasSufficientStorage(rootDir, requiredBytes)
    }

    fun formatLocalNameForExport(file: File): String = file.name.ifBlank { "file" }

    val STORAGE_BUILD_SDK_SUPPORT: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
}
