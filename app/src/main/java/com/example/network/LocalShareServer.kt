package com.example.network

import android.content.Context
import android.util.Log
import com.example.data.local.TransferHistoryEntity
import com.example.data.local.TransferSessionEntity
import com.example.model.ActiveTransferState
import com.example.model.IncomingTransferRequest
import com.example.model.SelectedFileItem
import com.example.model.TransferDirection
import com.example.model.TransferStatus
import com.example.optimization.RealTimeTransferAdapter
import com.example.optimization.SmartPerformanceEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class LocalShareServer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val performanceEngine: SmartPerformanceEngine,
    private val getPin: () -> String,
    private val getDeviceName: () -> String,
    private val isAutoAccept: () -> Boolean,
    private val isTurboMode: () -> Boolean,
    private val getSaveFolderUri: () -> String?,
    private val getSharedFiles: () -> List<SelectedFileItem> = { emptyList() },
    private val getMaxTransferBytes: () -> Long = { UNLIMITED_TRANSFER_BYTES },
    val authManager: WebAuthManager = WebAuthManager(),
    private val onSessionUpdated: ((TransferSessionEntity) -> Unit)? = null,
    private val onSessionRemoved: ((String) -> Unit)? = null,
    private val onTransferPathUpdated: ((transferKey: String, localFilePath: String) -> Unit)? = null,
    private val onTransferCompleted: (TransferHistoryEntity) -> Unit
) {

    companion object {
        private const val TAG = "LocalShareServer"
        const val PREFERRED_TCP_PORT = 9090
        const val PREFERRED_HTTP_PORT = 8080
        const val PROTOCOL_V1 = "FASTSHARE/1.0"
        const val PROTOCOL_HEADER = "FASTSHARE/1.1"
        const val UNLIMITED_TRANSFER_BYTES = 0L
        private const val APPROVAL_TIMEOUT_MS = 60_000L
        private const val PARTIAL_RETENTION_MS = 15 * 60 * 1000L
        private const val MAX_JSON_BODY_BYTES = 2048
        private const val MAX_HTTP_HEADERS = 64
        private const val MAX_REQUEST_LINE_BYTES = 4096
    }

    private val lifecycleLock = Any()
    private var tcpServerSocket: ServerSocket? = null
    private var httpServerSocket: ServerSocket? = null
    private var tcpJob: Job? = null
    private var httpJob: Job? = null
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val activePartialIds = ConcurrentHashMap.newKeySet<String>()
    private val activeWebSendCount = AtomicInteger(0)

    private val pendingApprovals = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    // Serialize incoming uploads so approval/progress/cancel state stays consistent,
    // while allowing non-blocking GET /, /info, /api/files, and /download requests.
    private val incomingUploadGate = Semaphore(permits = 1)

    private val _tcpPort = MutableStateFlow(PREFERRED_TCP_PORT)
    val tcpPort: StateFlow<Int> = _tcpPort.asStateFlow()

    private val _httpPort = MutableStateFlow(PREFERRED_HTTP_PORT)
    val httpPort: StateFlow<Int> = _httpPort.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _pendingRequest = MutableStateFlow<IncomingTransferRequest?>(null)
    val pendingRequest: StateFlow<IncomingTransferRequest?> = _pendingRequest.asStateFlow()

    private val _activeReceive = MutableStateFlow<ActiveTransferState?>(null)
    val activeReceive: StateFlow<ActiveTransferState?> = _activeReceive.asStateFlow()

    private val _activeWebSend = MutableStateFlow<ActiveTransferState?>(null)
    val activeWebSend: StateFlow<ActiveTransferState?> = _activeWebSend.asStateFlow()

    fun isHealthy(): Boolean = synchronized(lifecycleLock) {
        val tcpOk = tcpServerSocket?.let { !it.isClosed } == true
        val httpOk = httpServerSocket?.let { !it.isClosed } == true
        _isRunning.value && (tcpOk || httpOk)
    }

    fun invalidateWebSessions() {
        authManager.invalidateAllSessions()
    }

    fun start(): Pair<Int, Int> = synchronized(lifecycleLock) {
        stopLocked()
        cleanupStalePartials()
        val tcpSock = bindSocket(PREFERRED_TCP_PORT)
        val httpSock = bindSocket(PREFERRED_HTTP_PORT)
        tcpServerSocket = tcpSock
        httpServerSocket = httpSock
        _tcpPort.value = tcpSock?.localPort ?: 0
        _httpPort.value = httpSock?.localPort ?: 0
        _isRunning.value = tcpSock != null || httpSock != null

        Log.d(TAG, "Server started tcpPort=${_tcpPort.value} httpPort=${_httpPort.value}")

        if (tcpSock != null) {
            tcpJob = scope.launch(Dispatchers.IO) {
                while (isActive && !tcpSock.isClosed) {
                    try {
                        val client = tcpSock.accept()
                        launch(Dispatchers.IO) {
                            incomingUploadGate.withPermit { handleTcpClient(client) }
                        }
                    } catch (e: Exception) {
                        if (tcpSock.isClosed) break
                        Log.w(TAG, "TCP accept error: ${e.javaClass.simpleName}")
                    }
                }
            }
        }

        if (httpSock != null) {
            httpJob = scope.launch(Dispatchers.IO) {
                while (isActive && !httpSock.isClosed) {
                    try {
                        val client = httpSock.accept()
                        launch(Dispatchers.IO) {
                            handleHttpClient(client)
                        }
                    } catch (e: Exception) {
                        if (httpSock.isClosed) break
                        Log.w(TAG, "HTTP accept error: ${e.javaClass.simpleName}")
                    }
                }
            }
        }

        _tcpPort.value to _httpPort.value
    }

    fun stop() = synchronized(lifecycleLock) {
        stopLocked()
    }

    private fun stopLocked() {
        _isRunning.value = false
        authManager.invalidateAllSessions()
        pendingApprovals.values.forEach { it.complete(false) }
        pendingApprovals.clear()
        _pendingRequest.value = null
        cancelActiveTransfer()
        tcpJob?.cancel()
        httpJob?.cancel()
        tcpJob = null
        httpJob = null
        try {
            tcpServerSocket?.close()
        } catch (_: Exception) {
        }
        try {
            httpServerSocket?.close()
        } catch (_: Exception) {
        }
        tcpServerSocket = null
        httpServerSocket = null
    }

    fun respondToRequest(requestId: String, accepted: Boolean) {
        pendingApprovals.remove(requestId)?.complete(accepted)
        if (_pendingRequest.value?.requestId == requestId) {
            _pendingRequest.value = null
        }
    }

    fun cancelActiveTransfer() {
        activeSockets.toList().forEach { sock ->
            try {
                sock.close()
            } catch (_: Exception) {
            }
        }
        activeSockets.clear()
        activeWebSendCount.set(0)
        _activeReceive.value = null
        _activeWebSend.value = null
    }

    private fun cleanupStalePartials() {
        val partialDir = File(context.filesDir, "ReceivedFiles/.partial")
        PartialTransferMetadata.cleanupAbandonedPartials(
            partialDir = partialDir,
            retentionMs = PARTIAL_RETENTION_MS,
            activeIds = activePartialIds.toSet()
        )
    }

    private fun bindSocket(preferredPort: Int): ServerSocket? {
        return try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(preferredPort))
            }
        } catch (_: Exception) {
            try {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(0))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to bind server socket", e)
                null
            }
        }
    }

    private suspend fun awaitApproval(request: IncomingTransferRequest): Boolean {
        if (isAutoAccept()) return true
        val deferred = CompletableDeferred<Boolean>()
        pendingApprovals[request.requestId] = deferred
        _pendingRequest.value = request
        val result = withTimeoutOrNull(APPROVAL_TIMEOUT_MS) { deferred.await() } ?: false
        pendingApprovals.remove(request.requestId)
        if (_pendingRequest.value?.requestId == request.requestId) {
            _pendingRequest.value = null
        }
        return result
    }

    private suspend fun handleTcpClient(socket: Socket) {
        val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"
        var fileName = "file"
        var senderName = remoteIp
        var totalBytes = 0L
        var partialDir: File? = null
        var partialFile: File? = null
        var metaFile: File? = null
        var safeId = ""
        var receivedBytes = 0L
        var keepPartialForResume = false
        var transferStartMs = System.currentTimeMillis()
        var succeeded = false

        val adapter = performanceEngine.createTransferSessionAdapter()
        val initialPlan = adapter.activePlan

        try {
            socket.soTimeout = 30_000
            socket.tcpNoDelay = true
            socket.receiveBufferSize = initialPlan.socketBufferBytes

            val input = BufferedInputStream(socket.getInputStream(), initialPlan.socketBufferBytes)
            val output = BufferedOutputStream(socket.getOutputStream())

            val protocolLine = readAsciiLine(input) ?: return
            val isV11 = protocolLine == PROTOCOL_HEADER
            if (!isV11 && protocolLine != PROTOCOL_V1) {
                writeLine(output, "UNSUPPORTED_PROTOCOL")
                return
            }

            val metaLine = readAsciiLine(input) ?: return
            val meta = try {
                JSONObject(metaLine)
            } catch (_: Exception) {
                writeLine(output, "MALFORMED_REQUEST")
                return
            }

            val pin = meta.optString("pin", "")
            senderName = meta.optString("senderName", remoteIp).trim().take(64).ifBlank { remoteIp }
            fileName = NetworkUtils.sanitizeFileName(meta.optString("fileName", "received.bin"))
            totalBytes = meta.optLong("sizeBytes", -1L)
            if (totalBytes < 0L) {
                writeLine(output, "INVALID_SIZE")
                return
            }

            val maxAllowed = getMaxTransferBytes()
            if (maxAllowed > 0L && totalBytes > maxAllowed) {
                writeLine(output, "FILE_TOO_LARGE")
                return
            }

            val mimeType = meta.optString("mimeType", "application/octet-stream").take(128)
            val rawTransferId = meta.optString("transferId", "")
                .filter { it.isLetterOrDigit() || it == '_' || it == '-' }
                .take(40)
            val sha256Enabled = meta.optBoolean("sha256", isV11)

            when (authManager.verifyTcpPin(remoteIp, pin, getPin())) {
                is PinAuthResult.LockedOut -> {
                    writeLine(output, "RATE_LIMITED")
                    return
                }
                is PinAuthResult.InvalidPin -> {
                    writeLine(output, "INVALID_PIN")
                    return
                }
                is PinAuthResult.Success -> Unit
            }

            val pDir = File(context.filesDir, "ReceivedFiles/.partial").apply { mkdirs() }
            partialDir = pDir
            safeId = rawTransferId.ifBlank { UUID.randomUUID().toString() }
            activePartialIds.add(safeId)

            val tempPart = PartialTransferMetadata.partFileFor(pDir, safeId)
            val tempMeta = PartialTransferMetadata.metaFileFor(pDir, safeId)
            partialFile = tempPart
            metaFile = tempMeta

            val verifiedOffset = if (rawTransferId.isNotBlank() && totalBytes > 0L) {
                PartialTransferMetadata.validatePartialForResume(
                    partialDir = pDir,
                    safeId = safeId,
                    expectedFileName = fileName,
                    expectedSizeBytes = totalBytes
                )
            } else {
                0L
            }

            if (verifiedOffset == 0L) {
                PartialTransferMetadata.deletePartialAndMeta(pDir, safeId)
            }

            val neededBytes = (totalBytes - verifiedOffset).coerceAtLeast(0L)
            if (!NetworkUtils.hasSufficientStorage(pDir, neededBytes)) {
                writeLine(output, "INSUFFICIENT_STORAGE")
                return
            }

            val approved = if (verifiedOffset > 0L) {
                true
            } else {
                awaitApproval(
                    IncomingTransferRequest(
                        requestId = UUID.randomUUID().toString(),
                        senderName = senderName,
                        senderIp = remoteIp,
                        fileName = fileName,
                        sizeBytes = totalBytes,
                        protocol = "TCP"
                    )
                )
            }
            if (!approved) {
                writeLine(output, "REJECTED")
                return
            }

            if (isV11 && verifiedOffset > 0L) {
                writeLine(output, "RESUME:$verifiedOffset")
            } else {
                writeLine(output, "OK")
            }

            activeSockets.add(socket)
            val digest = MessageDigest.getInstance("SHA-256")
            var metaPersisted = verifiedOffset > 0L

            if (verifiedOffset > 0L) {
                hashFileIntoDigest(tempPart, digest)
                receivedBytes = verifiedOffset
            }

            val maxBuf = ByteArray(512 * 1024)
            var bytesSinceFlush = 0L
            var lastUiUpdate = 0L
            val sessionStartBytes = receivedBytes
            val prefixTarget = minOf(totalBytes, PartialTransferMetadata.PREFIX_HASH_MAX_BYTES)

            transferStartMs = System.currentTimeMillis()
            var speedWindowStartMs = transferStartMs
            var speedWindowStartBytes = receivedBytes
            var smoothedSpeedBps = 0L

            FileOutputStream(tempPart, verifiedOffset > 0L).use { fos ->
                while (receivedBytes < totalBytes) {
                    val targetChunk = adapter.activeChunkSizeBytes.coerceIn(32 * 1024, maxBuf.size)
                    val toRead = minOf(targetChunk.toLong(), totalBytes - receivedBytes).toInt()
                    val ioStart = System.currentTimeMillis()
                    val count = input.read(maxBuf, 0, toRead)
                    if (count <= 0) break
                    fos.write(maxBuf, 0, count)
                    digest.update(maxBuf, 0, count)
                    receivedBytes += count
                    bytesSinceFlush += count

                    if (bytesSinceFlush >= adapter.activePlan.diskFlushIntervalBytes) {
                        fos.flush()
                        bytesSinceFlush = 0L
                    }

                    if (!metaPersisted && rawTransferId.isNotBlank() && prefixTarget > 0L && receivedBytes >= prefixTarget) {
                        fos.flush()
                        persistPartialMetadata(
                            metaFile = tempMeta,
                            partFile = tempPart,
                            safeId = safeId,
                            fileName = fileName,
                            totalBytes = totalBytes,
                            receivedBytes = receivedBytes,
                            peerIp = remoteIp,
                            peerName = senderName,
                            status = "IN_PROGRESS"
                        )
                        metaPersisted = true
                    }

                    val ioDurationMs = (System.currentTimeMillis() - ioStart).coerceAtLeast(0L)
                    adapter.onChunkTransferred(receivedBytes - sessionStartBytes, ioDurationMs)

                    val now = System.currentTimeMillis()
                    if (now - lastUiUpdate >= 100L || receivedBytes == totalBytes) {
                        lastUiUpdate = now
                        val elapsedSec = ((now - transferStartMs).coerceAtLeast(1L)) / 1000.0
                        val avgSpeed = ((receivedBytes - sessionStartBytes).coerceAtLeast(0L) / elapsedSec).toLong()
                        val windowElapsedMs = now - speedWindowStartMs
                        val instantSpeed = if (windowElapsedMs >= 200L) {
                            val windowBytes = (receivedBytes - speedWindowStartBytes).coerceAtLeast(0L)
                            val bps = ((windowBytes * 1000.0) / windowElapsedMs.toDouble()).toLong()
                            if (windowElapsedMs >= 1000L) {
                                speedWindowStartMs = now
                                speedWindowStartBytes = receivedBytes
                            }
                            bps
                        } else {
                            avgSpeed
                        }
                        smoothedSpeedBps = if (smoothedSpeedBps <= 0L) {
                            instantSpeed.coerceAtLeast(avgSpeed)
                        } else {
                            ((smoothedSpeedBps * 6L + instantSpeed * 4L) / 10L).coerceAtLeast(1L)
                        }
                        _activeReceive.value = ActiveTransferState(
                            fileName = fileName,
                            peerName = senderName,
                            direction = TransferDirection.RECEIVED,
                            transferredBytes = receivedBytes,
                            totalBytes = totalBytes,
                            speedBytesPerSec = smoothedSpeedBps,
                            isTurbo = isTurboMode(),
                            chunkSizeKb = adapter.activePlan.chunkSizeKb,
                            integrityLabel = adapter.activePlan.integrityMode,
                            isResuming = verifiedOffset > 0L
                        )
                    }
                }
                fos.flush()
            }

            if (receivedBytes == totalBytes) {
                var integrityOk = true
                if (sha256Enabled) {
                    val checksumLine = readAsciiLine(input)
                    if (checksumLine != null && checksumLine.startsWith("SHA256:")) {
                        val expectedHash = checksumLine.removePrefix("SHA256:").trim().lowercase()
                        val actualHash = digest.digest().toHexString()
                        integrityOk = MessageDigest.isEqual(
                            expectedHash.toByteArray(StandardCharsets.UTF_8),
                            actualHash.toByteArray(StandardCharsets.UTF_8)
                        )
                    } else {
                        integrityOk = false
                    }
                }

                if (!integrityOk) {
                    writeLine(output, "INTEGRITY_MISMATCH")
                    PartialTransferMetadata.deletePartialAndMeta(pDir, safeId)
                    onSessionRemoved?.invoke(safeId)
                    onTransferCompleted(
                        TransferHistoryEntity(
                            fileName = fileName,
                            sizeBytes = totalBytes,
                            speedBytesPerSec = 0L,
                            direction = TransferDirection.RECEIVED.name,
                            status = TransferStatus.FAILED.name,
                            peerName = senderName,
                            peerIp = remoteIp,
                            protocol = "TCP (SHA-256 Mismatch)",
                            localFilePath = null,
                            mimeType = mimeType,
                            transferKey = "recv:$safeId:$totalBytes"
                        )
                    )
                    return
                }

                val receivedDir = File(context.filesDir, "ReceivedFiles")
                val finalFile = NetworkUtils.uniqueDestinationFile(receivedDir, fileName)
                if (!tempPart.renameTo(finalFile)) {
                    tempPart.copyTo(finalFile, overwrite = true)
                    tempPart.delete()
                }
                tempMeta.delete()
                onSessionRemoved?.invoke(safeId)
                succeeded = true
                writeLine(output, "DONE")

                val elapsedSec = ((System.currentTimeMillis() - transferStartMs).coerceAtLeast(1L)) / 1000.0
                val sessionTransferred = (receivedBytes - sessionStartBytes).coerceAtLeast(0L)
                val avgSpeed = (sessionTransferred / elapsedSec).toLong()
                val protoLabel = buildString {
                    append(if (isTurboMode()) "TCP Auto" else "TCP")
                    if (sha256Enabled) append(" • SHA-256")
                }
                val transferKey = "recv:$safeId:$totalBytes"

                // Record completion immediately at 100% so History updates instantly without waiting for export
                onTransferCompleted(
                    TransferHistoryEntity(
                        fileName = fileName,
                        sizeBytes = receivedBytes,
                        speedBytesPerSec = avgSpeed,
                        direction = TransferDirection.RECEIVED.name,
                        status = TransferStatus.DONE.name,
                        peerName = senderName,
                        peerIp = remoteIp,
                        protocol = protoLabel,
                        localFilePath = finalFile.absolutePath,
                        mimeType = mimeType,
                        transferKey = transferKey
                    )
                )

                val savedLocation = runCatching {
                    NetworkUtils.exportToSaveDestination(
                        context = context,
                        sourceFile = finalFile,
                        displayName = fileName,
                        mimeType = mimeType,
                        customTreeUriString = getSaveFolderUri()
                    )
                }.getOrElse { finalFile.absolutePath }

                if (savedLocation != finalFile.absolutePath) {
                    onTransferPathUpdated?.invoke(transferKey, savedLocation)
                }
            } else if (rawTransferId.isNotBlank() && receivedBytes in 1 until totalBytes && tempPart.exists()) {
                persistPartialMetadata(
                    metaFile = tempMeta,
                    partFile = tempPart,
                    safeId = safeId,
                    fileName = fileName,
                    totalBytes = totalBytes,
                    receivedBytes = receivedBytes,
                    peerIp = remoteIp,
                    peerName = senderName,
                    status = "INTERRUPTED"
                )
                keepPartialForResume = true
            }
        } catch (e: Exception) {
            Log.w(TAG, "TCP transfer interrupted for id=$safeId: ${e.javaClass.simpleName}")
            val pFile = partialFile
            val mFile = metaFile
            if (safeId.isNotBlank() && receivedBytes in 1 until totalBytes && pFile?.exists() == true && mFile != null) {
                persistPartialMetadata(
                    metaFile = mFile,
                    partFile = pFile,
                    safeId = safeId,
                    fileName = fileName,
                    totalBytes = totalBytes,
                    receivedBytes = receivedBytes,
                    peerIp = remoteIp,
                    peerName = senderName,
                    status = "INTERRUPTED"
                )
                keepPartialForResume = true
            } else if (receivedBytes > 0L) {
                onTransferCompleted(
                    TransferHistoryEntity(
                        fileName = fileName,
                        sizeBytes = totalBytes.coerceAtLeast(receivedBytes),
                        speedBytesPerSec = 0L,
                        direction = TransferDirection.RECEIVED.name,
                        status = TransferStatus.FAILED.name,
                        peerName = senderName,
                        peerIp = remoteIp,
                        protocol = "TCP",
                        localFilePath = null,
                        mimeType = "application/octet-stream",
                        transferKey = if (safeId.isNotBlank()) "recv:$safeId:$totalBytes" else ""
                    )
                )
            }
        } finally {
            if (!succeeded && !keepPartialForResume) {
                val pDir = partialDir
                if (pDir != null && safeId.isNotBlank()) {
                    PartialTransferMetadata.deletePartialAndMeta(pDir, safeId)
                    onSessionRemoved?.invoke(safeId)
                } else {
                    partialFile?.delete()
                    metaFile?.delete()
                }
            }
            if (safeId.isNotBlank()) {
                activePartialIds.remove(safeId)
            }
            activeSockets.remove(socket)
            _activeReceive.value = null
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun persistPartialMetadata(
        metaFile: File,
        partFile: File,
        safeId: String,
        fileName: String,
        totalBytes: Long,
        receivedBytes: Long,
        peerIp: String,
        peerName: String,
        status: String
    ) {
        try {
            val (prefixBytes, prefixSha256) = PartialTransferMetadata.computePrefixSha256(
                file = partFile,
                maxBytes = minOf(receivedBytes, PartialTransferMetadata.PREFIX_HASH_MAX_BYTES)
            )
            if (prefixBytes > 0L) {
                PartialTransferMetadata.writeMetadata(
                    metaFile = metaFile,
                    transferId = safeId,
                    fileName = fileName,
                    sizeBytes = totalBytes,
                    prefixBytes = prefixBytes,
                    prefixSha256 = prefixSha256
                )
                onSessionUpdated?.invoke(
                    TransferSessionEntity(
                        transferId = safeId,
                        fileName = fileName,
                        sizeBytes = totalBytes,
                        bytesTransferred = receivedBytes,
                        prefixBytes = prefixBytes,
                        prefixSha256 = prefixSha256,
                        partialFilePath = partFile.absolutePath,
                        peerIp = peerIp,
                        peerName = peerName,
                        direction = TransferDirection.RECEIVED.name,
                        status = status,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to persist partial metadata for id=$safeId", e)
        }
    }

    private suspend fun handleHttpClient(socket: Socket) {
        val remoteIp = socket.inetAddress?.hostAddress ?: "Browser"
        val adapter = performanceEngine.createTransferSessionAdapter()
        val plan = adapter.activePlan
        try {
            socket.soTimeout = 30_000
            socket.tcpNoDelay = true
            socket.receiveBufferSize = plan.socketBufferBytes
            socket.sendBufferSize = plan.socketBufferBytes
            val input = BufferedInputStream(socket.getInputStream(), plan.socketBufferBytes)
            val output = BufferedOutputStream(socket.getOutputStream(), plan.socketBufferBytes)

            val requestLine = readAsciiLine(input, MAX_REQUEST_LINE_BYTES) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) {
                sendHttpResponse(output, "400 Bad Request", "application/json; charset=utf-8", """{"error":"Malformed request"}""")
                return
            }
            val method = parts[0].uppercase()
            val fullTarget = parts[1]
            val path = fullTarget.substringBefore('?')
            val queryParams = parseQueryParams(fullTarget.substringAfter('?', ""))

            val headers = mutableMapOf<String, String>()
            var headerCount = 0
            while (true) {
                val line = readAsciiLine(input, MAX_REQUEST_LINE_BYTES) ?: break
                if (line.isEmpty()) break
                headerCount++
                if (headerCount > MAX_HTTP_HEADERS) {
                    sendHttpResponse(output, "431 Request Header Fields Too Large", "application/json; charset=utf-8", """{"error":"Too many headers"}""")
                    return
                }
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            if (!authManager.allowRequest(remoteIp)) {
                sendHttpResponse(
                    output = output,
                    status = "429 Too Many Requests",
                    contentType = "application/json; charset=utf-8",
                    body = """{"error":"Too many requests. Please wait before retrying."}""",
                    extraHeaders = mapOf("Retry-After" to "60")
                )
                return
            }

            if (headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
                output.flush()
            }

            when {
                method == "GET" && (path == "/" || path == "/index.html") -> {
                    val html = WebPortalHtml.build(getDeviceName())
                    sendHttpResponse(output, "200 OK", "text/html; charset=utf-8", html)
                }

                method == "GET" && path == "/info" -> {
                    val infoJson = JSONObject().apply {
                        put("deviceName", getDeviceName())
                        put("tcpPort", _tcpPort.value)
                        put("httpPort", _httpPort.value)
                        put("turbo", isTurboMode())
                        put("autoOptimized", plan.autoEnabled)
                        put("tier", plan.tier.name)
                        put("sharedFileCount", getSharedFiles().size)
                        put("authMode", "bearer-session")
                        put("transport", "http-local-lan")
                    }.toString()
                    sendHttpResponse(output, "200 OK", "application/json; charset=utf-8", infoJson)
                }

                method == "POST" && path == "/api/auth" -> {
                    handleWebAuth(input, output, headers, remoteIp)
                }

                method == "POST" && path == "/api/logout" -> {
                    val token = extractBearerToken(headers)
                    authManager.revokeSession(token)
                    sendHttpResponse(output, "200 OK", "application/json; charset=utf-8", """{"status":"logged_out"}""")
                }

                method == "POST" && path == "/api/download-ticket" -> {
                    handleDownloadTicketRequest(input, output, headers, remoteIp)
                }

                method == "GET" && path == "/api/files" -> {
                    val token = extractBearerToken(headers)
                    if (!authManager.validateSession(token, remoteIp)) {
                        sendHttpResponse(
                            output,
                            "401 Unauthorized",
                            "application/json; charset=utf-8",
                            """{"error":"Authentication required"}"""
                        )
                        return
                    }
                    val shared = getSharedFiles()
                    val arr = JSONArray()
                    shared.forEach { item ->
                        arr.put(
                            JSONObject().apply {
                                put("id", stableShareId(item))
                                put("name", item.displayName)
                                put("size", item.sizeBytes)
                                put("mimeType", item.mimeType)
                            }
                        )
                    }
                    val payload = JSONObject().apply {
                        put("deviceName", getDeviceName())
                        put("files", arr)
                    }.toString()
                    sendHttpResponse(output, "200 OK", "application/json; charset=utf-8", payload)
                }

                method == "GET" && path == "/download" -> {
                    val requestedId = queryParams["id"].orEmpty()
                    val bearerToken = extractBearerToken(headers)
                    val ticket = queryParams["ticket"]
                    val rangeHeader = headers["range"]
                    val authorized = authManager.validateSession(bearerToken, remoteIp) ||
                        authManager.validateDownloadTicket(
                            ticket = ticket,
                            fileId = requestedId,
                            clientIp = remoteIp,
                            consume = rangeHeader.isNullOrBlank()
                        )
                    if (!authorized) {
                        sendHttpResponse(
                            output,
                            "401 Unauthorized",
                            "application/json; charset=utf-8",
                            """{"error":"Authentication required"}"""
                        )
                        return
                    }
                    val shared = getSharedFiles()
                    val item = shared.firstOrNull { stableShareId(it) == requestedId }
                    if (item == null) {
                        sendHttpResponse(
                            output,
                            "404 Not Found",
                            "application/json; charset=utf-8",
                            """{"error":"File not found"}"""
                        )
                        return
                    }
                    handleWebDownload(
                        socket = socket,
                        output = output,
                        item = item,
                        rangeHeader = rangeHeader,
                        remoteIp = remoteIp,
                        adapter = adapter
                    )
                }

                method == "POST" && path == "/upload" -> {
                    val bearerToken = extractBearerToken(headers)
                    if (!authManager.validateSession(bearerToken, remoteIp)) {
                        sendHttpResponse(
                            output,
                            "401 Unauthorized",
                            "application/json; charset=utf-8",
                            """{"error":"Authentication required"}"""
                        )
                        return
                    }
                    incomingUploadGate.withPermit {
                        handleWebUpload(
                            socket = socket,
                            input = input,
                            output = output,
                            headers = headers,
                            remoteIp = remoteIp,
                            adapter = adapter
                        )
                    }
                }

                else -> {
                    sendHttpResponse(output, "404 Not Found", "application/json; charset=utf-8", """{"error":"Not found"}""")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "HTTP client handling error: ${e.javaClass.simpleName}")
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun handleWebAuth(
        input: BufferedInputStream,
        output: BufferedOutputStream,
        headers: Map<String, String>,
        remoteIp: String
    ) {
        val bodyText = readBoundedBody(input, headers, MAX_JSON_BODY_BYTES)
        if (bodyText == null) {
            sendHttpResponse(
                output,
                "400 Bad Request",
                "application/json; charset=utf-8",
                """{"error":"Invalid request body"}"""
            )
            return
        }
        val pin = try {
            JSONObject(bodyText).optString("pin", "")
        } catch (_: Exception) {
            ""
        }
        if (pin.length != 4 || !pin.all(Char::isDigit)) {
            sendHttpResponse(
                output,
                "400 Bad Request",
                "application/json; charset=utf-8",
                """{"error":"4-digit PIN required"}"""
            )
            return
        }

        when (val result = authManager.authenticateWebPin(remoteIp, pin, getPin())) {
            is PinAuthResult.Success -> {
                val json = JSONObject().apply {
                    put("token", result.token)
                    put("expiresInSec", result.expiresInSec)
                }.toString()
                sendHttpResponse(output, "200 OK", "application/json; charset=utf-8", json)
            }
            is PinAuthResult.InvalidPin -> {
                val json = JSONObject().apply {
                    put("error", "Invalid PIN")
                    put("remainingAttempts", result.remainingAttempts)
                }.toString()
                sendHttpResponse(output, "401 Unauthorized", "application/json; charset=utf-8", json)
            }
            is PinAuthResult.LockedOut -> {
                val json = JSONObject().apply {
                    put("error", "Too many failed PIN attempts. Try again in ${result.retryAfterSec}s.")
                    put("retryAfterSec", result.retryAfterSec)
                }.toString()
                sendHttpResponse(
                    output = output,
                    status = "429 Too Many Requests",
                    contentType = "application/json; charset=utf-8",
                    body = json,
                    extraHeaders = mapOf("Retry-After" to result.retryAfterSec.toString())
                )
            }
        }
    }

    private fun handleDownloadTicketRequest(
        input: BufferedInputStream,
        output: BufferedOutputStream,
        headers: Map<String, String>,
        remoteIp: String
    ) {
        val token = extractBearerToken(headers)
        if (!authManager.validateSession(token, remoteIp)) {
            sendHttpResponse(
                output,
                "401 Unauthorized",
                "application/json; charset=utf-8",
                """{"error":"Authentication required"}"""
            )
            return
        }
        val bodyText = readBoundedBody(input, headers, MAX_JSON_BODY_BYTES)
        val fileId = try {
            if (bodyText != null) JSONObject(bodyText).optString("id", "") else ""
        } catch (_: Exception) {
            ""
        }
        val shared = getSharedFiles()
        if (fileId.isBlank() || shared.none { stableShareId(it) == fileId }) {
            sendHttpResponse(
                output,
                "404 Not Found",
                "application/json; charset=utf-8",
                """{"error":"File not found"}"""
            )
            return
        }
        val ticket = authManager.issueDownloadTicket(token, fileId, remoteIp)
        if (ticket == null) {
            sendHttpResponse(
                output,
                "401 Unauthorized",
                "application/json; charset=utf-8",
                """{"error":"Session expired"}"""
            )
            return
        }
        val json = JSONObject().apply { put("ticket", ticket) }.toString()
        sendHttpResponse(output, "200 OK", "application/json; charset=utf-8", json)
    }

    private fun handleWebDownload(
        socket: Socket,
        output: BufferedOutputStream,
        item: SelectedFileItem,
        rangeHeader: String?,
        remoteIp: String,
        adapter: RealTimeTransferAdapter
    ) {
        val totalSize = item.sizeBytes
        var startByte = 0L
        var endByte = if (totalSize > 0L) totalSize - 1L else -1L
        var isPartial = false

        if (totalSize > 0L && !rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=")) {
            val spec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val startStr = spec.substring(0, dash).trim()
                val endStr = spec.substring(dash + 1).trim()
                val parsedStart = startStr.toLongOrNull()
                val parsedEnd = endStr.toLongOrNull()
                if (parsedStart != null && parsedStart in 0 until totalSize) {
                    startByte = parsedStart
                    endByte = (parsedEnd ?: (totalSize - 1L)).coerceIn(startByte, totalSize - 1L)
                    isPartial = true
                }
            }
        }

        val inputStream = try {
            context.contentResolver.openInputStream(item.uri)
        } catch (_: Exception) {
            null
        }
        if (inputStream == null) {
            sendHttpResponse(
                output,
                "404 Not Found",
                "application/json; charset=utf-8",
                """{"error":"Cannot read shared file"}"""
            )
            return
        }

        val contentLength = when {
            totalSize > 0L -> endByte - startByte + 1L
            totalSize == 0L -> 0L
            else -> -1L
        }
        val safeDisplayName = NetworkUtils.sanitizeFileName(item.displayName)
        val asciiFallback = safeDisplayName.replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { "file.bin" }
        val encodedName = URLEncoder.encode(safeDisplayName, StandardCharsets.UTF_8.name()).replace("+", "%20")

        val header = buildString {
            if (isPartial) {
                append("HTTP/1.1 206 Partial Content\r\n")
                append("Content-Range: bytes $startByte-$endByte/$totalSize\r\n")
            } else {
                append("HTTP/1.1 200 OK\r\n")
            }
            append("Content-Type: ${item.mimeType.replace(Regex("[\\r\\n]"), "").ifBlank { "application/octet-stream" }}\r\n")
            append("Content-Disposition: attachment; filename=\"$asciiFallback\"; filename*=UTF-8''$encodedName\r\n")
            append("Accept-Ranges: bytes\r\n")
            if (contentLength >= 0L) {
                append("Content-Length: $contentLength\r\n")
            }
            append("X-Content-Type-Options: nosniff\r\n")
            append("X-Frame-Options: DENY\r\n")
            append("Referrer-Policy: no-referrer\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }

        val startMs = System.currentTimeMillis()
        var sentBytes = 0L
        var lastUi = 0L
        activeSockets.add(socket)
        activeWebSendCount.incrementAndGet()

        try {
            inputStream.use { stream ->
                if (startByte > 0L) {
                    var toSkip = startByte
                    val skipBuf = ByteArray(64 * 1024)
                    while (toSkip > 0L) {
                        val skipped = stream.read(skipBuf, 0, minOf(skipBuf.size.toLong(), toSkip).toInt())
                        if (skipped <= 0) break
                        toSkip -= skipped
                    }
                }

                output.write(header.toByteArray(StandardCharsets.UTF_8))
                val maxBuf = ByteArray(256 * 1024)
                var remaining = if (contentLength >= 0L) contentLength else Long.MAX_VALUE

                while (remaining > 0L) {
                    val targetChunk = minOf(
                        adapter.activeChunkSizeBytes.coerceIn(32 * 1024, maxBuf.size).toLong(),
                        remaining
                    ).toInt()
                    val ioStart = System.currentTimeMillis()
                    val count = stream.read(maxBuf, 0, targetChunk)
                    if (count <= 0) break
                    output.write(maxBuf, 0, count)
                    sentBytes += count
                    if (contentLength >= 0L) remaining -= count
                    adapter.onChunkTransferred(sentBytes, System.currentTimeMillis() - ioStart)

                    val now = System.currentTimeMillis()
                    if (now - lastUi >= 120L || remaining == 0L) {
                        lastUi = now
                        val sec = ((now - startMs).coerceAtLeast(1L)) / 1000.0
                        _activeWebSend.value = ActiveTransferState(
                            fileName = safeDisplayName,
                            peerName = "Web ($remoteIp)",
                            direction = TransferDirection.SENT,
                            transferredBytes = startByte + sentBytes,
                            totalBytes = totalSize.coerceAtLeast(startByte + sentBytes),
                            speedBytesPerSec = (sentBytes / sec).toLong(),
                            isTurbo = isTurboMode(),
                            chunkSizeKb = adapter.activePlan.chunkSizeKb,
                            integrityLabel = "Web"
                        )
                    }
                }
                output.flush()
            }

            val reachedEndOfFile = !isPartial || (totalSize > 0L && startByte + sentBytes >= totalSize)
            if (sentBytes > 0L && (contentLength < 0L || sentBytes >= contentLength) && reachedEndOfFile) {
                val sec = ((System.currentTimeMillis() - startMs).coerceAtLeast(1L)) / 1000.0
                val reportedSize = if (totalSize > 0L) totalSize else sentBytes
                onTransferCompleted(
                    TransferHistoryEntity(
                        fileName = safeDisplayName,
                        sizeBytes = reportedSize,
                        speedBytesPerSec = (sentBytes / sec).toLong(),
                        direction = TransferDirection.SENT.name,
                        status = TransferStatus.DONE.name,
                        peerName = "Web ($remoteIp)",
                        peerIp = remoteIp,
                        protocol = "HTTP Web",
                        localFilePath = null,
                        mimeType = item.mimeType,
                        transferKey = "web-dl:${stableShareId(item)}:$remoteIp:${startMs / 10_000L}"
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Web download interrupted: ${e.javaClass.simpleName}")
        } finally {
            activeSockets.remove(socket)
            if (activeWebSendCount.decrementAndGet() <= 0) {
                activeWebSendCount.set(0)
                _activeWebSend.value = null
            }
        }
    }

    private suspend fun handleWebUpload(
        socket: Socket,
        input: BufferedInputStream,
        output: BufferedOutputStream,
        headers: Map<String, String>,
        remoteIp: String,
        adapter: RealTimeTransferAdapter
    ) {
        val contentLength = headers["content-length"]?.toLongOrNull() ?: -1L
        if (contentLength < 0L) {
            sendHttpResponse(
                output,
                "411 Length Required",
                "application/json; charset=utf-8",
                """{"error":"Content-Length required"}"""
            )
            return
        }
        val maxAllowed = getMaxTransferBytes()
        if (maxAllowed > 0L && contentLength > maxAllowed) {
            sendHttpResponse(
                output,
                "413 Payload Too Large",
                "application/json; charset=utf-8",
                """{"error":"File exceeds configured maximum size limit"}"""
            )
            return
        }

        val receivedDir = File(context.filesDir, "ReceivedFiles").apply { mkdirs() }
        val partialDir = File(receivedDir, ".partial").apply { mkdirs() }
        if (!NetworkUtils.hasSufficientStorage(partialDir, contentLength)) {
            sendHttpResponse(
                output,
                "507 Insufficient Storage",
                "application/json; charset=utf-8",
                """{"error":"Not enough storage space on device"}"""
            )
            return
        }

        val rawName = headers["x-file-name"]?.let { decodeUtf8(it) }
            ?: "upload_${System.currentTimeMillis()}.bin"
        val fileName = NetworkUtils.sanitizeFileName(rawName)
        val mimeType = headers["content-type"]?.replace(Regex("[\\r\\n]"), "")?.take(128)
            ?: "application/octet-stream"
        val senderName = headers["x-sender-name"]?.let { decodeUtf8(it) }
            ?.trim()?.take(64)?.ifBlank { "Web ($remoteIp)" } ?: "Web ($remoteIp)"

        val approved = awaitApproval(
            IncomingTransferRequest(
                requestId = UUID.randomUUID().toString(),
                senderName = senderName,
                senderIp = remoteIp,
                fileName = fileName,
                sizeBytes = contentLength,
                protocol = "HTTP Web"
            )
        )
        if (!approved) {
            sendHttpResponse(
                output,
                "403 Forbidden",
                "application/json; charset=utf-8",
                """{"error":"Declined by receiver"}"""
            )
            return
        }

        val uploadId = "web_${UUID.randomUUID()}"
        activePartialIds.add(uploadId)
        val tempFile = PartialTransferMetadata.partFileFor(partialDir, uploadId)
        activeSockets.add(socket)

        val maxBuf = ByteArray(512 * 1024)
        var received = 0L
        var completed = false
        var bytesSinceFlush = 0L
        val startMs = System.currentTimeMillis()
        var lastUi = 0L
        var speedWindowStartMs = startMs
        var speedWindowStartBytes = 0L
        var smoothedSpeedBps = 0L

        try {
            FileOutputStream(tempFile).use { fos ->
                while (received < contentLength) {
                    val targetChunk = adapter.activeChunkSizeBytes.coerceIn(32 * 1024, maxBuf.size)
                    val toRead = minOf(targetChunk.toLong(), contentLength - received).toInt()
                    val ioStart = System.currentTimeMillis()
                    val count = input.read(maxBuf, 0, toRead)
                    if (count <= 0) break
                    fos.write(maxBuf, 0, count)
                    received += count
                    bytesSinceFlush += count
                    if (bytesSinceFlush >= adapter.activePlan.diskFlushIntervalBytes) {
                        fos.flush()
                        bytesSinceFlush = 0L
                    }
                    adapter.onChunkTransferred(received, System.currentTimeMillis() - ioStart)

                    val now = System.currentTimeMillis()
                    if (now - lastUi >= 100L || received == contentLength) {
                        lastUi = now
                        val sec = ((now - startMs).coerceAtLeast(1L)) / 1000.0
                        val avgSpeed = (received / sec).toLong()
                        val windowElapsedMs = now - speedWindowStartMs
                        val instantSpeed = if (windowElapsedMs >= 200L) {
                            val windowBytes = (received - speedWindowStartBytes).coerceAtLeast(0L)
                            val bps = ((windowBytes * 1000.0) / windowElapsedMs.toDouble()).toLong()
                            if (windowElapsedMs >= 1000L) {
                                speedWindowStartMs = now
                                speedWindowStartBytes = received
                            }
                            bps
                        } else {
                            avgSpeed
                        }
                        smoothedSpeedBps = if (smoothedSpeedBps <= 0L) {
                            instantSpeed.coerceAtLeast(avgSpeed)
                        } else {
                            ((smoothedSpeedBps * 6L + instantSpeed * 4L) / 10L).coerceAtLeast(1L)
                        }
                        _activeReceive.value = ActiveTransferState(
                            fileName = fileName,
                            peerName = senderName,
                            direction = TransferDirection.RECEIVED,
                            transferredBytes = received,
                            totalBytes = contentLength,
                            speedBytesPerSec = smoothedSpeedBps,
                            isTurbo = isTurboMode(),
                            chunkSizeKb = adapter.activePlan.chunkSizeKb,
                            integrityLabel = "Web"
                        )
                    }
                }
                fos.flush()
            }

            if (received == contentLength) {
                val destFile = NetworkUtils.uniqueDestinationFile(receivedDir, fileName)
                if (!tempFile.renameTo(destFile)) {
                    tempFile.copyTo(destFile, overwrite = true)
                    tempFile.delete()
                }
                completed = true
                val sec = ((System.currentTimeMillis() - startMs).coerceAtLeast(1L)) / 1000.0
                val transferKey = "web-up:$uploadId"
                // Record completion immediately at 100% so History updates right away
                onTransferCompleted(
                    TransferHistoryEntity(
                        fileName = fileName,
                        sizeBytes = received,
                        speedBytesPerSec = (received / sec).toLong(),
                        direction = TransferDirection.RECEIVED.name,
                        status = TransferStatus.DONE.name,
                        peerName = senderName,
                        peerIp = remoteIp,
                        protocol = "HTTP Web",
                        localFilePath = destFile.absolutePath,
                        mimeType = mimeType,
                        transferKey = transferKey
                    )
                )
                val savedLocation = runCatching {
                    NetworkUtils.exportToSaveDestination(
                        context = context,
                        sourceFile = destFile,
                        displayName = fileName,
                        mimeType = mimeType,
                        customTreeUriString = getSaveFolderUri()
                    )
                }.getOrElse { destFile.absolutePath }
                if (savedLocation != destFile.absolutePath) {
                    onTransferPathUpdated?.invoke(transferKey, savedLocation)
                }
                val okJson = JSONObject().apply {
                    put("status", "ok")
                    put("saved", fileName)
                }.toString()
                sendHttpResponse(output, "200 OK", "application/json; charset=utf-8", okJson)
            } else {
                sendHttpResponse(
                    output,
                    "400 Bad Request",
                    "application/json; charset=utf-8",
                    """{"error":"Incomplete upload"}"""
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Web upload interrupted: ${e.javaClass.simpleName}")
        } finally {
            if (!completed && tempFile.exists()) {
                tempFile.delete()
            }
            activePartialIds.remove(uploadId)
            activeSockets.remove(socket)
            _activeReceive.value = null
        }
    }

    private fun extractBearerToken(headers: Map<String, String>): String? {
        val auth = headers["authorization"] ?: return null
        if (!auth.startsWith("Bearer ", ignoreCase = true)) return null
        return auth.substring(7).trim().takeIf { it.isNotBlank() }
    }

    private fun readBoundedBody(
        input: BufferedInputStream,
        headers: Map<String, String>,
        maxBytes: Int
    ): String? {
        val length = headers["content-length"]?.toIntOrNull() ?: return null
        if (length < 0 || length > maxBytes) return null
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(buf, offset, length - offset)
            if (read <= 0) break
            offset += read
        }
        return if (offset == length) String(buf, StandardCharsets.UTF_8) else null
    }

    private fun hashFileIntoDigest(file: File, digest: MessageDigest) {
        val buf = ByteArray(128 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val read = fis.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
    }

    private fun ByteArray.toHexString(): String = joinToString("") { "%02x".format(it) }

    private fun readAsciiLine(input: InputStream, maxLength: Int = 8192): String? {
        val out = ByteArrayOutputStream()
        var b = input.read()
        if (b == -1) return null
        while (b != -1 && b != '\n'.code) {
            if (b != '\r'.code) out.write(b)
            if (out.size() > maxLength) break
            b = input.read()
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    private fun writeLine(output: BufferedOutputStream, text: String) {
        output.write((text + "\n").toByteArray(StandardCharsets.UTF_8))
        output.flush()
    }

    private fun sendHttpResponse(
        output: BufferedOutputStream,
        status: String,
        contentType: String,
        body: String,
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("X-Frame-Options: DENY\r\n")
            append("Referrer-Policy: no-referrer\r\n")
            append("Cache-Control: no-store\r\n")
            extraHeaders.forEach { (k, v) ->
                append("$k: $v\r\n")
            }
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(StandardCharsets.UTF_8))
        output.write(bytes)
        output.flush()
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split("&").mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null
            else decodeUtf8(pair.substring(0, idx)) to decodeUtf8(pair.substring(idx + 1))
        }.toMap()
    }

    private fun decodeUtf8(value: String): String = try {
        URLDecoder.decode(value, StandardCharsets.UTF_8.name())
    } catch (_: Exception) {
        value
    }

    fun stableShareId(item: SelectedFileItem): String {
        val raw = "${item.uri}|${item.displayName}|${item.sizeBytes}"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(StandardCharsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }
}
