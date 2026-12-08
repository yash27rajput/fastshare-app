package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.model.FormatUtils
import com.example.network.NetworkConnectivityStatus
import com.example.network.ParsedQrResult
import com.example.network.QrCodeUtils
import com.example.optimization.DeviceCapabilityDetector
import com.example.optimization.SmartPerformanceEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `app name is Fast Share`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Fast Share", context.getString(R.string.app_name))
    }

    @Test
    fun `qr payload round trip preserves device name and pin`() {
        val payload = QrCodeUtils.buildAppQrPayload(
            ip = "192.168.1.42",
            tcpPort = 9090,
            httpPort = 8080,
            pin = "4829",
            deviceName = "OnePlus 12+"
        )
        val parsed = QrCodeUtils.parseQrPayload(payload)
        assertTrue(parsed is ParsedQrResult.FastSharePeer)
        val peer = parsed as ParsedQrResult.FastSharePeer
        assertEquals("192.168.1.42", peer.device.ipAddress)
        assertEquals(9090, peer.device.tcpPort)
        assertEquals(8080, peer.device.httpPort)
        assertEquals("4829", peer.pin)
        assertEquals("OnePlus 12+", peer.device.name)
    }

    @Test
    fun `smart performance engine defaults to auto optimization on with sha256 and resume`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = SmartPerformanceEngine(DeviceCapabilityDetector(context))
        val plan = engine.currentPlan()
        assertTrue(plan.autoEnabled)
        assertTrue(plan.resumeSupported)
        assertTrue(plan.integrityMode.startsWith("SHA-256"))
        assertTrue(plan.chunkSizeKb >= 64)
    }

    @Test
    fun `format utils formats sizes and speeds accurately`() {
        assertEquals("0 B", FormatUtils.formatFileSize(0L))
        assertEquals("1.0 MB", FormatUtils.formatFileSize(1024L * 1024L))
        assertEquals("10.0 MB/s", FormatUtils.formatSpeed(10L * 1024L * 1024L))
    }

    @Test
    fun `web qr payload never exposes pin in http url query parameters`() {
        val url = QrCodeUtils.buildWebQrPayload("192.168.1.55", 8080, "7391")
        assertEquals("http://192.168.1.55:8080", url)
        assertFalse(url.contains("pin="))
        val parsed = QrCodeUtils.parseQrPayload("http://192.168.1.55:8080/?pin=7391")
        assertTrue(parsed is ParsedQrResult.FastSharePeer)
        val peer = parsed as ParsedQrResult.FastSharePeer
        assertEquals("192.168.1.55", peer.device.ipAddress)
        assertEquals(8080, peer.device.httpPort)
        assertEquals(null, peer.pin)
    }

    @Test
    fun `connectivity status prompts only for disconnected wifi or hotspot`() {
        val offline = NetworkConnectivityStatus(
            isWifiEnabled = false,
            isWifiConnected = false,
            isHotspotActive = false,
            localIp = null
        )
        assertFalse(offline.isReadyForSharing)
        assertTrue(offline.needsWifiPrompt)
        assertTrue(offline.needsHotspotPrompt)

        val wifiConnected = NetworkConnectivityStatus(
            isWifiEnabled = true,
            isWifiConnected = true,
            isHotspotActive = false,
            localIp = "192.168.1.10"
        )
        assertTrue(wifiConnected.isReadyForSharing)
        assertFalse(wifiConnected.needsWifiPrompt)
        assertTrue(wifiConnected.needsHotspotPrompt)

        val hotspotActive = NetworkConnectivityStatus(
            isWifiEnabled = false,
            isWifiConnected = false,
            isHotspotActive = true,
            localIp = null
        )
        assertTrue(hotspotActive.isReadyForSharing)
        assertTrue(hotspotActive.needsWifiPrompt)
        assertFalse(hotspotActive.needsHotspotPrompt)
    }

    @Test
    fun `ipv4 validation accepts valid addresses and rejects malformed ones`() {
        assertTrue(com.example.network.NetworkUtils.isValidIpv4("192.168.1.42"))
        assertTrue(com.example.network.NetworkUtils.isValidIpv4("10.0.0.1"))
        assertFalse(com.example.network.NetworkUtils.isValidIpv4("192.168.001.1"))
        assertFalse(com.example.network.NetworkUtils.isValidIpv4("+1.2.3.4"))
        assertFalse(com.example.network.NetworkUtils.isValidIpv4("256.0.0.1"))
        assertFalse(com.example.network.NetworkUtils.isValidIpv4("not-an-ip"))
    }

    @Test
    fun `unlimited multi-gb and tb transfers format size and progress accurately`() {
        val tenGb = 10L * 1024L * 1024L * 1024L
        val twoTb = 2L * 1024L * 1024L * 1024L * 1024L
        assertEquals("10.00 GB", FormatUtils.formatFileSize(tenGb))
        assertEquals("2.00 TB", FormatUtils.formatFileSize(twoTb))

        val state = com.example.model.ActiveTransferState(
            fileName = "backup.tar",
            peerName = "Phone",
            direction = com.example.model.TransferDirection.SENT,
            transferredBytes = tenGb / 2L,
            totalBytes = tenGb,
            speedBytesPerSec = 50L * 1024L * 1024L,
            isTurbo = true
        )
        assertEquals(0.5f, state.progress, 0.0001f)
    }
}


