package com.example

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.local.TransferHistoryEntity
import com.example.model.AppLanguage
import com.example.model.ShareTab
import com.example.model.ThemeMode
import com.example.model.stringsFor
import com.example.network.NetworkUtils
import com.example.ui.components.ClearHistoryConfirmDialog
import com.example.ui.components.ConnectivityPromptDialog
import com.example.ui.components.DeleteFileConfirmDialog
import com.example.ui.components.FileDetailsDialog
import com.example.ui.components.FloatingCurvedNavDock
import com.example.ui.components.ManualConnectDialog
import com.example.ui.components.PinEntryDialog
import com.example.ui.components.ReceivedTextDialog
import com.example.ui.components.RenameFileDialog
import com.example.ui.components.SettingsModalDialog
import com.example.ui.components.TextShareDialog
import com.example.ui.components.TransferCompleteDialog
import com.example.ui.components.FastShareNavigationRail
import com.example.ui.components.FastShareTopBar
import com.example.ui.components.LaunchSplashOverlay
import com.example.ui.screens.HistoryTabContent
import com.example.ui.screens.ReceiveTabContent
import com.example.ui.screens.SendTabContent
import com.example.ui.theme.FastShareTheme
import com.example.viewmodel.FastShareViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.io.File

class MainActivity : ComponentActivity() {
    private val pendingSharedUris = MutableStateFlow<List<Uri>>(emptyList())
    private val pendingOpenHistory = MutableStateFlow(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingIntent(intent)
        setContent {
            FastShareApp(
                incomingSharedUris = pendingSharedUris,
                onConsumeIncomingSharedUris = { pendingSharedUris.value = emptyList() },
                openHistoryRequested = pendingOpenHistory,
                onConsumeOpenHistory = { pendingOpenHistory.value = false }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val uris = extractSharedUris(intent)
        if (uris.isNotEmpty()) {
            pendingSharedUris.value = uris
        }
        if (intent?.getBooleanExtra(com.example.service.TransferForegroundService.EXTRA_OPEN_HISTORY, false) == true) {
            pendingOpenHistory.value = true
            intent.removeExtra(com.example.service.TransferForegroundService.EXTRA_OPEN_HISTORY)
        }
    }

    companion object {
        @Suppress("DEPRECATION")
        fun extractSharedUris(intent: Intent?): List<Uri> {
            if (intent == null) return emptyList()
            val action = intent.action ?: return emptyList()
            val uris = linkedSetOf<Uri>()

            when (action) {
                Intent.ACTION_SEND -> {
                    val singleUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        intent.getParcelableExtra(Intent.EXTRA_STREAM)
                    }
                    if (singleUri != null) uris.add(singleUri)
                }

                Intent.ACTION_SEND_MULTIPLE -> {
                    val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                    }
                    list?.filterNotNull()?.let { uris.addAll(it) }
                }

                else -> return emptyList()
            }

            if (uris.isEmpty()) {
                val clip = intent.clipData
                if (clip != null) {
                    for (i in 0 until clip.itemCount) {
                        clip.getItemAt(i)?.uri?.let { uris.add(it) }
                    }
                }
            }
            return uris.toList()
        }
    }
}

@Composable
fun FastShareApp(
    viewModel: FastShareViewModel = viewModel(),
    incomingSharedUris: StateFlow<List<Uri>>? = null,
    onConsumeIncomingSharedUris: () -> Unit = {},
    openHistoryRequested: StateFlow<Boolean>? = null,
    onConsumeOpenHistory: () -> Unit = {}
) {
    val context = LocalContext.current
    val view = LocalView.current

    val isAppReady by viewModel.isAppReady.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val localIp by viewModel.localIp.collectAsStateWithLifecycle()
    val connectivityStatus by viewModel.connectivityStatus.collectAsStateWithLifecycle()
    val sessionPin by viewModel.sessionPin.collectAsStateWithLifecycle()
    val tcpPort by viewModel.tcpPort.collectAsStateWithLifecycle()
    val httpPort by viewModel.httpPort.collectAsStateWithLifecycle()
    val isReceivingActive by viewModel.isReceivingActive.collectAsStateWithLifecycle()
    val pendingIncoming by viewModel.pendingIncomingRequest.collectAsStateWithLifecycle()
    val activeTransfer by viewModel.activeTransfer.collectAsStateWithLifecycle()
    val nearbyDevices by viewModel.nearbyDevices.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val selectedFiles by viewModel.selectedFiles.collectAsStateWithLifecycle()
    val transferHistory by viewModel.transferHistory.collectAsStateWithLifecycle()
    val historyFilter by viewModel.historyFilter.collectAsStateWithLifecycle()
    val historyCategory by viewModel.historyCategory.collectAsStateWithLifecycle()
    val historySortOrder by viewModel.historySortOrder.collectAsStateWithLifecycle()
    val historySearchQuery by viewModel.historySearchQuery.collectAsStateWithLifecycle()
    val storageStatus by viewModel.storageStatus.collectAsStateWithLifecycle()
    val isLowStorageForSelection by viewModel.isLowStorageForSelection.collectAsStateWithLifecycle()
    val duplicateFileNames by viewModel.duplicateFileNames.collectAsStateWithLifecycle()
    val pausedTransfer by viewModel.pausedTransfer.collectAsStateWithLifecycle()
    val isRouterIsolationLikely by viewModel.isRouterIsolationLikely.collectAsStateWithLifecycle()
    val savedPeers by viewModel.savedPeers.collectAsStateWithLifecycle()
    val diagnosticEvents by viewModel.diagnosticEvents.collectAsStateWithLifecycle()
    val showSettings by viewModel.showSettingsDialog.collectAsStateWithLifecycle()
    val showManualConnect by viewModel.showManualConnectDialog.collectAsStateWithLifecycle()
    val showTextShareDialog by viewModel.showTextShareDialog.collectAsStateWithLifecycle()
    val receivedTextMessage by viewModel.receivedTextMessage.collectAsStateWithLifecycle()
    val pinPromptDevice by viewModel.pinPromptDevice.collectAsStateWithLifecycle()
    val showClearHistory by viewModel.showClearHistoryDialog.collectAsStateWithLifecycle()
    val showConnectivityPrompt by viewModel.showConnectivityPrompt.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val transferCompleteSummary by viewModel.transferCompleteSummary.collectAsStateWithLifecycle()
    var inspectedEntry by remember { mutableStateOf<TransferHistoryEntity?>(null) }
    var renameTargetEntry by remember { mutableStateOf<TransferHistoryEntity?>(null) }
    var deleteFileTargetEntry by remember { mutableStateOf<TransferHistoryEntity?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current

    // Re-check real Wi-Fi / Hotspot state on resume and throttle polling when backgrounded
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.setAppInForeground(true)
                Lifecycle.Event.ON_RESUME -> viewModel.refreshNetworkState(handleReconnect = true)
                Lifecycle.Event.ON_STOP -> viewModel.setAppInForeground(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            viewModel.setAppInForeground(false)
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val isSystemDark = isSystemInDarkTheme()
    val effectiveDarkTheme = when (settings.themeMode) {
        ThemeMode.SYSTEM -> isSystemDark
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }

    val isGujarati = settings.language == AppLanguage.GUJARATI
    val strings = remember(settings.language) { stringsFor(settings.language) }
    val snackbarHostState = remember { SnackbarHostState() }

    var minSplashElapsed by remember { mutableStateOf(false) }
    val sharedUris by (incomingSharedUris?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(emptyList()) })
    LaunchedEffect(sharedUris) {
        if (sharedUris.isNotEmpty()) {
            minSplashElapsed = true
            viewModel.onExternalFilesShared(sharedUris)
            onConsumeIncomingSharedUris()
        }
    }
    val openHistory by (openHistoryRequested?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(false) })
    LaunchedEffect(openHistory) {
        if (openHistory) {
            minSplashElapsed = true
            viewModel.selectTab(ShareTab.HISTORY)
            onConsumeOpenHistory()
        }
    }
    LaunchedEffect(pendingIncoming) {
        if (pendingIncoming != null) {
            viewModel.dismissTransferCompleteSummary()
            if (selectedTab != ShareTab.RECEIVE) {
                viewModel.selectTab(ShareTab.RECEIVE)
            }
        }
    }
    LaunchedEffect(activeTransfer != null) {
        if (activeTransfer != null) {
            viewModel.dismissTransferCompleteSummary()
        }
    }
    LaunchedEffect(Unit) {
        delay(950L)
        minSplashElapsed = true
    }
    val showLaunchSplash = !isAppReady || !minSplashElapsed

    // Update status bar & nav bar icon contrast dynamically for Splash / System / Dark / Light mode
    SideEffect {
        val window = (context as? ComponentActivity)?.window ?: return@SideEffect
        val insetsController = WindowCompat.getInsetsController(window, view)
        val useLightSystemBars = !showLaunchSplash && !effectiveDarkTheme
        insetsController.isAppearanceLightStatusBars = useLightSystemBars
        insetsController.isAppearanceLightNavigationBars = useLightSystemBars
    }

    LaunchedEffect(snackbarMessage) {
        snackbarMessage?.let { message ->
            snackbarHostState.showSnackbar(message)
            viewModel.clearMessage()
        }
    }

    // Handle system Back press cleanly to return to Receive tab from Send/History
    BackHandler(enabled = selectedTab != ShareTab.RECEIVE) {
        viewModel.selectTab(ShareTab.RECEIVE)
    }

    // Request Android 13+ (API 33+) notification permission for background transfer progress notifications
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Transfers still work even if notification permission is declined
    }

    LaunchedEffect(isAppReady) {
        if (isAppReady &&
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            !com.example.network.AndroidPermissionHelper.hasNotificationPermission(context)
        ) {
            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Zero-permission SAF multi-file picker
    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        viewModel.onFilesPicked(uris)
    }

    // Zero-permission SAF image/video picker — preserves exact original filenames (unlike Photo Picker's numeric IDs)
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        viewModel.onFilesPicked(uris)
    }

    // Zero-permission SAF folder picker for sharing all files inside a folder
    val folderSendPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
                // Best-effort persistable grant
            }
            viewModel.onFolderPickedForSending(treeUri)
        }
    }

    // Zero-permission SAF Save Folder Path picker
    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            try {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                context.contentResolver.takePersistableUriPermission(treeUri, flags)
            } catch (_: Exception) {
                // Best-effort persistable grant
            }
            viewModel.onSaveFolderSelected(treeUri)
        }
    }

    val pagerState = rememberPagerState(
        initialPage = selectedTab.ordinal,
        pageCount = { ShareTab.entries.size }
    )
    val currentSelectedTab by rememberUpdatedState(selectedTab)
    LaunchedEffect(selectedTab) {
        if (pagerState.currentPage != selectedTab.ordinal) {
            pagerState.animateScrollToPage(selectedTab.ordinal)
        }
    }
    LaunchedEffect(pagerState) {
        snapshotFlow {
            Triple(pagerState.settledPage, pagerState.currentPage, pagerState.isScrollInProgress)
        }
            .distinctUntilChanged()
            .collect { (settled, current, scrolling) ->
                if (!scrolling && settled == current) {
                    val settledTab = ShareTab.entries[settled]
                    if (settledTab != currentSelectedTab) {
                        viewModel.selectTab(settledTab)
                    }
                }
            }
    }
    val dockPageProgress by remember {
        derivedStateOf {
            (pagerState.currentPage + pagerState.currentPageOffsetFraction)
                .coerceIn(0f, (ShareTab.entries.size - 1).toFloat())
        }
    }

    FastShareTheme(
        darkTheme = effectiveDarkTheme,
        isGujarati = isGujarati
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isWideScreen = maxWidth >= 600.dp
            val isExpandedTablet = maxWidth >= 840.dp

            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                topBar = {
                    FastShareTopBar(
                        strings = strings,
                        onToggleLanguage = viewModel::toggleLanguage,
                        onOpenSettings = viewModel::openSettings
                    )
                },
                bottomBar = {
                    if (!isWideScreen) {
                        FloatingCurvedNavDock(
                            selectedTab = selectedTab,
                            strings = strings,
                            onSelectTab = viewModel::selectTab,
                            pageProgress = dockPageProgress
                        )
                    }
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (isWideScreen) {
                        FastShareNavigationRail(
                            selectedTab = selectedTab,
                            strings = strings,
                            onSelectTab = viewModel::selectTab,
                            modifier = Modifier
                                .fillMaxHeight()
                                .navigationBarsPadding()
                        )
                    }

                    HorizontalPager(
                        state = pagerState,
                        beyondViewportPageCount = 1,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    ) { page ->
                        val tab = ShareTab.entries[page]
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .widthIn(max = if (isExpandedTablet) 1080.dp else 640.dp)
                                    .verticalScroll(rememberScrollState())
                                    .then(if (isWideScreen) Modifier.navigationBarsPadding() else Modifier)
                                    .padding(
                                        horizontal = if (isWideScreen) 24.dp else 16.dp,
                                        vertical = 8.dp
                                    )
                            ) {
                                when (tab) {
                                    ShareTab.RECEIVE -> ReceiveTabContent(
                                        settings = settings,
                                        strings = strings,
                                        localIp = localIp,
                                        connectivityStatus = connectivityStatus,
                                        sessionPin = sessionPin,
                                        tcpPort = tcpPort,
                                        httpPort = httpPort,
                                        isReceivingActive = isReceivingActive,
                                        sharedFilesCount = selectedFiles.size,
                                        pendingRequest = pendingIncoming,
                                        activeTransfer = activeTransfer,
                                        isExpanded = isExpandedTablet,
                                        onToggleReceiving = viewModel::toggleReceiving,
                                        onRegeneratePin = viewModel::regeneratePin,
                                        onCopyWebUrl = { url ->
                                            copyToClipboard(context, url)
                                            viewModel.showMessage(strings.linkCopied)
                                        },
                                        onRespondIncoming = viewModel::respondToIncomingRequest,
                                        onCancelTransfer = viewModel::cancelActiveTransfer,
                                        onEnableWifi = { NetworkUtils.openWifiEnablePanel(context) },
                                        onEnableHotspot = { NetworkUtils.openHotspotSettings(context) },
                                        connectedDevices = nearbyDevices,
                                        onRespondIncomingWithTrust = viewModel::respondToIncomingRequest
                                    )

                                    ShareTab.SEND -> {
                                        SendTabContent(
                                            settings = settings,
                                            strings = strings,
                                            localIp = localIp,
                                            connectivityStatus = connectivityStatus,
                                            httpPort = httpPort,
                                            sessionPin = sessionPin,
                                            isServerActive = isReceivingActive,
                                            selectedFiles = selectedFiles,
                                            nearbyDevices = nearbyDevices,
                                            isScanning = isScanning,
                                            activeTransfer = activeTransfer,
                                            isExpanded = isExpandedTablet,
                                            onPickFiles = {
                                                documentPickerLauncher.launch(arrayOf("*/*"))
                                            },
                                            onPickPhotos = {
                                                photoPickerLauncher.launch(arrayOf("image/*", "video/*"))
                                            },
                                            onRemoveFile = viewModel::removeSelectedFile,
                                            onClearFiles = viewModel::clearSelectedFiles,
                                            onRescanDevices = viewModel::rescanNearbyDevices,
                                            onOpenManualConnect = viewModel::openManualConnectDialog,
                                            onSendToDevice = viewModel::requestSendToDevice,
                                            onCopyWebUrl = { url ->
                                                copyToClipboard(context, url)
                                                viewModel.showMessage(strings.linkCopied)
                                            },
                                            onToggleServer = viewModel::toggleReceiving,
                                            onCancelTransfer = viewModel::cancelActiveTransfer,
                                            onPickFolder = {
                                                folderSendPickerLauncher.launch(null)
                                            },
                                            onOpenTextShare = viewModel::openTextShareDialog,
                                            trustedDevices = settings.trustedDevices,
                                            onToggleTrustedDevice = viewModel::toggleTrustedDevice,
                                            pausedTransfer = pausedTransfer,
                                            onPauseTransfer = viewModel::pauseActiveTransfer,
                                            onResumeTransfer = viewModel::resumePausedTransfer,
                                            onDiscardPausedTransfer = viewModel::discardPausedTransfer,
                                            duplicateFileNames = duplicateFileNames,
                                            isLowStorage = isLowStorageForSelection,
                                            isRouterIsolationLikely = isRouterIsolationLikely
                                        )
                                    }

                                    ShareTab.HISTORY -> HistoryTabContent(
                                        history = transferHistory,
                                        filter = historyFilter,
                                        strings = strings,
                                        isExpanded = isExpandedTablet,
                                        onFilterChange = viewModel::setHistoryFilter,
                                        onOpenEntry = { entry ->
                                            val opened = openReceivedFile(context, entry)
                                            if (!opened) {
                                                viewModel.showMessage(strings.fileUnavailable)
                                            }
                                        },
                                        onDeleteEntry = viewModel::deleteHistoryItem,
                                        onRequestClearAll = viewModel::requestClearHistory,
                                        activeTransfer = activeTransfer,
                                        onCancelTransfer = viewModel::cancelActiveTransfer,
                                        onPauseTransfer = viewModel::pauseActiveTransfer,
                                        searchQuery = historySearchQuery,
                                        onSearchQueryChange = viewModel::setHistorySearchQuery,
                                        onRetryEntry = viewModel::retryHistoryEntry,
                                        selectedCategory = historyCategory,
                                        onCategoryChange = viewModel::setHistoryCategory,
                                        sortOrder = historySortOrder,
                                        onSortOrderChange = viewModel::setHistorySortOrder,
                                        storageStatus = storageStatus,
                                        onCleanTempFiles = viewModel::cleanupAppTempFiles,
                                        onInspectEntry = { entry -> inspectedEntry = entry }
                                    )
                                }
                                Spacer(modifier = Modifier.height(24.dp))
                            }
                        }
                    }
                }
            }

            if (showSettings) {
                SettingsModalDialog(
                    currentSettings = settings,
                    onPickSaveFolder = { folderPickerLauncher.launch(null) },
                    onResetSaveFolder = viewModel::resetSaveFolderToDefault,
                    onDismiss = viewModel::closeSettings,
                    onSave = viewModel::saveSettings,
                    savedPeers = savedPeers,
                    onRemoveSavedPeer = viewModel::removeSavedPeer,
                    diagnosticEvents = diagnosticEvents,
                    onClearDiagnostics = viewModel::clearDiagnostics
                )
            }

            if (showManualConnect) {
                ManualConnectDialog(
                    strings = strings,
                    hasSelectedFiles = selectedFiles.isNotEmpty(),
                    onDismiss = viewModel::closeManualConnectDialog,
                    onConfirm = viewModel::addOrSendManualDevice
                )
            }

            pinPromptDevice?.let { device ->
                PinEntryDialog(
                    device = device,
                    strings = strings,
                    onDismiss = viewModel::dismissPinPrompt,
                    onConfirmPin = { pin -> viewModel.sendSelectedFilesToDevice(device, pin) }
                )
            }

            if (showClearHistory) {
                ClearHistoryConfirmDialog(
                    strings = strings,
                    onDismiss = viewModel::dismissClearHistory,
                    onConfirm = viewModel::confirmClearHistory
                )
            }

            if (showConnectivityPrompt && !connectivityStatus.isReadyForSharing) {
                ConnectivityPromptDialog(
                    connectivityStatus = connectivityStatus,
                    strings = strings,
                    selectedTab = selectedTab,
                    onEnableWifi = { NetworkUtils.openWifiEnablePanel(context) },
                    onEnableHotspot = { NetworkUtils.openHotspotSettings(context) },
                    onDismiss = viewModel::dismissConnectivityPrompt
                )
            }

            if (showTextShareDialog) {
                val clipText = remember(showTextShareDialog) { readFromClipboard(context) }
                TextShareDialog(
                    strings = strings,
                    nearbyDevices = nearbyDevices,
                    clipboardText = clipText,
                    onDismiss = viewModel::closeTextShareDialog,
                    onOpenManualConnect = viewModel::openManualConnectDialog,
                    onSendText = viewModel::sendQuickText
                )
            }

            receivedTextMessage?.let { textMsg ->
                ReceivedTextDialog(
                    message = textMsg,
                    strings = strings,
                    onCopyText = { copied ->
                        copyToClipboard(context, copied)
                        viewModel.showMessage(strings.textCopiedNotice)
                    },
                    onOpenUrl = { url ->
                        if (url.startsWith("http://", ignoreCase = true) ||
                            url.startsWith("https://", ignoreCase = true)
                        ) {
                            runCatching {
                                val intent = Intent(Intent.ACTION_VIEW, url.toUri()).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                            }
                        }
                    },
                    onDismiss = viewModel::dismissReceivedTextMessage
                )
            }

            transferCompleteSummary?.let { summary ->
                TransferCompleteDialog(
                    summary = summary,
                    strings = strings,
                    onViewHistory = viewModel::openHistoryFromSummary,
                    onDismiss = viewModel::dismissTransferCompleteSummary,
                    onRetryFailed = { viewModel.retryFailedFilesFromSummary(summary) }
                )
            }

            inspectedEntry?.let { entry ->
                FileDetailsDialog(
                    entry = entry,
                    strings = strings,
                    isGujarati = isGujarati,
                    onOpen = {
                        inspectedEntry = null
                        val opened = openReceivedFile(context, entry)
                        if (!opened) {
                            viewModel.showMessage(strings.fileUnavailable)
                        }
                    },
                    onShare = {
                        inspectedEntry = null
                        viewModel.shareHistoryFile(entry)
                    },
                    onRequestRename = {
                        inspectedEntry = null
                        renameTargetEntry = entry
                    },
                    onRequestDeleteFile = {
                        inspectedEntry = null
                        deleteFileTargetEntry = entry
                    },
                    onDismiss = { inspectedEntry = null }
                )
            }

            renameTargetEntry?.let { entry ->
                RenameFileDialog(
                    entry = entry,
                    strings = strings,
                    onDismiss = { renameTargetEntry = null },
                    onConfirm = { newName ->
                        renameTargetEntry = null
                        viewModel.renameHistoryFile(entry, newName)
                    }
                )
            }

            deleteFileTargetEntry?.let { entry ->
                DeleteFileConfirmDialog(
                    entry = entry,
                    strings = strings,
                    onDismiss = { deleteFileTargetEntry = null },
                    onConfirm = {
                        deleteFileTargetEntry = null
                        viewModel.deleteHistoryLocalFile(entry)
                    }
                )
            }

            AnimatedVisibility(
                visible = showLaunchSplash,
                exit = fadeOut(animationSpec = tween(380)) +
                    scaleOut(targetScale = 1.06f, animationSpec = tween(380))
            ) {
                LaunchSplashOverlay(
                    appTitle = strings.appTitle,
                    isGujarati = isGujarati
                )
            }
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("Fast Share Link", text))
}

private fun readFromClipboard(context: Context): String? {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val clip = clipboard.primaryClip ?: return null
    if (clip.itemCount <= 0) return null
    return clip.getItemAt(0)?.coerceToText(context)?.toString()?.takeIf { it.isNotBlank() }
}

private fun openReceivedFile(context: Context, entry: TransferHistoryEntity): Boolean {
    val location = entry.localFilePath ?: return false
    if (location.startsWith("file://", ignoreCase = true)) return false
    return try {
        val uri = if (location.startsWith("content://")) {
            location.toUri()
        } else {
            val receivedRoot = File(context.filesDir, "ReceivedFiles")
            val partialRoot = File(receivedRoot, ".partial").canonicalPath
            val candidate = NetworkUtils.ensureFileInsideDir(receivedRoot, File(location))
            val canonicalCandidate = candidate.canonicalPath
            if (!candidate.exists() || !candidate.isFile ||
                canonicalCandidate == partialRoot ||
                canonicalCandidate.startsWith(partialRoot + File.separator)
            ) {
                return false
            }
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                candidate
            )
        }
        val resolvedMime = when {
            entry.mimeType.isNotBlank() &&
                !entry.mimeType.equals("application/octet-stream", ignoreCase = true) -> entry.mimeType
            else -> {
                val ext = entry.fileName.substringAfterLast('.', "").lowercase()
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
            }
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, resolvedMime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(intent, entry.fileName).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is android.app.Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(chooser)
        true
    } catch (_: Exception) {
        false
    }
}
