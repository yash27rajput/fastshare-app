package com.example

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import java.io.File
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.FileCategory
import com.example.data.local.FileSortOrder
import com.example.data.local.StorageStatus
import com.example.data.local.TransferHistoryEntity
import com.example.data.repository.SettingsRepository
import com.example.model.ActiveTransferState
import com.example.model.AppLanguage
import com.example.model.CompletedTransferFile
import com.example.model.HistoryFilter
import com.example.model.IncomingTransferRequest
import com.example.model.NearbyDevice
import com.example.model.PausedTransferState
import com.example.model.ReceivedTextMessage
import com.example.model.SelectedFileItem
import com.example.model.ShareTab
import com.example.model.ThemeMode
import com.example.model.TransferCompleteSummary
import com.example.model.TransferDirection
import com.example.model.TransferStatus
import com.example.model.UserSettings
import com.example.model.stringsFor
import com.example.network.NetworkConnectivityStatus
import com.example.network.NetworkUtils
import com.example.service.TransferForegroundService
import com.example.ui.components.ActiveTransferBanner
import com.example.ui.components.ConnectivityPromptDialog
import com.example.ui.components.DeleteFileConfirmDialog
import com.example.ui.components.FastShareNavigationRail
import com.example.ui.components.FastShareTopBar
import com.example.ui.components.FileDetailsDialog
import com.example.ui.components.FloatingCurvedNavDock
import com.example.ui.components.ManualConnectDialog
import com.example.ui.components.ReceivedTextDialog
import com.example.ui.components.RenameFileDialog
import com.example.ui.components.SettingsModalDialog
import com.example.ui.components.TextShareDialog
import com.example.ui.components.TransferCompleteDialog
import com.example.ui.screens.HistoryTabContent
import com.example.ui.screens.ReceiveTabContent
import com.example.ui.screens.SendTabContent
import com.example.ui.theme.FastShareTheme
import com.example.viewmodel.FastShareViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FastShareUiAndCompatibilityTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `receive tab renders cleanly on compact layout with pin hidden by default and no QR actions`() {
        var pinRefreshed = false
        var toggled = false
        val guStrings = stringsFor(AppLanguage.GUJARATI)

        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = true) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                ) {
                    ReceiveTabContent(
                        settings = UserSettings(deviceName = "Pixel Test", language = AppLanguage.GUJARATI),
                        strings = guStrings,
                        localIp = "192.168.1.42",
                        connectivityStatus = NetworkConnectivityStatus(
                            isWifiEnabled = true,
                            isWifiConnected = true,
                            localIp = "192.168.1.42"
                        ),
                        sessionPin = "4829",
                        tcpPort = 9090,
                        httpPort = 8080,
                        isReceivingActive = true,
                        sharedFilesCount = 0,
                        pendingRequest = null,
                        activeTransfer = null,
                        isExpanded = false,
                        onToggleReceiving = { toggled = true },
                        onRegeneratePin = { pinRefreshed = true },
                        onCopyWebUrl = {},
                        onRespondIncoming = { _, _ -> },
                        onCancelTransfer = {},
                        onEnableWifi = {},
                        onEnableHotspot = {}
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("ready_to_receive_card").assertIsDisplayed()
        // PIN must be completely hidden from the clean Receive UI by default
        assertTrue(
            composeTestRule.onAllNodesWithText("4829", substring = true)
                .fetchSemanticsNodes()
                .isEmpty()
        )
        composeTestRule.onNodeWithTag("receive_status_toggle_pill").performClick()

        // Expand collapsible Browser / PC card — PIN stays hidden until explicitly revealed
        composeTestRule.onNodeWithTag("expand_receive_browser_share_card").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("web_share_copy_pill").performScrollTo().assertIsDisplayed()
        assertTrue(
            composeTestRule.onAllNodesWithText("4829", substring = true)
                .fetchSemanticsNodes()
                .isEmpty()
        )

        // Tapping Web code toggle reveals PIN and allows rotation
        composeTestRule.onNodeWithTag("toggle_web_pin_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("4829").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("refresh_pin_button").performScrollTo().performClick()

        // Confirm QR code option is completely absent
        assertTrue(
            composeTestRule.onAllNodesWithText("QR", substring = true, ignoreCase = true)
                .fetchSemanticsNodes()
                .isEmpty()
        )
        composeTestRule.waitForIdle()

        assertTrue(pinRefreshed)
        assertTrue(toggled)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w960dp-h1000dp")
    fun `send tab displays 2-step workflow, file pickers, manual IP button, and nearby devices without QR on tablet`() {
        var manualConnectOpened = false
        var selectedPeer: NearbyDevice? = null
        val enStrings = stringsFor(AppLanguage.ENGLISH)
        val device = NearbyDevice(
            id = "peer_1",
            name = "Samsung Galaxy",
            ipAddress = "192.168.1.55",
            tcpPort = 9090
        )

        composeTestRule.setContent {
            FastShareTheme(darkTheme = true, isGujarati = false) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                ) {
                    SendTabContent(
                        settings = UserSettings(deviceName = "My Phone", language = AppLanguage.ENGLISH),
                        strings = enStrings,
                        localIp = "192.168.1.10",
                        connectivityStatus = NetworkConnectivityStatus(
                            isWifiEnabled = true,
                            isWifiConnected = true,
                            localIp = "192.168.1.10"
                        ),
                        httpPort = 8080,
                        sessionPin = "1234",
                        isServerActive = true,
                        selectedFiles = emptyList(),
                        nearbyDevices = listOf(device),
                        isScanning = false,
                        activeTransfer = null,
                        isExpanded = true,
                        onPickFiles = {},
                        onPickPhotos = {},
                        onRemoveFile = {},
                        onClearFiles = {},
                        onRescanDevices = {},
                        onOpenManualConnect = { manualConnectOpened = true },
                        onSendToDevice = { selectedPeer = it },
                        onCopyWebUrl = {},
                        onToggleServer = {},
                        onCancelTransfer = {}
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("select_files_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("select_photos_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("connect_via_ip_button").assertIsDisplayed()
        composeTestRule.onNodeWithText("Samsung Galaxy").assertIsDisplayed()

        // Confirm QR code option is completely absent
        assertTrue(
            composeTestRule.onAllNodesWithText("QR", substring = true, ignoreCase = true)
                .fetchSemanticsNodes()
                .isEmpty()
        )

        composeTestRule.onNodeWithTag("connect_via_ip_button").performClick()
        composeTestRule.onNodeWithTag("send_to_192.168.1.55").performClick()
        composeTestRule.waitForIdle()

        assertTrue(manualConnectOpened)
        assertEquals("Samsung Galaxy", selectedPeer?.name)
    }

    @Test
    fun `active transfer banner shows percentage, speed per second, speed per minute, and ETA`() {
        var cancelled = false
        val guStrings = stringsFor(AppLanguage.GUJARATI)
        val transfer = ActiveTransferState(
            fileName = "family_video.mp4",
            peerName = "Redmi Note",
            direction = TransferDirection.SENT,
            transferredBytes = 50L * 1024L * 1024L,
            totalBytes = 100L * 1024L * 1024L,
            speedBytesPerSec = 10L * 1024L * 1024L,
            isTurbo = true
        )

        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = true) {
                ActiveTransferBanner(
                    transfer = transfer,
                    strings = guStrings,
                    onCancel = { cancelled = true }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("50%").assertIsDisplayed()
        composeTestRule.onNodeWithText("10.0 MB/s").assertIsDisplayed()
        composeTestRule.onNodeWithText("600.0 MB/min").assertIsDisplayed()
        composeTestRule.onNodeWithText("5s બાકી").assertIsDisplayed()

        composeTestRule.onNodeWithTag("cancel_transfer_button").performClick()
        composeTestRule.waitForIdle()
        assertTrue(cancelled)
    }

    @Test
    fun `history tab displays completed entry with speed per second and per minute and filters cleanly`() {
        var selectedFilter = HistoryFilter.ALL
        var deletedId = -1L
        val enStrings = stringsFor(AppLanguage.ENGLISH)
        val sampleEntry = TransferHistoryEntity(
            id = 42L,
            fileName = "document.pdf",
            sizeBytes = 5L * 1024L * 1024L,
            speedBytesPerSec = 2L * 1024L * 1024L,
            direction = TransferDirection.RECEIVED.name,
            status = TransferStatus.DONE.name,
            peerName = "OnePlus",
            peerIp = "192.168.1.90",
            protocol = "TCP",
            localFilePath = "/tmp/document.pdf",
            mimeType = "application/pdf",
            transferKey = "recv:42:5242880"
        )

        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = false) {
                HistoryTabContent(
                    history = listOf(sampleEntry),
                    filter = HistoryFilter.ALL,
                    strings = enStrings,
                    isExpanded = false,
                    onFilterChange = { selectedFilter = it },
                    onOpenEntry = {},
                    onDeleteEntry = { deletedId = it },
                    onRequestClearAll = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("document.pdf").assertIsDisplayed()
        composeTestRule.onNodeWithText("5.0 MB • 2.0 MB/s • 120.0 MB/min").assertIsDisplayed()
        composeTestRule.onNodeWithTag("history_filter_sent").performClick()
        composeTestRule.onNodeWithTag("delete_history_42").performClick()
        composeTestRule.waitForIdle()

        assertEquals(HistoryFilter.SENT, selectedFilter)
        assertEquals(42L, deletedId)
    }

    @Test
    fun `settings dialog accepts name and theme edits and saves cleanly`() {
        var savedSettings: UserSettings? = null

        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = false) {
                SettingsModalDialog(
                    currentSettings = UserSettings(deviceName = "OldName", language = AppLanguage.ENGLISH),
                    onPickSaveFolder = {},
                    onResetSaveFolder = {},
                    onDismiss = {},
                    onSave = { savedSettings = it }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_device_name_input").performTextClearance()
        composeTestRule.onNodeWithTag("settings_device_name_input").performTextInput("Yash Phone")
        composeTestRule.onNodeWithTag("settings_theme_dark_chip").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("settings_save_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        assertEquals("Yash Phone", savedSettings?.deviceName)
        assertEquals(ThemeMode.DARK, savedSettings?.themeMode)
    }

    @Test
    fun `manual connect dialog submits IP and port cleanly without PIN input`() {
        var submittedIp = ""
        var submittedPort = ""
        var submittedPin = "initial"

        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = false) {
                ManualConnectDialog(
                    strings = stringsFor(AppLanguage.ENGLISH),
                    hasSelectedFiles = false,
                    onDismiss = {},
                    onConfirm = { ip, port, pin ->
                        submittedIp = ip
                        submittedPort = port
                        submittedPin = pin
                    }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("manual_ip_input").performTextInput("192.168.43.1")
        composeTestRule.onNodeWithTag("manual_connect_submit_button").performClick()
        composeTestRule.waitForIdle()

        assertEquals("192.168.43.1", submittedIp)
        assertEquals("9090", submittedPort)
        assertEquals("", submittedPin)
    }

    @Test
    fun `compact bottom nav dock, tablet navigation rail, and top bar actions work cleanly`() {
        var tab = ShareTab.RECEIVE
        var langToggled = false
        var settingsOpened = false
        val strings = stringsFor(AppLanguage.ENGLISH)

        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = false) {
                Column(modifier = Modifier.fillMaxSize()) {
                    FastShareTopBar(
                        strings = strings,
                        onToggleLanguage = { langToggled = true },
                        onOpenSettings = { settingsOpened = true }
                    )
                    FloatingCurvedNavDock(
                        selectedTab = tab,
                        strings = strings,
                        onSelectTab = { tab = it }
                    )
                    FastShareNavigationRail(
                        selectedTab = tab,
                        strings = strings,
                        onSelectTab = { tab = it }
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("language_toggle_chip").performClick()
        composeTestRule.onNodeWithTag("settings_button").performClick()
        composeTestRule.onNodeWithTag("nav_send_tab").performClick()
        composeTestRule.waitForIdle()

        assertTrue(langToggled)
        assertTrue(settingsOpened)
        assertEquals(ShareTab.SEND, tab)

        composeTestRule.onNodeWithTag("rail_history_tab").performClick()
        composeTestRule.waitForIdle()
        assertEquals(ShareTab.HISTORY, tab)
    }

    @Test
    fun `foreground service handles fast-transfer stop race and API 35 timeout safely`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val controller = Robolectric.buildService(TransferForegroundService::class.java).create()
        val service = controller.get()
        val shadowService = Shadows.shadowOf(service)

        // Simulate fast small-file transfer: startOrUpdate -> stop BEFORE onStartCommand executes
        val dummyState = ActiveTransferState(
            fileName = "tiny.txt",
            peerName = "Peer",
            direction = TransferDirection.SENT,
            transferredBytes = 100L,
            totalBytes = 100L,
            speedBytesPerSec = 1000L,
            isTurbo = true
        )
        TransferForegroundService.startOrUpdate(context, dummyState)
        TransferForegroundService.stop(context)

        val updateIntent = Intent(context, TransferForegroundService::class.java).apply {
            action = TransferForegroundService.ACTION_UPDATE_PROGRESS
            putExtra(TransferForegroundService.EXTRA_FILE_NAME, "tiny.txt")
            putExtra(TransferForegroundService.EXTRA_PEER_NAME, "Peer")
            putExtra(TransferForegroundService.EXTRA_DIRECTION, TransferDirection.SENT.name)
            putExtra(TransferForegroundService.EXTRA_TRANSFERRED_BYTES, 100L)
            putExtra(TransferForegroundService.EXTRA_TOTAL_BYTES, 100L)
            putExtra(TransferForegroundService.EXTRA_SPEED_BPS, 1000L)
        }
        service.onStartCommand(updateIntent, 0, 1)
        assertTrue("Service must self-stop when transfer already ended before onStartCommand", shadowService.isStoppedBySelf)

        // Verify Android 15+ onTimeout safeguard stops cleanly without crashing
        val controller2 = Robolectric.buildService(TransferForegroundService::class.java).create()
        val service2 = controller2.get()
        service2.onTimeout(2, 1)
        assertTrue(Shadows.shadowOf(service2).isStoppedBySelf)

        controller.destroy()
        controller2.destroy()
    }

    @Test
    fun `view model manual IP validation, PIN rotation, and tab state transitions behave reliably`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = FastShareViewModel(app)
        try {
            val initialPin = vm.sessionPin.value
            assertEquals(4, initialPin.length)

            vm.regeneratePin()
            val rotatedPin = vm.sessionPin.value
            assertEquals(4, rotatedPin.length)
            assertTrue(vm.snackbarMessage.value != null)
            vm.clearMessage()

            // Invalid IP should show error and NOT add device
            vm.addOrSendManualDevice("999.999.1.1", "9090", "1234")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(vm.snackbarMessage.value != null)
            assertTrue(vm.nearbyDevices.value.isEmpty())
            vm.clearMessage()

            // Valid manual IP should add device cleanly and stop scanning
            vm.addOrSendManualDevice("192.168.1.88", "9090", "4567")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, vm.nearbyDevices.value.size)
            assertEquals("192.168.1.88", vm.nearbyDevices.value.first().ipAddress)
            assertEquals("4567", vm.nearbyDevices.value.first().prefilledPin)
            assertFalse(vm.isScanning.value)

            // Tab switching
            vm.selectTab(ShareTab.HISTORY)
            assertEquals(ShareTab.HISTORY, vm.selectedTab.value)
            assertNotEquals(ShareTab.RECEIVE, vm.selectedTab.value)
        } finally {
            // Release server sockets cleanly
            val onClearedMethod = androidx.lifecycle.ViewModel::class.java.getDeclaredMethod("onCleared")
            onClearedMethod.isAccessible = true
            onClearedMethod.invoke(vm)
        }
    }

    @Test
    fun `exact original filenames and mime types are preserved without mangling`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "name_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            val gujaratiPhoto = File(tempDir, "દિવાળી ફોટો 2026.jpg").apply { writeBytes(ByteArray(128)) }
            val resolvedPhoto = NetworkUtils.resolveSelectedFile(context, Uri.fromFile(gujaratiPhoto))
            assertTrue(resolvedPhoto != null)
            assertEquals("દિવાળી ફોટો 2026.jpg", resolvedPhoto!!.displayName)
            assertEquals(128L, resolvedPhoto.sizeBytes)

            val apkFile = File(tempDir, "MyApp_v2.1 (Release).apk").apply { writeBytes(ByteArray(256)) }
            val resolvedApk = NetworkUtils.resolveSelectedFile(context, Uri.fromFile(apkFile))
            assertTrue(resolvedApk != null)
            assertEquals("MyApp_v2.1 (Release).apk", resolvedApk!!.displayName)
            assertEquals("application/vnd.android.package-archive", resolvedApk.mimeType)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `external android share sheet intents extract single and multiple uris and switch to send tab`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tempDir = File(app.cacheDir, "share_intent_test_${System.nanoTime()}").apply { mkdirs() }
        val f1 = File(tempDir, "Vacation_Video.mp4").apply { writeBytes(ByteArray(512)) }
        val f2 = File(tempDir, "Invoice_2026.pdf").apply { writeBytes(ByteArray(256)) }
        val u1 = Uri.fromFile(f1)
        val u2 = Uri.fromFile(f2)

        val singleIntent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, u1)
        }
        assertEquals(listOf(u1), MainActivity.extractSharedUris(singleIntent))

        val multiIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(u1, u2))
        }
        assertEquals(listOf(u1, u2), MainActivity.extractSharedUris(multiIntent))

        val clipOnlyIntent = Intent(Intent.ACTION_SEND).apply {
            type = "*/*"
            clipData = ClipData.newRawUri("shared", u2)
        }
        assertEquals(listOf(u2), MainActivity.extractSharedUris(clipOnlyIntent))

        val vm = FastShareViewModel(app)
        try {
            vm.onExternalFilesShared(listOf(u1, u2))
            assertEquals(ShareTab.SEND, vm.selectedTab.value)
        } finally {
            val onClearedMethod = androidx.lifecycle.ViewModel::class.java.getDeclaredMethod("onCleared")
            onClearedMethod.isAccessible = true
            onClearedMethod.invoke(vm)
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `active transfer banner displays sequential 1-by-1 file queue badge for multi-file transfers`() {
        val guStrings = stringsFor(AppLanguage.GUJARATI)
        val multiTransfer = ActiveTransferState(
            fileName = "vacation_3.jpg",
            peerName = "Pixel 9",
            direction = TransferDirection.SENT,
            transferredBytes = 2L * 1024L * 1024L,
            totalBytes = 4L * 1024L * 1024L,
            speedBytesPerSec = 5L * 1024L * 1024L,
            isTurbo = true,
            currentFileIndex = 3,
            totalFiles = 5
        )

        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = true) {
                ActiveTransferBanner(
                    transfer = multiTransfer,
                    strings = guStrings,
                    onCancel = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("active_transfer_queue_badge").assertIsDisplayed()
        composeTestRule.onNodeWithText("ફાઇલ 3/5").assertIsDisplayed()
        composeTestRule.onNodeWithText("vacation_3.jpg").assertIsDisplayed()
    }

    @Test
    fun `transfer complete popup dialog shows all transferred files and triggers history and done actions`() {
        var viewedHistory = false
        var dismissed = false
        val guStrings = stringsFor(AppLanguage.GUJARATI)
        val completedFiles = listOf(
            CompletedTransferFile("photo_01.jpg", 1_048_576L, TransferStatus.DONE),
            CompletedTransferFile("photo_02.jpg", 2_097_152L, TransferStatus.DONE),
            CompletedTransferFile("report_03.pdf", 524_288L, TransferStatus.DONE),
            CompletedTransferFile("song_04.mp3", 3_145_728L, TransferStatus.DONE),
            CompletedTransferFile("clip_05.mp4", 4_194_304L, TransferStatus.DONE)
        )
        val summary = TransferCompleteSummary(
            direction = TransferDirection.SENT,
            peerName = "Samsung S24",
            files = completedFiles,
            totalBytes = completedFiles.sumOf { it.sizeBytes },
            averageSpeedBytesPerSec = 8L * 1024L * 1024L
        )

        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = true) {
                TransferCompleteDialog(
                    summary = summary,
                    strings = guStrings,
                    onViewHistory = { viewedHistory = true },
                    onDismiss = { dismissed = true }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("transfer_complete_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithText("ટ્રાન્સફર પૂર્ણ થયું").assertIsDisplayed()
        composeTestRule.onNodeWithText("1. photo_01.jpg").assertIsDisplayed()
        composeTestRule.onNodeWithText("5. clip_05.mp4").performScrollTo().assertIsDisplayed()

        composeTestRule.onNodeWithTag("transfer_complete_view_history_button").performClick()
        composeTestRule.onNodeWithTag("transfer_complete_done_button").performClick()
        composeTestRule.waitForIdle()

        assertTrue(viewedHistory)
        assertTrue(dismissed)
    }

    @Test
    fun `receive tab shows connected peer status automatically when another device is on network`() {
        val guStrings = stringsFor(AppLanguage.GUJARATI)
        val peer = NearbyDevice(
            id = "lan-192.168.43.1:9090",
            name = "Galaxy S24",
            ipAddress = "192.168.43.1",
            tcpPort = 9090,
            protocolLabel = "Wi-Fi"
        )

        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = true) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                ) {
                    ReceiveTabContent(
                        settings = UserSettings(deviceName = "My Phone", language = AppLanguage.GUJARATI),
                        strings = guStrings,
                        localIp = "192.168.43.18",
                        connectivityStatus = NetworkConnectivityStatus(
                            isWifiEnabled = true,
                            isWifiConnected = true,
                            localIp = "192.168.43.18"
                        ),
                        sessionPin = "4829",
                        tcpPort = 9090,
                        httpPort = 8080,
                        isReceivingActive = true,
                        sharedFilesCount = 0,
                        pendingRequest = null,
                        activeTransfer = null,
                        connectedDevices = listOf(peer),
                        isExpanded = false,
                        onToggleReceiving = {},
                        onRegeneratePin = {},
                        onCopyWebUrl = {},
                        onRespondIncoming = { _, _ -> },
                        onCancelTransfer = {},
                        onEnableWifi = {},
                        onEnableHotspot = {}
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("કનેક્ટેડ • Galaxy S24").assertIsDisplayed()
        assertTrue(
            composeTestRule.onAllNodesWithText("4829", substring = true)
                .fetchSemanticsNodes()
                .isEmpty()
        )
    }

    @Test
    fun `completion notification posts to notification bar with gujarati summary and history intent`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = Shadows.shadowOf(nm)

        val summary = TransferCompleteSummary(
            direction = TransferDirection.RECEIVED,
            peerName = "Pixel 9",
            files = listOf(CompletedTransferFile("holiday_photo.jpg", 2_097_152L, TransferStatus.DONE)),
            totalBytes = 2_097_152L,
            averageSpeedBytesPerSec = 5_000_000L
        )
        TransferForegroundService.showCompletedNotification(app, summary, isGujarati = true)

        val posted = shadowNm.allNotifications.lastOrNull {
            it.channelId == TransferForegroundService.COMPLETE_CHANNEL_ID
        }
        assertTrue("Expected completion notification to be posted", posted != null)
        assertEquals("ફાઇલ મળી ગઈ", posted!!.extras.getString(Notification.EXTRA_TITLE))
        assertTrue(
            posted.extras.getString(Notification.EXTRA_TEXT).orEmpty().contains("holiday_photo.jpg")
        )
        val pendingShadow = Shadows.shadowOf(posted.contentIntent)
        assertTrue(
            pendingShadow.savedIntent.getBooleanExtra(
                TransferForegroundService.EXTRA_OPEN_HISTORY,
                false
            )
        )
    }

    @Test
    fun `view model automatically shows offline connectivity popup until dismissed and reopens when requested`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var simulatedStatus = NetworkConnectivityStatus(
            isWifiEnabled = false,
            isWifiConnected = false,
            isHotspotActive = false,
            localIp = null
        )
        val vm = FastShareViewModel(app) { simulatedStatus.localIp to simulatedStatus }
        try {
            val deadline = System.currentTimeMillis() + 3_000L
            while (!vm.isAppReady.value && System.currentTimeMillis() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(25L)
            }
            assertTrue(vm.isAppReady.value)
            assertFalse(vm.connectivityStatus.value.isReadyForSharing)
            assertTrue(
                "Offline startup should automatically trigger connectivity popup",
                vm.showConnectivityPrompt.value
            )

            vm.dismissConnectivityPrompt()
            assertFalse(vm.showConnectivityPrompt.value)

            // Refresh while still offline should respect explicit dismissal
            vm.refreshNetworkState(handleReconnect = false)
            Thread.sleep(100L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse(vm.showConnectivityPrompt.value)

            // Transitioning back online clears dismissal; dropping offline again re-shows popup
            simulatedStatus = NetworkConnectivityStatus(
                isWifiEnabled = true,
                isWifiConnected = true,
                localIp = "192.168.1.44"
            )
            vm.refreshNetworkState(handleReconnect = false)
            val onlineDeadline = System.currentTimeMillis() + 2_000L
            while (vm.connectivityStatus.value.isReadyForSharing.not() && System.currentTimeMillis() < onlineDeadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(25L)
            }
            assertFalse(vm.showConnectivityPrompt.value)

            simulatedStatus = NetworkConnectivityStatus()
            vm.refreshNetworkState(handleReconnect = false)
            val offlineAgainDeadline = System.currentTimeMillis() + 2_000L
            while (!vm.showConnectivityPrompt.value && System.currentTimeMillis() < offlineAgainDeadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(25L)
            }
            assertTrue(vm.showConnectivityPrompt.value)

            // Explicit dismiss and reopen resets dismissal and shows popup again while offline
            vm.dismissConnectivityPrompt()
            assertFalse(vm.showConnectivityPrompt.value)
            vm.openConnectivityPromptIfNeeded()
            val reopenDeadline = System.currentTimeMillis() + 2_000L
            while (!vm.showConnectivityPrompt.value && System.currentTimeMillis() < reopenDeadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(25L)
            }
            assertTrue(vm.showConnectivityPrompt.value)
        } finally {
            val onClearedMethod = androidx.lifecycle.ViewModel::class.java.getDeclaredMethod("onCleared")
            onClearedMethod.isAccessible = true
            onClearedMethod.invoke(vm)
        }
    }

    @Test
    fun `history tab shows in-app active transfer banner during live file transfer`() {
        val guStrings = stringsFor(AppLanguage.GUJARATI)
        val liveTransfer = ActiveTransferState(
            fileName = "backup_archive.zip",
            peerName = "OnePlus 13",
            direction = TransferDirection.RECEIVED,
            transferredBytes = 40L * 1024L * 1024L,
            totalBytes = 100L * 1024L * 1024L,
            speedBytesPerSec = 10L * 1024L * 1024L,
            isTurbo = true
        )

        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = true) {
                HistoryTabContent(
                    history = emptyList(),
                    filter = HistoryFilter.ALL,
                    strings = guStrings,
                    isExpanded = false,
                    onFilterChange = {},
                    onOpenEntry = {},
                    onDeleteEntry = {},
                    onRequestClearAll = {},
                    activeTransfer = liveTransfer,
                    onCancelTransfer = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("backup_archive.zip").assertIsDisplayed()
        composeTestRule.onNodeWithText("40%").assertIsDisplayed()
    }

    @Test
    fun `send tab folder button, quick text button, and device trust star trigger callbacks cleanly`() {
        var folderPicked = false
        var textDialogOpened = false
        var toggledTrustDevice: String? = null
        val enStrings = stringsFor(AppLanguage.ENGLISH)
        val peer = NearbyDevice(
            id = "peer_trusted_test",
            name = "Pixel 8a",
            ipAddress = "192.168.1.77",
            tcpPort = 9090
        )

        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = false) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                ) {
                    SendTabContent(
                        settings = UserSettings(
                            deviceName = "Tester",
                            language = AppLanguage.ENGLISH,
                            trustedDevices = setOf("Pixel 8a")
                        ),
                        strings = enStrings,
                        localIp = "192.168.1.10",
                        connectivityStatus = NetworkConnectivityStatus(
                            isWifiEnabled = true,
                            isWifiConnected = true,
                            localIp = "192.168.1.10"
                        ),
                        httpPort = 8080,
                        sessionPin = "1234",
                        isServerActive = true,
                        selectedFiles = emptyList(),
                        nearbyDevices = listOf(peer),
                        isScanning = false,
                        activeTransfer = null,
                        onPickFiles = {},
                        onPickPhotos = {},
                        onRemoveFile = {},
                        onClearFiles = {},
                        onRescanDevices = {},
                        onOpenManualConnect = {},
                        onSendToDevice = {},
                        onCopyWebUrl = {},
                        onToggleServer = {},
                        onCancelTransfer = {},
                        onPickFolder = { folderPicked = true },
                        onOpenTextShare = { textDialogOpened = true },
                        trustedDevices = setOf("Pixel 8a"),
                        onToggleTrustedDevice = { toggledTrustDevice = it }
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("select_folder_button").performClick()
        composeTestRule.onNodeWithTag("open_text_share_button").performClick()
        composeTestRule.onNodeWithText("Trusted • Connected • Tap to send").assertIsDisplayed()
        composeTestRule.onNodeWithTag("trust_device_192.168.1.77").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        assertTrue(folderPicked)
        assertTrue(textDialogOpened)
        assertEquals("Pixel 8a", toggledTrustDevice)
    }

    @Test
    fun `receive tab incoming request includes always trust toggle when accepting`() {
        var acceptedId: String? = null
        var acceptedFlag = false
        var trustedFlag = false
        val enStrings = stringsFor(AppLanguage.ENGLISH)
        val req = IncomingTransferRequest(
            requestId = "req_99",
            senderName = "Redmi Note 13",
            senderIp = "192.168.1.60",
            fileName = "notes.pdf",
            sizeBytes = 1024L,
            protocol = "TCP"
        )

        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = false) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                ) {
                    ReceiveTabContent(
                        settings = UserSettings(deviceName = "Receiver", language = AppLanguage.ENGLISH),
                        strings = enStrings,
                        localIp = "192.168.1.10",
                        connectivityStatus = NetworkConnectivityStatus(
                            isWifiEnabled = true,
                            isWifiConnected = true,
                            localIp = "192.168.1.10"
                        ),
                        sessionPin = "4829",
                        tcpPort = 9090,
                        httpPort = 8080,
                        isReceivingActive = true,
                        sharedFilesCount = 0,
                        pendingRequest = req,
                        activeTransfer = null,
                        onToggleReceiving = {},
                        onRegeneratePin = {},
                        onCopyWebUrl = {},
                        onRespondIncoming = { _, _ -> },
                        onCancelTransfer = {},
                        onEnableWifi = {},
                        onEnableHotspot = {},
                        onRespondIncomingWithTrust = { id, accept, trust ->
                            acceptedId = id
                            acceptedFlag = accept
                            trustedFlag = trust
                        }
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("trust_incoming_sender_toggle").performClick()
        composeTestRule.onNodeWithTag("accept_incoming_button").performClick()
        composeTestRule.waitForIdle()

        assertEquals("req_99", acceptedId)
        assertTrue(acceptedFlag)
        assertTrue(trustedFlag)
    }

    @Test
    fun `history search bar filters live and failed sent entry shows working retry button`() {
        var searchQuery = ""
        var retriedId = -1L
        val enStrings = stringsFor(AppLanguage.ENGLISH)
        val failedSent = TransferHistoryEntity(
            id = 101L,
            fileName = "tax_report_2026.pdf",
            sizeBytes = 2048L,
            speedBytesPerSec = 0L,
            direction = TransferDirection.SENT.name,
            status = TransferStatus.FAILED.name,
            peerName = "OnePlus 12",
            peerIp = "192.168.1.40",
            protocol = "TCP",
            localFilePath = "content://media/external/file/101",
            mimeType = "application/pdf",
            transferKey = "send:101"
        )
        val doneReceived = TransferHistoryEntity(
            id = 102L,
            fileName = "family_pic.jpg",
            sizeBytes = 4096L,
            speedBytesPerSec = 1024L * 1024L,
            direction = TransferDirection.RECEIVED.name,
            status = TransferStatus.DONE.name,
            peerName = "Pixel 9",
            peerIp = "192.168.1.41",
            protocol = "TCP",
            localFilePath = null,
            mimeType = "image/jpeg",
            transferKey = "recv:102"
        )

        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = false) {
                Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    HistoryTabContent(
                        history = listOf(failedSent, doneReceived),
                        filter = HistoryFilter.ALL,
                        strings = enStrings,
                        onFilterChange = {},
                        onOpenEntry = {},
                        onDeleteEntry = {},
                        onRequestClearAll = {},
                        searchQuery = searchQuery,
                        onSearchQueryChange = { searchQuery = it },
                        onRetryEntry = { retriedId = it.id }
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("history_search_input").assertIsDisplayed()
        composeTestRule.onNodeWithText("tax_report_2026.pdf").assertIsDisplayed()
        composeTestRule.onNodeWithText("family_pic.jpg").assertIsDisplayed()
        composeTestRule.onNodeWithTag("retry_history_101").performClick()
        assertEquals(101L, retriedId)

        // Filter directly via HistoryTabContent with query
        composeTestRule.onNodeWithTag("history_search_input").performTextInput("Pixel")
        composeTestRule.waitForIdle()
        assertEquals("Pixel", searchQuery)
    }

    @Test
    fun `text share dialog pastes clipboard and received text dialog exposes open url and copy actions`() {
        var sentText = ""
        var sentTargetName = ""
        var copiedText = ""
        var openedUrl = ""
        val enStrings = stringsFor(AppLanguage.ENGLISH)
        val target = NearbyDevice("d1", "Galaxy Tab", "192.168.1.88", 9090)
        val showReceivedState = androidx.compose.runtime.mutableStateOf(false)

        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = false) {
                Column {
                    if (!showReceivedState.value) {
                        TextShareDialog(
                            strings = enStrings,
                            nearbyDevices = listOf(target),
                            clipboardText = "https://android.com/jetpack",
                            onDismiss = {},
                            onOpenManualConnect = {},
                            onSendText = { txt, dev ->
                                sentText = txt
                                sentTargetName = dev.name
                            }
                        )
                    } else {
                        ReceivedTextDialog(
                            message = ReceivedTextMessage("Galaxy Tab", "192.168.1.88", "Visit https://example.org/docs now"),
                            strings = enStrings,
                            onCopyText = { copiedText = it },
                            onOpenUrl = { openedUrl = it },
                            onDismiss = {}
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("text_share_paste_button").performClick()
        composeTestRule.onNodeWithTag("text_share_send_button").performClick()
        composeTestRule.waitForIdle()

        assertEquals("https://android.com/jetpack", sentText)
        assertEquals("Galaxy Tab", sentTargetName)

        showReceivedState.value = true
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("received_text_open_url_button").performClick()
        composeTestRule.onNodeWithTag("received_text_copy_button").performClick()
        composeTestRule.waitForIdle()

        assertEquals("https://example.org/docs", openedUrl)
        assertEquals("Visit https://example.org/docs now", copiedText)
    }

    @Test
    fun `settings dialog persists trusted device removal and feedback alerts toggle, and repository stores trusted devices`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = SettingsRepository(context)
        repo.setTrustedDevice("Pixel 9", trusted = true)
        assertTrue(repo.settingsFlow.first().trustedDevices.contains("Pixel 9"))
        repo.setTrustedDevice("Pixel 9", trusted = false)
        assertFalse(repo.settingsFlow.first().trustedDevices.contains("Pixel 9"))

        var saved: UserSettings? = null
        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = false) {
                SettingsModalDialog(
                    currentSettings = UserSettings(
                        deviceName = "My Phone",
                        language = AppLanguage.ENGLISH,
                        trustedDevices = setOf("Pixel 9"),
                        feedbackAlertsEnabled = true
                    ),
                    onPickSaveFolder = {},
                    onResetSaveFolder = {},
                    onDismiss = {},
                    onSave = { saved = it }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_feedback_alerts_switch").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("remove_trusted_Pixel 9").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("settings_save_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        assertEquals(false, saved?.feedbackAlertsEnabled)
        assertTrue(saved?.trustedDevices?.isEmpty() == true)
    }

    @Test
    fun `transfer complete dialog shows retry button for failed sent files and text notification posts cleanly`() {
        var retryClicked = false
        val enStrings = stringsFor(AppLanguage.ENGLISH)
        val summary = TransferCompleteSummary(
            direction = TransferDirection.SENT,
            peerName = "Pixel 9",
            files = listOf(
                CompletedTransferFile("ok.jpg", 1024L, TransferStatus.DONE),
                CompletedTransferFile(
                    fileName = "broken.mp4",
                    sizeBytes = 2048L,
                    status = TransferStatus.FAILED,
                    sourceUri = "content://media/external/video/5"
                )
            ),
            totalBytes = 1024L,
            peerIp = "192.168.1.99"
        )

        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = false) {
                TransferCompleteDialog(
                    summary = summary,
                    strings = enStrings,
                    onViewHistory = {},
                    onDismiss = {},
                    onRetryFailed = { retryClicked = true }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("transfer_complete_retry_button").performClick()
        composeTestRule.waitForIdle()
        assertTrue(retryClicked)

        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        TransferForegroundService.showTextNotification(app, "FriendPhone", "Hello link", isGujarati = true)
        val posted = Shadows.shadowOf(nm).allNotifications.lastOrNull {
            it.channelId == TransferForegroundService.COMPLETE_CHANNEL_ID
        }
        assertTrue("Expected text notification to be posted", posted != null)
        assertEquals("FriendPhone તરફથી ટેક્સ્ટ મળ્યો", posted!!.extras.getString(Notification.EXTRA_TITLE))
    }

    @Test
    fun `active transfer banner pause button and send tab resume, duplicate, and router isolation UI work cleanly`() {
        var pausedClicked = false
        var resumedClicked = false
        var discardedClicked = false
        val enStrings = stringsFor(AppLanguage.ENGLISH)
        val device = NearbyDevice("d1", "OnePlus 13", "192.168.1.50", 9090)
        val pausedState = PausedTransferState(
            device = device,
            remainingFiles = listOf(SelectedFileItem(Uri.parse("file:///tmp/a.mp4"), "a.mp4", 1024L, "video/mp4")),
            currentFileName = "a.mp4",
            transferredBytes = 512L,
            totalBytes = 1024L,
            pin = "",
            completedCount = 0,
            totalFiles = 1
        )
        val activeState = ActiveTransferState(
            fileName = "movie.mp4",
            peerName = "OnePlus 13",
            direction = TransferDirection.SENT,
            transferredBytes = 500L,
            totalBytes = 1000L,
            speedBytesPerSec = 1000L,
            isTurbo = true,
            canPause = true
        )

        val showPausedOnly = androidx.compose.runtime.mutableStateOf(false)
        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = false) {
                Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    SendTabContent(
                        settings = UserSettings(deviceName = "MyPhone", language = AppLanguage.ENGLISH),
                        strings = enStrings,
                        localIp = "192.168.1.10",
                        connectivityStatus = NetworkConnectivityStatus(
                            isWifiEnabled = true,
                            isWifiConnected = true,
                            localIp = "192.168.1.10"
                        ),
                        httpPort = 8080,
                        sessionPin = "1234",
                        isServerActive = true,
                        selectedFiles = listOf(SelectedFileItem(Uri.parse("file:///tmp/dup.pdf"), "dup.pdf", 2048L, "application/pdf")),
                        nearbyDevices = emptyList(),
                        isScanning = false,
                        activeTransfer = if (showPausedOnly.value) null else activeState,
                        onPickFiles = {},
                        onPickPhotos = {},
                        onRemoveFile = {},
                        onClearFiles = {},
                        onRescanDevices = {},
                        onOpenManualConnect = {},
                        onSendToDevice = {},
                        onCopyWebUrl = {},
                        onToggleServer = {},
                        onCancelTransfer = {},
                        pausedTransfer = pausedState,
                        onPauseTransfer = { pausedClicked = true },
                        onResumeTransfer = { resumedClicked = true },
                        onDiscardPausedTransfer = { discardedClicked = true },
                        duplicateFileNames = listOf("dup.pdf"),
                        isLowStorage = true,
                        isRouterIsolationLikely = true
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("pause_transfer_button").performClick()
        composeTestRule.onNodeWithTag("duplicate_files_warning").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("low_storage_warning").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("router_isolation_hint").performScrollTo().assertIsDisplayed()

        showPausedOnly.value = true
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("paused_transfer_banner").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("resume_transfer_button").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("discard_paused_transfer_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        assertTrue(pausedClicked)
        assertTrue(resumedClicked)
        assertTrue(discardedClicked)
    }

    @Test
    fun `history categories, sort chip, storage bar, and file management modals operate cleanly`() {
        var selectedCategory = FileCategory.ALL
        var selectedSort = FileSortOrder.DATE_DESC
        var cleanedTemp = false
        var inspected: TransferHistoryEntity? = null
        var sharedClicked = false
        var renamedTo: String? = null
        var deletedConfirmed = false

        val enStrings = stringsFor(AppLanguage.ENGLISH)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val receivedDir = com.example.data.local.FileManagerHelper.receivedRootDir(context).apply { mkdirs() }
        val realFile = File(receivedDir, "app_v1.apk").apply { writeBytes(ByteArray(128)) }

        try {
            val apkEntry = TransferHistoryEntity(
                id = 55L,
                fileName = "app_v1.apk",
                sizeBytes = 128L,
                speedBytesPerSec = 0L,
                direction = TransferDirection.RECEIVED.name,
                status = TransferStatus.DONE.name,
                peerName = "Sender",
                peerIp = "192.168.1.30",
                protocol = "TCP",
                localFilePath = realFile.absolutePath,
                mimeType = "application/vnd.android.package-archive"
            )

            val mode = androidx.compose.runtime.mutableStateOf("history")
            composeTestRule.setContent {
                FastShareTheme(darkTheme = false, isGujarati = false) {
                    when (mode.value) {
                        "history" -> Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            HistoryTabContent(
                                history = listOf(apkEntry),
                                filter = HistoryFilter.ALL,
                                strings = enStrings,
                                onFilterChange = {},
                                onOpenEntry = {},
                                onDeleteEntry = {},
                                onRequestClearAll = {},
                                selectedCategory = selectedCategory,
                                onCategoryChange = { selectedCategory = it },
                                sortOrder = selectedSort,
                                onSortOrderChange = { selectedSort = it },
                                storageStatus = StorageStatus(
                                    availableBytes = 2L * 1024L * 1024L * 1024L,
                                    totalBytes = 16L * 1024L * 1024L * 1024L,
                                    tempPartialBytes = 4096L,
                                    isLowStorage = false
                                ),
                                onCleanTempFiles = { cleanedTemp = true },
                                onInspectEntry = { inspected = it }
                            )
                        }
                        "details" -> FileDetailsDialog(
                            entry = apkEntry,
                            strings = enStrings,
                            isGujarati = false,
                            onOpen = {},
                            onShare = { sharedClicked = true },
                            onRequestRename = { mode.value = "rename" },
                            onRequestDeleteFile = { mode.value = "delete" },
                            onDismiss = {}
                        )
                        "rename" -> RenameFileDialog(
                            entry = apkEntry,
                            strings = enStrings,
                            onDismiss = {},
                            onConfirm = { renamedTo = it }
                        )
                        "delete" -> DeleteFileConfirmDialog(
                            entry = apkEntry,
                            strings = enStrings,
                            onDismiss = {},
                            onConfirm = { deletedConfirmed = true }
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("history_cat_apk").performScrollTo().performClick()
            composeTestRule.onNodeWithTag("history_sort_chip").performScrollTo().performClick()
            composeTestRule.onNodeWithTag("storage_status_bar").performScrollTo().assertIsDisplayed()
            composeTestRule.onNodeWithTag("clean_temp_files_chip").performScrollTo().performClick()
            composeTestRule.onNodeWithTag("history_row_55").performScrollTo().performClick()
            composeTestRule.waitForIdle()

            assertEquals(FileCategory.APK, selectedCategory)
            assertEquals(FileSortOrder.NAME_ASC, selectedSort)
            assertTrue(cleanedTemp)
            assertEquals(55L, inspected?.id)

            // Verify FileDetailsDialog, RenameFileDialog, and DeleteFileConfirmDialog
            mode.value = "details"
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("file_details_dialog").assertIsDisplayed()
            composeTestRule.onNodeWithTag("file_detail_share_button").performClick()
            assertTrue(sharedClicked)

            composeTestRule.onNodeWithTag("file_detail_rename_button").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("rename_file_input").performTextClearance()
            composeTestRule.onNodeWithTag("rename_file_input").performTextInput("app_v2.apk")
            composeTestRule.onNodeWithTag("rename_file_confirm_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals("app_v2.apk", renamedTo)

            mode.value = "delete"
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("delete_file_confirm_button").performClick()
            composeTestRule.waitForIdle()
            assertTrue(deletedConfirmed)
        } finally {
            receivedDir.deleteRecursively()
        }
    }

    @Test
    fun `single-device lock keeps at most one connected peer and keeps discovery stopped until refresh`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = FastShareViewModel(app)
        try {
            vm.addOrSendManualDevice("192.168.1.40", "9090", "1234")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, vm.nearbyDevices.value.size)
            assertEquals("192.168.1.40", vm.nearbyDevices.value.first().ipAddress)
            assertFalse(vm.isScanning.value)

            // Adding/connecting a manual peer replaces rather than accumulating multiple devices
            vm.addOrSendManualDevice("192.168.1.55", "9090", "5678")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, vm.nearbyDevices.value.size)
            assertEquals("192.168.1.55", vm.nearbyDevices.value.first().ipAddress)
            assertFalse(vm.isScanning.value)

            // Periodic network refresh or tab switch must keep discovery stopped while locked
            vm.refreshNetworkState(handleReconnect = true)
            vm.selectTab(ShareTab.SEND)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, vm.nearbyDevices.value.size)
            assertFalse(vm.isScanning.value)

            // Explicit Refresh unlocks the previous peer
            vm.rescanNearbyDevices()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(vm.nearbyDevices.value.isEmpty())
        } finally {
            val onClearedMethod = androidx.lifecycle.ViewModel::class.java.getDeclaredMethod("onCleared")
            onClearedMethod.isAccessible = true
            onClearedMethod.invoke(vm)
        }
    }

    @Test
    fun `connectivity prompt shows only hotspot on receive tab and only wifi on send tab`() {
        val guStrings = stringsFor(AppLanguage.GUJARATI)
        val offlineStatus = NetworkConnectivityStatus()
        val tabState = androidx.compose.runtime.mutableStateOf(ShareTab.RECEIVE)

        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = true) {
                ConnectivityPromptDialog(
                    connectivityStatus = offlineStatus,
                    strings = guStrings,
                    selectedTab = tabState.value,
                    onEnableWifi = {},
                    onEnableHotspot = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("prompt_enable_hotspot_button").assertIsDisplayed()
        assertTrue(
            composeTestRule.onAllNodes(androidx.compose.ui.test.hasTestTag("prompt_enable_wifi_button"))
                .fetchSemanticsNodes()
                .isEmpty()
        )

        tabState.value = ShareTab.SEND
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("prompt_enable_wifi_button").assertIsDisplayed()
        assertTrue(
            composeTestRule.onAllNodes(androidx.compose.ui.test.hasTestTag("prompt_enable_hotspot_button"))
                .fetchSemanticsNodes()
                .isEmpty()
        )
    }

    @Test
    fun `receive tab shows hotspot-only offline card and shrinks to connected badge when paired`() {
        val guStrings = stringsFor(AppLanguage.GUJARATI)
        val peer = NearbyDevice("p1", "Galaxy S24", "192.168.43.8", 9090)
        val connectedState = androidx.compose.runtime.mutableStateOf(emptyList<NearbyDevice>())
        val statusState = androidx.compose.runtime.mutableStateOf(NetworkConnectivityStatus())

        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = true) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                ) {
                    ReceiveTabContent(
                        settings = UserSettings(deviceName = "Receiver", language = AppLanguage.GUJARATI),
                        strings = guStrings,
                        localIp = statusState.value.localIp,
                        connectivityStatus = statusState.value,
                        sessionPin = "4829",
                        tcpPort = 9090,
                        httpPort = 8080,
                        isReceivingActive = true,
                        sharedFilesCount = 0,
                        pendingRequest = null,
                        activeTransfer = null,
                        onToggleReceiving = {},
                        onRegeneratePin = {},
                        onCopyWebUrl = {},
                        onRespondIncoming = { _, _ -> },
                        onCancelTransfer = {},
                        onEnableWifi = {},
                        onEnableHotspot = {},
                        connectedDevices = connectedState.value
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("offline_enable_hotspot_button").assertIsDisplayed()
        assertTrue(
            composeTestRule.onAllNodes(androidx.compose.ui.test.hasTestTag("offline_enable_wifi_button"))
                .fetchSemanticsNodes()
                .isEmpty()
        )
        composeTestRule.onNodeWithTag("toggle_receive_emblem").performScrollTo().assertIsDisplayed()

        // Once connected on Receive, large radar hides and compact connected badge appears
        statusState.value = NetworkConnectivityStatus(
            isHotspotActive = true,
            localIp = "192.168.43.1"
        )
        connectedState.value = listOf(peer)
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("receive_connected_badge").assertIsDisplayed()
        composeTestRule.onNodeWithText("ડિવાઇસ કનેક્ટેડ • Galaxy S24").assertIsDisplayed()
        assertTrue(
            composeTestRule.onAllNodes(androidx.compose.ui.test.hasTestTag("toggle_receive_emblem"))
                .fetchSemanticsNodes()
                .isEmpty()
        )
    }

    @Test
    fun `send tab displays compact connected badge when a peer is connected`() {
        val guStrings = stringsFor(AppLanguage.GUJARATI)
        val peer = NearbyDevice("p2", "Pixel 9", "192.168.1.44", 9090)

        composeTestRule.setContent {
            FastShareTheme(darkTheme = false, isGujarati = true) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                ) {
                    SendTabContent(
                        settings = UserSettings(deviceName = "Sender", language = AppLanguage.GUJARATI),
                        strings = guStrings,
                        localIp = "192.168.1.10",
                        connectivityStatus = NetworkConnectivityStatus(
                            isWifiEnabled = true,
                            isWifiConnected = true,
                            localIp = "192.168.1.10"
                        ),
                        httpPort = 8080,
                        sessionPin = "1234",
                        isServerActive = true,
                        selectedFiles = emptyList(),
                        nearbyDevices = listOf(peer),
                        isScanning = false,
                        activeTransfer = null,
                        onPickFiles = {},
                        onPickPhotos = {},
                        onRemoveFile = {},
                        onClearFiles = {},
                        onRescanDevices = {},
                        onOpenManualConnect = {},
                        onSendToDevice = {},
                        onCopyWebUrl = {},
                        onToggleServer = {},
                        onCancelTransfer = {}
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("device_connected_badge").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("ડિવાઇસ કનેક્ટેડ").assertIsDisplayed()
        composeTestRule.onNodeWithTag("connect_via_ip_button").assertIsDisplayed()
    }
}

