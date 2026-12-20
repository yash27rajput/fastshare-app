package com.example

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.FastShareDatabase
import com.example.data.local.TransferHistoryEntity
import com.example.data.local.TransferSessionEntity
import com.example.data.repository.TransferHistoryRepository
import com.example.model.SelectedFileItem
import com.example.model.TransferStatus
import com.example.network.LanPeerDiscovery
import com.example.network.LocalShareClient
import com.example.network.LocalShareServer
import com.example.network.NetworkUtils
import com.example.network.PartialTransferMetadata
import com.example.network.TransferBatchCompletion
import com.example.optimization.DeviceCapabilityDetector
import com.example.optimization.SmartPerformanceEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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

    @Test
    fun `direct peer tcp transfer succeeds without entering a pin`() = runBlocking {
        val completedLatch = CountDownLatch(1)
        val completedEntries = CopyOnWriteArrayList<TransferHistoryEntity>()

        val srv = LocalShareServer(
            context = context,
            scope = serverScope,
            performanceEngine = engine,
            getPin = { "8392" },
            getDeviceName = { "NearbyPhone" },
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
        assertTrue(tcpPort > 0)

        val srcFile = createTestFile("direct_no_pin.bin", 96 * 1024, seed = 42)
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
            targetName = "NearbyPhone",
            pin = "",
            senderName = "SenderPhone",
            turboMode = true,
            onProgress = {}
        )

        assertEquals(TransferStatus.DONE, result.status)
        assertEquals(srcFile.length(), result.bytesTransferred)
        assertTrue(completedLatch.await(5, TimeUnit.SECONDS))
        assertEquals(1, completedEntries.size)
        assertEquals(TransferStatus.DONE.name, completedEntries.first().status)
    }

    @Test
    fun `partial resume verifies tail sha256 beyond prefix and trims unverified trailing bytes`() {
        val partialDir = File(tempSourceDir, "partial_tail_check").apply { mkdirs() }
        val safeId = "tail_check_1"
        val partFile = PartialTransferMetadata.partFileFor(partialDir, safeId)
        val metaFile = PartialTransferMetadata.metaFileFor(partialDir, safeId)

        val verifiedLen = 384L * 1024L // Exceeds 256 KB prefix window
        val original = ByteArray(verifiedLen.toInt()) { idx -> ((idx * 17 + 3) and 0xFF).toByte() }
        partFile.writeBytes(original)

        val (prefixBytes, prefixHash) = PartialTransferMetadata.computePrefixSha256(partFile)
        val tailHash = PartialTransferMetadata.computeTailSha256(partFile, verifiedLen)
        assertNotNull(tailHash)

        PartialTransferMetadata.writeMetadata(
            metaFile = metaFile,
            transferId = safeId,
            fileName = "big_archive.tar",
            sizeBytes = 1024L * 1024L,
            prefixBytes = prefixBytes,
            prefixSha256 = prefixHash,
            verifiedBytes = verifiedLen,
            tailOffset = tailHash!!.offset,
            tailBytes = tailHash.length,
            tailSha256 = tailHash.sha256
        )

        // 1. Exact verified file resumes at verifiedLen
        assertEquals(
            verifiedLen,
            PartialTransferMetadata.validatePartialForResume(partialDir, safeId, "big_archive.tar", 1024L * 1024L)
        )

        // 2. Unverified trailing bytes appended after checkpoint are truncated cleanly back to verifiedLen
        partFile.appendBytes(ByteArray(4096) { 0x5A.toByte() })
        assertEquals(verifiedLen + 4096L, partFile.length())
        assertEquals(
            verifiedLen,
            PartialTransferMetadata.validatePartialForResume(partialDir, safeId, "big_archive.tar", 1024L * 1024L)
        )
        assertEquals(verifiedLen, partFile.length())

        // 3. Corruption inside the tail (beyond 256 KB prefix) must be caught and rejected
        val corrupted = original.copyOf()
        corrupted[corrupted.size - 10] = (corrupted[corrupted.size - 10].toInt() xor 0xFF).toByte()
        partFile.writeBytes(corrupted)
        assertEquals(
            0L,
            PartialTransferMetadata.validatePartialForResume(partialDir, safeId, "big_archive.tar", 1024L * 1024L)
        )
    }

    @Test
    fun `zero byte and multi file tcp transfers preserve filenames and avoid overwriting duplicates`() = runBlocking {
        val completedLatch = CountDownLatch(3)
        val completedEntries = CopyOnWriteArrayList<TransferHistoryEntity>()

        val srv = LocalShareServer(
            context = context,
            scope = serverScope,
            performanceEngine = engine,
            getPin = { "4455" },
            getDeviceName = { "MultiReceiver" },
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

        val emptyFile = createTestFile("empty_notes.txt", 0)
        val doc1 = createTestFile("invoice.pdf", 32 * 1024, seed = 11)
        val doc2 = createTestFile("clip.mp4", 48 * 1024, seed = 23)
        val client = LocalShareClient(context, engine)

        listOf(emptyFile, doc1, doc2).forEach { src ->
            val res = client.sendFile(
                file = SelectedFileItem(
                    uri = Uri.fromFile(src),
                    displayName = src.name,
                    sizeBytes = src.length(),
                    mimeType = "application/octet-stream"
                ),
                targetIp = "127.0.0.1",
                targetPort = tcpPort,
                targetName = "MultiReceiver",
                pin = "",
                senderName = "MultiSender",
                turboMode = true,
                onProgress = {}
            )
            assertEquals("Transfer failed for ${src.name}: ${res.errorReason}", TransferStatus.DONE, res.status)
            assertEquals(src.length(), res.bytesTransferred)
        }

        assertTrue(completedLatch.await(5, TimeUnit.SECONDS))
        assertEquals(3, completedEntries.size)
        assertEquals(setOf("empty_notes.txt", "invoice.pdf", "clip.mp4"), completedEntries.map { it.fileName }.toSet())
    }

    @Test
    fun `stalled unauthenticated tcp connection does not block valid incoming file transfer`() = runBlocking {
        val completedLatch = CountDownLatch(1)
        val srv = LocalShareServer(
            context = context,
            scope = serverScope,
            performanceEngine = engine,
            getPin = { "6789" },
            getDeviceName = { "ProtectedReceiver" },
            isAutoAccept = { true },
            isTurboMode = { true },
            getSaveFolderUri = { null },
            onTransferCompleted = { completedLatch.countDown() }
        )
        server = srv
        val (tcpPort, _) = srv.start()

        // Hold open an idle/stalled socket that never sends protocol headers (Slowloris probe)
        Socket("127.0.0.1", tcpPort).use { stalledSocket ->
            assertTrue(stalledSocket.isConnected)
            delay(100L)

            // A legitimate transfer arriving concurrently MUST still complete immediately
            val srcFile = createTestFile("priority_doc.bin", 32 * 1024, seed = 9)
            val client = LocalShareClient(context, engine)
            val res = client.sendFile(
                file = SelectedFileItem(
                    uri = Uri.fromFile(srcFile),
                    displayName = srcFile.name,
                    sizeBytes = srcFile.length(),
                    mimeType = "application/octet-stream"
                ),
                targetIp = "127.0.0.1",
                targetPort = tcpPort,
                targetName = "ProtectedReceiver",
                pin = "6789",
                senderName = "ValidSender",
                turboMode = true,
                onProgress = {}
            )
            assertEquals(TransferStatus.DONE, res.status)
            assertTrue(completedLatch.await(5, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `five file batch transfers sequentially 1-by-1 with single manual approval and records all 5 files completely`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, FastShareDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = TransferHistoryRepository(db.transferHistoryDao(), db.transferSessionDao())
        val completedLatch = CountDownLatch(5)
        val batchCompletions = CopyOnWriteArrayList<TransferBatchCompletion>()
        val approvalPromptCount = AtomicInteger(0)

        try {
            val srv = LocalShareServer(
                context = context,
                scope = serverScope,
                performanceEngine = engine,
                getPin = { "9182" },
                getDeviceName = { "BatchReceiver" },
                isAutoAccept = { false }, // Real default: manual approval required on file 1/5
                isTurboMode = { true },
                getSaveFolderUri = { null },
                onBatchTransferCompleted = { completion ->
                    batchCompletions.add(completion)
                },
                onTransferCompleted = { entity ->
                    runBlocking { repo.recordTransfer(entity) }
                    completedLatch.countDown()
                }
            )
            server = srv
            val (tcpPort, _) = srv.start()
            assertTrue(tcpPort > 0)

            // 5 files including two identical-size files to verify zero history drops/overwrites
            val files = listOf(
                createTestFile("photo_01.jpg", 24 * 1024, seed = 1),
                createTestFile("photo_02.jpg", 24 * 1024, seed = 2),
                createTestFile("document_03.pdf", 36 * 1024, seed = 3),
                createTestFile("song_04.mp3", 40 * 1024, seed = 4),
                createTestFile("clip_05.mp4", 48 * 1024, seed = 5)
            )
            val batchId = "batch5test01"
            val totalBatchBytes = files.sumOf { it.length() }

            // Approve the FIRST incoming prompt once — files 2..5 in same batch must NOT prompt again
            val approvalWatcher = async(Dispatchers.IO) {
                var seenRequestId: String? = null
                val deadline = System.currentTimeMillis() + 8_000L
                while (System.currentTimeMillis() < deadline && completedLatch.count > 0) {
                    val req = srv.pendingRequest.value
                    if (req != null && req.requestId != seenRequestId) {
                        seenRequestId = req.requestId
                        val count = approvalPromptCount.incrementAndGet()
                        assertEquals(5, req.batchTotal)
                        assertEquals(totalBatchBytes, req.batchTotalBytes)
                        srv.respondToRequest(req.requestId, true)
                        assertEquals("Batch must only ask approval once", 1, count)
                    }
                    delay(20L)
                }
            }

            val client = LocalShareClient(context, engine)
            val observedIndices = mutableListOf<Int>()
            files.forEachIndexed { idx, src ->
                val batchIndex = idx + 1
                var sawCurrentIndex = false
                val res = client.sendFile(
                    file = SelectedFileItem(
                        uri = Uri.fromFile(src),
                        displayName = src.name,
                        sizeBytes = src.length(),
                        mimeType = "application/octet-stream"
                    ),
                    targetIp = "127.0.0.1",
                    targetPort = tcpPort,
                    targetName = "BatchReceiver",
                    pin = "",
                    senderName = "BatchSender",
                    turboMode = true,
                    batchId = batchId,
                    batchIndex = batchIndex,
                    batchTotal = files.size,
                    batchTotalBytes = totalBatchBytes,
                    onProgress = { state ->
                        if (state.currentFileIndex == batchIndex && state.totalFiles == 5) {
                            sawCurrentIndex = true
                        }
                    }
                )
                assertEquals("File #${batchIndex} failed: ${res.errorReason}", TransferStatus.DONE, res.status)
                assertEquals(src.length(), res.bytesTransferred)
                assertTrue("Progress must report $batchIndex/5", sawCurrentIndex)
                observedIndices.add(batchIndex)
            }

            assertTrue("All 5 files must complete on receiver", completedLatch.await(8, TimeUnit.SECONDS))
            approvalWatcher.await()

            assertEquals(1, approvalPromptCount.get())
            assertEquals(listOf(1, 2, 3, 4, 5), observedIndices)
            assertEquals(5, batchCompletions.size)
            assertEquals(listOf(1, 2, 3, 4, 5), batchCompletions.map { it.batchIndex })
            assertEquals(
                files.map { it.name },
                batchCompletions.map { it.entity.fileName }
            )

            // Verify ALL 5 files are stored completely in Room history (zero drops or collisions)
            val storedRows = db.transferHistoryDao().observeAll().first()
            assertEquals(5, storedRows.size)
            assertEquals(files.map { it.name }.toSet(), storedRows.map { it.fileName }.toSet())
        } finally {
            db.close()
        }
    }

    @Test
    fun `out of order updateLocalFilePath before recordTransfer preserves exported content uri`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, FastShareDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = TransferHistoryRepository(db.transferHistoryDao(), db.transferSessionDao())
        try {
            val transferKey = "recv:batch99:1:abc123"
            val exportedUri = "content://media/external/downloads/1042"

            // Simulate async MediaStore export finishing BEFORE recordTransfer inserts the initial row
            repo.updateLocalFilePath(transferKey, exportedUri)

            repo.recordTransfer(
                TransferHistoryEntity(
                    fileName = "receipt.pdf",
                    sizeBytes = 4096L,
                    speedBytesPerSec = 200_000L,
                    direction = "RECEIVED",
                    status = TransferStatus.DONE.name,
                    peerName = "SenderPhone",
                    peerIp = "192.168.43.10",
                    protocol = "TCP",
                    localFilePath = "/data/user/0/com.example/files/ReceivedFiles/receipt.pdf",
                    mimeType = "application/pdf",
                    transferKey = transferKey
                )
            )

            val savedRow = db.transferHistoryDao().findByTransferKey(transferKey)
            assertNotNull(savedRow)
            assertEquals(exportedUri, savedRow!!.localFilePath)
        } finally {
            db.close()
        }
    }

    @Test
    fun `lan peer discovery probes live server info cleanly and clears when server stops`() = runBlocking {
        val srv = LocalShareServer(
            context = context,
            scope = serverScope,
            performanceEngine = engine,
            getPin = { "4829" },
            getDeviceName = { "Galaxy S24 Ultra" },
            isAutoAccept = { false },
            isTurboMode = { true },
            getSaveFolderUri = { null },
            onTransferCompleted = {}
        )
        server = srv
        val (tcpPort, httpPort) = srv.start()
        assertTrue(tcpPort > 0)
        assertTrue(httpPort > 0)

        val discovery = LanPeerDiscovery(context)
        val found = discovery.probeSingleHost("127.0.0.1", httpPort)
        assertNotNull("Expected LAN /info probe to discover running Fast Share server", found)
        assertEquals("Galaxy S24 Ultra", found!!.name)
        assertEquals(tcpPort, found.tcpPort)
        assertEquals(httpPort, found.httpPort)
        assertTrue(found.turboSupported)

        srv.stop()
        val afterStop = discovery.probeSingleHost("127.0.0.1", httpPort)
        assertEquals(null, afterStop)
    }

    @Test
    fun `trusted sender bypasses manual approval prompt while untrusted sender waits for approval`() = runBlocking {
        val completedLatch = CountDownLatch(1)
        val promptSeen = AtomicInteger(0)

        val srv = LocalShareServer(
            context = context,
            scope = serverScope,
            performanceEngine = engine,
            getPin = { "5151" },
            getDeviceName = { "TrustedReceiver" },
            isAutoAccept = { false },
            isTurboMode = { true },
            getSaveFolderUri = { null },
            isTrustedSender = { name, _ -> name.equals("TrustedFriend", ignoreCase = true) },
            onTransferCompleted = { completedLatch.countDown() }
        )
        server = srv
        val (tcpPort, _) = srv.start()

        val srcFile = createTestFile("trusted_file.bin", 32 * 1024, seed = 13)
        val item = SelectedFileItem(
            uri = Uri.fromFile(srcFile),
            displayName = srcFile.name,
            sizeBytes = srcFile.length(),
            mimeType = "application/octet-stream"
        )
        val client = LocalShareClient(context, engine)

        // TrustedFriend must complete without waiting on pendingRequest
        val trustedResult = client.sendFile(
            file = item,
            targetIp = "127.0.0.1",
            targetPort = tcpPort,
            targetName = "TrustedReceiver",
            pin = "",
            senderName = "TrustedFriend",
            turboMode = true,
            onProgress = {}
        )
        assertEquals(TransferStatus.DONE, trustedResult.status)
        assertTrue(completedLatch.await(5, TimeUnit.SECONDS))
        assertEquals(null, srv.pendingRequest.value)

        // Untrusted Stranger must trigger manual approval prompt and fail/decline when declined
        val strangerJob = async(Dispatchers.IO) {
            client.sendFile(
                file = item,
                targetIp = "127.0.0.1",
                targetPort = tcpPort,
                targetName = "TrustedReceiver",
                pin = "",
                senderName = "Stranger",
                turboMode = true,
                onProgress = {}
            )
        }
        val deadline = System.currentTimeMillis() + 4_000L
        while (srv.pendingRequest.value == null && System.currentTimeMillis() < deadline) {
            delay(20L)
        }
        val pending = srv.pendingRequest.value
        assertNotNull("Expected manual prompt for untrusted sender", pending)
        promptSeen.incrementAndGet()
        srv.respondToRequest(pending!!.requestId, false)

        val strangerResult = strangerJob.await()
        assertEquals(1, promptSeen.get())
        assertEquals(TransferStatus.CANCELLED, strangerResult.status)
        assertEquals("REJECTED", strangerResult.errorReason)
    }

    @Test
    fun `quick text and link share transmits UTF-8 payload with SHA-256 verification and invokes text callback`() = runBlocking {
        val textLatch = CountDownLatch(1)
        val batchLatch = CountDownLatch(1)
        val receivedTexts = CopyOnWriteArrayList<com.example.model.ReceivedTextMessage>()
        val batchCompletions = CopyOnWriteArrayList<TransferBatchCompletion>()

        val srv = LocalShareServer(
            context = context,
            scope = serverScope,
            performanceEngine = engine,
            getPin = { "2026" },
            getDeviceName = { "TextReceiver" },
            isAutoAccept = { false },
            isTurboMode = { true },
            getSaveFolderUri = { null },
            isTrustedSender = { name, _ -> name == "FriendPhone" },
            onBatchTransferCompleted = {
                batchCompletions.add(it)
                batchLatch.countDown()
            },
            onTextMessageReceived = { msg ->
                receivedTexts.add(msg)
                textLatch.countDown()
            },
            onTransferCompleted = {}
        )
        server = srv
        val (tcpPort, _) = srv.start()

        val client = LocalShareClient(context, engine)
        val messageText = "નમસ્તે! અહીં લિંક છે: https://example.com/share?id=42"
        val res = client.sendText(
            text = messageText,
            targetIp = "127.0.0.1",
            targetPort = tcpPort,
            targetName = "TextReceiver",
            pin = "",
            senderName = "FriendPhone"
        )

        assertEquals(TransferStatus.DONE, res.status)
        assertTrue(res.bytesTransferred > 0L)
        assertTrue("Receiver text callback must fire", textLatch.await(5, TimeUnit.SECONDS))
        assertTrue("Batch callback must fire", batchLatch.await(5, TimeUnit.SECONDS))
        assertEquals(1, receivedTexts.size)
        assertEquals("FriendPhone", receivedTexts.first().senderName)
        assertEquals(messageText, receivedTexts.first().text)
        assertTrue(batchCompletions.any { it.isTextShare })
    }

    @Test
    fun `resolveFolderFiles handles non-tree uris safely without crashing`() {
        val fakeTree = Uri.fromFile(tempSourceDir)
        val resolved = NetworkUtils.resolveFolderFiles(context, fakeTree)
        assertTrue(resolved.isEmpty())
    }

    @Test
    fun `pauseActiveSend interrupts transfer cleanly with PAUSED status and info endpoint reports deviceModel and maxUploadBytes`() = runBlocking {
        val srv = LocalShareServer(
            context = context,
            scope = serverScope,
            performanceEngine = engine,
            getPin = { "3344" },
            getDeviceName = { "ModelReceiver" },
            isAutoAccept = { false },
            isTurboMode = { true },
            getSaveFolderUri = { null },
            getMaxTransferBytes = { 123_456_789L },
            onTransferCompleted = {}
        )
        server = srv
        val (tcpPort, httpPort) = srv.start()

        // Verify /info JSON exposes deviceModel and maxUploadBytes
        val infoConn = java.net.URL("http://127.0.0.1:$httpPort/info").openConnection() as java.net.HttpURLConnection
        assertEquals(200, infoConn.responseCode)
        val infoJson = JSONObject(infoConn.inputStream.bufferedReader().readText())
        assertEquals("ModelReceiver", infoJson.getString("deviceName"))
        assertTrue(infoJson.has("deviceModel"))
        assertEquals(123_456_789L, infoJson.getLong("maxUploadBytes"))
        infoConn.disconnect()

        val srcFile = createTestFile("pause_me.bin", 64 * 1024)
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
                targetName = "ModelReceiver",
                pin = "3344",
                senderName = "Sender",
                turboMode = true,
                onProgress = {}
            )
        }

        delay(200L)
        client.pauseActiveSend()
        val pausedResult = job.await()
        assertEquals(TransferStatus.PAUSED, pausedResult.status)
    }

    @Test
    fun `resending the exact same file back to back succeeds cleanly without hang or collision`(): Unit = runBlocking {
        val completedEntries = CopyOnWriteArrayList<TransferHistoryEntity>()
        val completedLatch = CountDownLatch(2)

        val srv = LocalShareServer(
            context = context,
            scope = serverScope,
            performanceEngine = engine,
            getPin = { "2244" },
            getDeviceName = { "Receiver" },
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

        val srcFile = createTestFile("same_movie_clip.mp4", 420 * 1024, seed = 73)
        val item = SelectedFileItem(
            uri = Uri.fromFile(srcFile),
            displayName = srcFile.name,
            sizeBytes = srcFile.length(),
            mimeType = "video/mp4"
        )
        val client = LocalShareClient(context, engine)

        val firstResult = client.sendFile(
            file = item,
            targetIp = "127.0.0.1",
            targetPort = tcpPort,
            targetName = "Receiver",
            pin = "2244",
            senderName = "Sender",
            turboMode = true,
            onProgress = {}
        )
        assertEquals(TransferStatus.DONE, firstResult.status)
        assertEquals(srcFile.length(), firstResult.bytesTransferred)

        val secondResult = client.sendFile(
            file = item,
            targetIp = "127.0.0.1",
            targetPort = tcpPort,
            targetName = "Receiver",
            pin = "2244",
            senderName = "Sender",
            turboMode = true,
            onProgress = {}
        )
        assertEquals(TransferStatus.DONE, secondResult.status)
        assertEquals(srcFile.length(), secondResult.bytesTransferred)

        assertTrue(completedLatch.await(5, TimeUnit.SECONDS))
        assertEquals(2, completedEntries.size)
        assertTrue(completedEntries.all { it.status == TransferStatus.DONE.name })
        org.junit.Assert.assertNotEquals(completedEntries[0].localFilePath, completedEntries[1].localFilePath)
    }

    @Test
    fun `resuming transfer larger than prefix threshold verifies circular RAM tail hash and completes accurately`(): Unit = runBlocking {
        val completedEntries = CopyOnWriteArrayList<TransferHistoryEntity>()
        val completedLatch = CountDownLatch(1)

        val srv = LocalShareServer(
            context = context,
            scope = serverScope,
            performanceEngine = engine,
            getPin = { "7788" },
            getDeviceName = { "Receiver" },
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

        val srcFile = createTestFile("large_resume_ram_tail.bin", 640 * 1024, seed = 41)
        val allBytes = srcFile.readBytes()
        // Exceed PREFIX_HASH_MAX_BYTES (256 KB) and TAIL_HASH_MAX_BYTES (64 KB)
        val partialCut = 384 * 1024
        val transferId = LocalShareClient.buildStableTransferId(srcFile.name, srcFile.length(), "127.0.0.1")

        Socket("127.0.0.1", tcpPort).use { socket ->
            socket.soTimeout = 5_000
            val out = socket.getOutputStream()
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
            val meta = JSONObject().apply {
                put("pin", "7788")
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
        }

        delay(350L)
        val item = SelectedFileItem(
            uri = Uri.fromFile(srcFile),
            displayName = srcFile.name,
            sizeBytes = srcFile.length(),
            mimeType = "application/octet-stream"
        )
        val client = LocalShareClient(context, engine)
        val resumeProgressSeen = mutableListOf<Long>()
        val resumeResult = client.sendFile(
            file = item,
            targetIp = "127.0.0.1",
            targetPort = tcpPort,
            targetName = "Receiver",
            pin = "7788",
            senderName = "Sender",
            turboMode = true,
            onProgress = { state -> resumeProgressSeen.add(state.transferredBytes) }
        )

        assertEquals(TransferStatus.DONE, resumeResult.status)
        assertEquals(partialCut.toLong(), resumeResult.resumedFromBytes)
        assertEquals(srcFile.length(), resumeResult.bytesTransferred)
        assertTrue(resumeProgressSeen.isNotEmpty())
        assertTrue(completedLatch.await(5, TimeUnit.SECONDS))
        val savedPath = completedEntries.first().localFilePath!!
        if (!savedPath.startsWith("content://")) {
            assertArrayEquals(allBytes, File(savedPath).readBytes())
        }
    }
}


