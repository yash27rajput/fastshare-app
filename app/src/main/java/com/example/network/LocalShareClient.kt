package com.example.network

import android.content.Context
import android.util.Log
import com.example.model.ActiveTransferState
import com.example.model.SelectedFileItem
import com.example.model.TransferDirection
import com.example.model.TransferStatus
import com.example.optimization.DevicePerformanceTier
import com.example.optimization.SmartPerformanceEngine
import com.example.reliability.DiagnosticCategory
import com.example.reliability.DiagnosticSeverity
import com.example.reliability.FastShareDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

data class SendFileResult(
    val status: TransferStatus,
    val bytesTransferred: Long,
    val speedBytesPerSec: Long,
    val errorReason: String? = null,
    val transferId: String = "",
    val resumedFromBytes: Long = 0L
)

class LocalShareClient(
    private val context: Context,
    private val performanceEngine: SmartPerformanceEngine,
    private val isNetworkAvailable: () -> Boolean = { true },
    private val reconnectWaitMaxMs: Long = DEFAULT_RECONNECT_WAIT_MAX_MS,
    private val retryBaseDelayMs: Long = DEFAULT_RETRY_BASE_DELAY_MS
) {

    companion object {
        private const val TAG = "LocalShareClient"
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val HANDSHAKE_APPROVAL_READ_TIMEOUT_MS = 65_000
        private const val SOCKET_READ_TIMEOUT_MS = 45_000
        private const val MAX_RETRY_ATTEMPTS = 4
        const val DEFAULT_RECONNECT_WAIT_MAX_MS = 12_000L
        const val DEFAULT_RETRY_BASE_DELAY_MS = 1_200L

        private val NON_RETRYABLE_ERRORS = setOf(
            "INVALID_PIN",
            "RATE_LIMITED",
            "REJECTED",
            "INTEGRITY_MISMATCH",
            "INVALID_SIZE",
            "FILE_TOO_LARGE",
            "INSUFFICIENT_STORAGE",
            "UNSUPPORTED_PROTOCOL",
            "MALFORMED_REQUEST",
            "Cannot read selected file",
            "Permission denied for selected file",
            "Invalid resume offset from receiver",
            "Selected file changed or could not resume",
            "Selected file ended before the expected size"
        )

        fun buildStableTransferId(
            name: String,
            size: Long,
            ip: String,
            senderDeviceId: String = ""
        ): String {
            val md = MessageDigest.getInstance("SHA-256")
            val seed = if (senderDeviceId.isNotBlank()) "$senderDeviceId|$name|$size|$ip" else "$name|$size|$ip"
            val bytes = md.digest(seed.toByteArray(StandardCharsets.UTF_8))
            return bytes.take(10).joinToString("") { "%02x".format(it) }
        }
    }

    private val sendMutex = Mutex()
    private val socketLock = Any()

    @Volatile
    private var activeSocket: Socket? = null

    @Volatile
    private var activeContentStream: InputStream? = null

    @Volatile
    private var cancelledByUser: Boolean = false

    @Volatile
    private var pausedByUser: Boolean = false

    fun cancelActiveSend() {
        pausedByUser = false
        cancelledByUser = true
        closeActiveSocketLocked()
    }

    fun pauseActiveSend() {
        pausedByUser = true
        closeActiveSocketLocked()
    }

    private fun closeActiveSocketLocked() {
        val (sock, stream) = synchronized(socketLock) {
            val currentSock = activeSocket
            val currentStream = activeContentStream
            activeSocket = null
            activeContentStream = null
            currentSock to currentStream
        }
        try {
            stream?.close()
        } catch (_: Exception) {
        }
        try {
            sock?.close()
        } catch (_: Exception) {
        }
    }

    suspend fun sendFile(
        file: SelectedFileItem,
        targetIp: String,
        targetPort: Int,
        targetName: String,
        pin: String,
        senderName: String,
        turboMode: Boolean,
        maxAttempts: Int = MAX_RETRY_ATTEMPTS,
        batchId: String = "",
        batchIndex: Int = 1,
        batchTotal: Int = 1,
        batchTotalBytes: Long = file.sizeBytes,
        senderDeviceId: String = "",
        onProgress: (ActiveTransferState) -> Unit
    ): SendFileResult = withContext(Dispatchers.IO) {
        sendMutex.withLock {
            // Ensure any previous socket is completely closed before starting a new transfer
            closeActiveSocketLocked()
            cancelledByUser = false
            pausedByUser = false

            val transferId = buildStableTransferId(file.displayName, file.sizeBytes, targetIp, senderDeviceId)
            var maxBytesTransferred = 0L
            var lastResult = SendFileResult(
                status = TransferStatus.FAILED,
                bytesTransferred = 0L,
                speedBytesPerSec = 0L,
                errorReason = "Connection failed",
                transferId = transferId
            )

            val effectiveMaxAttempts = maxAttempts.coerceAtLeast(1)
            for (attempt in 1..effectiveMaxAttempts) {
                if (pausedByUser) {
                    return@withLock SendFileResult(
                        status = TransferStatus.PAUSED,
                        bytesTransferred = maxBytesTransferred,
                        speedBytesPerSec = 0L,
                        errorReason = "Paused",
                        transferId = transferId
                    )
                }
                if (cancelledByUser || !coroutineContext.isActive) {
                    return@withLock SendFileResult(
                        status = TransferStatus.CANCELLED,
                        bytesTransferred = maxBytesTransferred,
                        speedBytesPerSec = 0L,
                        errorReason = "Cancelled",
                        transferId = transferId
                    )
                }

                if (attempt > 1 && !isNetworkAvailable()) {
                    val recovered = waitForNetworkRecovery()
                    if (!recovered) {
                        val interruptionStatus = when {
                            pausedByUser -> TransferStatus.PAUSED
                            cancelledByUser -> TransferStatus.CANCELLED
                            else -> TransferStatus.FAILED
                        }
                        return@withLock SendFileResult(
                            status = interruptionStatus,
                            bytesTransferred = maxBytesTransferred,
                            speedBytesPerSec = 0L,
                            errorReason = when (interruptionStatus) {
                                TransferStatus.PAUSED -> "Paused"
                                TransferStatus.CANCELLED -> "Cancelled"
                                else -> "Network disconnected"
                            },
                            transferId = transferId
                        )
                    }
                }

                val result = executeAttempt(
                    file = file,
                    transferId = transferId,
                    targetIp = targetIp,
                    targetPort = targetPort,
                    targetName = targetName,
                    pin = pin,
                    senderName = senderName,
                    senderDeviceId = senderDeviceId,
                    turboMode = turboMode,
                    batchId = batchId,
                    batchIndex = batchIndex,
                    batchTotal = batchTotal,
                    batchTotalBytes = batchTotalBytes,
                    onProgress = onProgress
                )
                maxBytesTransferred = maxOf(maxBytesTransferred, result.bytesTransferred)
                lastResult = result.copy(bytesTransferred = maxBytesTransferred)

                val shouldRetry = result.status == TransferStatus.FAILED &&
                    !cancelledByUser &&
                    !pausedByUser &&
                    coroutineContext.isActive &&
                    attempt < effectiveMaxAttempts &&
                    result.errorReason !in NON_RETRYABLE_ERRORS

                if (!shouldRetry) break

                val backoffMs = (retryBaseDelayMs * (1L shl (attempt - 1).coerceAtMost(4)))
                    .coerceAtMost(reconnectWaitMaxMs.coerceAtLeast(retryBaseDelayMs))
                Log.d(TAG, "Transfer id=$transferId attempt $attempt failed (${result.errorReason}); auto-resume in ${backoffMs}ms")
                FastShareDiagnostics.record(
                    DiagnosticCategory.TRANSFER,
                    DiagnosticSeverity.WARN,
                    "SEND_RETRY",
                    "Transfer attempt $attempt/$effectiveMaxAttempts failed (${result.errorReason ?: "unknown"}); retrying in ${backoffMs}ms"
                )
                if (!isNetworkAvailable()) {
                    waitForNetworkRecovery()
                } else {
                    delay(backoffMs)
                }
            }

            if (lastResult.status == TransferStatus.FAILED) {
                FastShareDiagnostics.record(
                    DiagnosticCategory.TRANSFER,
                    DiagnosticSeverity.ERROR,
                    "SEND_FAILED",
                    "Send failed for ${file.displayName}: ${lastResult.errorReason ?: "unknown"}"
                )
            }
            lastResult
        }
    }

    suspend fun sendText(
        text: String,
        targetIp: String,
        targetPort: Int,
        targetName: String,
        pin: String,
        senderName: String,
        senderDeviceId: String = ""
    ): SendFileResult = withContext(Dispatchers.IO) {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) {
            return@withContext SendFileResult(
                status = TransferStatus.FAILED,
                bytesTransferred = 0L,
                speedBytesPerSec = 0L,
                errorReason = "Empty text"
            )
        }
        val payload = cleanText.toByteArray(StandardCharsets.UTF_8)
        if (payload.size > 256 * 1024) {
            return@withContext SendFileResult(
                status = TransferStatus.FAILED,
                bytesTransferred = 0L,
                speedBytesPerSec = 0L,
                errorReason = "Text exceeds 256 KB limit"
            )
        }

        cancelledByUser = false
        val socket = Socket()
        synchronized(socketLock) {
            if (cancelledByUser) {
                try { socket.close() } catch (_: Exception) {}
                return@withContext SendFileResult(
                    status = TransferStatus.CANCELLED,
                    bytesTransferred = 0L,
                    speedBytesPerSec = 0L,
                    errorReason = "Cancelled"
                )
            }
            activeSocket = socket
        }
        val transferStartMs = System.currentTimeMillis()
        try {
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(targetIp, targetPort), CONNECT_TIMEOUT_MS)
            socket.soTimeout = HANDSHAKE_APPROVAL_READ_TIMEOUT_MS

            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())

            val fileName = "SharedText_${transferStartMs}.txt"
            val meta = JSONObject().apply {
                put("pin", pin.trim())
                put("direct", pin.isBlank())
                put("senderName", senderName)
                if (senderDeviceId.isNotBlank()) put("senderDeviceId", senderDeviceId)
                put("fileName", fileName)
                put("sizeBytes", payload.size.toLong())
                put("mimeType", "text/plain")
                put("turbo", true)
                put("sha256", true)
                put("isTextShare", true)
            }
            output.write((LocalShareServer.PROTOCOL_HEADER + "\n").toByteArray(StandardCharsets.UTF_8))
            output.write((meta.toString() + "\n").toByteArray(StandardCharsets.UTF_8))
            output.flush()

            val response = readAsciiLine(input) ?: return@withContext SendFileResult(
                status = if (cancelledByUser) TransferStatus.CANCELLED else TransferStatus.FAILED,
                bytesTransferred = 0L,
                speedBytesPerSec = 0L,
                errorReason = if (cancelledByUser) "Cancelled" else "No response from peer"
            )
            if (response != "OK") {
                return@withContext SendFileResult(
                    status = if (response == "REJECTED" || cancelledByUser) TransferStatus.CANCELLED else TransferStatus.FAILED,
                    bytesTransferred = 0L,
                    speedBytesPerSec = 0L,
                    errorReason = if (cancelledByUser) "Cancelled" else response
                )
            }

            socket.soTimeout = SOCKET_READ_TIMEOUT_MS
            output.write(payload)
            val hashHex = MessageDigest.getInstance("SHA-256")
                .digest(payload)
                .joinToString("") { "%02x".format(it) }
            output.write(("SHA256:$hashHex\n").toByteArray(StandardCharsets.UTF_8))
            output.flush()

            val finalAck = readAsciiLine(input)
            if (finalAck != "DONE") {
                return@withContext SendFileResult(
                    status = if (cancelledByUser) TransferStatus.CANCELLED else TransferStatus.FAILED,
                    bytesTransferred = payload.size.toLong(),
                    speedBytesPerSec = 0L,
                    errorReason = if (cancelledByUser) "Cancelled" else (finalAck ?: "No final confirmation from receiver")
                )
            }

            val elapsedSec = ((System.currentTimeMillis() - transferStartMs).coerceAtLeast(1L)) / 1000.0
            val speed = (payload.size / elapsedSec).toLong()
            SendFileResult(
                status = TransferStatus.DONE,
                bytesTransferred = payload.size.toLong(),
                speedBytesPerSec = speed
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            SendFileResult(
                status = if (cancelledByUser) TransferStatus.CANCELLED else TransferStatus.FAILED,
                bytesTransferred = 0L,
                speedBytesPerSec = 0L,
                errorReason = if (cancelledByUser) "Cancelled" else (e.message ?: "Connection failed")
            )
        } finally {
            synchronized(socketLock) {
                if (activeSocket === socket) {
                    activeSocket = null
                }
            }
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun waitForNetworkRecovery(): Boolean {
        val deadline = System.currentTimeMillis() + reconnectWaitMaxMs
        while (System.currentTimeMillis() < deadline) {
            if (cancelledByUser || pausedByUser || !coroutineContext.isActive) return false
            if (isNetworkAvailable()) {
                // Brief settling delay so routes/sockets stabilize after Wi-Fi reconnect
                delay(400L)
                return isNetworkAvailable() && !cancelledByUser && !pausedByUser
            }
            delay(400L)
        }
        return isNetworkAvailable() && !cancelledByUser && !pausedByUser
    }

    private fun executeAttempt(
        file: SelectedFileItem,
        transferId: String,
        targetIp: String,
        targetPort: Int,
        targetName: String,
        pin: String,
        senderName: String,
        senderDeviceId: String = "",
        turboMode: Boolean,
        batchId: String,
        batchIndex: Int,
        batchTotal: Int,
        batchTotalBytes: Long,
        onProgress: (ActiveTransferState) -> Unit
    ): SendFileResult {
        val adapter = performanceEngine.createTransferSessionAdapter()
        val initialPlan = adapter.activePlan
        val socket = Socket()
        synchronized(socketLock) {
            if (pausedByUser) {
                try { socket.close() } catch (_: Exception) {}
                return SendFileResult(
                    status = TransferStatus.PAUSED,
                    bytesTransferred = 0L,
                    speedBytesPerSec = 0L,
                    errorReason = "Paused",
                    transferId = transferId
                )
            }
            if (cancelledByUser) {
                try {
                    socket.close()
                } catch (_: Exception) {
                }
                return SendFileResult(
                    status = TransferStatus.CANCELLED,
                    bytesTransferred = 0L,
                    speedBytesPerSec = 0L,
                    errorReason = "Cancelled",
                    transferId = transferId
                )
            }
            activeSocket = socket
        }

        var sentBytes = 0L
        var resumeOffset = 0L
        var transferStartMs = System.currentTimeMillis()

        try {
            socket.tcpNoDelay = true
            socket.sendBufferSize = initialPlan.socketBufferBytes
            socket.connect(InetSocketAddress(targetIp, targetPort), CONNECT_TIMEOUT_MS)
            // Wait long enough for receiver's 60s manual approval prompt before timing out
            socket.soTimeout = HANDSHAKE_APPROVAL_READ_TIMEOUT_MS

            val input = BufferedInputStream(socket.getInputStream())
            val rawOutput = socket.getOutputStream()
            val headerOutput = BufferedOutputStream(rawOutput, 4096)

            val meta = JSONObject().apply {
                put("pin", pin.trim())
                put("direct", pin.isBlank())
                put("senderName", senderName)
                if (senderDeviceId.isNotBlank()) put("senderDeviceId", senderDeviceId)
                put("fileName", file.displayName)
                put("sizeBytes", file.sizeBytes)
                put("mimeType", file.mimeType)
                put("turbo", turboMode)
                put("transferId", transferId)
                put("sha256", true)
                if (batchId.isNotBlank()) put("batchId", batchId)
                if (batchTotal > 1) {
                    put("batchIndex", batchIndex.coerceIn(1, batchTotal))
                    put("batchTotal", batchTotal)
                    put("batchTotalBytes", batchTotalBytes.coerceAtLeast(file.sizeBytes))
                }
            }

            headerOutput.write((LocalShareServer.PROTOCOL_HEADER + "\n").toByteArray(StandardCharsets.UTF_8))
            headerOutput.write((meta.toString() + "\n").toByteArray(StandardCharsets.UTF_8))
            headerOutput.flush()

            val response = readAsciiLine(input) ?: return SendFileResult(
                status = TransferStatus.FAILED,
                bytesTransferred = 0L,
                speedBytesPerSec = 0L,
                errorReason = "No response from peer",
                transferId = transferId
            )
            socket.soTimeout = SOCKET_READ_TIMEOUT_MS

            resumeOffset = when {
                response == "OK" -> 0L
                response.startsWith("RESUME:") -> {
                    val parsed = response.removePrefix("RESUME:").trim().toLongOrNull() ?: -1L
                    if (parsed !in 0L until file.sizeBytes) {
                        return SendFileResult(
                            status = TransferStatus.FAILED,
                            bytesTransferred = 0L,
                            speedBytesPerSec = 0L,
                            errorReason = "Invalid resume offset from receiver",
                            transferId = transferId
                        )
                    }
                    parsed
                }
                else -> {
                    return SendFileResult(
                        status = if (response == "REJECTED") TransferStatus.CANCELLED else TransferStatus.FAILED,
                        bytesTransferred = 0L,
                        speedBytesPerSec = 0L,
                        errorReason = response,
                        transferId = transferId
                    )
                }
            }

            val contentStream = try {
                context.contentResolver.openInputStream(file.uri)
            } catch (_: SecurityException) {
                return SendFileResult(
                    status = TransferStatus.FAILED,
                    bytesTransferred = 0L,
                    speedBytesPerSec = 0L,
                    errorReason = "Permission denied for selected file",
                    transferId = transferId
                )
            } ?: return SendFileResult(
                status = TransferStatus.FAILED,
                bytesTransferred = 0L,
                speedBytesPerSec = 0L,
                errorReason = "Cannot read selected file",
                transferId = transferId
            )

            synchronized(socketLock) {
                if (pausedByUser || cancelledByUser) {
                    try { contentStream.close() } catch (_: Exception) {}
                    return SendFileResult(
                        status = if (pausedByUser) TransferStatus.PAUSED else TransferStatus.CANCELLED,
                        bytesTransferred = 0L,
                        speedBytesPerSec = 0L,
                        errorReason = if (pausedByUser) "Paused" else "Cancelled",
                        transferId = transferId
                    )
                }
                activeContentStream = contentStream
            }

            val digest = MessageDigest.getInstance("SHA-256")
            val bufferCeiling = if (initialPlan.tier == DevicePerformanceTier.LOW_END) {
                128 * 1024
            } else {
                512 * 1024
            }
            val maxBuf = ByteArray(bufferCeiling)
            var lastUiUpdate = 0L
            sentBytes = resumeOffset

            contentStream.use { stream ->
                // Hash skipped prefix bytes when resuming so full-file SHA-256 matches receiver,
                // updating UI periodically so large same-file resumes never look frozen.
                var remainingToSkip = resumeOffset
                var lastSkipUiUpdate = 0L
                while (remainingToSkip > 0L) {
                    if (pausedByUser) {
                        return SendFileResult(
                            status = TransferStatus.PAUSED,
                            bytesTransferred = sentBytes,
                            speedBytesPerSec = 0L,
                            errorReason = "Paused",
                            transferId = transferId,
                            resumedFromBytes = resumeOffset
                        )
                    }
                    if (cancelledByUser) {
                        return SendFileResult(
                            status = TransferStatus.CANCELLED,
                            bytesTransferred = sentBytes,
                            speedBytesPerSec = 0L,
                            errorReason = "Cancelled",
                            transferId = transferId,
                            resumedFromBytes = resumeOffset
                        )
                    }
                    val toRead = minOf(maxBuf.size.toLong(), remainingToSkip).toInt()
                    val count = stream.read(maxBuf, 0, toRead)
                    if (count <= 0) {
                        return SendFileResult(
                            status = TransferStatus.FAILED,
                            bytesTransferred = 0L,
                            speedBytesPerSec = 0L,
                            errorReason = "Selected file changed or could not resume",
                            transferId = transferId
                        )
                    }
                    digest.update(maxBuf, 0, count)
                    remainingToSkip -= count
                    val nowSkip = System.currentTimeMillis()
                    if (nowSkip - lastSkipUiUpdate >= 180L || remainingToSkip == 0L) {
                        lastSkipUiUpdate = nowSkip
                        onProgress(
                            ActiveTransferState(
                                fileName = file.displayName,
                                peerName = targetName,
                                direction = TransferDirection.SENT,
                                transferredBytes = (resumeOffset - remainingToSkip).coerceIn(0L, file.sizeBytes),
                                totalBytes = file.sizeBytes,
                                speedBytesPerSec = 0L,
                                isTurbo = turboMode,
                                chunkSizeKb = adapter.activePlan.chunkSizeKb,
                                integrityLabel = adapter.activePlan.integrityMode,
                                isResuming = true,
                                currentFileIndex = batchIndex.coerceIn(1, batchTotal.coerceAtLeast(1)),
                                totalFiles = batchTotal.coerceAtLeast(1),
                                canPause = true
                            )
                        )
                    }
                }

                transferStartMs = System.currentTimeMillis()
                var speedWindowStartMs = transferStartMs
                var speedWindowStartBytes = sentBytes
                var smoothedSpeedBps = 0L

                while (sentBytes < file.sizeBytes) {
                    if (pausedByUser) {
                        return SendFileResult(
                            status = TransferStatus.PAUSED,
                            bytesTransferred = sentBytes,
                            speedBytesPerSec = 0L,
                            errorReason = "Paused",
                            transferId = transferId,
                            resumedFromBytes = resumeOffset
                        )
                    }
                    if (cancelledByUser) {
                        return SendFileResult(
                            status = TransferStatus.CANCELLED,
                            bytesTransferred = sentBytes,
                            speedBytesPerSec = 0L,
                            errorReason = "Cancelled",
                            transferId = transferId,
                            resumedFromBytes = resumeOffset
                        )
                    }
                    val chunkTarget = minOf(
                        adapter.activeChunkSizeBytes.coerceIn(32 * 1024, maxBuf.size).toLong(),
                        file.sizeBytes - sentBytes
                    ).toInt()
                    val ioStart = System.currentTimeMillis()
                    val count = stream.read(maxBuf, 0, chunkTarget)
                    if (count <= 0) {
                        return SendFileResult(
                            status = TransferStatus.FAILED,
                            bytesTransferred = sentBytes,
                            speedBytesPerSec = 0L,
                            errorReason = "Selected file ended before the expected size",
                            transferId = transferId,
                            resumedFromBytes = resumeOffset
                        )
                    }
                    rawOutput.write(maxBuf, 0, count)
                    val ioDurationMs = (System.currentTimeMillis() - ioStart).coerceAtLeast(0L)
                    digest.update(maxBuf, 0, count)
                    sentBytes += count

                    adapter.onChunkTransferred(sentBytes - resumeOffset, ioDurationMs)

                    val now = System.currentTimeMillis()
                    if (now - lastUiUpdate >= 180L || sentBytes >= file.sizeBytes) {
                        lastUiUpdate = now
                        val windowElapsedMs = now - speedWindowStartMs
                        val sessionElapsedSec = ((now - transferStartMs).coerceAtLeast(1L)) / 1000.0
                        val sessionBytes = (sentBytes - resumeOffset).coerceAtLeast(0L)
                        val avgSpeedBps = (sessionBytes / sessionElapsedSec).toLong()
                        val instantSpeedBps = if (windowElapsedMs >= 200L) {
                            val windowBytes = (sentBytes - speedWindowStartBytes).coerceAtLeast(0L)
                            val bps = ((windowBytes * 1000.0) / windowElapsedMs.toDouble()).toLong()
                            if (windowElapsedMs >= 1000L) {
                                speedWindowStartMs = now
                                speedWindowStartBytes = sentBytes
                            }
                            bps
                        } else {
                            avgSpeedBps
                        }
                        smoothedSpeedBps = if (smoothedSpeedBps <= 0L) {
                            instantSpeedBps.coerceAtLeast(avgSpeedBps)
                        } else {
                            ((smoothedSpeedBps * 6L + instantSpeedBps * 4L) / 10L).coerceAtLeast(1L)
                        }
                        onProgress(
                            ActiveTransferState(
                                fileName = file.displayName,
                                peerName = targetName,
                                direction = TransferDirection.SENT,
                                transferredBytes = sentBytes,
                                totalBytes = file.sizeBytes.coerceAtLeast(sentBytes),
                                speedBytesPerSec = smoothedSpeedBps,
                                isTurbo = turboMode,
                                chunkSizeKb = adapter.activePlan.chunkSizeKb,
                                integrityLabel = adapter.activePlan.integrityMode,
                                isResuming = resumeOffset > 0L,
                                currentFileIndex = batchIndex.coerceIn(1, batchTotal.coerceAtLeast(1)),
                                totalFiles = batchTotal.coerceAtLeast(1),
                                canPause = true
                            )
                        )
                    }
                }
            }

            // Send SHA-256 integrity trailer and verify receiver ack
            val hashHex = digest.digest().joinToString("") { "%02x".format(it) }
            rawOutput.write(("SHA256:$hashHex\n").toByteArray(StandardCharsets.UTF_8))
            rawOutput.flush()

            val finalAck = readAsciiLine(input)
            if (finalAck != "DONE") {
                return SendFileResult(
                    status = TransferStatus.FAILED,
                    bytesTransferred = sentBytes,
                    speedBytesPerSec = 0L,
                    errorReason = when (finalAck) {
                        "INTEGRITY_MISMATCH" -> "INTEGRITY_MISMATCH"
                        null -> "No final confirmation from receiver"
                        else -> "Receiver did not confirm completion: $finalAck"
                    },
                    transferId = transferId,
                    resumedFromBytes = resumeOffset
                )
            }

            val elapsedSec = ((System.currentTimeMillis() - transferStartMs).coerceAtLeast(1L)) / 1000.0
            val effectiveBytes = (sentBytes - resumeOffset).coerceAtLeast(0L)
            val finalSpeed = (effectiveBytes / elapsedSec).toLong()
            onProgress(
                ActiveTransferState(
                    fileName = file.displayName,
                    peerName = targetName,
                    direction = TransferDirection.SENT,
                    transferredBytes = sentBytes,
                    totalBytes = file.sizeBytes.coerceAtLeast(sentBytes),
                    speedBytesPerSec = finalSpeed,
                    isTurbo = turboMode,
                    chunkSizeKb = adapter.activePlan.chunkSizeKb,
                    integrityLabel = adapter.activePlan.integrityMode,
                    isResuming = resumeOffset > 0L,
                    currentFileIndex = batchIndex.coerceIn(1, batchTotal.coerceAtLeast(1)),
                    totalFiles = batchTotal.coerceAtLeast(1),
                    canPause = false
                )
            )
            return SendFileResult(
                status = TransferStatus.DONE,
                bytesTransferred = sentBytes,
                speedBytesPerSec = finalSpeed,
                transferId = transferId,
                resumedFromBytes = resumeOffset
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val friendlyError = when {
                pausedByUser -> "Paused"
                cancelledByUser -> "Cancelled"
                e is NoRouteToHostException ->
                    "Peer unreachable on local network (check Wi-Fi/hotspot client isolation)"
                e is SocketTimeoutException ->
                    "Connection timed out (peer may be on an isolated hotspot or different subnet)"
                e is ConnectException ->
                    "Peer refused connection (ensure Fast Share Receive is open on $targetIp)"
                else -> e.message ?: "Connection failed"
            }
            val exitStatus = when {
                pausedByUser -> TransferStatus.PAUSED
                cancelledByUser -> TransferStatus.CANCELLED
                else -> TransferStatus.FAILED
            }
            return SendFileResult(
                status = exitStatus,
                bytesTransferred = sentBytes,
                speedBytesPerSec = 0L,
                errorReason = friendlyError,
                transferId = transferId,
                resumedFromBytes = resumeOffset
            )
        } finally {
            synchronized(socketLock) {
                if (activeSocket === socket) {
                    activeSocket = null
                    activeContentStream = null
                }
            }
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun readAsciiLine(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        var b = input.read()
        if (b == -1) return null
        while (b != -1 && b != '\n'.code) {
            if (b != '\r'.code) out.write(b)
            if (out.size() > 2048) break
            b = input.read()
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }
}
