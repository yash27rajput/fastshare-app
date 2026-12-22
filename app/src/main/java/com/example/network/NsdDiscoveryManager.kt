package com.example.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.example.model.NearbyDevice
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.Inet4Address
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class NsdDiscoveryManager(context: Context) {

    companion object {
        const val SERVICE_TYPE = "_fastshare._tcp."
        private const val SERVICE_PREFIX = "FastShare-"
        private const val MULTICAST_LOCK_TIMEOUT_MS = 60_000L
    }

    private val appContext = context.applicationContext
    private val nsdManager: NsdManager? =
        appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager: WifiManager? =
        appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val lockReleaseHandler = Handler(Looper.getMainLooper())
    private val multicastTimeoutRunnable = Runnable {
        synchronized(stateLock) {
            releaseMulticastLock()
        }
    }

    private val stateLock = Any()
    private var multicastLock: WifiManager.MulticastLock? = null
    @Volatile
    private var registrationListener: NsdManager.RegistrationListener? = null
    @Volatile
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    @Volatile
    private var registeredServiceName: String? = null

    private val discoveryGeneration = AtomicInteger(0)
    private val resolveQueue = ConcurrentLinkedQueue<NsdServiceInfo>()
    private val isResolving = AtomicBoolean(false)

    private val _discoveredDevices = MutableStateFlow<List<NearbyDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<NearbyDevice>> = _discoveredDevices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    fun registerService(
        deviceName: String,
        tcpPort: Int,
        httpPort: Int,
        turboEnabled: Boolean,
        localIpv4: String? = NetworkUtils.getLocalIpv4Address()
    ) {
        synchronized(stateLock) {
            unregisterServiceLocked()
            val manager = nsdManager ?: return
            if (tcpPort <= 0) return

            val asciiSlug = deviceName
                .filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }
                .take(20)
                .ifBlank { "Device" }
            val safeServiceName = "$SERVICE_PREFIX$asciiSlug-${tcpPort.coerceIn(1, 65535)}"
            val modelLabel = "${Build.MANUFACTURER.orEmpty()} ${Build.MODEL.orEmpty()}".trim().take(40)
            val advertisedIp = localIpv4?.let { NetworkUtils.normalizeRemoteIp(it) }
                ?.takeIf { NetworkUtils.isValidIpv4(it) && it != "127.0.0.1" }
            val serviceInfo = NsdServiceInfo().apply {
                serviceName = safeServiceName
                serviceType = SERVICE_TYPE
                port = tcpPort
                try {
                    setAttribute("name", deviceName.take(32))
                    setAttribute("http", httpPort.toString())
                    setAttribute("turbo", if (turboEnabled) "1" else "0")
                    if (advertisedIp != null) {
                        setAttribute("ip", advertisedIp)
                    }
                    if (modelLabel.isNotBlank()) {
                        setAttribute("model", modelLabel)
                    }
                } catch (_: Exception) {
                    // TXT attributes best-effort
                }
            }

            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) {
                    if (registrationListener === this) {
                        registeredServiceName = info.serviceName
                    }
                }

                override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                    if (registrationListener === this) {
                        registeredServiceName = null
                        registrationListener = null
                        com.example.reliability.FastShareDiagnostics.record(
                            com.example.reliability.DiagnosticCategory.CONNECTIVITY,
                            com.example.reliability.DiagnosticSeverity.WARN,
                            "NSD_REG_FAILED",
                            "NSD registration failed (code=$errorCode)"
                        )
                    }
                }

                override fun onServiceUnregistered(info: NsdServiceInfo) {
                    if (registrationListener === this) {
                        registeredServiceName = null
                    }
                }

                override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                    if (registrationListener === this) {
                        registeredServiceName = null
                    }
                }
            }

            registrationListener = listener
            try {
                manager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
            } catch (_: Exception) {
                registrationListener = null
                registeredServiceName = null
            }
        }
    }

    fun unregisterService() = synchronized(stateLock) {
        unregisterServiceLocked()
    }

    private fun unregisterServiceLocked() {
        val manager = nsdManager ?: return
        val listener = registrationListener ?: return
        registrationListener = null
        try {
            manager.unregisterService(listener)
        } catch (_: Exception) {
        }
        registeredServiceName = null
    }

    fun startDiscovery() {
        synchronized(stateLock) {
            stopDiscoveryLocked()
            val manager = nsdManager ?: return
            val generation = discoveryGeneration.incrementAndGet()
            acquireMulticastLock()

            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {
                    if (discoveryListener !== this || discoveryGeneration.get() != generation) return
                    _isScanning.value = true
                }

                override fun onServiceFound(service: NsdServiceInfo) {
                    if (discoveryListener !== this || discoveryGeneration.get() != generation) return
                    if (!service.serviceType.trimEnd('.').equals(SERVICE_TYPE.trimEnd('.'), ignoreCase = true)) return
                    if (service.serviceName == registeredServiceName) return
                    resolveQueue.offer(service)
                    drainResolveQueue(generation)
                }

                override fun onServiceLost(service: NsdServiceInfo) {
                    if (discoveryListener !== this || discoveryGeneration.get() != generation) return
                    _discoveredDevices.update { current ->
                        current.filterNot { it.id == service.serviceName }
                    }
                }

                override fun onDiscoveryStopped(serviceType: String) {
                    if (discoveryListener === this) {
                        _isScanning.value = false
                    }
                }

                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    synchronized(stateLock) {
                        if (discoveryListener === this) {
                            _isScanning.value = false
                            discoveryListener = null
                            releaseMulticastLock()
                        }
                    }
                    try {
                        manager.stopServiceDiscovery(this)
                    } catch (_: Exception) {
                    }
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                    if (discoveryListener === this) {
                        _isScanning.value = false
                    }
                }
            }

            discoveryListener = listener
            try {
                manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            } catch (_: Exception) {
                _isScanning.value = false
                discoveryListener = null
                releaseMulticastLock()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun drainResolveQueue(expectedGeneration: Int) {
        val manager = nsdManager ?: return
        if (discoveryGeneration.get() != expectedGeneration || discoveryListener == null) return
        if (!isResolving.compareAndSet(false, true)) return
        val next = resolveQueue.poll()
        if (next == null) {
            isResolving.set(false)
            return
        }

        try {
            manager.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    if (discoveryGeneration.get() == expectedGeneration) {
                        isResolving.set(false)
                        if (discoveryListener != null) {
                            drainResolveQueue(expectedGeneration)
                        }
                    }
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    try {
                        if (discoveryGeneration.get() != expectedGeneration || discoveryListener == null) return
                        val hostIp = extractPreferredIpv4(serviceInfo)
                        val localIps = NetworkUtils.getAllLocalIpv4Addresses()
                        if (!hostIp.isNullOrBlank() &&
                            NetworkUtils.isValidIpv4(hostIp) &&
                            hostIp !in localIps &&
                            serviceInfo.serviceName != registeredServiceName &&
                            serviceInfo.port > 0
                        ) {
                            val attrName = serviceInfo.attributes["name"]?.decodeToString()
                                ?.takeIf { it.isNotBlank() }
                                ?: serviceInfo.serviceName.removePrefix(SERVICE_PREFIX)
                            val httpPort = serviceInfo.attributes["http"]?.decodeToString()
                                ?.toIntOrNull() ?: LocalShareServer.PREFERRED_HTTP_PORT
                            val turbo = serviceInfo.attributes["turbo"]?.decodeToString() != "0"
                            val model = serviceInfo.attributes["model"]?.decodeToString()
                                ?.trim()?.take(48).orEmpty()

                            val device = NearbyDevice(
                                id = serviceInfo.serviceName,
                                name = attrName,
                                ipAddress = hostIp,
                                tcpPort = serviceInfo.port,
                                httpPort = httpPort,
                                protocolLabel = "NSD",
                                turboSupported = turbo,
                                deviceModel = model
                            )
                            _discoveredDevices.update { current ->
                                current.filterNot { it.id == device.id || it.ipAddress == device.ipAddress } + device
                            }
                        }
                    } finally {
                        if (discoveryGeneration.get() == expectedGeneration) {
                            isResolving.set(false)
                            if (discoveryListener != null) {
                                drainResolveQueue(expectedGeneration)
                            }
                        }
                    }
                }
            })
        } catch (_: Exception) {
            if (discoveryGeneration.get() == expectedGeneration) {
                isResolving.set(false)
            }
        }
    }

    @Suppress("DEPRECATION")
    internal fun extractPreferredIpv4(serviceInfo: NsdServiceInfo): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val v4 = serviceInfo.hostAddresses
                .firstOrNull { addr ->
                    addr is Inet4Address &&
                        !addr.isLoopbackAddress &&
                        NetworkUtils.isValidIpv4(addr.hostAddress.orEmpty())
                }
                ?.hostAddress
            if (!v4.isNullOrBlank()) return v4
        }
        val legacyHost = serviceInfo.host
        if (legacyHost is Inet4Address && !legacyHost.isLoopbackAddress) {
            val legacyIp = legacyHost.hostAddress?.let { NetworkUtils.normalizeRemoteIp(it) }
            if (!legacyIp.isNullOrBlank() && NetworkUtils.isValidIpv4(legacyIp)) {
                return legacyIp
            }
        }
        // Fallback for Android dual-stack / Hotspot devices where mDNS resolves only fe80:: link-local IPv6
        val txtIp = serviceInfo.attributes["ip"]
            ?.decodeToString()
            ?.let { NetworkUtils.normalizeRemoteIp(it) }
            ?.takeIf { NetworkUtils.isValidIpv4(it) && it != "127.0.0.1" }
        return txtIp
    }

    fun stopDiscovery() = synchronized(stateLock) {
        stopDiscoveryLocked()
    }

    private fun stopDiscoveryLocked() {
        discoveryGeneration.incrementAndGet()
        val manager = nsdManager
        val listener = discoveryListener
        discoveryListener = null
        resolveQueue.clear()
        isResolving.set(false)
        _isScanning.value = false
        if (manager != null && listener != null) {
            try {
                manager.stopServiceDiscovery(listener)
            } catch (_: Exception) {
            }
        }
        releaseMulticastLock()
    }

    fun clearDiscovered() = synchronized(stateLock) {
        stopDiscoveryLocked()
        _discoveredDevices.value = emptyList()
    }

    fun restartDiscovery() = synchronized(stateLock) {
        stopDiscoveryLocked()
        _discoveredDevices.value = emptyList()
        startDiscovery()
    }

    fun release() = synchronized(stateLock) {
        stopDiscoveryLocked()
        unregisterServiceLocked()
    }

    private fun acquireMulticastLock() {
        try {
            if (multicastLock == null) {
                multicastLock = wifiManager?.createMulticastLock("fast_share_nsd")?.apply {
                    setReferenceCounted(false)
                }
            }
            lockReleaseHandler.removeCallbacks(multicastTimeoutRunnable)
            multicastLock?.takeIf { !it.isHeld }?.acquire()
            lockReleaseHandler.postDelayed(multicastTimeoutRunnable, MULTICAST_LOCK_TIMEOUT_MS)
        } catch (_: Exception) {
        }
    }

    private fun releaseMulticastLock() {
        try {
            lockReleaseHandler.removeCallbacks(multicastTimeoutRunnable)
            multicastLock?.takeIf { it.isHeld }?.release()
        } catch (_: Exception) {
        }
    }
}
