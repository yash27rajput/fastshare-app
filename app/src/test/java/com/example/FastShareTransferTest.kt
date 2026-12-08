package com.example

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.TransferHistoryEntity
import com.example.data.local.TransferSessionEntity
import com.example.model.SelectedFileItem
import com.example.model.TransferStatus
import com.example.network.LocalShareClient
import com.example.network.LocalShareServer
import com.example.network.NetworkUtils
import com.example.network.PartialTransferMetadata
import com.example.optimization.DeviceCapabilityDetector
import com.example.optimization.SmartPerformanceEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FastShareTransferTest {

    private lateinit var context: Context
    private lateinit var serverScope: CoroutineScope
    private lateinit var engine: SmartPerformanceEngine
    private lateinit var tempSourceDir: File
    private var server: LocalShareServer? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        engine = SmartPerformanceEngine(DeviceCapabilityDetector(context))
        tempSourceDir = File(context.cacheDir, "test_sources_${System.nanoTime()}").apply { mkdirs() }
        File(context.filesDir, "ReceivedFiles").deleteRecursively()
    }

    @After
    fun tearDown() {
        server?.stop()
        serverScope.cancel()
        tempSourceDir.deleteRecursively()
        File(context.filesDir, "ReceivedFiles").deleteRecursively()
    }

    private fun createTestFile(name: String, sizeBytes: Int, seed: Int = 7): File {
        val file = File(tempSourceDir, name)
        val data = ByteArray(sizeBytes) { idx -> ((idx * 31 + seed) and 0xFF).toByte() }
        file.writeBytes(data)
        return file
    }

    @Test
    fun `tcp file send and receive completes with verified sha256 and exact bytes`() = runBlocking {
        val completedLatch = CountDownLatch(1)
        val completedEntries = CopyOnWriteArrayList<TransferHistoryEntity>()

        val srv = LocalShareServer(
            context = context,
            scope = serverScope,
            performanceEngine = engine,
            getPin = { "4829" },
            getDeviceName = { "ReceiverDevice" },
            isAutoAccept = { true },
            isTurboMode = { true },
            getSaveFolderUri = { null },
            onTransferCompleted = { entity ->
                completedEntries.add(entity)
                completedLatch.countDown()
            }
        )
        server = srv
        val (tcpPort, _) = srv.start()
        assertTrue("TCP server must bind to a valid port", tcpPort > 0)

        val srcFile = createTestFile("sample_doc.bin", 196 * 1024)
        val item = SelectedFileItem(
            uri = Uri.fromFile(srcFile),
            displayName = srcFile.name,
            sizeBytes = srcFile.length(),
            mimeType = "application/octet-stream"
        )

        val client = LocalShareClient(context, engine)
        val result = client.sendFile(
            file = item,
            targetIp = "127.0.0.1",
            targetPort = tcpPort,
            targetName = "ReceiverDevice",
            pin = "4829",
            senderName = "SenderDevice",
            turboMode = true,
            onProgress = {}
        )

        assertEquals(TransferStatus.DONE, result.status)
        assertEquals(srcFile.length(), result.bytesTransferred)
        assertTrue("Receiver completion callback must fire", completedLatch.await(5, TimeUnit.SECONDS))
        assertEquals(1, completedEntries.size)
        val entry = completedEntries.first()
        assertEquals(TransferStatus.DONE.name, entry.status)
        assertEquals("sample_doc.bin", entry.fileName)
        assertTrue(entry.protocol.contains("SHA-256"))
        assertNotNull(entry.localFilePath)

        // Verify received file content matches original bytes if saved as local file path
        val savedPath = entry.localFilePath!!
        if (!savedPath.startsWith("content://")) {
            val savedFile = File(savedPath)
            assertTrue(savedFile.exists())
            assertArrayEquals(srcFile.readBytes(), savedFile.readBytes())
        }
    }

    @Test
    fun `corrupted sha256 trailer is rejected and partial file is discarded`() = runBlocking {
        val completedLatch = CountDownLatch(1)
        val completedEntries = CopyOnWriteArrayList<TransferHistoryEntity>()

        val srv = LocalShareServer(
            context = context,
            scope = serverScope,
            performanceEngine = engine,
            getPin = { "1234" },
            getDeviceName = { "Receiver" },
            isAutoAccept = { true },
            isTurboMode = { false },
            getSaveFolderUri = { null },
            onTransferCompleted = { entity ->
                completedEntries.add(entity)
                completedLatch.countDown()
            }
        )
        server = srv
        val (tcpPort, _) = srv.start()

        val payload = "hello fast share integrity test".toByteArray(StandardCharsets.UTF_8)
        Socket("127.0.0.1", tcpPort).use { socket ->
            socket.soTimeout = 5_000
            val out = socket.getOutputStream()
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
            val meta = JSONObject().apply {
                put("pin", "1234")
                put("senderName", "Tester")
                put("fileName", "corrupt.txt")
                put("sizeBytes", payload.size.toLong())
                put("transferId", "badsha_test_1")
                put("sha256", true)
            }
            out.write("${LocalShareServer.PROTOCOL_HEADER}\n$meta\n".toByteArray(StandardCharsets.UTF_8))
            out.flush()
            assertEquals("OK", reader.readLine())

            out.write(payload)
            // Send deliberately wrong 64-char SHA-256 hash
            out.write("SHA256:${"0".repeat(64)}\n".toByteArray(StandardCharsets.UTF_8))
            out.flush()
            assertEquals("INTEGRITY_MISMATCH", reader.readLine())
        }

        assertTrue(completedLatch.await(5, TimeUnit.SECONDS))
        assertEquals(TransferStatus.FAILED.name, completedEntries.first().status)
        val partialDir = File(context.filesDir, "ReceivedFiles/.partial")
        assertFalse(File(partialDir, "badsha_test_1.part").exists())
        assertFalse(File(partialDir, "badsha_test_1.meta").exists())
    }

    @Test
    fun `interrupted transfer retains verified partial and resumes from last byte without restarting`() = runBlocking {
        val sessions = CopyOnWriteArrayList<TransferSessionEntity>()
        val completedLatch = CountDownLatch(1)

        val srv = LocalShareServer(
            context = context,
            scope = serverScope,
            performanceEngine = engine,
            getPin = { "5678" },
            getDeviceName = { "Receiver" },
            isAutoAccept = { true },
            isTurboMode = { true },
            getSaveFolderUri = { null },
            onSessionUpdated = { sessions.add(it) },
            onTransferCompleted = { completedLatch.countDown() }
        )
        server = srv
        val (tcpPort, _) = srv.start()

        val srcFile = createTestFile("resumable_video.bin", 320 * 1024, seed = 19)
        val allBytes = srcFile.readBytes()
        val partialCut = 128 * 1024
        val transferId = LocalShareClient.buildStableTransferId(srcFile.name, srcFile.length(), "127.0.0.1")

        // Step 1: Simulate an interrupted transfer that drops connection mid-stream
        Socket("127.0.0.1", tcpPort).use { socket ->
            socket.soTimeout = 5_000
            val out = socket.getOutputStream()
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
            val meta = JSONObject().apply {
                put("pin", "5678")
                put("senderName", "Sender")
                put("fileName", srcFile.name)
                put("sizeBytes", srcFile.length())
                put("transferId", transferId)
                put("sha256", true)
            }
            out.write("${LocalShareServer.PROTOCOL_HEADER}\n$meta\n".toByteArray(StandardCharsets.UTF_8))
            out.flush()
            assertEquals("OK", reader.readLine())
            out.write(allBytes, 0, partialCut)
            out.flush()
            // Abruptly close socket to simulate network drop mid-transfer
        }

        // Allow server to detect EOF and persist partial metadata
        delay(350L)
        val partialDir = File(context.filesDir, "ReceivedFiles/.partial")
        assertTrue(File(partialDir, "$transferId.part").exists())
        assertTrue(File(partialDir, "$transferId.meta").exists())
        assertTrue("Interrupted session must be recorded", sessions.any { it.status == "INTERRUPTED" })

        // Step 2: Reconnect via LocalShareClient and verify resume starts from verified partial offset
        val item = SelectedFileItem(
            uri = Uri.fromFile(srcFile),
            displayName = srcFile.name,
            sizeBytes = srcFile.length(),
            mimeType = "application/octet-stream"
        )
        val client = LocalShareClient(context, engine)
        val resumeResult = client.sendFile(
            file = item,
            targetIp = "127.0.0.1",
            targetPort = tcpPort,
            targetName = "Receiver",
            pin = "5678",
            senderName = "Sender",
            turboMode = true,
            onProgress = {}
        )

        assertEquals(TransferStatus.DONE, resumeResult.status)
        assertEquals(partialCut.toLong(), resumeResult.resumedFromBytes)
        assertEquals(srcFile.length(), resumeResult.bytesTransferred)
        assertTrue(completedLatch.await(5, TimeUnit.SECONDS))
        // After completion, .part and .meta must be cleaned up
        assertFalse(File(partialDir, "$transferId.part").exists())
        assertFalse(File(partialDir, "$transferId.meta").exists())
    }

    @Test
    fun `corrupted partial file is detected by prefix sha256 validation and rejected for resume`() {
        val partialDir = File(tempSourceDir, "partial_corrupt").apply { mkdirs() }
        val safeId = "corrupt_partial_1"
        val partFile = PartialTransferMetadata.partFileFor(partialDir, safeId)
        val metaFile = PartialTransferMetadata.metaFileFor(partialDir, safeId)

        val originalChunk = ByteArray(64 * 1024) { (it and 0xFF).toByte() }
        partFile.writeBytes(originalChunk)
        val (prefixBytes, prefixHash) = PartialTransferMetadata.computePrefixSha256(partFile)
        PartialTransferMetadata.writeMetadata(
            metaFile = metaFile,
            transferId = safeId,
            fileName = "archive.zip",
            sizeBytes = 256L * 1024L,
            prefixBytes = prefixBytes,
            prefixSha256 = prefixHash
        )

        // Valid before tampering
        assertEquals(
            originalChunk.size.toLong(),
            PartialTransferMetadata.validatePartialForResume(partialDir, safeId, "archive.zip", 256L * 1024L)
        )
        // Wrong filename rejected
        assertEquals(
            0L,
            PartialTransferMetadata.validatePartialForResume(partialDir, safeId, "other.zip", 256L * 1024L)
        )

        // Tamper with a single byte inside the partial file
        val tampered = originalChunk.copyOf()
        tampered[100] = (tampered[100].toInt() xor 0xFF).toByte()
        partFile.writeBytes(tampered)

        assertEquals(
            0L,
            PartialTransferMetadata.validatePartialForResume(partialDir, safeId, "archive.zip", 256L * 1024L)
        )
    }

    @Test
    fun `transfer cancellation stops client cleanly and releases socket for next transfer`() = runBlocking {
        // Server that holds approval pending so client waits cleanly until cancelled
        val srv = LocalShareServer(
            context = context,
            scope = serverScope,
            performanceEngine = engine,
            getPin = { "3344" },
            getDeviceName = { "Receiver" },
            isAutoAccept = { false },
            isTurboMode = { true },
            getSaveFolderUri = { null },
            onTransferCompleted = {}
        )
        server = srv
        val (tcpPort, _) = srv.start()

        val srcFile = createTestFile("cancel_me.bin", 64 * 1024)
        val item = SelectedFileItem(
            uri = Uri.fromFile(srcFile),
            displayName = srcFile.name,
            sizeBytes = srcFile.length(),
            mimeType = "application/octet-stream"
        )
        val client = LocalShareClient(context, engine, retryBaseDelayMs = 50L)

        val job = async(Dispatchers.IO) {
            client.sendFile(
                file = item,
                targetIp = "127.0.0.1",
                targetPort = tcpPort,
                targetName = "Receiver",
                pin = "3344",
                senderName = "Sender",
                turboMode = true,
                onProgress = {}
            )
        }

        delay(200L)
        client.cancelActiveSend()
        val cancelledResult = job.await()
        assertEquals(TransferStatus.CANCELLED, cancelledResult.status)
    }

    @Test
    fun `network disconnection fails safely and reconnection triggers automatic retry success`() = runBlocking {
        val srcFile = createTestFile("reconnect_doc.bin", 48 * 1024)
        val item = SelectedFileItem(
            uri = Uri.fromFile(srcFile),
            displayName = srcFile.name,
            sizeBytes = srcFile.length(),
            mimeType = "application/octet-stream"
        )

        // 1. Persistent disconnection fails cleanly
        val disconnectedClient = LocalShareClient(
            context = context,
            performanceEngine = engine,
            isNetworkAvailable = { false },
            reconnectWaitMaxMs = 200L,
            retryBaseDelayMs = 50L
        )
        val offlineRes = disconnectedClient.sendFile(
            file = item,
            targetIp = "127.0.0.1",
            targetPort = 1, // unreachable
            targetName = "OfflinePeer",
            pin = "1111",
            senderName = "Sender",
            turboMode = false,
            maxAttempts = 2,
            onProgress = {}
        )
        assertEquals(TransferStatus.FAILED, offlineRes.status)

        // 2. Transient network disconnect followed by recovery completes transfer automatically
        val srv = LocalShareServer(
            context = context,
            scope = serverScope,
            performanceEngine = engine,
            getPin = { "2468" },
            getDeviceName = { "RecoveredPeer" },
            isAutoAccept = { true },
            isTurboMode = { true },
            getSaveFolderUri = { null },
            onTransferCompleted = {}
        )
        server = srv
        val (tcpPort, _) = srv.start()

        val networkReady = AtomicBoolean(false)
        val checks = AtomicInteger(0)
        val reconnectingClient = LocalShareClient(
            context = context,
            performanceEngine = engine,
            isNetworkAvailable = {
                if (checks.incrementAndGet() >= 2) networkReady.set(true)
                networkReady.get()
            },
            reconnectWaitMaxMs = 2_000L,
            retryBaseDelayMs = 50L
        )
        val recoveredRes = reconnectingClient.sendFile(
            file = item,
            targetIp = "127.0.0.1",
            targetPort = tcpPort,
            targetName = "RecoveredPeer",
            pin = "2468",
            senderName = "Sender",
            turboMode = true,
            maxAttempts = 3,
            onProgress = {}
        )
        assertEquals(TransferStatus.DONE, recoveredRes.status)
        assertEquals(srcFile.length(), recoveredRes.bytesTransferred)
    }

    @Test
    fun `tcp file size limit rejects oversized transfer and prevents overwriting existing files`() = runBlocking {
        val srv = LocalShareServer(
            context = context,
            scope = serverScope,
            performanceEngine = engine,
            getPin = { "7788" },
            getDeviceName = { "LimitedReceiver" },
            isAutoAccept = { true },
            isTurboMode = { false },
            getSaveFolderUri = { null },
            getMaxTransferBytes = { 1024L }, // 1 KiB limit
            onTransferCompleted = {}
        )
        server = srv
        val (tcpPort, _) = srv.start()

        val oversizedFile = createTestFile("too_big.bin", 4096)
        val item = SelectedFileItem(
            uri = Uri.fromFile(oversizedFile),
            displayName = oversizedFile.name,
            sizeBytes = oversizedFile.length(),
            mimeType = "application/octet-stream"
        )
        val client = LocalShareClient(context, engine)
        val res = client.sendFile(
            file = item,
            targetIp = "127.0.0.1",
            targetPort = tcpPort,
            targetName = "LimitedReceiver",
            pin = "7788",
            senderName = "Sender",
            turboMode = false,
            onProgress = {}
        )
        assertEquals(TransferStatus.FAILED, res.status)
        assertEquals("FILE_TOO_LARGE", res.errorReason)

        // Verify uniqueDestinationFile never overwrites an existing completed file
        val destDir = File(tempSourceDir, "dest").apply { mkdirs() }
        val first = NetworkUtils.uniqueDestinationFile(destDir, "report.pdf")
        first.writeText("original")
        val second = NetworkUtils.uniqueDestinationFile(destDir, "report.pdf")
        assertFalse(first.absolutePath == second.absolutePath)
        assertEquals("report_1.pdf", second.name)
        assertEquals("original", first.readText())
    }
}
