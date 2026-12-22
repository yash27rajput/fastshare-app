package com.example.network

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import com.example.model.SelectedFileItem
import java.io.File
import java.io.FileInputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

data class NetworkConnectivityStatus(
    val isWifiEnabled: Boolean = false,
    val isWifiConnected: Boolean = false,
    val isHotspotActive: Boolean = false,
    val localIp: String? = null
) {
    /** True when either Wi-Fi is connected, Hotspot is active, or a local LAN IP is available. */
    val isReadyForSharing: Boolean
        get() = isWifiConnected || isHotspotActive || !localIp.isNullOrBlank()

    /** Show Wi-Fi prompt action only when Wi-Fi is not connected. */
    val needsWifiPrompt: Boolean
        get() = !isWifiConnected

    /** Show Hotspot prompt action only when Hotspot is not active. */
    val needsHotspotPrompt: Boolean
        get() = !isHotspotActive
}

object NetworkUtils {

    fun getRealDeviceName(context: Context): String {
        val globalName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            try {
                Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        if (!globalName.isNullOrBlank()) {
            return globalName.trim().take(32)
        }
        val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
        val model = Build.MODEL?.trim().orEmpty()
        val combined = when {
            model.isBlank() -> "Android Device"
            manufacturer.isBlank() -> model
            model.lowercase(Locale.US).startsWith(manufacturer.lowercase(Locale.US)) -> model
            else -> "${manufacturer.replaceFirstChar { it.titlecase(Locale.US) }} $model"
        }
        return combined.take(32)
    }

    fun getLocalIpv4Address(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            val candidates = mutableListOf<Pair<Int, String>>()
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val name = iface.name.lowercase(Locale.US)
                // Skip cellular carrier data, VPN tunnels, and dummy interfaces so local Wi-Fi/Hotspot is selected
                if (name.startsWith("rmnet") || name.startsWith("ccmni") ||
                    name.startsWith("pdp") || name.startsWith("wwan") ||
                    name.startsWith("tun") || name.startsWith("ppp") ||
                    name.startsWith("dummy")
                ) {
                    continue
                }
                // Prefer Hotspot AP interface only when no client Wi-Fi is up, or keep Wi-Fi wlan0 highest
                // so devices with both Wi-Fi client and SoftAP enabled advertise their reachable LAN IP predictably.
                val basePriority = when {
                    name == "wlan0" -> 0
                    name.startsWith("ap") || name.startsWith("swlan") ||
                        name.startsWith("softap") || name.startsWith("tether") ||
                        name.startsWith("wifi-ap") || name.startsWith("br") -> 1
                    name.startsWith("wlan") -> 1
                    name.startsWith("p2p") -> 2
                    name.startsWith("eth") -> 3
                    name.startsWith("rndis") || name.startsWith("usb") -> 4
                    else -> 5
                }
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (!ip.startsWith("169.254.") && !ip.startsWith("127.")) {
                            val isPrivateLan = addr.isSiteLocalAddress
                            val priority = if (isPrivateLan) basePriority else basePriority + 10
                            candidates.add(priority to ip)
                        }
                    }
                }
            }
            candidates.minByOrNull { it.first }?.second
        } catch (_: Exception) {
            null
        }
    }

    fun getAllLocalIpv4Addresses(): Set<String> {
        return try {
            val result = mutableSetOf<String>()
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        addr.hostAddress?.let { result.add(it) }
                    }
                }
            }
            result
        } catch (_: Exception) {
            emptySet()
        }
    }

    fun sanitizeFileName(raw: String?): String {
        val base = raw
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.replace(Regex("[\\u0000-\\u001F<>:\"|?*]"), "_")
            ?.trim()
            .orEmpty()
        return if (base.isBlank() || base == "." || base == "..") {
            "received_${System.currentTimeMillis()}.bin"
        } else {
            base.take(240)
        }
    }

    /**
     * Resolves an accurate MIME type from [fileName]'s extension when [providedMime] is blank
     * or generic ("application/octet-stream"), preventing MediaStore / SAF from appending ".bin".
     */
    fun resolveMimeTypeForFileName(fileName: String, providedMime: String?): String {
        val cleaned = providedMime?.trim()?.lowercase(Locale.US).orEmpty()
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        if (cleaned.isNotBlank() &&
            cleaned != "application/octet-stream" &&
            cleaned != "*/*"
        ) {
            return cleaned
        }
        if (ext.isNotBlank()) {
            val mapped = when (ext) {
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                "bmp" -> "image/bmp"
                "heic" -> "image/heic"
                "heif" -> "image/heif"
                "mp4" -> "video/mp4"
                "mkv" -> "video/x-matroska"
                "webm" -> "video/webm"
                "mov" -> "video/quicktime"
                "avi" -> "video/x-msvideo"
                "3gp" -> "video/3gpp"
                "mp3" -> "audio/mpeg"
                "wav" -> "audio/wav"
                "ogg" -> "audio/ogg"
                "flac" -> "audio/flac"
                "m4a" -> "audio/mp4"
                "aac" -> "audio/aac"
                "apk" -> "application/vnd.android.package-archive"
                "zip" -> "application/zip"
                "rar" -> "application/vnd.rar"
                "7z" -> "application/x-7z-compressed"
                "pdf" -> "application/pdf"
                "txt" -> "text/plain"
                "csv" -> "text/csv"
                "json" -> "application/json"
                "doc" -> "application/msword"
                "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                "xls" -> "application/vnd.ms-excel"
                "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                "ppt" -> "application/vnd.ms-powerpoint"
                "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            }
            if (!mapped.isNullOrBlank()) return mapped
        }
        return "application/octet-stream"
    }

    /**
     * Ensures [targetFile] resolves strictly inside [baseDir] after canonicalization,
     * preventing path traversal or symlink escape attacks.
     */
    fun ensureFileInsideDir(baseDir: File, targetFile: File): File {
        val canonicalBase = baseDir.canonicalFile
        val canonicalTarget = targetFile.canonicalFile
        val basePath = canonicalBase.path
        val targetPath = canonicalTarget.path
        val prefix = if (basePath.endsWith(File.separator)) basePath else "$basePath${File.separator}"
        if (!targetPath.startsWith(prefix)) {
            throw SecurityException("Path traversal attempt blocked")
        }
        return canonicalTarget
    }

    /**
     * Verifies whether [dir] has enough usable space for [requiredBytes] plus a safety margin.
     * Returns false when storage space cannot be determined (usableSpace <= 0L) unless
     * [allowUnknownSpace] is explicitly enabled.
     */
    fun hasSufficientStorage(
        dir: File,
        requiredBytes: Long,
        safetyMarginBytes: Long = 16L * 1024L * 1024L,
        allowUnknownSpace: Boolean = false
    ): Boolean {
        if (requiredBytes <= 0L) return true
        return try {
            if (!dir.exists()) dir.mkdirs()
            val usable = dir.usableSpace
            if (usable <= 0L) {
                allowUnknownSpace
            } else {
                usable >= requiredBytes + safetyMarginBytes || (requiredBytes < safetyMarginBytes && usable >= requiredBytes)
            }
        } catch (_: Exception) {
            allowUnknownSpace
        }
    }

    fun uniqueDestinationFile(dir: File, rawName: String): File {
        if (!dir.exists()) dir.mkdirs()
        val clean = sanitizeFileName(rawName)
        var candidate = ensureFileInsideDir(dir, File(dir, clean))
        if (!candidate.exists()) return candidate
        val dotIndex = clean.lastIndexOf('.')
        val stem = if (dotIndex > 0) clean.substring(0, dotIndex) else clean
        val ext = if (dotIndex > 0) clean.substring(dotIndex) else ""
        var counter = 1
        while (candidate.exists()) {
            candidate = ensureFileInsideDir(dir, File(dir, "${stem}_$counter$ext"))
            counter++
        }
        return candidate
    }

    fun formatTreeUriDisplayPath(uri: Uri): String {
        return try {
            val docId = DocumentsContract.getTreeDocumentId(uri)
            when {
                docId.startsWith("primary:") -> {
                    val rel = docId.removePrefix("primary:").trim('/')
                    if (rel.isBlank()) "Internal Storage" else "Internal Storage/$rel"
                }
                docId.contains(":") -> {
                    val vol = docId.substringBefore(':')
                    val rel = docId.substringAfter(':').trim('/')
                    if (rel.isBlank()) vol else "$vol/$rel"
                }
                else -> docId
            }
        } catch (_: Exception) {
            uri.lastPathSegment ?: uri.toString()
        }
    }

    /**
     * Exports received file to the user's selected SAF folder (if configured and writable),
     * or falls back to Downloads/FastShare via zero-permission MediaStore on Android 10+.
     * Returns a content:// URI if saved to custom SAF folder, or the local file path otherwise.
     */
    fun exportToSaveDestination(
        context: Context,
        sourceFile: File,
        displayName: String,
        mimeType: String,
        customTreeUriString: String?
    ): String {
        val safeName = sanitizeFileName(displayName)
        val safeMime = resolveMimeTypeForFileName(safeName, mimeType)

        if (!customTreeUriString.isNullOrBlank()) {
            var createdUri: Uri? = null
            try {
                val expectedBytes = sourceFile.length()
                val treeUri = customTreeUriString.toUri()
                val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(
                    treeUri,
                    DocumentsContract.getTreeDocumentId(treeUri)
                )
                createdUri = DocumentsContract.createDocument(
                    context.contentResolver,
                    parentDocUri,
                    safeMime,
                    safeName
                )
                if (createdUri != null) {
                    val outStream = context.contentResolver.openOutputStream(createdUri)
                    if (outStream != null) {
                        var copiedBytes = 0L
                        outStream.use { out ->
                            FileInputStream(sourceFile).use { input ->
                                copiedBytes = input.copyTo(out, bufferSize = 256 * 1024)
                            }
                            out.flush()
                        }
                        if (copiedBytes == expectedBytes) {
                            // Delete temporary app-private copy only after verified full write
                            sourceFile.delete()
                            return createdUri.toString()
                        } else {
                            try {
                                DocumentsContract.deleteDocument(context.contentResolver, createdUri)
                            } catch (_: Exception) {
                            }
                        }
                    } else {
                        try {
                            DocumentsContract.deleteDocument(context.contentResolver, createdUri)
                        } catch (_: Exception) {
                        }
                    }
                }
            } catch (_: Exception) {
                createdUri?.let {
                    try {
                        DocumentsContract.deleteDocument(context.contentResolver, it)
                    } catch (_: Exception) {
                    }
                }
                // Fall back to default Downloads/FastShare export
            }
        }

        val mediaStoreUri = exportToDownloadsIfSupported(context, sourceFile, safeName, safeMime)
        if (mediaStoreUri != null) {
            // Delete temporary app-private copy once safely committed to Downloads/FastShare
            sourceFile.delete()
            return mediaStoreUri
        }
        return sourceFile.absolutePath
    }

    /**
     * Exports received file to Downloads/FastShare via MediaStore on Android 10+ (API 29+).
     * On Android 9 and older (API < 29), returns null so the file safely remains in app-private
     * storage (`filesDir/ReceivedFiles`) without requiring broad legacy storage permissions.
     */
    private fun exportToDownloadsIfSupported(
        context: Context,
        sourceFile: File,
        displayName: String,
        mimeType: String
    ): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val resolver = context.contentResolver
        var insertedUri: Uri? = null
        return try {
            val expectedBytes = sourceFile.length()
            val safeName = sanitizeFileName(displayName)
            val resolvedMime = resolveMimeTypeForFileName(safeName, mimeType)
            val lastDot = safeName.lastIndexOf('.')
            val rawExt = if (lastDot > 0) safeName.substring(lastDot + 1).lowercase(Locale.US) else ""
            // Treat only real file extensions (not numeric year suffixes like "report.2026") as extensions
            val hasKnownExtension = rawExt.isNotBlank() &&
                rawExt.any { it.isLetter() } &&
                MimeTypeMap.getSingleton().hasExtension(rawExt)
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                if (!hasKnownExtension) {
                    put(MediaStore.Downloads.MIME_TYPE, resolvedMime)
                }
                put(
                    MediaStore.Downloads.RELATIVE_PATH,
                    "${Environment.DIRECTORY_DOWNLOADS}/FastShare"
                )
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            insertedUri = uri
            val outStream = resolver.openOutputStream(uri)
                ?: throw IllegalStateException("Unable to open MediaStore output stream")
            var copiedBytes = 0L
            outStream.use { out ->
                FileInputStream(sourceFile).use { input ->
                    copiedBytes = input.copyTo(out, bufferSize = 256 * 1024)
                }
                out.flush()
            }
            if (copiedBytes != expectedBytes) {
                throw IllegalStateException("Incomplete MediaStore export ($copiedBytes/$expectedBytes)")
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            val updatedRows = resolver.update(uri, values, null, null)
            if (updatedRows <= 0) {
                throw IllegalStateException("Failed finalizing MediaStore pending entry")
            }
            uri.toString()
        } catch (_: Exception) {
            insertedUri?.let {
                try {
                    resolver.delete(it, null, null)
                } catch (_: Exception) {
                }
            }
            null
        }
    }

    fun resolveSelectedFile(context: Context, uri: Uri): SelectedFileItem? {
        return try {
            val resolver = context.contentResolver
            var displayName: String? = null
            var sizeBytes = 0L

            if ("file".equals(uri.scheme, ignoreCase = true)) {
                val file = uri.path?.let { File(it) }
                if (file != null && file.name.isNotBlank()) {
                    displayName = file.name
                    if (file.exists()) sizeBytes = file.length()
                }
            }

            if (displayName.isNullOrBlank() || sizeBytes <= 0L) {
                try {
                    resolver.query(
                        uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                        null,
                        null,
                        null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (nameIdx >= 0 && displayName.isNullOrBlank()) {
                                cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let {
                                    displayName = it
                                }
                            }
                            if (sizeIdx >= 0 && !cursor.isNull(sizeIdx) && sizeBytes <= 0L) {
                                sizeBytes = cursor.getLong(sizeIdx)
                            }
                        }
                    }
                } catch (_: Exception) {
                    // Some providers reject custom projections; try fallback below
                }
            }

            if (displayName.isNullOrBlank()) {
                val rawSegment = uri.lastPathSegment?.let { seg ->
                    runCatching { URLDecoder.decode(seg, StandardCharsets.UTF_8.name()) }.getOrDefault(seg)
                }
                val extracted = rawSegment
                    ?.substringAfterLast(':')
                    ?.substringAfterLast('/')
                    ?.substringAfterLast('\\')
                    ?.trim()
                if (!extracted.isNullOrBlank() && extracted.contains('.')) {
                    displayName = extracted
                }
            }

            val rawMime = runCatching { resolver.getType(uri) }.getOrNull()
            val finalName = if (!displayName.isNullOrBlank()) {
                sanitizeFileName(displayName)
            } else {
                val guessedExt = rawMime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
                if (!guessedExt.isNullOrBlank()) {
                    "file_${System.currentTimeMillis()}.$guessedExt"
                } else {
                    "file_${System.currentTimeMillis()}"
                }
            }

            if (sizeBytes <= 0L) {
                runCatching {
                    resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                        if (afd.length > 0L) sizeBytes = afd.length
                    }
                }
            }
            if (sizeBytes <= 0L) {
                // Bounded fallback probe (8 MB max) so providers omitting metadata never stall UI/IO on multi-GB files
                val maxProbeBytes = 8L * 1024L * 1024L
                runCatching {
                    resolver.openInputStream(uri)?.use { input ->
                        val buf = ByteArray(32 * 1024)
                        var total = 0L
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            total += read
                            if (total > maxProbeBytes) {
                                total = 0L
                                break
                            }
                        }
                        sizeBytes = total
                    }
                }
            }
            val mimeType = resolveMimeTypeForFileName(finalName, rawMime)
            SelectedFileItem(
                uri = uri,
                displayName = finalName,
                sizeBytes = sizeBytes.coerceAtLeast(0L),
                mimeType = mimeType
            )
        } catch (_: Exception) {
            null
        }
    }

    data class FolderResolutionResult(
        val files: List<SelectedFileItem>,
        val truncated: Boolean
    )

    /**
     * Traverses a SAF directory tree URI iteratively (cycle-safe and bounded) and returns
     * all regular non-hidden files inside it as [SelectedFileItem]s.
     */
    fun resolveFolderFiles(
        context: Context,
        treeUri: Uri,
        maxFiles: Int = 500
    ): List<SelectedFileItem> = resolveFolderFilesWithStatus(context, treeUri, maxFiles).files

    fun resolveFolderFilesWithStatus(
        context: Context,
        treeUri: Uri,
        maxFiles: Int = 500
    ): FolderResolutionResult {
        return try {
            val resolver = context.contentResolver
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val queue = ArrayDeque<String>()
            val visitedDirs = HashSet<String>()
            val results = mutableListOf<SelectedFileItem>()
            var truncated = false
            queue.addLast(rootDocId)

            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
            )

            while (queue.isNotEmpty() && !truncated) {
                val currentDirId = queue.removeFirst()
                if (!visitedDirs.add(currentDirId)) continue

                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, currentDirId)
                try {
                    resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                        val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                        val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                        val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                        val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)

                        while (cursor.moveToNext()) {
                            val childId = if (idIdx >= 0) cursor.getString(idIdx) else continue
                            if (childId.isNullOrBlank()) continue
                            val rawName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                            val rawMime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""

                            if (rawMime == DocumentsContract.Document.MIME_TYPE_DIR) {
                                if (!rawName.startsWith(".")) {
                                    queue.addLast(childId)
                                }
                                continue
                            }

                            if (rawName.startsWith(".")) continue
                            if (results.size >= maxFiles) {
                                truncated = true
                                break
                            }
                            val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                            val sizeFromCursor = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                                cursor.getLong(sizeIdx).coerceAtLeast(0L)
                            } else {
                                -1L
                            }
                            if (rawName.isNotBlank() && sizeFromCursor > 0L) {
                                val safeName = sanitizeFileName(rawName)
                                val safeMime = resolveMimeTypeForFileName(safeName, rawMime)
                                results.add(
                                    SelectedFileItem(
                                        uri = fileUri,
                                        displayName = safeName,
                                        sizeBytes = sizeFromCursor,
                                        mimeType = safeMime
                                    )
                                )
                            } else {
                                resolveSelectedFile(context, fileUri)?.let { results.add(it) }
                            }
                        }
                    }
                } catch (_: Exception) {
                    // Skip unreadable subfolder cleanly
                }
            }
            FolderResolutionResult(files = results, truncated = truncated)
        } catch (_: Exception) {
            FolderResolutionResult(files = emptyList(), truncated = false)
        }
    }

    fun isValidIpv4(ip: String): Boolean {
        val parts = ip.trim().split(".")
        if (parts.size != 4) return false
        val octets = IntArray(4)
        for (i in 0..3) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || !part.all(Char::isDigit)) return false
            if (part.length > 1 && part.startsWith('0')) return false
            val num = part.toIntOrNull() ?: return false
            if (num !in 0..255) return false
            octets[i] = num
        }
        // Reject unspecified (0.0.0.0), limited broadcast (255.255.255.255), and multicast (224.0.0.0-239.255.255.255)
        if (octets[0] == 0 && octets[1] == 0 && octets[2] == 0 && octets[3] == 0) return false
        if (octets[0] == 255 && octets[1] == 255 && octets[2] == 255 && octets[3] == 255) return false
        if (octets[0] in 224..239) return false
        return true
    }

    /**
     * Normalizes remote socket addresses by stripping IPv6 zone/scope IDs (e.g. `%wlan0`)
     * and unwrapping IPv4-mapped IPv6 addresses (`::ffff:192.168.1.5` -> `192.168.1.5`).
     */
    fun normalizeRemoteIp(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        val withoutScope = trimmed.substringBefore('%')
        val lower = withoutScope.lowercase(Locale.US)
        if (lower.startsWith("::ffff:")) {
            val mapped = withoutScope.substring(7)
            if (isValidIpv4(mapped)) return mapped
        }
        return withoutScope
    }

    /**
     * Returns true when [ip] is an IPv6 link-local address (`fe80::` - `febf::`),
     * which cannot be dialed reliably across Android sockets without an interface scope ID.
     */
    fun isLinkLocalIpv6(ip: String): Boolean {
        val lower = ip.trim().lowercase(Locale.US)
        return lower.startsWith("fe8") ||
            lower.startsWith("fe9") ||
            lower.startsWith("fea") ||
            lower.startsWith("feb")
    }

    fun isWifiEnabled(context: Context): Boolean {
        return try {
            val wifiManager = context.applicationContext
                .getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wifiManager?.isWifiEnabled == true
        } catch (_: Exception) {
            false
        }
    }

    fun isWifiConnected(context: Context): Boolean {
        try {
            val cm = context.applicationContext
                .getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            if (cm != null) {
                val activeCaps = cm.getNetworkCapabilities(cm.activeNetwork)
                if (activeCaps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true) {
                    return true
                }
                @Suppress("DEPRECATION")
                val networks = cm.allNetworks
                if (networks.any { net ->
                        cm.getNetworkCapabilities(net)
                            ?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true
                    }
                ) {
                    return true
                }
            }
        } catch (_: Exception) {
            // Fall through to interface check
        }
        return hasActiveWifiClientInterface()
    }

    private fun hasActiveWifiClientInterface(): Boolean {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            interfaces.any { iface ->
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) return@any false
                val name = iface.name.lowercase(Locale.US)
                val isClientWifi = name == "wlan0" || name == "eth0"
                isClientWifi && iface.inetAddresses.toList().any { addr ->
                    addr is Inet4Address && !addr.isLoopbackAddress &&
                        addr.hostAddress?.startsWith("169.254.") == false
                }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isHotspotInterfaceActive(): Boolean {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            interfaces.any { iface ->
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) return@any false
                val name = iface.name.lowercase(Locale.US)
                val isApName = name.startsWith("ap") ||
                    name.startsWith("swlan") ||
                    name.startsWith("softap") ||
                    name.startsWith("tether") ||
                    name.startsWith("wifi-ap") ||
                    name.startsWith("br") ||
                    name == "wlan1" ||
                    name == "wlan2"
                isApName && iface.inetAddresses.toList().any { it is Inet4Address && !it.isLoopbackAddress }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isHotspotActive(context: Context): Boolean {
        if (isHotspotInterfaceActive()) return true
        return isWifiApEnabledReflective(context)
    }

    private fun isWifiApEnabledReflective(context: Context): Boolean {
        val wifiManager = try {
            context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        } catch (_: Exception) {
            null
        } ?: return false

        try {
            val method = wifiManager.javaClass.getDeclaredMethod("isWifiApEnabled")
            method.isAccessible = true
            if ((method.invoke(wifiManager) as? Boolean) == true) return true
        } catch (_: Exception) {
        }

        return try {
            val method = wifiManager.javaClass.getDeclaredMethod("getWifiApState")
            method.isAccessible = true
            val state = method.invoke(wifiManager) as? Int
            // WIFI_AP_STATE_ENABLING = 12, WIFI_AP_STATE_ENABLED = 13
            state == 12 || state == 13
        } catch (_: Exception) {
            false
        }
    }

    fun getConnectivityStatus(context: Context, cachedLocalIp: String? = getLocalIpv4Address()): NetworkConnectivityStatus {
        val wifiEnabled = isWifiEnabled(context)
        val wifiConnected = isWifiConnected(context)
        val hotspotActive = isHotspotActive(context)
        return NetworkConnectivityStatus(
            isWifiEnabled = wifiEnabled,
            isWifiConnected = wifiConnected,
            isHotspotActive = hotspotActive,
            localIp = cachedLocalIp
        )
    }

    fun openWifiEnablePanel(context: Context) {
        val intents = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(Intent(Settings.Panel.ACTION_WIFI))
            }
            add(Intent(Settings.ACTION_WIFI_SETTINGS))
        }
        launchFirstAvailableIntent(context, intents)
    }

    fun openHotspotSettings(context: Context) {
        val intents = listOf(
            Intent().setClassName(
                "com.android.settings",
                "com.android.settings.TetherSettings"
            ),
            Intent("android.settings.TETHER_SETTINGS"),
            Intent(Settings.ACTION_WIRELESS_SETTINGS)
        )
        launchFirstAvailableIntent(context, intents)
    }

    private fun launchFirstAvailableIntent(context: Context, intents: List<Intent>) {
        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return
            } catch (_: Exception) {
                // Try next fallback settings screen
            }
        }
    }
}
