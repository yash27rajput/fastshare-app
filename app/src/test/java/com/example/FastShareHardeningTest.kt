package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.net.nsd.NsdServiceInfo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.FastShareDatabase
import com.example.data.local.FileManagerHelper
import com.example.data.local.SavedPeerEntity
import com.example.data.local.TransferHistoryEntity
import com.example.data.local.TransferSessionEntity
import com.example.data.repository.SettingsRepository
import com.example.model.AppLanguage
import com.example.model.SelectedFileItem
import com.example.model.TransferDirection
import com.example.model.TransferStatus
import com.example.network.LocalShareClient
import com.example.network.NetworkUtils
import com.example.network.NsdDiscoveryManager
import com.example.network.PartialTransferMetadata
import com.example.network.PinAuthResult
import com.example.network.RequestBucket
import com.example.network.TransferSpeedTracker
import com.example.network.WebAuthManager
import com.example.optimization.DeviceCapabilityDetector
import com.example.optimization.SmartPerformanceEngine
import com.example.reliability.DiagnosticCategory
import com.example.reliability.DiagnosticSeverity
import com.example.reliability.FastShareDiagnostics
import java.net.InetAddress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FastShareHardeningTest {

    private lateinit var context: Context
    private lateinit var db: FastShareDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, FastShareDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `migration 3 to 4 preserves saved peers and trust status with peerId primary key`() {
        val dbFile = File(context.cacheDir, "migration_3_4_${System.nanoTime()}.db")
        try {
            val v3Db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
            v3Db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `transfer_history` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `fileName` TEXT NOT NULL,
                    `sizeBytes` INTEGER NOT NULL,
                    `speedBytesPerSec` INTEGER NOT NULL,
                    `direction` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `peerName` TEXT NOT NULL,
                    `peerIp` TEXT NOT NULL,
                    `protocol` TEXT NOT NULL,
                    `localFilePath` TEXT,
                    `mimeType` TEXT NOT NULL,
                    `timestamp` INTEGER NOT NULL,
                    `transferKey` TEXT NOT NULL
                )
                """.trimIndent()
            )
            v3Db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_transfer_history_transferKey` ON `transfer_history` (`transferKey`)"
            )
            v3Db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `transfer_sessions` (
                    `transferId` TEXT NOT NULL PRIMARY KEY,
                    `fileName` TEXT NOT NULL,
                    `sizeBytes` INTEGER NOT NULL,
                    `bytesTransferred` INTEGER NOT NULL,
                    `prefixBytes` INTEGER NOT NULL,
                    `prefixSha256` TEXT NOT NULL,
                    `partialFilePath` TEXT NOT NULL,
                    `peerIp` TEXT NOT NULL,
                    `peerName` TEXT NOT NULL,
                    `direction` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `updatedAt` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            v3Db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `saved_peers` (
                    `ipAddress` TEXT NOT NULL PRIMARY KEY,
                    `deviceName` TEXT NOT NULL,
                    `deviceModel` TEXT NOT NULL,
                    `tcpPort` INTEGER NOT NULL,
                    `httpPort` INTEGER NOT NULL,
                    `protocolLabel` TEXT NOT NULL,
                    `isTrusted` INTEGER NOT NULL,
                    `lastSeenAt` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            v3Db.execSQL(
                """
                INSERT INTO saved_peers (ipAddress, deviceName, deviceModel, tcpPort, httpPort, protocolLabel, isTrusted, lastSeenAt)
                VALUES ('192.168.1.77', 'TrustedPhone', 'Pixel 8', 9090, 8080, 'Wi-Fi', 1, 1700000500)
                """.trimIndent()
            )
            v3Db.version = 3
            v3Db.close()

            val migrated = Room.databaseBuilder(context, FastShareDatabase::class.java, dbFile.absolutePath)
                .addMigrations(FastShareDatabase.MIGRATION_3_4)
                .allowMainThreadQueries()
                .build()
            try {
                runBlocking {
                    val peers = migrated.savedPeerDao().observeAll().first()
                    assertEquals(1, peers.size)
                    val peer = peers.first()
                    assertEquals("192.168.1.77", peer.peerId)
                    assertEquals("192.168.1.77", peer.ipAddress)
                    assertEquals("TrustedPhone", peer.deviceName)
                    assertTrue(peer.isTrusted)
                }
            } finally {
                migrated.close()
            }
        } finally {
            dbFile.delete()
        }
    }

    @Test
    fun `savedPeerDao upsert preserves trust and scoped trust update isolates same-name peers`() = runBlocking {
        val dao = db.savedPeerDao()
        val peerA = SavedPeerEntity(
            ipAddress = "192.168.1.10",
            deviceName = "Android",
            deviceModel = "Model A",
            tcpPort = 9090,
            httpPort = 8080,
            isTrusted = true,
            lastSeenAt = 100L,
            peerId = "peer-a"
        )
        val peerB = SavedPeerEntity(
            ipAddress = "192.168.1.20",
            deviceName = "Android",
            deviceModel = "Model B",
            tcpPort = 9090,
            httpPort = 8080,
            isTrusted = false,
            lastSeenAt = 100L,
            peerId = "peer-b"
        )
        dao.upsert(peerA)
        dao.upsert(peerB)

        // Refreshing metadata with isTrusted = false must NOT clear existing trust on peerA
        dao.upsert(peerA.copy(deviceModel = "Model A v2", isTrusted = false, lastSeenAt = 200L))
        val updatedA = dao.findById("peer-a")
        assertNotNull(updatedA)
        assertTrue(updatedA!!.isTrusted)
        assertEquals("Model A v2", updatedA.deviceModel)

        // Updating trust by name+IP must NOT affect peerB sharing the same deviceName
        dao.updateTrustedByNameAndIp("Android", "192.168.1.10", false)
        assertFalse(dao.findById("peer-a")!!.isTrusted)
        dao.updateTrustedByNameAndIp("Android", "192.168.1.20", true)
        assertTrue(dao.findById("peer-b")!!.isTrusted)
        assertFalse(dao.findById("peer-a")!!.isTrusted)
    }

    @Test
    fun `transferHistoryDao ignores empty transferKey updates`() = runBlocking {
        val dao = db.transferHistoryDao()
        val id1 = dao.insert(
            TransferHistoryEntity(
                fileName = "legacy1.bin",
                sizeBytes = 10L,
                speedBytesPerSec = 0L,
                direction = TransferDirection.RECEIVED.name,
                status = "DONE",
                peerName = "P1",
                peerIp = "192.168.1.2",
                protocol = "TCP",
                localFilePath = "/orig/1.bin",
                mimeType = "application/octet-stream",
                transferKey = ""
            )
        )
        val affected = dao.updateLocalFilePathByTransferKey("", "/hijack/bad.bin")
        assertEquals(0, affected)
        val rows = dao.observeAll().first()
        assertEquals("/orig/1.bin", rows.first { it.id == id1 }.localFilePath)
    }

    @Test
    fun `transferSessionDao updateProgress keeps metadata and deleteStale preserves IN_PROGRESS`() = runBlocking {
        val dao = db.transferSessionDao()
        val now = System.currentTimeMillis()
        val inProgressOld = TransferSessionEntity(
            transferId = "tx_in_progress",
            fileName = "huge.iso",
            sizeBytes = 5_000_000L,
            bytesTransferred = 1_000_000L,
            prefixBytes = 262_144L,
            prefixSha256 = "c".repeat(64),
            partialFilePath = "/tmp/huge.part",
            peerIp = "192.168.1.5",
            peerName = "Sender",
            direction = TransferDirection.RECEIVED.name,
            status = "IN_PROGRESS",
            updatedAt = now - 72 * 60 * 60_000L
        )
        val staleInterrupted = inProgressOld.copy(
            transferId = "tx_interrupted_old",
            status = "INTERRUPTED"
        )
        dao.upsert(inProgressOld)
        dao.upsert(staleInterrupted)

        dao.updateProgress("tx_in_progress", 2_500_000L, now)
        val reloaded = dao.getById("tx_in_progress")!!
        assertEquals(2_500_000L, reloaded.bytesTransferred)
        assertEquals("huge.iso", reloaded.fileName)
        assertEquals("IN_PROGRESS", reloaded.status)

        dao.deleteStaleSessions(now - 24 * 60 * 60_000L)
        assertNotNull(dao.getById("tx_in_progress"))
        assertNull(dao.getById("tx_interrupted_old"))
    }

    @Test
    fun `settingsRepository atomic toggleLanguage and name normalization`() = runBlocking {
        val repo = SettingsRepository(context)
        val before = repo.settingsFlow.first().language
        repo.toggleLanguage()
        val after = repo.settingsFlow.first().language
        assertEquals(if (before == AppLanguage.GUJARATI) AppLanguage.ENGLISH else AppLanguage.GUJARATI, after)
        repo.toggleLanguage()
        assertEquals(before, repo.settingsFlow.first().language)

        val cleaned = SettingsRepository.normalizeDeviceName("  My\u0000\nDevice" + "X".repeat(80) + "  ")
        assertFalse(cleaned.contains("\u0000"))
        assertFalse(cleaned.contains("\n"))
        assertEquals(SettingsRepository.MAX_DEVICE_NAME_LENGTH, cleaned.length)

        val peerCleaned = SettingsRepository.normalizePeerName("  Peer\t\u0007Name  ")
        assertEquals("PeerName", peerCleaned)
    }

    @Test
    fun `fileManagerHelper rename handles dots in base name and duplicate filter scopes direction and peerIp`() {
        val receivedDir = FileManagerHelper.receivedRootDir(context).apply { mkdirs() }
        val dottedFile = File(receivedDir, "movie.2026.mp4").apply { writeBytes(ByteArray(128)) }
        try {
            val entry = TransferHistoryEntity(
                id = 10L,
                fileName = "movie.2026.mp4",
                sizeBytes = 128L,
                speedBytesPerSec = 0L,
                direction = "RECEIVED",
                status = "DONE",
                peerName = "P",
                peerIp = "192.168.1.50",
                protocol = "TCP",
                localFilePath = dottedFile.absolutePath,
                mimeType = "video/mp4"
            )
            val renamed = FileManagerHelper.renameEntryFile(context, entry, "newname")
            assertTrue(renamed.success)
            assertEquals("newname.mp4", renamed.newName)
            assertTrue(File(receivedDir, "newname.mp4").exists())

            val selected = listOf(
                SelectedFileItem(Uri.fromFile(File(receivedDir, "newname.mp4")), "movie.2026.mp4", 128L, "video/mp4")
            )
            assertTrue(
                FileManagerHelper.findDuplicateSelectedFiles(
                    selected, listOf(entry), direction = "SENT", peerIp = "192.168.1.50"
                ).isEmpty()
            )
            assertTrue(
                FileManagerHelper.findDuplicateSelectedFiles(
                    selected, listOf(entry), direction = "RECEIVED", peerIp = "192.168.1.99"
                ).isEmpty()
            )
            assertEquals(
                listOf("movie.2026.mp4"),
                FileManagerHelper.findDuplicateSelectedFiles(
                    selected, listOf(entry), direction = "RECEIVED", peerIp = "192.168.1.50"
                )
            )
        } finally {
            receivedDir.deleteRecursively()
        }
    }

    @Test
    fun `webAuthManager separates request buckets, respects slideExpiry, and allows bounded range reuse`() {
        var nowMs = 1_000_000L
        val auth = WebAuthManager(
            maxRequestsPerWindow = 2,
            sessionTtlMs = 10_000L,
            maxSessionLifetimeMs = 60_000L,
            clock = { nowMs }
        )

        // Exhaust WEB_HTTP bucket
        assertTrue(auth.allowRequest("10.0.0.9", RequestBucket.WEB_HTTP))
        assertTrue(auth.allowRequest("10.0.0.9", RequestBucket.WEB_HTTP))
        assertFalse(auth.allowRequest("10.0.0.9", RequestBucket.WEB_HTTP))

        // Separate INFO_PROBE and TCP_TRANSFER buckets remain available
        assertTrue(auth.allowRequest("10.0.0.9", RequestBucket.INFO_PROBE))
        assertTrue(auth.allowRequest("10.0.0.9", RequestBucket.TCP_TRANSFER))

        val authResult = auth.authenticateWebPin("10.0.0.9", "4321", "4321") as PinAuthResult.Success
        val token = authResult.token

        // Background polling with slideExpiry = false must NOT extend session TTL
        nowMs += 8_000L
        assertTrue(auth.validateSession(token, "10.0.0.9", slideExpiry = false))
        nowMs += 3_000L
        assertFalse(auth.validateSession(token, "10.0.0.9", slideExpiry = false))

        // Re-auth and verify Range ticket supports more than 8 non-consuming uses
        val authResult2 = auth.authenticateWebPin("10.0.0.9", "4321", "4321") as PinAuthResult.Success
        val ticket = auth.issueDownloadTicket(authResult2.token, "file-1", "10.0.0.9")
        assertNotNull(ticket)
        repeat(12) {
            assertTrue(auth.validateDownloadTicket(ticket, "file-1", "10.0.0.9", consume = false))
        }
    }

    @Test
    fun `partialTransferMetadata validates peer binding and cleans paired artifacts`() {
        val partialDir = File(context.cacheDir, "partial_hardening_${System.nanoTime()}").apply { mkdirs() }
        try {
            val safeId = "tx_bound_1"
            val payload = ByteArray(1024) { (it % 127).toByte() }
            val partFile = PartialTransferMetadata.partFileFor(partialDir, safeId).apply { writeBytes(payload) }
            val metaFile = PartialTransferMetadata.metaFileFor(partialDir, safeId)
            val (prefixBytes, prefixSha) = PartialTransferMetadata.computePrefixSha256(partFile, payload.size.toLong())
            val oldTime = System.currentTimeMillis() - 48L * 60L * 60_000L

            PartialTransferMetadata.writeMetadata(
                metaFile = metaFile,
                transferId = safeId,
                fileName = "clip.mp4",
                sizeBytes = 4096L,
                prefixBytes = prefixBytes,
                prefixSha256 = prefixSha,
                createdAt = oldTime,
                peerIp = "192.168.1.11",
                senderDeviceId = "dev-alpha"
            )

            // Matching peer & senderDeviceId succeeds
            assertEquals(
                1024L,
                PartialTransferMetadata.validatePartialForResume(
                    partialDir, safeId, "clip.mp4", 4096L,
                    expectedPeerIp = "192.168.1.11",
                    expectedSenderDeviceId = "dev-alpha"
                )
            )
            // Mismatched senderDeviceId rejected
            assertEquals(
                0L,
                PartialTransferMetadata.validatePartialForResume(
                    partialDir, safeId, "clip.mp4", 4096L,
                    expectedPeerIp = "192.168.1.11",
                    expectedSenderDeviceId = "dev-evil"
                )
            )
            // Matching senderDeviceId survives DHCP IP reassignment
            assertEquals(
                1024L,
                PartialTransferMetadata.validatePartialForResume(
                    partialDir, safeId, "clip.mp4", 4096L,
                    expectedPeerIp = "192.168.1.99",
                    expectedSenderDeviceId = "dev-alpha"
                )
            )
            // Legacy caller without senderDeviceId is rejected on mismatched peerIp
            assertEquals(
                0L,
                PartialTransferMetadata.validatePartialForResume(
                    partialDir, safeId, "clip.mp4", 4096L,
                    expectedPeerIp = "192.168.1.99",
                    expectedSenderDeviceId = ""
                )
            )

            // Abandoned cleanup removes paired .part, .meta, and .meta.tmp together
            val tmpFile = File(partialDir, "${metaFile.name}.tmp").apply { writeText("tmp") }
            val deleted = PartialTransferMetadata.cleanupAbandonedPartials(
                partialDir,
                retentionMs = 24L * 60L * 60_000L
            )
            assertEquals(3, deleted)
            assertFalse(partFile.exists())
            assertFalse(metaFile.exists())
            assertFalse(tmpFile.exists())
        } finally {
            partialDir.deleteRecursively()
        }
    }

    @Test
    fun `networkUtils isValidIpv4 rejects unspecified broadcast and multicast addresses`() {
        assertFalse(NetworkUtils.isValidIpv4("0.0.0.0"))
        assertFalse(NetworkUtils.isValidIpv4("255.255.255.255"))
        assertFalse(NetworkUtils.isValidIpv4("224.0.0.1"))
        assertFalse(NetworkUtils.isValidIpv4("239.255.255.250"))
        assertTrue(NetworkUtils.isValidIpv4("192.168.1.42"))
        assertTrue(NetworkUtils.isValidIpv4("10.0.0.5"))
    }

    @Test
    fun `diagnostics redacts compound secret keys unquoted numeric pin and spaced sha256`() {
        FastShareDiagnostics.clear()
        FastShareDiagnostics.record(
            DiagnosticCategory.WEB_PORTAL,
            DiagnosticSeverity.WARN,
            "HARDENING_TEST",
            """sessionToken=abc999xyz webPin=7351 {"pin": 8246} SHA256: 0123456789abcdef0123456789abcdef"""
        )
        val logged = FastShareDiagnostics.events.value.first().message
        assertFalse(logged.contains("abc999xyz"))
        assertFalse(logged.contains("7351"))
        assertFalse(logged.contains("8246"))
        assertFalse(logged.contains("0123456789abcdef0123456789abcdef"))
        assertTrue(logged.contains("[REDACTED]"))
        FastShareDiagnostics.clear()
    }

    @Test
    @Suppress("DEPRECATION")
    fun `nsdDiscoveryManager rejects link-local IPv6 and falls back to TXT IPv4`() {
        val manager = NsdDiscoveryManager(context)
        try {
            val ipv6Addr = InetAddress.getByName("fe80::b473:f3ff:fe61:1600")
            val ipv6OnlyInfo = NsdServiceInfo().apply {
                serviceName = "FastShare-realme6-9090"
                serviceType = NsdDiscoveryManager.SERVICE_TYPE
                port = 9090
                host = ipv6Addr
            }
            assertNull(manager.extractPreferredIpv4(ipv6OnlyInfo))

            val ipv6WithTxtFallback = NsdServiceInfo().apply {
                serviceName = "FastShare-realme6-9090"
                serviceType = NsdDiscoveryManager.SERVICE_TYPE
                port = 9090
                host = ipv6Addr
                setAttribute("ip", "192.168.43.1")
            }
            assertEquals("192.168.43.1", manager.extractPreferredIpv4(ipv6WithTxtFallback))

            val ipv4Info = NsdServiceInfo().apply {
                serviceName = "FastShare-realme6-9090"
                serviceType = NsdDiscoveryManager.SERVICE_TYPE
                port = 9090
                host = InetAddress.getByName("192.168.1.44")
            }
            assertEquals("192.168.1.44", manager.extractPreferredIpv4(ipv4Info))
        } finally {
            manager.release()
        }
    }

    @Test
    fun `networkUtils normalizes remote IPs and localShareClient fails fast on link-local IPv6`() = runBlocking {
        assertEquals("192.168.43.5", NetworkUtils.normalizeRemoteIp("::ffff:192.168.43.5"))
        assertEquals("fe80::b473:f3ff:fe61:1600", NetworkUtils.normalizeRemoteIp("fe80::b473:f3ff:fe61:1600%wlan0"))
        assertTrue(NetworkUtils.isLinkLocalIpv6("fe80::b473:f3ff:fe61:1600"))
        assertFalse(NetworkUtils.isLinkLocalIpv6("192.168.43.5"))

        val engine = SmartPerformanceEngine(DeviceCapabilityDetector(context))
        val client = LocalShareClient(context = context, performanceEngine = engine, retryBaseDelayMs = 1L)
        val tmpFile = File(context.cacheDir, "ipv6_guard_${System.nanoTime()}.bin").apply { writeBytes(ByteArray(32)) }
        try {
            val result = client.sendFile(
                file = SelectedFileItem(Uri.fromFile(tmpFile), tmpFile.name, tmpFile.length(), "application/octet-stream"),
                targetIp = "fe80::b473:f3ff:fe61:1600",
                targetPort = 9090,
                targetName = "realme 6",
                pin = "",
                senderName = "Test",
                turboMode = true,
                onProgress = {}
            )
            assertEquals(TransferStatus.FAILED, result.status)
            assertTrue(result.errorReason.orEmpty().contains("IPv6 link-local"))
        } finally {
            tmpFile.delete()
        }
    }

    @Test
    fun `transferSpeedTracker suppresses warmup bursts, tracks real drops, and computes exact final average`() {
        var nowMs = 1_000L
        val mb = 1024L * 1024L
        val tracker = TransferSpeedTracker(
            startBytes = 100L * mb, // simulate resumed transfer
            warmupMs = 800L,
            windowMs = 4_000L,
            minSampleIntervalMs = 200L,
            clockMs = { nowMs }
        )

        // Fake initial kernel-buffer burst of 32 MB in 200 ms must stay suppressed during warm-up
        nowMs = 1_200L
        assertEquals(0L, tracker.update(132L * mb))
        nowMs = 1_500L
        assertEquals(0L, tracker.update(135L * mb))

        // Steady 10 MB/s for 6 seconds after initial fill
        var bytes = 135L * mb
        for (i in 1..12) {
            nowMs += 500L
            bytes += 5L * mb
            tracker.update(bytes)
        }
        val steadySpeed = tracker.update(bytes)
        assertTrue("Expected ~10 MB/s steady speed, got $steadySpeed", steadySpeed in (8L * mb)..(13L * mb))

        // Real slowdown to 2 MB/s for 5 seconds must drop speed promptly (no stale high speed!)
        for (i in 1..10) {
            nowMs += 500L
            bytes += 1L * mb
            tracker.update(bytes)
        }
        val slowedSpeed = tracker.update(bytes)
        assertTrue("Expected slowed speed near 2 MB/s, got $slowedSpeed", slowedSpeed < 4L * mb)

        // Final average equals exact session bytes / exact monotonic duration
        val expectedFinal = (((bytes - 100L * mb) * 1000.0) / (nowMs - 1_000L).toDouble()).toLong()
        assertEquals(expectedFinal, tracker.finalAverageSpeed(bytes))
    }
}
