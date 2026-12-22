package com.example.viewmodel

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.FileCategory
import com.example.data.local.FileManagerHelper
import com.example.data.local.FileSortOrder
import com.example.data.local.SavedPeerEntity
import com.example.data.local.StorageStatus
import com.example.data.local.TransferHistoryEntity
import com.example.data.local.TransferSessionEntity
import com.example.data.repository.SettingsRepository
import com.example.data.repository.TransferHistoryRepository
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
import com.example.model.TransferCompleteSummary
import com.example.model.TransferDirection
import com.example.model.TransferStatus
import com.example.model.UserSettings
import com.example.model.stringsFor
import com.example.network.LanPeerDiscovery
import com.example.network.LocalShareClient
import com.example.network.LocalShareServer
import com.example.network.NetworkConnectivityStatus
import com.example.network.NetworkUtils
import com.example.network.NsdDiscoveryManager
import com.example.network.TransferBatchCompletion
import com.example.optimization.DeviceCapabilityDetector
import com.example.optimization.SmartPerformanceEngine
import com.example.reliability.DiagnosticCategory
import com.example.reliability.DiagnosticEvent
import com.example.reliability.DiagnosticSeverity
import com.example.reliability.FastShareDiagnostics
import com.example.service.TransferFeedbackHelper
import com.example.service.TransferForegroundService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.SecureRandom
import java.util.UUID

class FastShareViewModel @JvmOverloads constructor(
    application: Application,
    private val connectivityLookup: (Context) -> Pair<String?, NetworkConnectivityStatus> = { ctx ->
        val ip = NetworkUtils.getLocalIpv4Address()
        ip to NetworkUtils.getConnectivityStatus(ctx, ip)
    }
) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "FastShareViewModel"
        private const val SERVICE_UPDATE_THROTTLE_MS = 450L
        private const val SESSION_STALE_RETENTION_MS = 24 * 60 * 60_000L
        private const val RECEIVE_BATCH_SETTLE_MS = 6_000L
    }

    private data class ReceiveBatchAccumulator(
        val peerName: String,
        val expectedTotal: Int,
        val files: MutableList<CompletedTransferFile> = mutableListOf(),
        val speedSamples: MutableList<Long> = mutableListOf(),
        var settleJob: Job? = null
    )

    private val appContext = application.applicationContext
    private val secureRandom = SecureRandom()
    private val settingsRepository = SettingsRepository(appContext)
    private val historyRepository = TransferHistoryRepository.getInstance(appContext)
    private val nsdManager = NsdDiscoveryManager(appContext)
    private val lanDiscovery = LanPeerDiscovery(appContext)
    private val capabilityDetector = DeviceCapabilityDetector(appContext)
    private val performanceEngine = SmartPerformanceEngine(capabilityDetector)
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    val settings: StateFlow<UserSettings> = settingsRepository.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = UserSettings(deviceName = settingsRepository.getDefaultDeviceName())
    )

    val transferHistory: StateFlow<List<TransferHistoryEntity>> = historyRepository.historyFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    val savedPeers: StateFlow<List<SavedPeerEntity>> = historyRepository.savedPeersFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    val diagnosticEvents: StateFlow<List<DiagnosticEvent>> = FastShareDiagnostics.events

    private val _isAppReady = MutableStateFlow(false)
    val isAppReady: StateFlow<Boolean> = _isAppReady.asStateFlow()

    private val _selectedTab = MutableStateFlow(ShareTab.RECEIVE)
    val selectedTab: StateFlow<ShareTab> = _selectedTab.asStateFlow()

    private val _localIp = MutableStateFlow<String?>(null)
    val localIp: StateFlow<String?> = _localIp.asStateFlow()

    private val _connectivityStatus = MutableStateFlow(NetworkConnectivityStatus())
    val connectivityStatus: StateFlow<NetworkConnectivityStatus> = _connectivityStatus.asStateFlow()

    private val _sessionPin = MutableStateFlow(generateRandomPin())
    val sessionPin: StateFlow<String> = _sessionPin.asStateFlow()

    private val _manualDevices = MutableStateFlow<List<NearbyDevice>>(emptyList())
    private val _lockedPeer = MutableStateFlow<NearbyDevice?>(null)

    val nearbyDevices: StateFlow<List<NearbyDevice>> = _lockedPeer
        .map { peer -> if (peer == null) emptyList() else listOf(peer) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = emptyList()
        )

    val isScanning: StateFlow<Boolean> = combine(
        nsdManager.isScanning,
        lanDiscovery.isScanning
    ) { nsd, lan -> nsd || lan }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = false
    )

    private val _selectedFiles = MutableStateFlow<List<SelectedFileItem>>(emptyList())
    val selectedFiles: StateFlow<List<SelectedFileItem>> = _selectedFiles.asStateFlow()

    val duplicateFileNames: StateFlow<List<String>> = combine(
        _selectedFiles,
        transferHistory,
        _lockedPeer
    ) { files, history, peer ->
        FileManagerHelper.findDuplicateSelectedFiles(
            selectedFiles = files,
            history = history,
            direction = TransferDirection.SENT.name,
            peerIp = peer?.ipAddress
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    private val _historyFilter = MutableStateFlow(HistoryFilter.ALL)
    val historyFilter: StateFlow<HistoryFilter> = _historyFilter.asStateFlow()

    private val _historyCategory = MutableStateFlow(FileCategory.ALL)
    val historyCategory: StateFlow<FileCategory> = _historyCategory.asStateFlow()

    private val _historySortOrder = MutableStateFlow(FileSortOrder.DATE_DESC)
    val historySortOrder: StateFlow<FileSortOrder> = _historySortOrder.asStateFlow()

    private val _historySearchQuery = MutableStateFlow("")
    val historySearchQuery: StateFlow<String> = _historySearchQuery.asStateFlow()

    private val _storageStatus = MutableStateFlow(StorageStatus())
    val storageStatus: StateFlow<StorageStatus> = _storageStatus.asStateFlow()

    // Only flag low storage based on device free space for receiving;
    // picking large files to SEND does not require extra local free space.
    val isLowStorageForSelection: StateFlow<Boolean> = _storageStatus
        .map { it.isLowStorage }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = false
        )

    private val _resumableSessions = MutableStateFlow<List<TransferSessionEntity>>(emptyList())
    val resumableSessions: StateFlow<List<TransferSessionEntity>> = _resumableSessions.asStateFlow()

    private val _pausedTransfer = MutableStateFlow<PausedTransferState?>(null)
    val pausedTransfer: StateFlow<PausedTransferState?> = _pausedTransfer.asStateFlow()

    private val _isRouterIsolationLikely = MutableStateFlow(false)
    val isRouterIsolationLikely: StateFlow<Boolean> = _isRouterIsolationLikely.asStateFlow()

    private val _activeSend = MutableStateFlow<ActiveTransferState?>(null)

    private val _showSettingsDialog = MutableStateFlow(false)
    val showSettingsDialog: StateFlow<Boolean> = _showSettingsDialog.asStateFlow()

    private val _showManualConnectDialog = MutableStateFlow(false)
    val showManualConnectDialog: StateFlow<Boolean> = _showManualConnectDialog.asStateFlow()

    private val _showTextShareDialog = MutableStateFlow(false)
    val showTextShareDialog: StateFlow<Boolean> = _showTextShareDialog.asStateFlow()

    private val _receivedTextMessage = MutableStateFlow<ReceivedTextMessage?>(null)
    val receivedTextMessage: StateFlow<ReceivedTextMessage?> = _receivedTextMessage.asStateFlow()

    private val _pinPromptDevice = MutableStateFlow<NearbyDevice?>(null)
    val pinPromptDevice: StateFlow<NearbyDevice?> = _pinPromptDevice.asStateFlow()

    private val _showClearHistoryDialog = MutableStateFlow(false)
    val showClearHistoryDialog: StateFlow<Boolean> = _showClearHistoryDialog.asStateFlow()

    private val _showConnectivityPrompt = MutableStateFlow(false)
    val showConnectivityPrompt: StateFlow<Boolean> = _showConnectivityPrompt.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _transferCompleteSummary = MutableStateFlow<TransferCompleteSummary?>(null)
    val transferCompleteSummary: StateFlow<TransferCompleteSummary?> = _transferCompleteSummary.asStateFlow()

    private val shareClient = LocalShareClient(
        context = appContext,
        performanceEngine = performanceEngine,
        isNetworkAvailable = {
            _connectivityStatus.value.isReadyForSharing || NetworkUtils.getLocalIpv4Address() != null
        }
    )

    private val sendLifecycleMutex = Mutex()
    private val receiveBatchMutex = Mutex()
    private val pendingReceiveBatches = mutableMapOf<String, ReceiveBatchAccumulator>()
    private val networkRecoveryMutex = Mutex()
    private var sendJob: Job? = null

    @Volatile
    private var activeSendSignature: String? = null

    @Volatile
    private var userWantsReceiving: Boolean = true

    @Volatile
    private var lastKnownIp: String? = null

    @Volatile
    private var wasNetworkReady: Boolean = false

    @Volatile
    private var connectivityPromptDismissed: Boolean = false

    @Volatile
    private var isAppInForeground: Boolean = true

    @Volatile
    private var installId: String = ""

    private var rescanJob: Job? = null
    private var networkCallbackRegistered = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            refreshNetworkState(handleReconnect = true)
        }

        override fun onLost(network: Network) {
            refreshNetworkState(handleReconnect = true)
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            refreshNetworkState(handleReconnect = true)
        }
    }

    private val shareServer = LocalShareServer(
        context = appContext,
        scope = viewModelScope,
        performanceEngine = performanceEngine,
        getPin = { _sessionPin.value },
        getDeviceName = { settings.value.deviceName.ifBlank { settingsRepository.getDefaultDeviceName() } },
        isAutoAccept = { settings.value.autoAccept },
        isTurboMode = { settings.value.turboMode },
        getSaveFolderUri = { settings.value.saveFolderUri },
        getSharedFiles = { _selectedFiles.value },
        isTrustedSender = { senderName, senderIp -> isDeviceTrusted(senderName, senderIp) },
        getResumableSessionIds = { _resumableSessions.value.map { it.transferId }.toSet() },
        onSessionUpdated = { session ->
            viewModelScope.launch(Dispatchers.IO) {
                historyRepository.saveTransferSession(session)
            }
        },
        onSessionProgressUpdated = { transferId, bytes, updatedAt ->
            viewModelScope.launch(Dispatchers.IO) {
                historyRepository.updateTransferSessionProgress(transferId, bytes, updatedAt)
            }
        },
        onSessionRemoved = { transferId ->
            viewModelScope.launch(Dispatchers.IO) {
                historyRepository.removeTransferSession(transferId)
            }
        },
        onTransferPathUpdated = { transferKey, savedPath ->
            viewModelScope.launch(Dispatchers.IO) {
                historyRepository.updateLocalFilePath(transferKey, savedPath)
            }
        },
        onBatchTransferCompleted = { completion ->
            if (completion.entity.status == TransferStatus.DONE.name &&
                !completion.isTextShare &&
                !completion.isWebDownload
            ) {
                handleReceivedBatchCompletion(completion)
                val senderIp = completion.entity.peerIp
                if (_lockedPeer.value == null &&
                    NetworkUtils.isValidIpv4(senderIp) &&
                    senderIp != "127.0.0.1"
                ) {
                    viewModelScope.launch(Dispatchers.IO) {
                        val probed = lanDiscovery.probeSingleHost(senderIp, LocalShareServer.PREFERRED_HTTP_PORT)
                        if (probed != null && _lockedPeer.value == null) {
                            _lockedPeer.value = probed
                            nsdManager.stopDiscovery()
                            lanDiscovery.stop()
                        }
                    }
                }
            }
        },
        onTextMessageReceived = { message ->
            _receivedTextMessage.value = message
            val isGujarati = settings.value.language == AppLanguage.GUJARATI
            TransferForegroundService.showTextNotification(
                context = appContext,
                senderName = message.senderName,
                textPreview = message.text,
                isGujarati = isGujarati
            )
            TransferFeedbackHelper.playTransferCompleteAlert(
                context = appContext,
                enabled = settings.value.feedbackAlertsEnabled
            )
        },
        onTransferCompleted = { entity ->
            viewModelScope.launch(Dispatchers.IO) {
                historyRepository.recordTransfer(entity)
                if (entity.status != TransferStatus.DONE.name) {
                    val strings = stringsFor(settings.value.language)
                    _snackbarMessage.value = "${strings.transferFailed}: ${entity.fileName}"
                }
            }
        }
    )

    val isReceivingActive: StateFlow<Boolean> = shareServer.isRunning
    val tcpPort: StateFlow<Int> = shareServer.tcpPort
    val httpPort: StateFlow<Int> = shareServer.httpPort
    val pendingIncomingRequest: StateFlow<IncomingTransferRequest?> = shareServer.pendingRequest

    @OptIn(ExperimentalCoroutinesApi::class)
    val activeTransfer: StateFlow<ActiveTransferState?> = combine(
        shareServer.activeReceive,
        shareServer.activeWebSend,
        _activeSend
    ) { receive, webSend, send ->
        send ?: webSend ?: receive
    }.transformLatest { state ->
        emit(state)
        if (state != null && state.speedBytesPerSec > 0L && state.transferredBytes < state.totalBytes) {
            val baseSpeed = state.speedBytesPerSec
            var stalledMs = 0L
            while (stalledMs < 12_000L) {
                val waitStep = if (stalledMs == 0L) 3_000L else 1_000L
                delay(waitStep)
                stalledMs += waitStep
                val decayed = if (stalledMs >= 12_000L) {
                    0L
                } else {
                    ((baseSpeed * 2_500L) / stalledMs).coerceAtLeast(1L)
                }
                emit(state.copy(speedBytesPerSec = decayed))
            }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = null
    )

    init {
        registerNetworkObserver()
        TransferForegroundService.setCancelCallback { cancelActiveTransfer() }

        // Alert gently with vibration/chime whenever a manual incoming transfer request arrives
        viewModelScope.launch {
            var lastRequestId: String? = null
            pendingIncomingRequest.collect { req ->
                val newId = req?.requestId
                if (newId != null && newId != lastRequestId) {
                    TransferFeedbackHelper.playIncomingRequestAlert(
                        context = appContext,
                        enabled = settings.value.feedbackAlertsEnabled
                    )
                }
                lastRequestId = newId
            }
        }

        // Keep Foreground Service & WakeLock strictly synchronized with active transfer state
        viewModelScope.launch {
            var lastServiceUpdateMs = 0L
            var serviceActive = false
            activeTransfer.collect { state ->
                if (state != null) {
                    val now = System.currentTimeMillis()
                    if (!serviceActive || now - lastServiceUpdateMs >= SERVICE_UPDATE_THROTTLE_MS ||
                        state.transferredBytes >= state.totalBytes
                    ) {
                        lastServiceUpdateMs = now
                        serviceActive = true
                        val isGujarati = settings.value.language == AppLanguage.GUJARATI
                        TransferForegroundService.startOrUpdate(appContext, state, isGujarati = isGujarati)
                    }
                } else if (serviceActive) {
                    serviceActive = false
                    TransferForegroundService.stop(appContext)
                }
            }
        }

        // Strict single-device lock: connect to the first discovered peer and immediately stop
        // scanning for other devices until the user explicitly taps Refresh (or disconnects).
        viewModelScope.launch {
            combine(
                nsdManager.discoveredDevices,
                lanDiscovery.discoveredDevices,
                _manualDevices,
                activeTransfer
            ) { nsdList, lanList, manualList, transfer ->
                QuadrupleDiscovery(nsdList, lanList, manualList, transfer != null)
            }.collect { (nsdList, lanList, manualList, isTransferring) ->
                val currentLocked = _lockedPeer.value
                if (currentLocked == null) {
                    val candidate = pickSingleCandidate(nsdList, lanList, manualList)
                    if (candidate != null) {
                        _lockedPeer.value = candidate
                        nsdManager.stopDiscovery()
                        lanDiscovery.stop()
                    }
                } else {
                    val sameIpLan = lanList.firstOrNull { it.ipAddress == currentLocked.ipAddress }
                    val sameIpNsd = nsdList.firstOrNull { it.ipAddress == currentLocked.ipAddress }
                    val enriched = mergeSinglePeerMetadata(currentLocked, sameIpNsd, sameIpLan)
                    if (enriched != currentLocked) {
                        _lockedPeer.value = enriched
                    }
                    if (isScanning.value) {
                        nsdManager.stopDiscovery()
                        lanDiscovery.stop()
                    }
                }
                if (isTransferring && isScanning.value) {
                    nsdManager.stopDiscovery()
                    lanDiscovery.stop()
                }
            }
        }

        // Run startup initialization off the main thread so the animated logo screen
        // renders immediately on frame 0 and transitions smoothly once everything is ready.
        viewModelScope.launch(Dispatchers.IO) {
            try {
                installId = runCatching { settingsRepository.getOrCreateInstallId() }.getOrDefault("")
                historyRepository.cleanupStaleSessions(
                    System.currentTimeMillis() - SESSION_STALE_RETENTION_MS
                )
                val resumable = historyRepository.getResumableSessions()
                _resumableSessions.value = resumable
                FileManagerHelper.cleanupStalePartialsOnStartup(
                    context = appContext,
                    activeTransferIds = resumable.map { it.transferId }.toSet()
                )
                _storageStatus.value = FileManagerHelper.getStorageStatus(appContext)

                runCatching { settingsRepository.verifyAndPruneSaveFolderPermission() }
                val initialSettings = runCatching { settingsRepository.settingsFlow.first() }
                    .getOrElse { settings.value }
                runCatching {
                    performanceEngine.initialize(
                        autoOptimization = initialSettings.autoOptimization,
                        turboMode = initialSettings.turboMode
                    )
                }
                val (ip, status) = connectivityLookup(appContext)
                _localIp.value = ip
                _connectivityStatus.value = status
                lastKnownIp = ip
                wasNetworkReady = status.isReadyForSharing
                if (!status.isReadyForSharing && !connectivityPromptDismissed) {
                    _showConnectivityPrompt.value = true
                }
                startReceivingServer(initialSettings)
                if (_lockedPeer.value == null) {
                    nsdManager.startDiscovery()
                    if (status.isReadyForSharing) {
                        launch {
                            lanDiscovery.scanIfNeeded(forceFullScan = true, stopOnFirstPeer = true)
                            _isRouterIsolationLikely.value = lanDiscovery.isLikelyRouterIsolation()
                        }
                    }
                }
                FastShareDiagnostics.record(
                    DiagnosticCategory.RECOVERY,
                    DiagnosticSeverity.INFO,
                    "APP_READY",
                    "Startup ready (wifi=${status.isWifiConnected}, hotspot=${status.isHotspotActive}, resumable=${resumable.size})"
                )
            } finally {
                _isAppReady.value = true
            }
        }

        // Persist discovered peers into saved device history for fast reconnection (Module B3)
        viewModelScope.launch(Dispatchers.IO) {
            nearbyDevices.collect { devices ->
                val trustedSet = settings.value.trustedDevices
                devices.forEach { dev ->
                    if (dev.name.isNotBlank() && NetworkUtils.isValidIpv4(dev.ipAddress)) {
                        historyRepository.recordSavedPeer(
                            SavedPeerEntity(
                                ipAddress = dev.ipAddress,
                                deviceName = dev.name,
                                deviceModel = dev.deviceModel,
                                tcpPort = dev.tcpPort,
                                httpPort = dev.httpPort,
                                protocolLabel = dev.protocolLabel,
                                isTrusted = trustedSet.any { it.equals(dev.name, ignoreCase = true) },
                                lastSeenAt = System.currentTimeMillis()
                            )
                        )
                    }
                }
                _isRouterIsolationLikely.value = if (devices.isNotEmpty()) false else lanDiscovery.isLikelyRouterIsolation()
            }
        }

        viewModelScope.launch {
            settings
                .map { Triple(it.deviceName, it.turboMode, it.autoOptimization) }
                .distinctUntilChanged()
                .drop(1)
                .collect { (deviceName, turboMode, autoOptimization) ->
                    performanceEngine.refreshNow(
                        autoOptimization = autoOptimization,
                        turboMode = turboMode
                    )
                    if (isReceivingActive.value && tcpPort.value > 0) {
                        nsdManager.registerService(
                            deviceName = deviceName.ifBlank { settingsRepository.getDefaultDeviceName() },
                            tcpPort = tcpPort.value,
                            httpPort = httpPort.value,
                            turboEnabled = turboMode,
                            localIpv4 = _localIp.value ?: NetworkUtils.getLocalIpv4Address()
                        )
                    }
                }
        }

        viewModelScope.launch {
            while (isActive) {
                delay(if (isAppInForeground || activeTransfer.value != null) 6_000L else 30_000L)
                if (isAppInForeground || activeTransfer.value != null) {
                    refreshNetworkState(handleReconnect = true)
                }
            }
        }
    }

    fun setAppInForeground(inForeground: Boolean) {
        isAppInForeground = inForeground
    }

    private fun registerNetworkObserver() {
        try {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .build()
            connectivityManager?.registerNetworkCallback(request, networkCallback)
            networkCallbackRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Unable to register NetworkCallback: ${e.javaClass.simpleName}")
            networkCallbackRegistered = false
        }
    }

    fun selectTab(tab: ShareTab) {
        _selectedTab.value = tab
        if (tab == ShareTab.SEND &&
            _lockedPeer.value == null &&
            !isScanning.value &&
            nearbyDevices.value.isEmpty() &&
            activeTransfer.value == null
        ) {
            nsdManager.startDiscovery()
            if (_connectivityStatus.value.isReadyForSharing) {
                viewModelScope.launch(Dispatchers.IO) {
                    lanDiscovery.scanIfNeeded(forceFullScan = false, stopOnFirstPeer = true)
                }
            }
        }
    }

    fun toggleLanguage() {
        viewModelScope.launch {
            settingsRepository.toggleLanguage()
        }
    }

    fun openSettings() {
        _showSettingsDialog.value = true
    }

    fun closeSettings() {
        _showSettingsDialog.value = false
    }

    fun openConnectivityPromptIfNeeded() {
        viewModelScope.launch(Dispatchers.IO) {
            val (ip, status) = connectivityLookup(appContext)
            _localIp.value = ip
            _connectivityStatus.value = status
            if (!status.isReadyForSharing) {
                connectivityPromptDismissed = false
                _showConnectivityPrompt.value = true
            } else {
                _showConnectivityPrompt.value = false
            }
        }
    }

    fun dismissConnectivityPrompt() {
        connectivityPromptDismissed = true
        _showConnectivityPrompt.value = false
    }

    fun onSaveFolderSelected(uri: Uri) {
        val displayPath = NetworkUtils.formatTreeUriDisplayPath(uri)
        viewModelScope.launch {
            settingsRepository.updateSaveFolder(uri.toString(), displayPath)
            val strings = stringsFor(settings.value.language)
            _snackbarMessage.value = "${strings.folderUpdated}: $displayPath"
        }
    }

    fun resetSaveFolderToDefault() {
        viewModelScope.launch {
            settingsRepository.updateSaveFolder(null, null)
            val strings = stringsFor(settings.value.language)
            _snackbarMessage.value = "${strings.folderUpdated}: ${strings.defaultSaveFolder}"
        }
    }

    fun saveSettings(updated: UserSettings) {
        viewModelScope.launch {
            val previousTrusted = settings.value.trustedDevices
            val normalizedDeviceName = SettingsRepository.normalizeDeviceName(updated.deviceName)
                .ifBlank { settingsRepository.getDefaultDeviceName() }
            val normalizedTrusted = SettingsRepository.deduplicateTrustedDevices(updated.trustedDevices)
            settingsRepository.updateCoreSettings(
                deviceName = normalizedDeviceName,
                language = updated.language,
                autoOptimization = updated.autoOptimization,
                turboMode = updated.turboMode,
                autoAccept = updated.autoAccept,
                themeMode = updated.themeMode,
                trustedDevices = normalizedTrusted,
                feedbackAlertsEnabled = updated.feedbackAlertsEnabled
            )
            val removed = previousTrusted.filter { prev ->
                normalizedTrusted.none { it.equals(prev, ignoreCase = true) }
            }
            val added = normalizedTrusted.filter { cur ->
                previousTrusted.none { it.equals(cur, ignoreCase = true) }
            }
            withContext(Dispatchers.IO) {
                removed.forEach { name -> historyRepository.setSavedPeerTrusted(name, trusted = false) }
                added.forEach { name -> historyRepository.setSavedPeerTrusted(name, trusted = true) }
            }
            _showSettingsDialog.value = false
        }
    }

    fun regeneratePin() {
        _sessionPin.value = generateRandomPin()
        // Immediately revoke all active Web Sharing sessions when PIN rotates
        shareServer.invalidateWebSessions()
        val strings = stringsFor(settings.value.language)
        // Do not include the raw PIN in snackbar/accessibility announcements
        _snackbarMessage.value = strings.newPinGenerated
    }

    fun toggleReceiving() {
        val currentlyActive = isReceivingActive.value
        userWantsReceiving = !currentlyActive
        if (!currentlyActive && !_connectivityStatus.value.isReadyForSharing) {
            openConnectivityPromptIfNeeded()
        }
        viewModelScope.launch(Dispatchers.IO) {
            if (currentlyActive) {
                shareServer.stop()
                nsdManager.unregisterService()
            } else {
                startReceivingServer()
            }
        }
    }

    private fun startReceivingServer(currentSettings: UserSettings = settings.value) {
        val (tcp, http) = shareServer.start()
        if (tcp > 0) {
            nsdManager.registerService(
                deviceName = currentSettings.deviceName.ifBlank { settingsRepository.getDefaultDeviceName() },
                tcpPort = tcp,
                httpPort = http,
                turboEnabled = currentSettings.turboMode,
                localIpv4 = _localIp.value ?: NetworkUtils.getLocalIpv4Address()
            )
        }
    }

    fun refreshNetworkState(handleReconnect: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            networkRecoveryMutex.withLock {
                val (ip, status) = connectivityLookup(appContext)
                val prevReady = wasNetworkReady
                val prevIp = lastKnownIp
                val nowReady = status.isReadyForSharing

                _localIp.value = ip
                _connectivityStatus.value = status
                lastKnownIp = ip
                wasNetworkReady = nowReady

                if (nowReady) {
                    connectivityPromptDismissed = false
                    _showConnectivityPrompt.value = false
                } else {
                    if (prevReady) {
                        connectivityPromptDismissed = false
                    }
                    if (!connectivityPromptDismissed) {
                        _showConnectivityPrompt.value = true
                    }
                }

                if (handleReconnect) {
                    val networkRecovered = !prevReady && nowReady
                    val ipChanged = nowReady && !ip.isNullOrBlank() && !prevIp.isNullOrBlank() && ip != prevIp
                    val ipNewlyAssigned = nowReady && !ip.isNullOrBlank() && prevIp.isNullOrBlank()
                    val isLocked = _lockedPeer.value != null
                    if (networkRecovered || ipChanged || ipNewlyAssigned) {
                        Log.d(TAG, "Network restored/changed; verifying server (locked=$isLocked)")
                        val currentSettings = settings.value
                        if (userWantsReceiving) {
                            if (!shareServer.isHealthy()) {
                                startReceivingServer(currentSettings)
                            } else if (tcpPort.value > 0) {
                                nsdManager.registerService(
                                    deviceName = currentSettings.deviceName.ifBlank {
                                        settingsRepository.getDefaultDeviceName()
                                    },
                                    tcpPort = tcpPort.value,
                                    httpPort = httpPort.value,
                                    turboEnabled = currentSettings.turboMode,
                                    localIpv4 = ip ?: NetworkUtils.getLocalIpv4Address()
                                )
                            }
                        }
                        if (!isLocked && nearbyDevices.value.isEmpty() && activeTransfer.value == null) {
                            nsdManager.restartDiscovery()
                            lanDiscovery.scanNow(forceFullScan = true, stopOnFirstPeer = true)
                        }
                        performanceEngine.refreshNow(
                            autoOptimization = currentSettings.autoOptimization,
                            turboMode = currentSettings.turboMode
                        )
                    } else if (nowReady && activeTransfer.value == null) {
                        if (!isLocked && nearbyDevices.value.isEmpty()) {
                            if (!nsdManager.isScanning.value) {
                                nsdManager.startDiscovery()
                            }
                            lanDiscovery.scanIfNeeded(forceFullScan = false, stopOnFirstPeer = true)
                        }
                    } else if (!nowReady) {
                        nsdManager.clearDiscovered()
                        lanDiscovery.clear()
                        _manualDevices.value = emptyList()
                        _lockedPeer.value = null
                    }
                }
            }
        }
    }

    fun rescanNearbyDevices() {
        if (activeTransfer.value != null) {
            return
        }
        rescanJob?.cancel()
        val hadLockedPeer = _lockedPeer.value != null
        nsdManager.clearDiscovered()
        lanDiscovery.clear()
        _manualDevices.value = emptyList()
        _lockedPeer.value = null
        rescanJob = viewModelScope.launch(Dispatchers.IO) {
            val (ip, status) = connectivityLookup(appContext)
            _localIp.value = ip
            _connectivityStatus.value = status
            lastKnownIp = ip
            wasNetworkReady = status.isReadyForSharing
            if (!status.isReadyForSharing) {
                connectivityPromptDismissed = false
                _showConnectivityPrompt.value = true
                return@launch
            }
            if (hadLockedPeer) {
                _snackbarMessage.value = stringsFor(settings.value.language).rescaningDevicesNotice
            }
            nsdManager.restartDiscovery()
            lanDiscovery.scanNow(forceFullScan = true, stopOnFirstPeer = true)
            _isRouterIsolationLikely.value = lanDiscovery.isLikelyRouterIsolation()
        }
    }

    fun onFilesPicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val resolved = withContext(Dispatchers.IO) {
                uris.mapNotNull { NetworkUtils.resolveSelectedFile(appContext, it) }
            }
            val existingUris = _selectedFiles.value.map { it.uri }.toSet()
            _selectedFiles.value = _selectedFiles.value + resolved.filterNot { it.uri in existingUris }
        }
    }

    fun onFolderPickedForSending(treeUri: Uri) {
        viewModelScope.launch {
            val strings = stringsFor(settings.value.language)
            val result = withContext(Dispatchers.IO) {
                NetworkUtils.resolveFolderFilesWithStatus(appContext, treeUri)
            }
            if (result.files.isEmpty()) {
                _snackbarMessage.value = strings.folderEmptyNotice
                return@launch
            }
            val existingUris = _selectedFiles.value.map { it.uri }.toSet()
            val added = result.files.filterNot { it.uri in existingUris }
            _selectedFiles.value = _selectedFiles.value + added
            val suffix = if (result.truncated) " ${strings.folderTruncatedNotice}" else ""
            _snackbarMessage.value = "${strings.folderFilesAddedPrefix} ${added.size}$suffix"
        }
    }

    fun onExternalFilesShared(uris: List<Uri>) {
        if (uris.isEmpty()) return
        selectTab(ShareTab.SEND)
        onFilesPicked(uris)
    }

    fun removeSelectedFile(uri: Uri) {
        _selectedFiles.value = _selectedFiles.value.filterNot { it.uri == uri }
    }

    fun clearSelectedFiles() {
        _selectedFiles.value = emptyList()
    }

    fun openManualConnectDialog() {
        if (!_connectivityStatus.value.isReadyForSharing) {
            openConnectivityPromptIfNeeded()
            return
        }
        _showManualConnectDialog.value = true
    }

    fun closeManualConnectDialog() {
        _showManualConnectDialog.value = false
    }

    fun addOrSendManualDevice(ip: String, portText: String, pin: String) {
        val strings = stringsFor(settings.value.language)
        val cleanIp = ip.trim()
        val port = portText.trim().toIntOrNull()
        if (!NetworkUtils.isValidIpv4(cleanIp) || port == null || port !in 1..65535) {
            _snackbarMessage.value = strings.invalidIpOrPort
            return
        }
        val cleanPin = pin.trim().filter(Char::isDigit).take(4).takeIf { it.length == 4 }
        val manualDevice = NearbyDevice(
            id = "manual-$cleanIp:$port",
            name = "Device ($cleanIp)",
            ipAddress = cleanIp,
            tcpPort = port,
            protocolLabel = "TCP Manual",
            turboSupported = true,
            prefilledPin = cleanPin
        )
        _manualDevices.value = listOf(manualDevice)
        _lockedPeer.value = manualDevice
        nsdManager.stopDiscovery()
        lanDiscovery.stop()
        _showManualConnectDialog.value = false

        if (_selectedFiles.value.isNotEmpty()) {
            sendSelectedFilesToDevice(manualDevice, cleanPin.orEmpty())
        }
    }

    fun requestSendToDevice(device: NearbyDevice) {
        val strings = stringsFor(settings.value.language)
        if (!_connectivityStatus.value.isReadyForSharing) {
            openConnectivityPromptIfNeeded()
            return
        }
        if (_selectedFiles.value.isEmpty()) {
            _snackbarMessage.value = strings.pickFileFirst
            return
        }
        _transferCompleteSummary.value = null
        // Send immediately without asking for a PIN when a peer device is found/connected
        sendSelectedFilesToDevice(device, device.prefilledPin.orEmpty())
    }

    fun dismissPinPrompt() {
        _pinPromptDevice.value = null
    }

    fun sendSelectedFilesToDevice(
        device: NearbyDevice,
        pin: String,
        overrideFiles: List<SelectedFileItem>? = null,
        resumeBatchId: String? = null,
        resumeCompletedOffset: Int = 0,
        resumeOriginalTotal: Int? = null,
        treatAsCustomBatch: Boolean? = null
    ) {
        _pinPromptDevice.value = null
        _transferCompleteSummary.value = null
        val isCustomBatch = treatAsCustomBatch ?: (overrideFiles != null)
        val files = overrideFiles ?: _selectedFiles.value.toList()
        val strings = stringsFor(settings.value.language)
        if (files.isEmpty()) {
            _snackbarMessage.value = strings.pickFileFirst
            return
        }
        _pausedTransfer.value = null

        val requestSignature = buildTransferSignature(device, files)
        // Duplicate transfer prevention: ignore duplicate send request while identical transfer is active
        if (sendJob?.isActive == true && activeSendSignature == requestSignature) {
            Log.d(TAG, "Ignoring duplicate active transfer request to ${device.ipAddress}")
            return
        }

        viewModelScope.launch {
            sendLifecycleMutex.withLock {
                // Properly close and await cleanup of any previous transfer before starting a new one
                val previous = sendJob
                if (previous != null) {
                    if (previous.isActive) {
                        shareClient.cancelActiveSend()
                    }
                    previous.cancelAndJoin()
                    _activeSend.value = null
                }

                activeSendSignature = requestSignature
                nsdManager.stopDiscovery()
                sendJob = viewModelScope.launch {
                    val currentJob = coroutineContext[Job]
                    try {
                        var allDone = true
                        val myDeviceName = settings.value.deviceName.ifBlank {
                            settingsRepository.getDefaultDeviceName()
                        }
                        val senderDeviceId = installId.ifBlank {
                            runCatching { settingsRepository.getOrCreateInstallId() }.getOrDefault("").also {
                                installId = it
                            }
                        }
                        val batchId = resumeBatchId?.takeIf { it.isNotBlank() }
                            ?: UUID.randomUUID().toString().replace("-", "").take(12)
                        val batchTotal = (resumeOriginalTotal ?: (resumeCompletedOffset + files.size)).coerceAtLeast(files.size)
                        val batchTotalBytes = files.sumOf { it.sizeBytes.coerceAtLeast(0L) }
                        val batchResults = mutableListOf<CompletedTransferFile>()
                        var totalSentBytes = 0L
                        val speedSamples = mutableListOf<Long>()

                        for ((index, file) in files.withIndex()) {
                            val batchIndex = (resumeCompletedOffset + index + 1).coerceIn(1, batchTotal)
                            // Immediately reflect the active 1-by-1 file queue item in UI before handshake completes
                            _activeSend.value = ActiveTransferState(
                                fileName = file.displayName,
                                peerName = device.name,
                                direction = TransferDirection.SENT,
                                transferredBytes = 0L,
                                totalBytes = file.sizeBytes,
                                speedBytesPerSec = 0L,
                                isTurbo = settings.value.turboMode,
                                currentFileIndex = batchIndex,
                                totalFiles = batchTotal
                            )
                            val result = shareClient.sendFile(
                                file = file,
                                targetIp = device.ipAddress,
                                targetPort = device.tcpPort,
                                targetName = device.name,
                                pin = pin,
                                senderName = myDeviceName,
                                senderDeviceId = senderDeviceId,
                                turboMode = settings.value.turboMode,
                                batchId = batchId,
                                batchIndex = batchIndex,
                                batchTotal = batchTotal,
                                batchTotalBytes = batchTotalBytes,
                                onProgress = { progress -> _activeSend.value = progress }
                            )
                            val uniqueSuffix = result.transferId.ifBlank { file.displayName.hashCode().toString() }
                            val transferKey = "send:$batchId:$batchIndex:$uniqueSuffix"
                            val finalSize = file.sizeBytes.coerceAtLeast(result.bytesTransferred)
                            withContext(Dispatchers.IO + NonCancellable) {
                                historyRepository.recordTransfer(
                                    TransferHistoryEntity(
                                        fileName = file.displayName,
                                        sizeBytes = finalSize,
                                        speedBytesPerSec = result.speedBytesPerSec,
                                        direction = TransferDirection.SENT.name,
                                        status = result.status.name,
                                        peerName = device.name,
                                        peerIp = device.ipAddress,
                                        protocol = if (settings.value.turboMode) "TCP Turbo" else "TCP",
                                        localFilePath = file.uri.toString(),
                                        mimeType = file.mimeType,
                                        transferKey = transferKey
                                    )
                                )
                            }
                            batchResults.add(
                                CompletedTransferFile(
                                    fileName = file.displayName,
                                    sizeBytes = finalSize,
                                    status = result.status,
                                    sourceUri = file.uri.toString(),
                                    mimeType = file.mimeType
                                )
                            )
                            if (result.status == TransferStatus.DONE) {
                                totalSentBytes += finalSize
                                if (result.speedBytesPerSec > 0L) {
                                    speedSamples.add(result.speedBytesPerSec)
                                }
                                if (result.transferId.isNotBlank()) {
                                    viewModelScope.launch(Dispatchers.IO) {
                                        historyRepository.removeTransferSession(result.transferId)
                                    }
                                }
                                // Drain completed file from queue immediately so user sees 1-by-1 progress
                                if (!isCustomBatch) {
                                    _selectedFiles.value = _selectedFiles.value.filterNot { it.uri == file.uri }
                                }
                            } else if (result.status == TransferStatus.PAUSED) {
                                allDone = false
                                val pausedCount = resumeCompletedOffset + index
                                _pausedTransfer.value = PausedTransferState(
                                    device = device,
                                    remainingFiles = files.drop(index),
                                    currentFileName = file.displayName,
                                    transferredBytes = result.bytesTransferred,
                                    totalBytes = file.sizeBytes,
                                    pin = pin,
                                    completedCount = pausedCount,
                                    totalFiles = batchTotal,
                                    batchId = batchId,
                                    isCustomBatch = isCustomBatch
                                )
                                if (result.transferId.isNotBlank()) {
                                    withContext(Dispatchers.IO + NonCancellable) {
                                        historyRepository.saveTransferSession(
                                            TransferSessionEntity(
                                                transferId = result.transferId,
                                                fileName = file.displayName,
                                                sizeBytes = file.sizeBytes,
                                                bytesTransferred = result.bytesTransferred,
                                                prefixBytes = 0L,
                                                prefixSha256 = "",
                                                partialFilePath = file.uri.toString(),
                                                peerIp = device.ipAddress,
                                                peerName = device.name,
                                                direction = TransferDirection.SENT.name,
                                                status = TransferStatus.PAUSED.name,
                                                updatedAt = System.currentTimeMillis()
                                            )
                                        )
                                        _resumableSessions.value = historyRepository.getResumableSessions()
                                    }
                                }
                                _snackbarMessage.value = "${strings.pausedTransferTitle}: ${file.displayName}"
                                FastShareDiagnostics.record(
                                    DiagnosticCategory.TRANSFER,
                                    DiagnosticSeverity.INFO,
                                    "SEND_PAUSED",
                                    "Paused ${file.displayName} at ${result.bytesTransferred}/${file.sizeBytes} bytes"
                                )
                                break
                            } else {
                                allDone = false
                                val isSingleFileReadError = result.errorReason == "Cannot read selected file" ||
                                    result.errorReason == "Permission denied for selected file"
                                if (isSingleFileReadError) {
                                    continue
                                }
                                _snackbarMessage.value = when {
                                    result.status == TransferStatus.CANCELLED && result.errorReason == "REJECTED" ->
                                        strings.errorRejected
                                    result.status == TransferStatus.CANCELLED ->
                                        strings.statusCancelled
                                    result.errorReason == "INSUFFICIENT_STORAGE" ->
                                        strings.errorInsufficientStorage
                                    result.errorReason == "INVALID_PIN" && pin.isBlank() -> {
                                        _pinPromptDevice.value = device
                                        strings.enterPinPrompt
                                    }
                                    result.errorReason == "INVALID_PIN" ->
                                        strings.errorInvalidPin
                                    result.errorReason == "INTEGRITY_MISMATCH" ->
                                        strings.errorIntegrityMismatch
                                    else ->
                                        "${strings.transferFailed}: ${result.errorReason ?: file.displayName}"
                                }
                                break
                            }
                        }

                        if (batchResults.any { it.status == TransferStatus.DONE }) {
                            val avgSpeed = if (speedSamples.isNotEmpty()) {
                                speedSamples.average().toLong()
                            } else {
                                0L
                            }
                            val summary = TransferCompleteSummary(
                                direction = TransferDirection.SENT,
                                peerName = device.name,
                                files = batchResults.toList(),
                                totalBytes = totalSentBytes,
                                averageSpeedBytesPerSec = avgSpeed,
                                peerIp = device.ipAddress,
                                targetDevice = device
                            )
                            publishTransferCompletionAlerts(summary)
                        }
                        if (allDone && !isCustomBatch) {
                            _selectedFiles.value = emptyList()
                        }
                    } finally {
                        if (sendJob === currentJob) {
                            _activeSend.value = null
                            sendJob = null
                        }
                        if (activeSendSignature == requestSignature) {
                            activeSendSignature = null
                        }
                        refreshStorageStatus()
                    }
                }
            }
        }
    }

    fun isDeviceTrusted(deviceName: String, deviceIp: String? = null): Boolean {
        val clean = SettingsRepository.normalizePeerName(deviceName)
        if (clean.isEmpty()) return false
        if (!deviceIp.isNullOrBlank()) {
            val peerMatch = savedPeers.value.firstOrNull { it.ipAddress == deviceIp }
            if (peerMatch != null) {
                return peerMatch.isTrusted
            }
        }
        return settings.value.trustedDevices.any { it.equals(clean, ignoreCase = true) }
    }

    fun toggleTrustedDevice(deviceName: String) {
        val clean = SettingsRepository.normalizePeerName(deviceName)
        if (clean.isEmpty()) return
        val currentlyTrusted = isDeviceTrusted(clean)
        viewModelScope.launch {
            settingsRepository.setTrustedDevice(clean, trusted = !currentlyTrusted)
            historyRepository.setSavedPeerTrusted(
                deviceName = clean,
                trusted = !currentlyTrusted,
                peerIp = _lockedPeer.value?.takeIf { it.name.equals(clean, ignoreCase = true) }?.ipAddress
            )
            val strings = stringsFor(settings.value.language)
            _snackbarMessage.value = if (!currentlyTrusted) {
                strings.trustedDeviceAddedNotice
            } else {
                strings.trustedDeviceRemovedNotice
            }
        }
    }

    fun removeTrustedDevice(deviceName: String) {
        val clean = SettingsRepository.normalizePeerName(deviceName)
        viewModelScope.launch {
            settingsRepository.setTrustedDevice(clean, trusted = false)
            historyRepository.setSavedPeerTrusted(clean, trusted = false)
            val strings = stringsFor(settings.value.language)
            _snackbarMessage.value = strings.trustedDeviceRemovedNotice
        }
    }

    fun removeSavedPeer(ipAddress: String) {
        viewModelScope.launch(Dispatchers.IO) {
            historyRepository.removeSavedPeer(ipAddress)
        }
    }

    fun clearDiagnostics() {
        FastShareDiagnostics.clear()
    }

    fun openTextShareDialog() {
        if (!_connectivityStatus.value.isReadyForSharing) {
            openConnectivityPromptIfNeeded()
            return
        }
        _showTextShareDialog.value = true
    }

    fun closeTextShareDialog() {
        _showTextShareDialog.value = false
    }

    fun dismissReceivedTextMessage() {
        _receivedTextMessage.value = null
    }

    fun sendQuickText(text: String, device: NearbyDevice) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        _showTextShareDialog.value = false
        viewModelScope.launch {
            val strings = stringsFor(settings.value.language)
            val myName = settings.value.deviceName.ifBlank { settingsRepository.getDefaultDeviceName() }
            val senderDeviceId = installId.ifBlank {
                runCatching { settingsRepository.getOrCreateInstallId() }.getOrDefault("").also {
                    installId = it
                }
            }
            val result = shareClient.sendText(
                text = clean,
                targetIp = device.ipAddress,
                targetPort = device.tcpPort,
                targetName = device.name,
                pin = device.prefilledPin.orEmpty(),
                senderName = myName,
                senderDeviceId = senderDeviceId
            )
            if (result.status == TransferStatus.DONE) {
                withContext(Dispatchers.IO) {
                    historyRepository.recordTransfer(
                        TransferHistoryEntity(
                            fileName = clean.lineSequence().firstOrNull().orEmpty().take(48).ifBlank { "SharedText.txt" },
                            sizeBytes = result.bytesTransferred,
                            speedBytesPerSec = result.speedBytesPerSec,
                            direction = TransferDirection.SENT.name,
                            status = TransferStatus.DONE.name,
                            peerName = device.name,
                            peerIp = device.ipAddress,
                            protocol = "Text",
                            localFilePath = null,
                            mimeType = "text/plain",
                            transferKey = "text:${System.currentTimeMillis()}"
                        )
                    )
                }
                _snackbarMessage.value = "${strings.textSentNotice} • ${device.name}"
                TransferFeedbackHelper.playTransferCompleteAlert(
                    context = appContext,
                    enabled = settings.value.feedbackAlertsEnabled
                )
            } else {
                _snackbarMessage.value = "${strings.transferFailed}: ${result.errorReason ?: device.name}"
            }
        }
    }

    fun retryFailedFilesFromSummary(summary: TransferCompleteSummary) {
        _transferCompleteSummary.value = null
        val failedUris = summary.files
            .filter { it.status != TransferStatus.DONE && !it.sourceUri.isNullOrBlank() }
            .mapNotNull { it.sourceUri }
        if (failedUris.isEmpty()) return

        val peerIp = summary.targetDevice?.ipAddress ?: summary.peerIp
        val targetDevice = summary.targetDevice
            ?: nearbyDevices.value.firstOrNull { peerIp != null && it.ipAddress == peerIp }
            ?: peerIp?.let { ip ->
                NearbyDevice(
                    id = "retry-$ip",
                    name = summary.peerName,
                    ipAddress = ip,
                    tcpPort = LocalShareServer.PREFERRED_TCP_PORT,
                    protocolLabel = "TCP"
                )
            }
        if (targetDevice == null) {
            val strings = stringsFor(settings.value.language)
            _snackbarMessage.value = strings.selectDeviceFirstNotice
            return
        }

        viewModelScope.launch {
            val strings = stringsFor(settings.value.language)
            val resolved = withContext(Dispatchers.IO) {
                failedUris.mapNotNull { raw ->
                    runCatching { Uri.parse(raw) }.getOrNull()?.let { NetworkUtils.resolveSelectedFile(appContext, it) }
                }
            }
            if (resolved.isEmpty()) {
                _snackbarMessage.value = strings.fileNoLongerAccessible
                return@launch
            }
            selectTab(ShareTab.SEND)
            sendSelectedFilesToDevice(
                device = targetDevice,
                pin = targetDevice.prefilledPin.orEmpty(),
                overrideFiles = resolved
            )
        }
    }

    fun retryHistoryEntry(entry: TransferHistoryEntity) {
        val strings = stringsFor(settings.value.language)
        if (!_connectivityStatus.value.isReadyForSharing) {
            openConnectivityPromptIfNeeded()
            return
        }
        val rawUri = entry.localFilePath
        if (rawUri.isNullOrBlank()) {
            _snackbarMessage.value = strings.fileNoLongerAccessible
            return
        }
        val targetDevice = nearbyDevices.value.firstOrNull { it.ipAddress == entry.peerIp }
            ?: if (NetworkUtils.isValidIpv4(entry.peerIp)) {
                NearbyDevice(
                    id = "retry-${entry.peerIp}",
                    name = entry.peerName.ifBlank { entry.peerIp },
                    ipAddress = entry.peerIp,
                    tcpPort = LocalShareServer.PREFERRED_TCP_PORT,
                    protocolLabel = "TCP"
                )
            } else {
                nearbyDevices.value.firstOrNull { it.name.equals(entry.peerName, ignoreCase = true) }
            }

        if (targetDevice == null) {
            _snackbarMessage.value = strings.selectDeviceFirstNotice
            return
        }

        viewModelScope.launch {
            val resolved = withContext(Dispatchers.IO) {
                runCatching { Uri.parse(rawUri) }.getOrNull()
                    ?.let { NetworkUtils.resolveSelectedFile(appContext, it) }
            }
            if (resolved == null) {
                _snackbarMessage.value = strings.fileNoLongerAccessible
                return@launch
            }
            selectTab(ShareTab.SEND)
            sendSelectedFilesToDevice(
                device = targetDevice,
                pin = targetDevice.prefilledPin.orEmpty(),
                overrideFiles = listOf(resolved)
            )
        }
    }

    fun pauseActiveTransfer() {
        shareClient.pauseActiveSend()
    }

    fun resumePausedTransfer() {
        val paused = _pausedTransfer.value ?: return
        _pausedTransfer.value = null
        sendSelectedFilesToDevice(
            device = paused.device,
            pin = paused.pin,
            overrideFiles = paused.remainingFiles,
            resumeBatchId = paused.batchId,
            resumeCompletedOffset = paused.completedCount,
            resumeOriginalTotal = paused.totalFiles,
            treatAsCustomBatch = paused.isCustomBatch
        )
    }

    fun discardPausedTransfer() {
        val paused = _pausedTransfer.value
        _pausedTransfer.value = null
        if (paused != null && paused.remainingFiles.isNotEmpty()) {
            val first = paused.remainingFiles.first()
            val txId = LocalShareClient.buildStableTransferId(
                first.displayName,
                first.sizeBytes,
                paused.device.ipAddress,
                installId
            )
            viewModelScope.launch(Dispatchers.IO) {
                historyRepository.removeTransferSession(txId)
                _resumableSessions.value = historyRepository.getResumableSessions()
            }
        }
    }

    fun cancelActiveTransfer() {
        _pausedTransfer.value = null
        shareClient.cancelActiveSend()
        sendJob?.cancel()
        activeSendSignature = null
        shareServer.cancelActiveTransfer()
        _activeSend.value = null
        TransferForegroundService.stop(appContext)
    }

    fun respondToIncomingRequest(requestId: String, accept: Boolean, trustDevice: Boolean = false) {
        val currentRequest = pendingIncomingRequest.value
        if (accept && trustDevice && currentRequest != null) {
            val senderName = SettingsRepository.normalizePeerName(currentRequest.senderName)
            if (senderName.isNotBlank()) {
                viewModelScope.launch {
                    settingsRepository.setTrustedDevice(senderName, trusted = true)
                    historyRepository.setSavedPeerTrusted(
                        deviceName = senderName,
                        trusted = true,
                        peerIp = currentRequest.senderIp
                    )
                }
            }
        }
        shareServer.respondToRequest(requestId, accept)
    }

    fun setHistoryFilter(filter: HistoryFilter) {
        _historyFilter.value = filter
    }

    fun setHistoryCategory(category: FileCategory) {
        _historyCategory.value = category
    }

    fun setHistorySortOrder(order: FileSortOrder) {
        _historySortOrder.value = order
    }

    fun setHistorySearchQuery(query: String) {
        _historySearchQuery.value = query.take(80)
    }

    fun refreshStorageStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            _storageStatus.value = FileManagerHelper.getStorageStatus(appContext)
        }
    }

    fun cleanupAppTempFiles() {
        viewModelScope.launch(Dispatchers.IO) {
            val resumableIds = historyRepository.getResumableSessions().map { it.transferId }.toSet()
            FileManagerHelper.cleanupAppTempFiles(
                context = appContext,
                activeTransferIds = resumableIds,
                retentionMs = 0L
            )
            _resumableSessions.value = historyRepository.getResumableSessions()
            _storageStatus.value = FileManagerHelper.getStorageStatus(appContext)
            val strings = stringsFor(settings.value.language)
            _snackbarMessage.value = strings.tempCleanedNotice
        }
    }

    fun shareHistoryFile(entry: TransferHistoryEntity) {
        val strings = stringsFor(settings.value.language)
        if (!FileManagerHelper.shareEntry(appContext, entry)) {
            _snackbarMessage.value = strings.fileMissingNotice
        }
    }

    fun renameHistoryFile(entry: TransferHistoryEntity, newName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val strings = stringsFor(settings.value.language)
            val result = FileManagerHelper.renameEntryFile(appContext, entry, newName)
            if (result.success) {
                val updatedMime = NetworkUtils.resolveMimeTypeForFileName(result.newName, null)
                    .takeIf { it != "application/octet-stream" } ?: entry.mimeType
                historyRepository.updateFileInfo(entry.id, result.newName, result.newPath, updatedMime)
                _snackbarMessage.value = "${strings.renameSuccessNotice}: ${result.newName}"
            } else {
                _snackbarMessage.value = result.errorReason ?: strings.renameFailedNotice
            }
        }
    }

    fun deleteHistoryLocalFile(entry: TransferHistoryEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val strings = stringsFor(settings.value.language)
            val deleted = FileManagerHelper.deleteEntryFile(appContext, entry)
            if (deleted) {
                historyRepository.deleteEntry(entry.id)
                _storageStatus.value = FileManagerHelper.getStorageStatus(appContext)
                _snackbarMessage.value = strings.deleteFileSuccessNotice
            } else {
                _snackbarMessage.value = strings.deleteFileFailedNotice
            }
        }
    }

    fun deleteHistoryItem(id: Long) {
        viewModelScope.launch {
            historyRepository.deleteEntry(id)
        }
    }

    fun requestClearHistory() {
        _showClearHistoryDialog.value = true
    }

    fun dismissClearHistory() {
        _showClearHistoryDialog.value = false
    }

    fun confirmClearHistory() {
        _showClearHistoryDialog.value = false
        viewModelScope.launch {
            historyRepository.clearHistory()
        }
    }

    fun dismissTransferCompleteSummary() {
        _transferCompleteSummary.value = null
    }

    fun openHistoryFromSummary() {
        _transferCompleteSummary.value = null
        selectTab(ShareTab.HISTORY)
    }

    private fun handleReceivedBatchCompletion(completion: TransferBatchCompletion) {
        val entity = completion.entity
        val direction = if (entity.direction == TransferDirection.SENT.name) {
            TransferDirection.SENT
        } else {
            TransferDirection.RECEIVED
        }
        val completedFile = CompletedTransferFile(
            fileName = entity.fileName,
            sizeBytes = entity.sizeBytes,
            status = TransferStatus.DONE,
            localFilePath = entity.localFilePath
        )

        if (completion.batchId.isBlank() || completion.batchTotal <= 1) {
            publishTransferCompletionAlerts(
                TransferCompleteSummary(
                    direction = direction,
                    peerName = entity.peerName,
                    files = listOf(completedFile),
                    totalBytes = entity.sizeBytes,
                    averageSpeedBytesPerSec = entity.speedBytesPerSec
                )
            )
            return
        }

        viewModelScope.launch {
            receiveBatchMutex.withLock {
                val acc = pendingReceiveBatches.getOrPut(completion.batchId) {
                    ReceiveBatchAccumulator(
                        peerName = entity.peerName,
                        expectedTotal = completion.batchTotal
                    )
                }
                acc.files.add(completedFile)
                if (entity.speedBytesPerSec > 0L) {
                    acc.speedSamples.add(entity.speedBytesPerSec)
                }
                acc.settleJob?.cancel()

                if (acc.files.size >= acc.expectedTotal || completion.batchIndex >= acc.expectedTotal) {
                    pendingReceiveBatches.remove(completion.batchId)
                    publishReceiveBatchSummary(acc)
                } else {
                    val batchIdKey = completion.batchId
                    acc.settleJob = viewModelScope.launch {
                        delay(RECEIVE_BATCH_SETTLE_MS)
                        receiveBatchMutex.withLock {
                            val pending = pendingReceiveBatches.remove(batchIdKey) ?: return@withLock
                            if (pending.files.isNotEmpty()) {
                                publishReceiveBatchSummary(pending)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun publishReceiveBatchSummary(acc: ReceiveBatchAccumulator) {
        val totalBytes = acc.files.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val avgSpeed = if (acc.speedSamples.isNotEmpty()) {
            acc.speedSamples.average().toLong()
        } else {
            0L
        }
        publishTransferCompletionAlerts(
            TransferCompleteSummary(
                direction = TransferDirection.RECEIVED,
                peerName = acc.peerName,
                files = acc.files.toList(),
                totalBytes = totalBytes,
                averageSpeedBytesPerSec = avgSpeed
            )
        )
    }

    private fun publishTransferCompletionAlerts(summary: TransferCompleteSummary) {
        _transferCompleteSummary.value = summary
        val isGujarati = settings.value.language == AppLanguage.GUJARATI
        val strings = stringsFor(settings.value.language)
        val count = summary.succeededCount
        val countLabel = when (summary.direction) {
            TransferDirection.SENT -> if (count == 1) strings.fileSentSummaryLabel else strings.filesSentSummaryLabel
            TransferDirection.RECEIVED -> if (count == 1) strings.fileReceivedSummaryLabel else strings.filesReceivedSummaryLabel
        }
        _snackbarMessage.value = "${strings.transferCompleteTitle}: $count $countLabel"
        TransferForegroundService.showCompletedNotification(
            context = appContext,
            summary = summary,
            isGujarati = isGujarati
        )
        TransferFeedbackHelper.playTransferCompleteAlert(
            context = appContext,
            enabled = settings.value.feedbackAlertsEnabled
        )
    }

    fun showMessage(message: String) {
        _snackbarMessage.value = message
    }

    fun clearMessage() {
        _snackbarMessage.value = null
    }

    override fun onCleared() {
        super.onCleared()
        pendingReceiveBatches.values.forEach { it.settleJob?.cancel() }
        pendingReceiveBatches.clear()
        TransferForegroundService.setCancelCallback(null)
        TransferForegroundService.stop(appContext)
        if (networkCallbackRegistered) {
            try {
                connectivityManager?.unregisterNetworkCallback(networkCallback)
            } catch (_: Exception) {
            }
        }
        cancelActiveTransfer()
        shareServer.stop()
        lanDiscovery.clear()
        nsdManager.release()
    }

    private fun pickSingleCandidate(
        nsdList: List<NearbyDevice>,
        lanList: List<NearbyDevice>,
        manualList: List<NearbyDevice>
    ): NearbyDevice? {
        val validNsd = nsdList.filter { NetworkUtils.isValidIpv4(it.ipAddress) }
        val validLan = lanList.filter { NetworkUtils.isValidIpv4(it.ipAddress) }
        if (manualList.isNotEmpty()) {
            val manual = manualList.first()
            return mergeSinglePeerMetadata(
                base = manual,
                nsd = validNsd.firstOrNull { it.ipAddress == manual.ipAddress },
                lan = validLan.firstOrNull { it.ipAddress == manual.ipAddress }
            )
        }
        val firstLan = validLan.firstOrNull()
        val firstNsd = validNsd.firstOrNull()
        return when {
            firstNsd != null && firstLan != null && firstNsd.ipAddress == firstLan.ipAddress ->
                mergeSinglePeerMetadata(firstNsd, firstNsd, firstLan)
            firstLan != null -> firstLan
            firstNsd != null -> firstNsd
            else -> null
        }
    }

    private fun mergeSinglePeerMetadata(
        base: NearbyDevice,
        nsd: NearbyDevice?,
        lan: NearbyDevice?
    ): NearbyDevice {
        var result = base
        if (nsd != null && nsd.ipAddress == result.ipAddress) {
            result = result.copy(
                name = result.name.ifBlank { nsd.name },
                deviceModel = result.deviceModel.ifBlank { nsd.deviceModel }
            )
        }
        if (lan != null && lan.ipAddress == result.ipAddress) {
            result = result.copy(
                name = lan.name.ifBlank { result.name },
                tcpPort = lan.tcpPort,
                httpPort = lan.httpPort,
                turboSupported = lan.turboSupported,
                deviceModel = lan.deviceModel.ifBlank { result.deviceModel }
            )
        }
        return result
    }

    private data class QuadrupleDiscovery(
        val nsdList: List<NearbyDevice>,
        val lanList: List<NearbyDevice>,
        val manualList: List<NearbyDevice>,
        val isTransferring: Boolean
    )

    private fun buildTransferSignature(device: NearbyDevice, files: List<SelectedFileItem>): String {
        val fileSig = files.joinToString("|") { "${it.uri}:${it.sizeBytes}" }
        return "${device.ipAddress}:${device.tcpPort}::$fileSig"
    }

    private fun generateRandomPin(): String = (1000 + secureRandom.nextInt(9000)).toString()
}
