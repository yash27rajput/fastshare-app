package com.example.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.util.Log
import com.example.model.NearbyDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Complementary local-network & Mobile Hotspot peer discovery via lightweight `/info` probing.
 *
 * mDNS/NSD multicast is often delayed or dropped across Android Mobile Hotspot (`ap0`/`swlan0`)
 * bridges and strict Wi-Fi routers. Probing the local LAN subnet (starting with the gateway /
 * hotspot host IP and known peers) discovers any peer running Fast Share without needing internet
 * or manual IP entry.
 */
class LanPeerDiscovery(private val context: Context) {

    companion object {
        private const val TAG = "LanPeerDiscovery"
        private const val CONNECT_TIMEOUT_MS = 240
        private const val READ_TIMEOUT_MS = 450
        private const val MAX_CONCURRENT_PROBES = 32
        private const val MAX_INFO_RESPONSE_BYTES = 8192
        private const val MIN_FULL_SCAN_INTERVAL_MS = 5_000L

        fun isPrivateLanIpv4(ip: String): Boolean {
            val parts = ip.split('.')
            if (parts.size != 4) return false
            val a = parts[0].toIntOrNull() ?: return false
            val b = parts[1].toIntOrNull() ?: return false
            val c = parts[2].toIntOrNull() ?: return false
            val d = parts[3].toIntOrNull() ?: return false
            if (a !in 0..255 || b !in 0..255 || c !in 0..255 || d !in 0..255) return false
            return when {
                a == 10 -> true
                a == 172 && b in 16..31 -> true
                a == 192 && b == 168 -> true
                else -> false
            }
        }
    }

    private val appContext = context.applicationContext
    private val scanMutex = Mutex()
    private val _discoveredDevices = MutableStateFlow<List<NearbyDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<NearbyDevice>> = _discoveredDevices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    @Volatile
    private var lastFullScanAtMs: Long = 0L

    @Volatile
    private var cancelled: Boolean = false

    fun stop() {
        cancelled = true
        _isScanning.value = false
    }

    fun clear() {
        cancelled = true
        _isScanning.value = false
        _discoveredDevices.value = emptyList()
        lastFullScanAtMs = 0L
    }

    suspend fun scanIfNeeded(
        forceFullScan: Boolean = false,
        stopOnFirstPeer: Boolean = true
    ) {
        val now = System.currentTimeMillis()
        if (!forceFullScan && now - lastFullScanAtMs < MIN_FULL_SCAN_INTERVAL_MS) {
            return
        }
        scanNow(forceFullScan = forceFullScan, stopOnFirstPeer = stopOnFirstPeer)
    }

    suspend fun scanNow(
        forceFullScan: Boolean = true,
        stopOnFirstPeer: Boolean = true
    ) = withContext(Dispatchers.IO) {
        scanMutex.withLock {
            cancelled = false
            val localPrivateIps = getLocalPrivateLanIps()
            if (localPrivateIps.isEmpty()) {
                _discoveredDevices.value = emptyList()
                _isScanning.value = false
                return@withLock
            }

            val allLocalIps = NetworkUtils.getAllLocalIpv4Addresses()
            val existingByIp = _discoveredDevices.value.associateBy { it.ipAddress }
            val priorityIps = linkedSetOf<String>()

            // 1. Add known gateway / hotspot host IPs and already discovered peers first (<50ms)
            collectGatewayIps().filter { it !in allLocalIps && isPrivateLanIpv4(it) }
                .forEach { priorityIps.add(it) }
            localPrivateIps.forEach { localIp ->
                val prefix = localIp.substringBeforeLast('.')
                val gw = "$prefix.1"
                if (gw !in allLocalIps) priorityIps.add(gw)
            }
            existingByIp.keys.filter { it !in allLocalIps && isPrivateLanIpv4(it) }
                .forEach { priorityIps.add(it) }

            _isScanning.value = true
            try {
                val foundMap = linkedMapOf<String, NearbyDevice>()

                // Probe priority IPs immediately so Hotspot hosts & known peers appear right away
                if (priorityIps.isNotEmpty() && !cancelled) {
                    val priorityHits = probeTargets(
                        ips = priorityIps.toList(),
                        existingByIp = existingByIp,
                        stopOnFirst = stopOnFirstPeer
                    )
                    priorityHits.forEach { dev -> foundMap[dev.ipAddress] = dev }
                    if (foundMap.isNotEmpty()) {
                        _discoveredDevices.value = if (stopOnFirstPeer) {
                            listOf(foundMap.values.first())
                        } else {
                            foundMap.values.toList()
                        }
                        if (stopOnFirstPeer) {
                            lastFullScanAtMs = System.currentTimeMillis()
                            return@withLock
                        }
                    }
                }

                // Sweep the remaining /24 local LAN hosts only when no peer was found yet (or multi-peer forced)
                if (!cancelled && (forceFullScan || foundMap.isEmpty()) && (!stopOnFirstPeer || foundMap.isEmpty())) {
                    lastFullScanAtMs = System.currentTimeMillis()
                    val subnetTargets = linkedSetOf<String>()
                    localPrivateIps.forEach { localIp ->
                        val prefix = localIp.substringBeforeLast('.')
                        for (host in 1..254) {
                            val candidate = "$prefix.$host"
                            if (candidate !in allLocalIps && candidate !in priorityIps) {
                                subnetTargets.add(candidate)
                            }
                        }
                    }
                    val subnetHits = probeTargets(
                        ips = subnetTargets.toList(),
                        existingByIp = existingByIp,
                        stopOnFirst = stopOnFirstPeer
                    )
                    subnetHits.forEach { dev -> foundMap[dev.ipAddress] = dev }
                }

                if (!cancelled) {
                    _discoveredDevices.value = if (stopOnFirstPeer && foundMap.isNotEmpty()) {
                        listOf(foundMap.values.first())
                    } else {
                        foundMap.values.toList()
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "LAN scan failed: ${e.javaClass.simpleName}")
            } finally {
                _isScanning.value = false
            }
        }
    }

    /**
     * Quickly re-checks currently known peers + gateway IPs without running a full 254-host sweep.
     * Removes peers that closed Fast Share or disconnected from the Wi-Fi/Hotspot network.
     */
    suspend fun refreshKnownPeers(
        extraCandidateIps: List<String> = emptyList(),
        knownPortsByIp: Map<String, Int> = emptyMap()
    ) = withContext(Dispatchers.IO) {
        if (scanMutex.isLocked) return@withContext
        scanMutex.withLock {
            cancelled = false
            val localPrivateIps = getLocalPrivateLanIps()
            if (localPrivateIps.isEmpty()) {
                _discoveredDevices.value = emptyList()
                return@withLock
            }
            val allLocalIps = NetworkUtils.getAllLocalIpv4Addresses()
            val existingByIp = _discoveredDevices.value.associateBy { it.ipAddress }
            val targets = linkedSetOf<String>()
            existingByIp.keys.filter { it !in allLocalIps && isPrivateLanIpv4(it) }
                .forEach { targets.add(it) }
            extraCandidateIps.filter { it !in allLocalIps && isPrivateLanIpv4(it) }
                .forEach { targets.add(it) }
            collectGatewayIps().filter { it !in allLocalIps && isPrivateLanIpv4(it) }
                .forEach { targets.add(it) }
            localPrivateIps.forEach { localIp ->
                val gw = "${localIp.substringBeforeLast('.')}.1"
                if (gw !in allLocalIps) targets.add(gw)
            }
            if (targets.isEmpty()) return@withLock

            val hits = probeTargets(
                ips = targets.toList(),
                existingByIp = existingByIp,
                knownPortsByIp = knownPortsByIp
            )
            if (cancelled) return@withLock
            val hitIps = hits.map { it.ipAddress }.toSet()
            val updated = _discoveredDevices.value
                .filter { it.ipAddress in hitIps }
                .associateBy { it.ipAddress }
                .toMutableMap()
            hits.forEach { updated[it.ipAddress] = it }
            _discoveredDevices.value = updated.values.toList()
        }
    }

    private suspend fun probeTargets(
        ips: List<String>,
        existingByIp: Map<String, NearbyDevice>,
        stopOnFirst: Boolean = false,
        knownPortsByIp: Map<String, Int> = emptyMap()
    ): List<NearbyDevice> = coroutineScope {
        if (ips.isEmpty()) return@coroutineScope emptyList()
        val semaphore = Semaphore(MAX_CONCURRENT_PROBES)
        val foundOne = AtomicBoolean(false)
        ips.map { ip ->
            async(Dispatchers.IO) {
                if (cancelled || (stopOnFirst && foundOne.get())) return@async null
                semaphore.withPermit {
                    if (cancelled || (stopOnFirst && foundOne.get())) return@withPermit null
                    val preferredPort = knownPortsByIp[ip]?.takeIf { it in 1..65535 }
                        ?: existingByIp[ip]?.httpPort?.takeIf { it in 1..65535 }
                        ?: LocalShareServer.PREFERRED_HTTP_PORT
                    var hit = probeSingleHost(ip, preferredPort)
                    if (hit == null && preferredPort != LocalShareServer.PREFERRED_HTTP_PORT && !cancelled) {
                        hit = probeSingleHost(ip, LocalShareServer.PREFERRED_HTTP_PORT)
                    }
                    if (hit != null && stopOnFirst) {
                        foundOne.set(true)
                    }
                    hit
                }
            }
        }.awaitAll().filterNotNull()
    }

    fun probeSingleHost(ip: String, httpPort: Int = LocalShareServer.PREFERRED_HTTP_PORT): NearbyDevice? {
        if (httpPort !in 1..65535) return null
        return try {
            Socket().use { socket ->
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(ip, httpPort), CONNECT_TIMEOUT_MS)
                socket.soTimeout = READ_TIMEOUT_MS

                val req = "GET /info HTTP/1.1\r\nHost: $ip:$httpPort\r\nConnection: close\r\n\r\n"
                val out = socket.getOutputStream()
                out.write(req.toByteArray(StandardCharsets.UTF_8))
                out.flush()

                val input = socket.getInputStream()
                val buf = ByteArray(2048)
                val rawOut = ByteArrayOutputStream()
                while (rawOut.size() < MAX_INFO_RESPONSE_BYTES) {
                    val read = input.read(buf, 0, minOf(buf.size, MAX_INFO_RESPONSE_BYTES - rawOut.size()))
                    if (read <= 0) break
                    rawOut.write(buf, 0, read)
                }
                val raw = rawOut.toString(StandardCharsets.UTF_8.name())
                val body = raw.substringAfter("\r\n\r\n", "")
                    .ifBlank { raw.substringAfter("\n\n", "") }
                    .trim()
                if (!body.startsWith("{")) return null

                val json = JSONObject(body)
                if (json.optString("transport", "") != "http-local-lan") return null
                val tcpPort = json.optInt("tcpPort", -1)
                if (tcpPort !in 1..65535) return null
                val deviceName = json.optString("deviceName", "").trim().take(64)
                if (deviceName.isBlank()) return null
                val reportedHttpPort = json.optInt("httpPort", httpPort).takeIf { it in 1..65535 } ?: httpPort
                val turbo = json.optBoolean("turbo", true)
                val deviceModel = json.optString("deviceModel", "").trim().take(48)

                NearbyDevice(
                    id = "lan-$ip:$tcpPort",
                    name = deviceName,
                    ipAddress = ip,
                    tcpPort = tcpPort,
                    httpPort = reportedHttpPort,
                    protocolLabel = "Wi-Fi",
                    turboSupported = turbo,
                    deviceModel = deviceModel
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Returns true when we have a private Wi-Fi/LAN IP and gateway configured, yet LAN scanning
     * found zero peers—a common indicator of AP/router client isolation where manual IP helps.
     */
    fun isLikelyRouterIsolation(): Boolean {
        return getLocalPrivateLanIps().isNotEmpty() &&
            collectGatewayIps().isNotEmpty() &&
            _discoveredDevices.value.isEmpty()
    }

    private fun getLocalPrivateLanIps(): List<String> {
        return try {
            val result = linkedSetOf<String>()
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val name = iface.name.lowercase(Locale.US)
                if (name.startsWith("rmnet") || name.startsWith("ccmni") ||
                    name.startsWith("pdp") || name.startsWith("wwan") ||
                    name.startsWith("tun") || name.startsWith("ppp") ||
                    name.startsWith("dummy")
                ) {
                    continue
                }
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (isPrivateLanIpv4(ip)) {
                            result.add(ip)
                        }
                    }
                }
            }
            result.toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Suppress("DEPRECATION")
    private fun collectGatewayIps(): List<String> {
        val gateways = linkedSetOf<String>()
        try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val networks = buildList {
                    cm.activeNetwork?.let { add(it) }
                    cm.allNetworks.forEach { add(it) }
                }.distinct()
                networks.forEach { net ->
                    val caps = cm.getNetworkCapabilities(net)
                    if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
                        caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
                    ) {
                        cm.getLinkProperties(net)?.routes?.forEach { route ->
                            val gw = route.gateway as? Inet4Address ?: return@forEach
                            gw.hostAddress?.takeIf { !gw.isLoopbackAddress }?.let { gateways.add(it) }
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        try {
            val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val dhcp = wifiManager?.dhcpInfo
            if (dhcp != null) {
                listOf(dhcp.gateway, dhcp.serverAddress).forEach { rawIp ->
                    if (rawIp != 0) {
                        intToIpv4(rawIp)?.let { gateways.add(it) }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return gateways.toList()
    }

    private fun intToIpv4(ipInt: Int): String? {
        val ip = "${ipInt and 0xFF}.${(ipInt ushr 8) and 0xFF}.${(ipInt ushr 16) and 0xFF}.${(ipInt ushr 24) and 0xFF}"
        return ip.takeIf { it != "0.0.0.0" && NetworkUtils.isValidIpv4(it) }
    }
}
