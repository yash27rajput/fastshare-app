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
import com.example.data.local.FastShareDatabase
import com.example.data.local.TransferHistoryEntity
import com.example.data.repository.SettingsRepository
import com.example.data.repository.TransferHistoryRepository
import com.example.model.ActiveTransferState
import com.example.model.HistoryFilter
import com.example.model.IncomingTransferRequest
import com.example.model.NearbyDevice
import com.example.model.SelectedFileItem
import com.example.model.ShareTab
import com.example.model.TransferDirection
import com.example.model.TransferStatus
import com.example.model.UserSettings
import com.example.model.stringsFor
import com.example.network.LocalShareClient
import com.example.network.LocalShareServer
import com.example.network.NetworkConnectivityStatus
import com.example.network.NetworkUtils
import com.example.network.NsdDiscoveryManager
import com.example.network.ParsedQrResult
import com.example.network.QrCodeUtils
import com.example.optimization.DeviceCapabilityDetector
import com.example.optimization.SmartPerformanceEngine
import com.example.service.TransferForegroundService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.SecureRandom

class FastShareViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "FastShareViewModel"
        private const val SERVICE_UPDATE_THROTTLE_MS = 450L
        private const val SESSION_STALE_RETENTION_MS = 24 * 60 * 60_000L
    }

    private val appContext = application.applicationContext
    private val secureRandom = SecureRandom()
    private val settingsRepository = SettingsRepository(appContext)
    private val database = FastShareDatabase.getInstance(appContext)
    private val historyRepository = TransferHistoryRepository(
        dao = database.transferHistoryDao(),
        sessionDao = database.transferSessionDao()
    )
    private val nsdManager = NsdDiscoveryManager(appContext)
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
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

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

    val nearbyDevices: StateFlow<List<NearbyDevice>> = combine(
        nsdManager.discoveredDevices,
        _manualDevices
    ) { nsdList, manualList ->
        val manualByIp = manualList.associateBy { it.ipAddress }
        val mergedNsd = nsdList.map { nsd ->
            val matchedManual = manualByIp[nsd.ipAddress]
            if (matchedManual?.prefilledPin != null) {
                nsd.copy(prefilledPin = matchedManual.prefilledPin)
            } else {
                nsd
            }
        }
        val nsdIps = mergedNsd.map { it.ipAddress }.toSet()
        mergedNsd + manualList.filterNot { it.ipAddress in nsdIps }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val isScanning: StateFlow<Boolean> = nsdManager.isScanning

    private val _selectedFiles = MutableStateFlow<List<SelectedFileItem>>(emptyList())
    val selectedFiles: StateFlow<List<SelectedFileItem>> = _selectedFiles.asStateFlow()

    private val _historyFilter = MutableStateFlow(HistoryFilter.ALL)
    val historyFilter: StateFlow<HistoryFilter> = _historyFilter.asStateFlow()

    private val _activeSend = MutableStateFlow<ActiveTransferState?>(null)

    private val _showSettingsDialog = MutableStateFlow(false)
    val showSettingsDialog: StateFlow<Boolean> = _showSettingsDialog.asStateFlow()

    private val _showQrHubDialog = MutableStateFlow(false)
    val showQrHubDialog: StateFlow<Boolean> = _showQrHubDialog.asStateFlow()

    private val _showQrHubWebMode = MutableStateFlow(false)
    val showQrHubWebMode: StateFlow<Boolean> = _showQrHubWebMode.asStateFlow()

    private val _showManualConnectDialog = MutableStateFlow(false)
    val showManualConnectDialog: StateFlow<Boolean> = _showManualConnectDialog.asStateFlow()

    private val _pinPromptDevice = MutableStateFlow<NearbyDevice?>(null)
    val pinPromptDevice: StateFlow<NearbyDevice?> = _pinPromptDevice.asStateFlow()

    private val _showClearHistoryDialog = MutableStateFlow(false)
    val showClearHistoryDialog: StateFlow<Boolean> = _showClearHistoryDialog.asStateFlow()

    private val _showConnectivityPrompt = MutableStateFlow(false)
    val showConnectivityPrompt: StateFlow<Boolean> = _showConnectivityPrompt.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val shareClient = LocalShareClient(
        context = appContext,
        performanceEngine = performanceEngine,
        isNetworkAvailable = {
            _connectivityStatus.value.isReadyForSharing || NetworkUtils.getLocalIpv4Address() != null
        }
    )

    private val sendLifecycleMutex = Mutex()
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
        onSessionUpdated = { session ->
            viewModelScope.launch(Dispatchers.IO) {
                historyRepository.saveTransferSession(session)
            }
        },
        onSessionRemoved = { transferId ->
            viewModelScope.launch(Dispatchers.IO) {
                historyRepository.removeTransferSession(transferId)
            }
        },
        onTransferCompleted = { entity ->
            viewModelScope.launch {
                historyRepository.recordTransfer(entity)
                val strings = stringsFor(settings.value.language)
                _snackbarMessage.value = if (entity.status == TransferStatus.DONE.name) {
                    "${strings.transferComplete}: ${entity.fileName}"
                } else {
                    "${strings.transferFailed}: ${entity.fileName}"
                }
            }
        }
    )

    val isReceivingActive: StateFlow<Boolean> = shareServer.isRunning
    val tcpPort: StateFlow<Int> = shareServer.tcpPort
    val httpPort: StateFlow<Int> = shareServer.httpPort
    val pendingIncomingRequest: StateFlow<IncomingTransferRequest?> = shareServer.pendingRequest

    val activeTransfer: StateFlow<ActiveTransferState?> = combine(
        shareServer.activeReceive,
        shareServer.activeWebSend,
        _activeSend
    ) { receive, webSend, send ->
        send ?: webSend ?: receive
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = null
    )

    init {
        registerNetworkObserver()
        TransferForegroundService.setCancelCallback { cancelActiveTransfer() }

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
                        TransferForegroundService.startOrUpdate(appContext, state)
                    }
                } else if (serviceActive) {
                    serviceActive = false
                    TransferForegroundService.stop(appContext)
                }
            }
        }

        // Run startup initialization off the main thread so the animated logo screen
        // renders immediately on frame 0 and transitions smoothly once everything is ready.
        viewModelScope.launch(Dispatchers.IO) {
            try {
                historyRepository.cleanupStaleSessions(
                    System.currentTimeMillis() - SESSION_STALE_RETENTION_MS
                )
                val initialSettings = runCatching { settingsRepository.settingsFlow.first() }
                    .getOrElse { settings.value }
                val ip = NetworkUtils.getLocalIpv4Address()
                val status = NetworkUtils.getConnectivityStatus(appContext, ip)
                _localIp.value = ip
                _connectivityStatus.value = status
                lastKnownIp = ip
                wasNetworkReady = status.isReadyForSharing
                startReceivingServer(initialSettings)
                nsdManager.startDiscovery()
            } finally {
                _isAppReady.value = true
            }
        }

        viewModelScope.launch {
            performanceEngine.initialize(
                autoOptimization = settings.value.autoOptimization,
                turboMode = settings.value.turboMode
            )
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
                            turboEnabled = turboMode
                        )
                    }
                }
        }

        viewModelScope.launch {
            while (isActive) {
                delay(6_000)
                refreshNetworkState(handleReconnect = true)
            }
        }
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
        if (tab == ShareTab.SEND && !isScanning.value) {
            nsdManager.startDiscovery()
        }
    }

    fun toggleLanguage() {
        viewModelScope.launch {
            settingsRepository.toggleLanguage(settings.value.language)
        }
    }

    fun openSettings() {
        _showSettingsDialog.value = true
    }

    fun closeSettings() {
        _showSettingsDialog.value = false
    }

    fun openQrHub(preferWebMode: Boolean = false) {
        refreshNetworkState()
        if (preferWebMode && !_connectivityStatus.value.isReadyForSharing) {
            _showConnectivityPrompt.value = true
            return
        }
        _showQrHubWebMode.value = preferWebMode
        _showQrHubDialog.value = true
    }

    fun closeQrHub() {
        _showQrHubDialog.value = false
        _showQrHubWebMode.value = false
    }

    fun openConnectivityPromptIfNeeded() {
        viewModelScope.launch(Dispatchers.IO) {
            val ip = NetworkUtils.getLocalIpv4Address()
            val status = NetworkUtils.getConnectivityStatus(appContext, ip)
            _localIp.value = ip
            _connectivityStatus.value = status
            _showConnectivityPrompt.value = !status.isReadyForSharing
        }
    }

    fun dismissConnectivityPrompt() {
        _showConnectivityPrompt.value = false
    }

    fun onQrCodeScanned(rawText: String) {
        val strings = stringsFor(settings.value.language)
        when (val parsed = QrCodeUtils.parseQrPayload(rawText)) {
            is ParsedQrResult.FastSharePeer -> {
                _showQrHubDialog.value = false
                val peer = parsed.device
                _manualDevices.value =
                    _manualDevices.value.filterNot { it.ipAddress == peer.ipAddress } + peer
                _selectedTab.value = ShareTab.SEND

                if (_selectedFiles.value.isNotEmpty() && !parsed.pin.isNullOrBlank()) {
                    sendSelectedFilesToDevice(peer, parsed.pin)
                } else {
                    _snackbarMessage.value = "${strings.qrPairedSuccess}: ${peer.name}"
                }
            }

            ParsedQrResult.Invalid -> {
                _snackbarMessage.value = strings.qrInvalidCode
            }
        }
    }

    fun decodeQrFromPickedImage(uri: Uri) {
        val strings = stringsFor(settings.value.language)
        viewModelScope.launch {
            val decoded = withContext(Dispatchers.IO) {
                QrCodeUtils.decodeFromImageUri(appContext, uri)
            }
            if (decoded.isNullOrBlank()) {
                _snackbarMessage.value = strings.qrNoCodeInImage
            } else {
                onQrCodeScanned(decoded)
            }
        }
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
            val liveFolderUri = settings.value.saveFolderUri
            val liveFolderPath = settings.value.saveFolderDisplayPath
            val merged = updated.copy(
                deviceName = updated.deviceName.trim().ifBlank { settingsRepository.getDefaultDeviceName() },
                saveFolderUri = liveFolderUri,
                saveFolderDisplayPath = liveFolderPath
            )
            settingsRepository.updateSettings(merged)
            _showSettingsDialog.value = false
        }
    }

    fun regeneratePin() {
        _sessionPin.value = generateRandomPin()
        // Immediately revoke all active Web Sharing sessions when PIN rotates
        shareServer.invalidateWebSessions()
        val strings = stringsFor(settings.value.language)
        _snackbarMessage.value = "${strings.newPinGenerated}: ${_sessionPin.value}"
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
                turboEnabled = currentSettings.turboMode
            )
        }
    }

    fun refreshNetworkState(handleReconnect: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            networkRecoveryMutex.withLock {
                val ip = NetworkUtils.getLocalIpv4Address()
                val status = NetworkUtils.getConnectivityStatus(appContext, ip)
                val prevReady = wasNetworkReady
                val prevIp = lastKnownIp
                val nowReady = status.isReadyForSharing

                _localIp.value = ip
                _connectivityStatus.value = status
                lastKnownIp = ip
                wasNetworkReady = nowReady

                if (nowReady) {
                    _showConnectivityPrompt.value = false
                }

                if (handleReconnect) {
                    val networkRecovered = !prevReady && nowReady
                    val ipChanged = nowReady && !ip.isNullOrBlank() && !prevIp.isNullOrBlank() && ip != prevIp
                    if (networkRecovered || ipChanged) {
                        Log.d(TAG, "Network restored/changed; restarting discovery and verifying server")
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
                                    turboEnabled = currentSettings.turboMode
                                )
                            }
                        }
                        nsdManager.restartDiscovery()
                    }
                }

                performanceEngine.refreshNow(
                    autoOptimization = settings.value.autoOptimization,
                    turboMode = settings.value.turboMode
                )
            }
        }
    }

    fun rescanNearbyDevices() {
        refreshNetworkState(handleReconnect = true)
        if (!_connectivityStatus.value.isReadyForSharing) {
            openConnectivityPromptIfNeeded()
            return
        }
        nsdManager.restartDiscovery()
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
        _manualDevices.value = _manualDevices.value.filterNot { it.ipAddress == cleanIp } + manualDevice
        _showManualConnectDialog.value = false

        if (_selectedFiles.value.isNotEmpty() && cleanPin != null) {
            sendSelectedFilesToDevice(manualDevice, cleanPin)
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
        if (!device.prefilledPin.isNullOrBlank() && device.prefilledPin.length == 4) {
            sendSelectedFilesToDevice(device, device.prefilledPin)
        } else {
            _pinPromptDevice.value = device
        }
    }

    fun dismissPinPrompt() {
        _pinPromptDevice.value = null
    }

    fun sendSelectedFilesToDevice(device: NearbyDevice, pin: String) {
        _pinPromptDevice.value = null
        val files = _selectedFiles.value.toList()
        val strings = stringsFor(settings.value.language)
        if (files.isEmpty()) {
            _snackbarMessage.value = strings.pickFileFirst
            return
        }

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
                if (previous != null && previous.isActive) {
                    shareClient.cancelActiveSend()
                    previous.cancelAndJoin()
                    _activeSend.value = null
                }

                activeSendSignature = requestSignature
                sendJob = viewModelScope.launch {
                    try {
                        var allDone = true
                        val myDeviceName = settings.value.deviceName.ifBlank {
                            settingsRepository.getDefaultDeviceName()
                        }
                        for (file in files) {
                            val result = shareClient.sendFile(
                                file = file,
                                targetIp = device.ipAddress,
                                targetPort = device.tcpPort,
                                targetName = device.name,
                                pin = pin,
                                senderName = myDeviceName,
                                turboMode = settings.value.turboMode,
                                onProgress = { progress -> _activeSend.value = progress }
                            )
                            val transferKey = if (result.transferId.isNotBlank()) {
                                "send:${result.transferId}:${file.sizeBytes}"
                            } else {
                                ""
                            }
                            historyRepository.recordTransfer(
                                TransferHistoryEntity(
                                    fileName = file.displayName,
                                    sizeBytes = file.sizeBytes.coerceAtLeast(result.bytesTransferred),
                                    speedBytesPerSec = result.speedBytesPerSec,
                                    direction = TransferDirection.SENT.name,
                                    status = result.status.name,
                                    peerName = device.name,
                                    peerIp = device.ipAddress,
                                    protocol = if (settings.value.turboMode) "TCP Turbo" else "TCP",
                                    localFilePath = null,
                                    mimeType = file.mimeType,
                                    transferKey = transferKey
                                )
                            )
                            if (result.status != TransferStatus.DONE) {
                                allDone = false
                                _snackbarMessage.value = when {
                                    result.status == TransferStatus.CANCELLED && result.errorReason == "REJECTED" ->
                                        strings.errorRejected
                                    result.status == TransferStatus.CANCELLED ->
                                        strings.statusCancelled
                                    result.errorReason == "INSUFFICIENT_STORAGE" ->
                                        strings.errorInsufficientStorage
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
                        if (allDone) {
                            _selectedFiles.value = emptyList()
                            _snackbarMessage.value = strings.transferComplete
                        }
                    } finally {
                        _activeSend.value = null
                        if (activeSendSignature == requestSignature) {
                            activeSendSignature = null
                        }
                    }
                }
            }
        }
    }

    fun cancelActiveTransfer() {
        shareClient.cancelActiveSend()
        sendJob?.cancel()
        sendJob = null
        activeSendSignature = null
        shareServer.cancelActiveTransfer()
        _activeSend.value = null
        TransferForegroundService.stop(appContext)
    }

    fun respondToIncomingRequest(requestId: String, accept: Boolean) {
        shareServer.respondToRequest(requestId, accept)
    }

    fun setHistoryFilter(filter: HistoryFilter) {
        _historyFilter.value = filter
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

    fun showMessage(message: String) {
        _snackbarMessage.value = message
    }

    fun clearMessage() {
        _snackbarMessage.value = null
    }

    override fun onCleared() {
        super.onCleared()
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
        nsdManager.release()
    }

    private fun buildTransferSignature(device: NearbyDevice, files: List<SelectedFileItem>): String {
        val fileSig = files.joinToString("|") { "${it.uri}:${it.sizeBytes}" }
        return "${device.ipAddress}:${device.tcpPort}::$fileSig"
    }

    private fun generateRandomPin(): String = (1000 + secureRandom.nextInt(9000)).toString()
}
