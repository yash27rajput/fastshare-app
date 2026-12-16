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
import com.example.ui.components.FloatingCurvedNavDock
import com.example.ui.components.ManualConnectDialog
import com.example.ui.components.PinEntryDialog
import com.example.ui.components.SettingsModalDialog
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingShareIntent(intent)
        setContent {
            FastShareApp(
                incomingSharedUris = pendingSharedUris,
                onConsumeIncomingSharedUris = { pendingSharedUris.value = emptyList() }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingShareIntent(intent)
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        val uris = extractSharedUris(intent)
        if (uris.isNotEmpty()) {
            pendingSharedUris.value = uris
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
    onConsumeIncomingSharedUris: () -> Unit = {}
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
    val showSettings by viewModel.showSettingsDialog.collectAsStateWithLifecycle()
    val showManualConnect by viewModel.showManualConnectDialog.collectAsStateWithLifecycle()
    val pinPromptDevice by viewModel.pinPromptDevice.collectAsStateWithLifecycle()
    val showClearHistory by viewModel.showClearHistoryDialog.collectAsStateWithLifecycle()
    val showConnectivityPrompt by viewModel.showConnectivityPrompt.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val transferCompleteSummary by viewModel.transferCompleteSummary.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    // Re-check real Wi-Fi / Hotspot state immediately whenever user returns from system settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshNetworkState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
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
                                        onEnableHotspot = { NetworkUtils.openHotspotSettings(context) }
                                    )

                                    ShareTab.SEND -> SendTabContent(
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
                                        onCancelTransfer = viewModel::cancelActiveTransfer
                                    )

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
                                        onRequestClearAll = viewModel::requestClearHistory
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
                    onSave = viewModel::saveSettings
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
                    onEnableWifi = { NetworkUtils.openWifiEnablePanel(context) },
                    onEnableHotspot = { NetworkUtils.openHotspotSettings(context) },
                    onDismiss = viewModel::dismissConnectivityPrompt
                )
            }

            transferCompleteSummary?.let { summary ->
                TransferCompleteDialog(
                    summary = summary,
                    strings = strings,
                    onViewHistory = viewModel::openHistoryFromSummary,
                    onDismiss = viewModel::dismissTransferCompleteSummary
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

private fun openReceivedFile(context: Context, entry: TransferHistoryEntity): Boolean {
    val location = entry.localFilePath ?: return false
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
