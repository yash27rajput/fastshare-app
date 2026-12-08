package com.example.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.example.model.NearbyDevice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

class NsdDiscoveryManager(context: Context) {

    companion object {
        const val SERVICE_TYPE = "_fastshare._tcp."
        private const val SERVICE_PREFIX = "FastShare-"
    }

    private val appContext = context.applicationContext
    private val nsdManager: NsdManager? =
        appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager: WifiManager? =
        appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private var multicastLock: WifiManager.MulticastLock? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var registeredServiceName: String? = null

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
        turboEnabled: Boolean
    ) {
        unregisterService()
        val manager = nsdManager ?: return
        if (tcpPort <= 0) return

        val safeServiceName = "$SERVICE_PREFIX${deviceName.take(24).ifBlank { "Device" }}"
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = safeServiceName
            serviceType = SERVICE_TYPE
            port = tcpPort
            try {
                setAttribute("name", deviceName.take(32))
                setAttribute("http", httpPort.toString())
                setAttribute("turbo", if (turboEnabled) "1" else "0")
            } catch (_: Exception) {
                // TXT attributes best-effort
            }
        }

        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                registeredServiceName = info.serviceName
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                registeredServiceName = null
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) {
                registeredServiceName = null
            }

            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                registeredServiceName = null
            }
        }

        registrationListener = listener
        try {
            manager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Exception) {
            registrationListener = null
        }
    }

    fun unregisterService() {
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
        stopDiscovery()
        val manager = nsdManager ?: return
        acquireMulticastLock()

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                _isScanning.value = true
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                if (!service.serviceType.trimEnd('.').equals(SERVICE_TYPE.trimEnd('.'), ignoreCase = true)) return
                if (service.serviceName == registeredServiceName) return
                resolveQueue.offer(service)
                drainResolveQueue()
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                _discoveredDevices.value = _discoveredDevices.value.filterNot {
                    it.id == service.serviceName
                }
            }

            override fun onDiscoveryStopped(serviceType: String) {
                _isScanning.value = false
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                _isScanning.value = false
                try {
                    manager.stopServiceDiscovery(this)
                } catch (_: Exception) {
                }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                _isScanning.value = false
            }
        }

        discoveryListener = listener
        try {
            manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Exception) {
            _isScanning.value = false
            discoveryListener = null
        }
    }

    @Suppress("DEPRECATION")
    private fun drainResolveQueue() {
        val manager = nsdManager ?: return
        if (!isResolving.compareAndSet(false, true)) return
        val next = resolveQueue.poll()
        if (next == null) {
            isResolving.set(false)
            return
        }

        try {
            manager.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    isResolving.set(false)
                    drainResolveQueue()
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    try {
                        val hostIp = serviceInfo.host?.hostAddress
                        val localIps = NetworkUtils.getAllLocalIpv4Addresses()
                        if (!hostIp.isNullOrBlank() &&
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

                            val device = NearbyDevice(
                                id = serviceInfo.serviceName,
                                name = attrName,
                                ipAddress = hostIp,
                                tcpPort = serviceInfo.port,
                                httpPort = httpPort,
                                protocolLabel = "NSD",
                                turboSupported = turbo
                            )
                            val updated = _discoveredDevices.value
                                .filterNot { it.id == device.id || it.ipAddress == device.ipAddress } + device
                            _discoveredDevices.value = updated
                        }
                    } finally {
                        isResolving.set(false)
                        drainResolveQueue()
                    }
                }
            })
        } catch (_: Exception) {
            isResolving.set(false)
        }
    }

    fun stopDiscovery() {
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

    fun restartDiscovery() {
        stopDiscovery()
        _discoveredDevices.value = emptyList()
        startDiscovery()
    }

    fun release() {
        stopDiscovery()
        unregisterService()
    }

    private fun acquireMulticastLock() {
        try {
            if (multicastLock == null) {
                multicastLock = wifiManager?.createMulticastLock("fast_share_nsd")?.apply {
                    setReferenceCounted(false)
                }
            }
            multicastLock?.takeIf { !it.isHeld }?.acquire()
        } catch (_: Exception) {
        }
    }

    private fun releaseMulticastLock() {
        try {
            multicastLock?.takeIf { it.isHeld }?.release()
        } catch (_: Exception) {
        }
    }
}
