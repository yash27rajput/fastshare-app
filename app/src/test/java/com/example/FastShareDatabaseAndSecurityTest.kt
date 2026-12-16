package com.example

import android.Manifest
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.FastShareDatabase
import com.example.data.local.TransferHistoryEntity
import com.example.data.local.TransferSessionEntity
import com.example.data.repository.TransferHistoryRepository
import com.example.model.TransferDirection
import com.example.model.TransferStatus
import com.example.network.AndroidPermissionHelper
import com.example.network.NetworkUtils
import com.example.service.TransferForegroundService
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FastShareDatabaseAndSecurityTest {

    private lateinit var context: Context
    private lateinit var db: FastShareDatabase
    private lateinit var repository: TransferHistoryRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, FastShareDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = TransferHistoryRepository(
            dao = db.transferHistoryDao(),
            sessionDao = db.transferSessionDao()
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `database records history, prevents duplicate entries by transferKey, deletes and clears safely`() = runBlocking {
        val entry1 = TransferHistoryEntity(
            fileName = "invoice.pdf",
            sizeBytes = 2048L,
            speedBytesPerSec = 512_000L,
            direction = TransferDirection.SENT.name,
            status = TransferStatus.DONE.name,
            peerName = "Phone A",
            peerIp = "192.168.1.20",
            protocol = "TCP Turbo",
            localFilePath = null,
            mimeType = "application/pdf",
            transferKey = "send:abc123:2048"
        )
        val firstId = repository.recordTransfer(entry1)
        assertTrue(firstId > 0L)

        // Recording the exact same transferKey again must update/deduplicate instead of inserting a duplicate
        val secondId = repository.recordTransfer(entry1.copy(speedBytesPerSec = 600_000L))
        assertEquals(firstId, secondId)

        val allAfterDedup = repository.historyFlow.first()
        assertEquals(1, allAfterDedup.size)
        assertEquals(600_000L, allAfterDedup.first().speedBytesPerSec)

        // Rapid identical entry without transferKey is also deduplicated within window
        val noKey = entry1.copy(fileName = "photo.jpg", transferKey = "")
        repository.recordTransfer(noKey)
        repository.recordTransfer(noKey)
        assertEquals(2, repository.historyFlow.first().size)

        // Delete single entry & clear all
        repository.deleteEntry(firstId)
        assertEquals(1, repository.historyFlow.first().size)
        repository.clearHistory()
        assertTrue(repository.historyFlow.first().isEmpty())
    }

    @Test
    fun `transfer session persistence stores, retrieves, and cleans stale resume records`() = runBlocking {
        val now = System.currentTimeMillis()
        val activeSession = TransferSessionEntity(
            transferId = "tx_active",
            fileName = "movie.mp4",
            sizeBytes = 1_000_000L,
            bytesTransferred = 400_000L,
            prefixBytes = 262_144L,
            prefixSha256 = "a".repeat(64),
            partialFilePath = "/tmp/tx_active.part",
            peerIp = "192.168.1.50",
            peerName = "Tablet",
            direction = TransferDirection.RECEIVED.name,
            status = "INTERRUPTED",
            updatedAt = now
        )
        val oldSession = activeSession.copy(
            transferId = "tx_stale",
            updatedAt = now - 48 * 60 * 60_000L
        )

        repository.saveTransferSession(activeSession)
        repository.saveTransferSession(oldSession)

        assertNotNull(repository.getTransferSession("tx_active"))
        assertEquals(2, db.transferSessionDao().getResumableSessions().size)

        repository.cleanupStaleSessions(now - 24 * 60 * 60_000L)
        assertNotNull(repository.getTransferSession("tx_active"))
        assertNull(repository.getTransferSession("tx_stale"))

        repository.removeTransferSession("tx_active")
        assertNull(repository.getTransferSession("tx_active"))
    }

    @Test
    fun `database migration 1 to 2 preserves existing v1 transfer history and adds transfer_sessions`() {
        val dbFile = File(context.cacheDir, "migration_test_${System.nanoTime()}.db")
        try {
            // Create authentic v1 schema database with a pre-existing history row
            val v1Db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
            v1Db.execSQL(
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
                    `timestamp` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            v1Db.execSQL(
                """
                INSERT INTO transfer_history
                (fileName, sizeBytes, speedBytesPerSec, direction, status, peerName, peerIp, protocol, localFilePath, mimeType, timestamp)
                VALUES ('legacy_backup.zip', 4096, 1024, 'RECEIVED', 'DONE', 'OldPhone', '192.168.1.9', 'TCP', '/tmp/a', 'application/zip', 1700000000)
                """.trimIndent()
            )
            v1Db.version = 1
            v1Db.close()

            // Open with Room v2 + MIGRATION_1_2 and verify legacy row is preserved
            val migrated = Room.databaseBuilder(context, FastShareDatabase::class.java, dbFile.absolutePath)
                .addMigrations(FastShareDatabase.MIGRATION_1_2)
                .allowMainThreadQueries()
                .build()
            try {
                runBlocking {
                    val rows = migrated.transferHistoryDao().observeAll().first()
                    assertEquals(1, rows.size)
                    assertEquals("legacy_backup.zip", rows.first().fileName)
                    assertEquals("", rows.first().transferKey)

                    // Verify new transfer_sessions table is operational
                    migrated.transferSessionDao().upsert(
                        TransferSessionEntity(
                            transferId = "mig_tx",
                            fileName = "f.bin",
                            sizeBytes = 100L,
                            bytesTransferred = 50L,
                            prefixBytes = 50L,
                            prefixSha256 = "b".repeat(64),
                            partialFilePath = "/tmp/f.part",
                            peerIp = "192.168.1.10",
                            peerName = "Peer",
                            direction = TransferDirection.RECEIVED.name,
                            status = "INTERRUPTED"
                        )
                    )
                    assertNotNull(migrated.transferSessionDao().getById("mig_tx"))
                }
            } finally {
                migrated.close()
            }
        } finally {
            dbFile.delete()
        }
    }

    @Test
    fun `android permission helper adapts accurately from API 24 to API 36`() {
        // Android 7.0 (API 24) through Android 12L (API 32): no runtime notification permission
        assertFalse(AndroidPermissionHelper.requiresNotificationRuntimePermission(Build.VERSION_CODES.N))
        assertFalse(AndroidPermissionHelper.requiresNotificationRuntimePermission(Build.VERSION_CODES.Q))
        assertFalse(AndroidPermissionHelper.requiresNotificationRuntimePermission(Build.VERSION_CODES.S_V2))
        assertTrue(AndroidPermissionHelper.runtimePermissionsForStartup(Build.VERSION_CODES.N).isEmpty())

        // Android 13 (API 33) through Android 16 (API 36): requires POST_NOTIFICATIONS runtime request
        assertTrue(AndroidPermissionHelper.requiresNotificationRuntimePermission(Build.VERSION_CODES.TIRAMISU))
        assertTrue(AndroidPermissionHelper.requiresNotificationRuntimePermission(Build.VERSION_CODES.UPSIDE_DOWN_CAKE))
        assertTrue(AndroidPermissionHelper.requiresNotificationRuntimePermission(36))
        assertEquals(
            listOf(Manifest.permission.POST_NOTIFICATIONS),
            AndroidPermissionHelper.runtimePermissionsForStartup(Build.VERSION_CODES.TIRAMISU)
        )

        // Foreground service dataSync permission required on Android 14+ (API 34+)
        assertFalse(AndroidPermissionHelper.requiresForegroundServiceDataSyncPermission(Build.VERSION_CODES.TIRAMISU))
        assertTrue(AndroidPermissionHelper.requiresForegroundServiceDataSyncPermission(Build.VERSION_CODES.UPSIDE_DOWN_CAKE))

        // Legacy broad storage permission is never requested (zero-permission SAF / Photo Picker)
        assertFalse(AndroidPermissionHelper.requiresLegacyStoragePermission(Build.VERSION_CODES.N))
        assertFalse(AndroidPermissionHelper.requiresLegacyStoragePermission(Build.VERSION_CODES.TIRAMISU))
    }

    @Test
    fun `foreground transfer service handles progress update, cancel callback, and clean stop`() {
        var cancelInvoked = false
        TransferForegroundService.setCancelCallback { cancelInvoked = true }
        try {
            val controller = Robolectric.buildService(TransferForegroundService::class.java).create()
            val service = controller.get()

            val updateIntent = Intent(context, TransferForegroundService::class.java).apply {
                action = TransferForegroundService.ACTION_UPDATE_PROGRESS
                putExtra(TransferForegroundService.EXTRA_FILE_NAME, "video.mp4")
                putExtra(TransferForegroundService.EXTRA_PEER_NAME, "Pixel 9")
                putExtra(TransferForegroundService.EXTRA_DIRECTION, TransferDirection.SENT.name)
                putExtra(TransferForegroundService.EXTRA_TRANSFERRED_BYTES, 50L * 1024L * 1024L)
                putExtra(TransferForegroundService.EXTRA_TOTAL_BYTES, 100L * 1024L * 1024L)
                putExtra(TransferForegroundService.EXTRA_SPEED_BPS, 25L * 1024L * 1024L)
            }
            service.onStartCommand(updateIntent, 0, 1)

            val cancelIntent = Intent(context, TransferForegroundService::class.java).apply {
                action = TransferForegroundService.ACTION_CANCEL_REQUESTED
            }
            service.onStartCommand(cancelIntent, 0, 2)
            assertTrue("Cancel notification action must trigger registered cancel callback", cancelInvoked)

            controller.destroy()
        } finally {
            TransferForegroundService.setCancelCallback(null)
        }
    }

    @Test
    fun `storage availability check handles valid and impossible sizes gracefully`() {
        val dir = context.cacheDir
        assertTrue(NetworkUtils.hasSufficientStorage(dir, 1024L))
        assertFalse(NetworkUtils.hasSufficientStorage(dir, Long.MAX_VALUE / 2L))
    }

    @Test
    fun `fileprovider only grants uris inside ReceivedFiles and rejects broad paths`() {
        val receivedDir = File(context.filesDir, "ReceivedFiles").apply { mkdirs() }
        val completedFile = File(receivedDir, "photo_ok.jpg").apply { writeText("ok") }
        val outsideFilesDir = File(context.filesDir, "outside_secret.txt").apply { writeText("secret") }
        val cacheSecret = File(context.cacheDir, "cache_secret.txt").apply { writeText("secret") }

        try {
            val authority = "${context.packageName}.fileprovider"
            val allowedUri = androidx.core.content.FileProvider.getUriForFile(context, authority, completedFile)
            assertNotNull(allowedUri)
            assertTrue(allowedUri.toString().contains("received_files"))

            var outsideBlocked = false
            try {
                androidx.core.content.FileProvider.getUriForFile(context, authority, outsideFilesDir)
            } catch (_: IllegalArgumentException) {
                outsideBlocked = true
            }
            assertTrue("Files outside ReceivedFiles must be rejected by FileProvider", outsideBlocked)

            var cacheBlocked = false
            try {
                androidx.core.content.FileProvider.getUriForFile(context, authority, cacheSecret)
            } catch (_: IllegalArgumentException) {
                cacheBlocked = true
            }
            assertTrue("Cache files must be rejected by FileProvider", cacheBlocked)
        } finally {
            completedFile.delete()
            outsideFilesDir.delete()
            cacheSecret.delete()
        }
    }

    @Test
    fun `backup and data extraction rules exclude databases, partials, and received files`() {
        fun parseXmlTags(resId: Int): List<Pair<String, Map<String, String>>> {
            val parser = context.resources.getXml(resId)
            val tags = mutableListOf<Pair<String, Map<String, String>>>()
            var event = parser.eventType
            while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (event == org.xmlpull.v1.XmlPullParser.START_TAG) {
                    val attrs = (0 until parser.attributeCount).associate { idx ->
                        parser.getAttributeName(idx) to parser.getAttributeValue(idx)
                    }
                    tags.add(parser.name to attrs)
                }
                event = parser.next()
            }
            return tags
        }

        val backupTags = parseXmlTags(R.xml.backup_rules)
        val backupIncludes = backupTags.filter { it.first == "include" }
        assertEquals(1, backupIncludes.size)
        assertEquals("file", backupIncludes.first().second["domain"])
        assertEquals("datastore/fast_share_settings.preferences_pb", backupIncludes.first().second["path"])
        assertTrue(backupIncludes.none { it.second["domain"] == "database" || it.second["path"] == "." })

        val extractionTags = parseXmlTags(R.xml.data_extraction_rules)
        assertTrue(
            extractionTags.any {
                it.first == "cloud-backup" && it.second["disableIfNoEncryptionCapabilities"] == "true"
            }
        )
        assertTrue(extractionTags.any { it.first == "device-transfer" })
        val extractionIncludes = extractionTags.filter { it.first == "include" }
        assertEquals(2, extractionIncludes.size)
        assertTrue(
            extractionIncludes.all {
                it.second["domain"] == "file" && it.second["path"] == "datastore/fast_share_settings.preferences_pb"
            }
        )
    }

    @Test
    fun `nsd discovery manager lifecycle start stop restart and release are idempotent and safe`() {
        val manager = com.example.network.NsdDiscoveryManager(context)
        manager.registerService("TestPhone", 9090, 8080, true)
        manager.startDiscovery()
        manager.restartDiscovery()
        manager.stopDiscovery()
        manager.unregisterService()
        manager.release()
        assertFalse(manager.isScanning.value)
        assertTrue(manager.discoveredDevices.value.isEmpty())
    }
}

