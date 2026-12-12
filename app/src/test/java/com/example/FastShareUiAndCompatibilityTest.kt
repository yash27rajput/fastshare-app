package com.example

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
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
import com.example.data.local.TransferHistoryEntity
import com.example.model.ActiveTransferState
import com.example.model.AppLanguage
import com.example.model.HistoryFilter
import com.example.model.NearbyDevice
import com.example.model.ShareTab
import com.example.model.ThemeMode
import com.example.model.TransferDirection
import com.example.model.TransferStatus
import com.example.model.UserSettings
import com.example.model.stringsFor
import com.example.network.NetworkConnectivityStatus
import com.example.service.TransferForegroundService
import com.example.ui.components.ActiveTransferBanner
import com.example.ui.components.FastShareNavigationRail
import com.example.ui.components.FastShareTopBar
import com.example.ui.components.FloatingCurvedNavDock
import com.example.ui.components.ManualConnectDialog
import com.example.ui.components.SettingsModalDialog
import com.example.ui.screens.HistoryTabContent
import com.example.ui.screens.ReceiveTabContent
import com.example.ui.screens.SendTabContent
import com.example.ui.theme.FastShareTheme
import com.example.viewmodel.FastShareViewModel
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
    fun `receive tab renders cleanly on compact layout with pin, web share, and no QR actions`() {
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
        composeTestRule.onNodeWithText("4829").assertIsDisplayed()
        composeTestRule.onNodeWithTag("refresh_pin_button").performClick()
        composeTestRule.onNodeWithTag("receive_status_toggle_pill").performClick()

        composeTestRule.onNodeWithTag("web_share_copy_pill").performScrollTo().assertIsDisplayed()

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
    fun `manual connect dialog submits IP, port, and 4-digit PIN cleanly`() {
        var submittedIp = ""
        var submittedPort = ""
        var submittedPin = ""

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
        composeTestRule.onNodeWithTag("manual_pin_input").performTextInput("9876")
        composeTestRule.onNodeWithTag("manual_connect_submit_button").performClick()
        composeTestRule.waitForIdle()

        assertEquals("192.168.43.1", submittedIp)
        assertEquals("9090", submittedPort)
        assertEquals("9876", submittedPin)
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
}
