package com.example.network

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

sealed interface PinAuthResult {
    data class Success(val token: String, val expiresInSec: Long) : PinAuthResult
    data class InvalidPin(val remainingAttempts: Int) : PinAuthResult
    data class LockedOut(val retryAfterSec: Long) : PinAuthResult
}

/**
 * Manages secure PIN authentication, brute-force lockouts, per-IP sliding-window rate limiting,
 * cryptographically random session tokens with expiration, and short-lived single-use download tickets.
 *
 * Security notes:
 * - PINs and session tokens are never logged.
 * - Constant-time byte comparison is used for PIN verification.
 * - All sessions are invalidated whenever the PIN changes or the server stops.
 */
class WebAuthManager(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val maxFailedAttempts: Int = DEFAULT_MAX_FAILED_ATTEMPTS,
    private val lockoutDurationMs: Long = DEFAULT_LOCKOUT_DURATION_MS,
    private val sessionTtlMs: Long = DEFAULT_SESSION_TTL_MS,
    private val maxSessionLifetimeMs: Long = DEFAULT_MAX_SESSION_LIFETIME_MS,
    private val maxRequestsPerWindow: Int = DEFAULT_MAX_REQUESTS_PER_WINDOW,
    private val rateWindowMs: Long = DEFAULT_RATE_WINDOW_MS,
    private val downloadTicketTtlMs: Long = DEFAULT_DOWNLOAD_TICKET_TTL_MS
) {
    companion object {
        const val DEFAULT_MAX_FAILED_ATTEMPTS = 5
        const val DEFAULT_LOCKOUT_DURATION_MS = 60_000L
        const val DEFAULT_SESSION_TTL_MS = 15 * 60_000L
        const val DEFAULT_MAX_SESSION_LIFETIME_MS = 60 * 60_000L
        const val DEFAULT_MAX_REQUESTS_PER_WINDOW = 90
        const val DEFAULT_RATE_WINDOW_MS = 60_000L
        const val DEFAULT_DOWNLOAD_TICKET_TTL_MS = 60_000L
        private const val MAX_ACTIVE_SESSIONS = 32
        private const val MAX_ACTIVE_TICKETS = 64
        private const val MAX_RANGE_TICKET_USES = 8
        private const val ATTEMPT_RESET_WINDOW_MS = 5 * 60_000L
    }

    private data class FailureRecord(
        var failedCount: Int = 0,
        var firstFailureMs: Long = 0L,
        var lockedUntilMs: Long = 0L
    )

    private data class SessionRecord(
        val token: String,
        val clientIp: String,
        val createdAtMs: Long,
        var expiresAtMs: Long
    )

    private data class DownloadTicket(
        val ticket: String,
        val sessionToken: String,
        val fileId: String,
        val clientIp: String,
        val expiresAtMs: Long,
        var rangeUseCount: Int = 0
    )

    private val secureRandom = SecureRandom()
    private val failureByIp = ConcurrentHashMap<String, FailureRecord>()
    private val rateWindowByIp = ConcurrentHashMap<String, ArrayDeque<Long>>()
    private val sessions = ConcurrentHashMap<String, SessionRecord>()
    private val downloadTickets = ConcurrentHashMap<String, DownloadTicket>()
    private val lock = Any()

    /**
     * Checks general per-IP sliding-window request rate limit.
     * Returns true if allowed, false if rate-limited.
     */
    fun allowRequest(clientIp: String): Boolean = synchronized(lock) {
        val now = clock()
        val key = clientIp.ifBlank { "unknown" }
        val timestamps = rateWindowByIp.getOrPut(key) { ArrayDeque() }
        val cutoff = now - rateWindowMs
        while (timestamps.isNotEmpty() && timestamps.first() < cutoff) {
            timestamps.removeFirst()
        }
        if (timestamps.size >= maxRequestsPerWindow) {
            return false
        }
        timestamps.addLast(now)
        // Evict stale IP buckets if map grows large
        if (rateWindowByIp.size > 128) {
            rateWindowByIp.entries.removeIf { it.value.isEmpty() || it.value.last() < cutoff }
        }
        true
    }

    /**
     * Verifies PIN for Web Sharing and issues an expiring bearer session token on success.
     */
    fun authenticateWebPin(clientIp: String, providedPin: String, expectedPin: String): PinAuthResult =
        synchronized(lock) {
            val now = clock()
            val key = clientIp.ifBlank { "unknown" }
            pruneExpiredLocked(now)

            val record = failureByIp.getOrPut(key) { FailureRecord() }
            if (record.lockedUntilMs > now) {
                val retrySec = ((record.lockedUntilMs - now + 999L) / 1000L).coerceAtLeast(1L)
                return PinAuthResult.LockedOut(retrySec)
            }
            if (record.firstFailureMs > 0L && now - record.firstFailureMs > ATTEMPT_RESET_WINDOW_MS) {
                record.failedCount = 0
                record.firstFailureMs = 0L
                record.lockedUntilMs = 0L
            }

            if (constantTimeEquals(providedPin.trim(), expectedPin.trim()) && expectedPin.isNotBlank()) {
                failureByIp.remove(key)
                val token = generateRandomHex(32)
                if (sessions.size >= MAX_ACTIVE_SESSIONS) {
                    val oldest = sessions.values.minByOrNull { it.expiresAtMs }
                    if (oldest != null) sessions.remove(oldest.token)
                }
                sessions[token] = SessionRecord(
                    token = token,
                    clientIp = key,
                    createdAtMs = now,
                    expiresAtMs = now + sessionTtlMs
                )
                return PinAuthResult.Success(
                    token = token,
                    expiresInSec = (sessionTtlMs / 1000L).coerceAtLeast(1L)
                )
            }

            if (record.failedCount == 0) {
                record.firstFailureMs = now
            }
            record.failedCount++
            if (record.failedCount >= maxFailedAttempts) {
                record.lockedUntilMs = now + lockoutDurationMs
                record.failedCount = 0
                record.firstFailureMs = 0L
                val retrySec = ((lockoutDurationMs + 999L) / 1000L).coerceAtLeast(1L)
                return PinAuthResult.LockedOut(retrySec)
            }
            val remaining = (maxFailedAttempts - record.failedCount).coerceAtLeast(0)
            PinAuthResult.InvalidPin(remaining)
        }

    /**
     * Verifies PIN for TCP peer connections with brute-force protection.
     */
    fun verifyTcpPin(clientIp: String, providedPin: String, expectedPin: String): PinAuthResult =
        synchronized(lock) {
            val now = clock()
            val key = clientIp.ifBlank { "unknown" }
            val record = failureByIp.getOrPut(key) { FailureRecord() }
            if (record.lockedUntilMs > now) {
                val retrySec = ((record.lockedUntilMs - now + 999L) / 1000L).coerceAtLeast(1L)
                return PinAuthResult.LockedOut(retrySec)
            }
            if (record.firstFailureMs > 0L && now - record.firstFailureMs > ATTEMPT_RESET_WINDOW_MS) {
                record.failedCount = 0
                record.firstFailureMs = 0L
                record.lockedUntilMs = 0L
            }
            if (constantTimeEquals(providedPin.trim(), expectedPin.trim()) && expectedPin.isNotBlank()) {
                failureByIp.remove(key)
                return PinAuthResult.Success(token = "", expiresInSec = 0L)
            }
            if (record.failedCount == 0) {
                record.firstFailureMs = now
            }
            record.failedCount++
            if (record.failedCount >= maxFailedAttempts) {
                record.lockedUntilMs = now + lockoutDurationMs
                record.failedCount = 0
                record.firstFailureMs = 0L
                val retrySec = ((lockoutDurationMs + 999L) / 1000L).coerceAtLeast(1L)
                return PinAuthResult.LockedOut(retrySec)
            }
            val remaining = (maxFailedAttempts - record.failedCount).coerceAtLeast(0)
            PinAuthResult.InvalidPin(remaining)
        }

    /**
     * Validates an active Bearer token for the given client IP and slides expiration forward
     * within the absolute max session lifetime.
     */
    fun validateSession(token: String?, clientIp: String): Boolean = synchronized(lock) {
        if (token.isNullOrBlank()) return false
        val now = clock()
        pruneExpiredLocked(now)
        val record = sessions[token] ?: return false
        val key = clientIp.ifBlank { "unknown" }
        if (record.clientIp != key) return false
        val absoluteLimit = record.createdAtMs + maxSessionLifetimeMs
        if (now >= record.expiresAtMs || now >= absoluteLimit) {
            sessions.remove(token)
            return false
        }
        record.expiresAtMs = minOf(now + sessionTtlMs, absoluteLimit)
        true
    }

    /**
     * Issues a short-lived single-use opaque ticket for native browser <a download> requests
     * so neither the PIN nor the bearer session token ever appears in URL query parameters.
     */
    fun issueDownloadTicket(token: String?, fileId: String, clientIp: String): String? =
        synchronized(lock) {
            if (!validateSession(token, clientIp) || fileId.isBlank()) return null
            val now = clock()
            val key = clientIp.ifBlank { "unknown" }
            if (downloadTickets.size >= MAX_ACTIVE_TICKETS) {
                val oldest = downloadTickets.values.minByOrNull { it.expiresAtMs }
                if (oldest != null) downloadTickets.remove(oldest.ticket)
            }
            val ticket = generateRandomHex(24)
            downloadTickets[ticket] = DownloadTicket(
                ticket = ticket,
                sessionToken = token!!,
                fileId = fileId,
                clientIp = key,
                expiresAtMs = now + downloadTicketTtlMs
            )
            ticket
        }

    /**
     * Validates a download ticket for the requested fileId and client IP.
     * Supports bounded browser Range retries while unexpired and while the issuing session
     * remains active, or invalidates immediately when consume=true.
     */
    fun validateDownloadTicket(
        ticket: String?,
        fileId: String,
        clientIp: String,
        consume: Boolean = true
    ): Boolean = synchronized(lock) {
        if (ticket.isNullOrBlank() || fileId.isBlank()) return false
        val now = clock()
        pruneExpiredLocked(now)
        val record = downloadTickets[ticket] ?: return false
        val key = clientIp.ifBlank { "unknown" }
        val sessionActive = sessions.containsKey(record.sessionToken)
        val valid = sessionActive &&
            record.fileId == fileId &&
            record.clientIp == key &&
            now < record.expiresAtMs &&
            record.rangeUseCount < MAX_RANGE_TICKET_USES
        if (consume || !valid) {
            downloadTickets.remove(ticket)
        } else {
            record.rangeUseCount++
            if (record.rangeUseCount >= MAX_RANGE_TICKET_USES) {
                downloadTickets.remove(ticket)
            }
        }
        valid
    }

    fun revokeSession(token: String?) = synchronized(lock) {
        if (!token.isNullOrBlank()) {
            sessions.remove(token)
            downloadTickets.entries.removeIf { (_, rec) -> rec.sessionToken == token }
        }
    }

    fun invalidateAllSessions() = synchronized(lock) {
        sessions.clear()
        downloadTickets.clear()
    }

    fun resetAll() = synchronized(lock) {
        sessions.clear()
        downloadTickets.clear()
        failureByIp.clear()
        rateWindowByIp.clear()
    }

    fun activeSessionCount(): Int = synchronized(lock) {
        pruneExpiredLocked(clock())
        sessions.size
    }

    private fun pruneExpiredLocked(now: Long) {
        sessions.entries.removeIf { (_, rec) ->
            now >= rec.expiresAtMs || now >= rec.createdAtMs + maxSessionLifetimeMs
        }
        downloadTickets.entries.removeIf { (_, rec) -> now >= rec.expiresAtMs }
    }

    private fun generateRandomHex(numBytes: Int): String {
        val bytes = ByteArray(numBytes)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        val aBytes = a.toByteArray(StandardCharsets.UTF_8)
        val bBytes = b.toByteArray(StandardCharsets.UTF_8)
        return MessageDigest.isEqual(aBytes, bBytes)
    }
}
