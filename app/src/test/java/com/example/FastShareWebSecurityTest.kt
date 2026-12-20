package com.example

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.TransferHistoryEntity
import com.example.model.SelectedFileItem
import com.example.network.LocalShareServer
import com.example.network.NetworkUtils
import com.example.network.PinAuthResult
import com.example.network.WebAuthManager
import com.example.optimization.DeviceCapabilityDetector
import com.example.optimization.SmartPerformanceEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FastShareWebSecurityTest {

    private lateinit var context: Context
    private lateinit var serverScope: CoroutineScope
    private lateinit var engine: SmartPerformanceEngine
    private lateinit var tempDir: File
    private var server: LocalShareServer? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        engine = SmartPerformanceEngine(DeviceCapabilityDetector(context))
        tempDir = File(context.cacheDir, "web_sec_test_${System.nanoTime()}").apply { mkdirs() }
        File(context.filesDir, "ReceivedFiles").deleteRecursively()
    }

    @After
    fun tearDown() {
        server?.stop()
        serverScope.cancel()
        tempDir.deleteRecursively()
        File(context.filesDir, "ReceivedFiles").deleteRecursively()
    }

    @Test
    fun `pin auth enforces brute force lockout, rate limiting, and session expiration`() {
        val fakeClock = AtomicLong(1_000_000L)
        val auth = WebAuthManager(
            clock = { fakeClock.get() },
            maxFailedAttempts = 5,
            lockoutDurationMs = 60_000L,
            sessionTtlMs = 15 * 60_000L,
            maxRequestsPerWindow = 3,
            rateWindowMs = 10_000L
        )

        // Rate limiter allows 3 requests and blocks 4th within window
        assertTrue(auth.allowRequest("10.0.0.5"))
        assertTrue(auth.allowRequest("10.0.0.5"))
        assertTrue(auth.allowRequest("10.0.0.5"))
        assertFalse(auth.allowRequest("10.0.0.5"))
        fakeClock.addAndGet(10_001L)
        assertTrue(auth.allowRequest("10.0.0.5"))

        // 4 wrong PINs decrement attempts, 5th triggers brute-force lockout
        for (attempt in 1..4) {
            val res = auth.authenticateWebPin("10.0.0.8", "0000", "4321")
            assertTrue(res is PinAuthResult.InvalidPin)
            assertEquals(5 - attempt, (res as PinAuthResult.InvalidPin).remainingAttempts)
        }
        val locked = auth.authenticateWebPin("10.0.0.8", "0000", "4321")
        assertTrue(locked is PinAuthResult.LockedOut)

        // Even the correct PIN is blocked during lockout window
        val stillLocked = auth.authenticateWebPin("10.0.0.8", "4321", "4321")
        assertTrue(stillLocked is PinAuthResult.LockedOut)

        // After lockout expires, valid PIN succeeds and issues expiring session token
        fakeClock.addAndGet(61_000L)
        val ok = auth.authenticateWebPin("10.0.0.8", "4321", "4321")
        assertTrue(ok is PinAuthResult.Success)
        val token = (ok as PinAuthResult.Success).token
        assertEquals(64, token.length)
        assertTrue(auth.validateSession(token, "10.0.0.8"))
        // Token bound to client IP cannot be reused from another IP
        assertFalse(auth.validateSession(token, "10.0.0.99"))

        // Session expires cleanly after TTL
        fakeClock.addAndGet(15 * 60_000L + 1L)
        assertFalse(auth.validateSession(token, "10.0.0.8"))
    }

    @Test
    fun `web sharing portal uses bearer auth, rejects query pin, supports upload, download tickets, and blocks path traversal`() {
        val sharedFile = File(tempDir, "shared_photo.bin").apply {
            writeBytes("FastShare-Web-Download-Bytes-12345".toByteArray(StandardCharsets.UTF_8))
        }
        val sharedItem = SelectedFileItem(
            uri = Uri.fromFile(sharedFile),
            displayName = sharedFile.name,
            sizeBytes = sharedFile.length(),
            mimeType = "application/octet-stream"
        )
        val completed = CopyOnWriteArrayList<TransferHistoryEntity>()
        val srv = LocalShareServer(
            context = context,
            scope = serverScope,
            performanceEngine = engine,
            getPin = { "9182" },
            getDeviceName = { "PixelTest" },
            isAutoAccept = { true },
            isTurboMode = { true },
            getSaveFolderUri = { null },
            getSharedFiles = { listOf(sharedItem) },
            getMaxTransferBytes = { 64 * 1024L },
            onTransferCompleted = { completed.add(it) }
        )
        server = srv
        val (_, httpPort) = srv.start()
        assertTrue(httpPort > 0)

        // 1. Portal HTML served with security headers, NO wildcard CORS, NO sessionStorage PIN leakage
        val portalConn = (URL("http://127.0.0.1:$httpPort/").openConnection() as HttpURLConnection)
        assertEquals(200, portalConn.responseCode)
        assertEquals("nosniff", portalConn.getHeaderField("X-Content-Type-Options"))
        assertEquals("DENY", portalConn.getHeaderField("X-Frame-Options"))
        assertEquals("no-referrer", portalConn.getHeaderField("Referrer-Policy"))
        assertNull(portalConn.getHeaderField("Access-Control-Allow-Origin"))
        val html = portalConn.inputStream.bufferedReader().readText()
        assertTrue(html.contains("/api/auth"))
        assertFalse(html.contains("sessionStorage"))
        assertFalse(html.contains("?pin="))
        portalConn.disconnect()

        // 2. Query-parameter PIN on /api/files MUST be rejected with 401
        val queryPinConn = (URL("http://127.0.0.1:$httpPort/api/files?pin=9182").openConnection() as HttpURLConnection)
        assertEquals(401, queryPinConn.responseCode)
        queryPinConn.disconnect()

        // 3. Authenticate via POST /api/auth
        val authConn = (URL("http://127.0.0.1:$httpPort/api/auth").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            outputStream.use { it.write("""{"pin":"9182"}""".toByteArray(StandardCharsets.UTF_8)) }
        }
        assertEquals(200, authConn.responseCode)
        val authJson = JSONObject(authConn.inputStream.bufferedReader().readText())
        val bearerToken = authJson.getString("token")
        assertTrue(bearerToken.length == 64)
        authConn.disconnect()

        // 4. List shared files with Bearer token
        val listConn = (URL("http://127.0.0.1:$httpPort/api/files").openConnection() as HttpURLConnection).apply {
            setRequestProperty("Authorization", "Bearer $bearerToken")
        }
        assertEquals(200, listConn.responseCode)
        val listJson = JSONObject(listConn.inputStream.bufferedReader().readText())
        val filesArr = listJson.getJSONArray("files")
        assertEquals(1, filesArr.length())
        val fileId = filesArr.getJSONObject(0).getString("id")
        listConn.disconnect()

        // 5. Request single-use download ticket and download exact file bytes
        val ticketConn = (URL("http://127.0.0.1:$httpPort/api/download-ticket").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $bearerToken")
            setRequestProperty("Content-Type", "application/json")
            outputStream.use { it.write("""{"id":"$fileId"}""".toByteArray(StandardCharsets.UTF_8)) }
        }
        assertEquals(200, ticketConn.responseCode)
        val ticket = JSONObject(ticketConn.inputStream.bufferedReader().readText()).getString("ticket")
        ticketConn.disconnect()

        val dlConn = (URL("http://127.0.0.1:$httpPort/download?id=$fileId&ticket=$ticket").openConnection() as HttpURLConnection)
        assertEquals(200, dlConn.responseCode)
        val downloadedBytes = dlConn.inputStream.readBytes()
        assertArrayEquals(sharedFile.readBytes(), downloadedBytes)
        dlConn.disconnect()

        // Reusing the single-use ticket must fail with 401
        val replayConn = (URL("http://127.0.0.1:$httpPort/download?id=$fileId&ticket=$ticket").openConnection() as HttpURLConnection)
        assertEquals(401, replayConn.responseCode)
        replayConn.disconnect()

        // 5b. Browser-style Range: bytes=0- download (206) reaching 100% also records history
        val rangeTicketConn = (URL("http://127.0.0.1:$httpPort/api/download-ticket").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $bearerToken")
            setRequestProperty("Content-Type", "application/json")
            outputStream.use { it.write("""{"id":"$fileId"}""".toByteArray(StandardCharsets.UTF_8)) }
        }
        assertEquals(200, rangeTicketConn.responseCode)
        val rangeTicket = JSONObject(rangeTicketConn.inputStream.bufferedReader().readText()).getString("ticket")
        rangeTicketConn.disconnect()

        val rangeDlConn = (URL("http://127.0.0.1:$httpPort/download?id=$fileId&ticket=$rangeTicket").openConnection() as HttpURLConnection).apply {
            setRequestProperty("Range", "bytes=0-")
        }
        assertEquals(206, rangeDlConn.responseCode)
        assertArrayEquals(sharedFile.readBytes(), rangeDlConn.inputStream.readBytes())
        rangeDlConn.disconnect()

        // 6. Upload with traversal filename is sanitized safely inside ReceivedFiles
        val uploadBytes = "Web uploaded file payload".toByteArray(StandardCharsets.UTF_8)
        val uploadConn = (URL("http://127.0.0.1:$httpPort/upload").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setFixedLengthStreamingMode(uploadBytes.size)
            setRequestProperty("Authorization", "Bearer $bearerToken")
            setRequestProperty("Content-Type", "text/plain")
            setRequestProperty("X-File-Name", "../../evil_traversal.txt")
            outputStream.use { it.write(uploadBytes) }
        }
        assertEquals(200, uploadConn.responseCode)
        val uploadJson = JSONObject(uploadConn.inputStream.bufferedReader().readText())
        assertEquals("evil_traversal.txt", uploadJson.getString("saved"))
        uploadConn.disconnect()

        // Verify completed transfer history captured both downloads (200 & 206) and upload
        assertTrue(
            "Expected history to record completed web download",
            completed.any { it.fileName == "shared_photo.bin" && it.direction == "SENT" }
        )
        assertTrue(
            "Expected history to record completed web upload",
            completed.any { it.fileName == "evil_traversal.txt" && it.direction == "RECEIVED" }
        )

        // 7. Oversized web upload returns 413 Payload Too Large
        val oversizedConn = (URL("http://127.0.0.1:$httpPort/upload").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setFixedLengthStreamingMode(100 * 1024)
            setRequestProperty("Authorization", "Bearer $bearerToken")
            setRequestProperty("X-File-Name", "huge.bin")
            try {
                outputStream.use { it.write(ByteArray(100 * 1024)) }
            } catch (_: Exception) {
            }
        }
        assertEquals(413, oversizedConn.responseCode)
        oversizedConn.disconnect()

        // 8. Invalidate sessions immediately revokes bearer token
        srv.invalidateWebSessions()
        val revokedConn = (URL("http://127.0.0.1:$httpPort/api/files").openConnection() as HttpURLConnection).apply {
            setRequestProperty("Authorization", "Bearer $bearerToken")
        }
        assertEquals(401, revokedConn.responseCode)
        revokedConn.disconnect()
    }

    @Test
    fun `path confinement guard blocks directory traversal escape`() {
        val baseDir = File(tempDir, "sandbox").apply { mkdirs() }
        val safeChild = NetworkUtils.ensureFileInsideDir(baseDir, File(baseDir, "valid.txt"))
        assertNotNull(safeChild)

        var blocked = false
        try {
            NetworkUtils.ensureFileInsideDir(baseDir, File(baseDir, "../outside_secret.txt"))
        } catch (_: SecurityException) {
            blocked = true
        }
        assertTrue("Path traversal outside baseDir must throw SecurityException", blocked)
    }

    @Test
    fun `logout revokes issued download tickets and range ticket reuse is capped`() {
        val fakeClock = AtomicLong(2_000_000L)
        val auth = WebAuthManager(clock = { fakeClock.get() })
        val authRes = auth.authenticateWebPin("192.168.1.55", "1357", "1357") as PinAuthResult.Success
        val token = authRes.token

        val ticket1 = auth.issueDownloadTicket(token, "file_a", "192.168.1.55")
        assertNotNull(ticket1)

        // Revoking the issuing session immediately invalidates its download tickets
        auth.revokeSession(token)
        assertFalse(auth.validateDownloadTicket(ticket1, "file_a", "192.168.1.55", consume = false))

        // Re-authenticate and verify Range requests are bounded to MAX_RANGE_TICKET_USES
        val authRes2 = auth.authenticateWebPin("192.168.1.55", "1357", "1357") as PinAuthResult.Success
        val ticket2 = auth.issueDownloadTicket(authRes2.token, "file_b", "192.168.1.55")
        assertNotNull(ticket2)
        for (i in 1..WebAuthManager.MAX_RANGE_TICKET_USES) {
            assertTrue("Range hit $i should succeed", auth.validateDownloadTicket(ticket2, "file_b", "192.168.1.55", consume = false))
        }
        assertFalse(
            "Range hit beyond MAX_RANGE_TICKET_USES must be rejected",
            auth.validateDownloadTicket(ticket2, "file_b", "192.168.1.55", consume = false)
        )
    }

    @Test
    fun `web server sets CSP header and rejects oversized request lines and header lines`() {
        val srv = LocalShareServer(
            context = context,
            scope = serverScope,
            performanceEngine = engine,
            getPin = { "2468" },
            getDeviceName = { "HardenedWeb" },
            isAutoAccept = { true },
            isTurboMode = { true },
            getSaveFolderUri = { null },
            onTransferCompleted = {}
        )
        server = srv
        val (_, httpPort) = srv.start()

        val conn = (URL("http://127.0.0.1:$httpPort/").openConnection() as HttpURLConnection)
        assertEquals(200, conn.responseCode)
        val csp = conn.getHeaderField("Content-Security-Policy")
        assertNotNull("Content-Security-Policy header must be set", csp)
        assertTrue(csp.contains("frame-ancestors 'none'"))
        conn.disconnect()

        // Oversized HTTP request line (> 4096 bytes) must receive 414 URI Too Long
        java.net.Socket("127.0.0.1", httpPort).use { sock ->
            sock.soTimeout = 5_000
            val out = sock.getOutputStream()
            val hugePath = "/a" + "b".repeat(5000)
            out.write("GET $hugePath HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
            out.flush()
            val statusLine = sock.getInputStream().bufferedReader().readLine()
            assertNotNull(statusLine)
            assertTrue("Expected 414 status, got: $statusLine", statusLine.contains("414"))
        }

        // Oversized HTTP header line (> 4096 bytes) must receive 431 Request Header Fields Too Large
        java.net.Socket("127.0.0.1", httpPort).use { sock ->
            sock.soTimeout = 5_000
            val out = sock.getOutputStream()
            val hugeHeader = "X-Huge: " + "z".repeat(5000)
            out.write("GET /info HTTP/1.1\r\nHost: 127.0.0.1\r\n$hugeHeader\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
            out.flush()
            val statusLine = sock.getInputStream().bufferedReader().readLine()
            assertNotNull(statusLine)
            assertTrue("Expected 431 status, got: $statusLine", statusLine.contains("431"))
        }
    }

    @Test
    fun `web portal supports folder upload, upload cancellation, and enforces bounded concurrent clients with 503`() {
        val srv = LocalShareServer(
            context = context,
            scope = serverScope,
            performanceEngine = engine,
            getPin = { "2468" },
            getDeviceName = { "BoundedWeb" },
            isAutoAccept = { true },
            isTurboMode = { true },
            getSaveFolderUri = { null },
            onTransferCompleted = {}
        )
        server = srv
        val (_, httpPort) = srv.start()

        val conn = (URL("http://127.0.0.1:$httpPort/").openConnection() as HttpURLConnection)
        assertEquals(200, conn.responseCode)
        val html = conn.inputStream.bufferedReader().readText()
        assertTrue("Portal HTML must support folder selection", html.contains("webkitdirectory"))
        assertTrue("Portal HTML must support drag-and-drop directory traversal", html.contains("webkitGetAsEntry"))
        assertTrue("Portal HTML must expose upload cancellation button", html.contains("cancelUploadBtn"))
        assertTrue("Portal HTML must support aborting active XHR upload", html.contains("activeUploadXhr.abort()"))
        conn.disconnect()

        // Hold 16 idle HTTP sockets open simultaneously to saturate MAX_CONCURRENT_HTTP_CLIENTS
        val heldSockets = mutableListOf<java.net.Socket>()
        try {
            repeat(LocalShareServer.MAX_CONCURRENT_HTTP_CLIENTS) {
                heldSockets.add(java.net.Socket("127.0.0.1", httpPort).apply { soTimeout = 2_000 })
            }
            Thread.sleep(250L)

            val overflow = java.net.Socket("127.0.0.1", httpPort).apply { soTimeout = 2_000 }
            overflow.use { sock ->
                val out = sock.getOutputStream()
                out.write("GET /info HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
                out.flush()
                val statusLine = sock.getInputStream().bufferedReader().readLine()
                assertNotNull("Expected 503 status line when HTTP client slots are full", statusLine)
                assertTrue("Expected 503 Service Unavailable, got: $statusLine", statusLine.contains("503"))
            }
        } finally {
            heldSockets.forEach { runCatching { it.close() } }
        }
    }
}

