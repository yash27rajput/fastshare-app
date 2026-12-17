package com.example.reliability

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

enum class DiagnosticSeverity {
    INFO,
    WARN,
    ERROR
}

enum class DiagnosticCategory {
    TRANSFER,
    CONNECTIVITY,
    WEB_PORTAL,
    STORAGE,
    SERVICE,
    RECOVERY
}

data class DiagnosticEvent(
    val id: Long,
    val timestamp: Long,
    val category: DiagnosticCategory,
    val severity: DiagnosticSeverity,
    val code: String,
    val message: String
)

/**
 * Bounded, secret-redacting structured diagnostic logger for local troubleshooting
 * (Module G5). Never stores PINs, Bearer tokens, download tickets, or private file contents.
 */
object FastShareDiagnostics {

    private const val MAX_EVENTS = 200
    private val seq = AtomicLong(1L)
    private val lock = Any()
    private val buffer = ArrayDeque<DiagnosticEvent>(MAX_EVENTS)

    private val _events = MutableStateFlow<List<DiagnosticEvent>>(emptyList())
    val events: StateFlow<List<DiagnosticEvent>> = _events.asStateFlow()

    private val bearerRegex = Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+")
    private val kvSecretRegex = Regex(
        "(?i)\\b(pin|token|ticket|secret|password|auth|authorization)\\s*([=:])\\s*([^\\s,;\"'}]+)"
    )
    private val jsonSecretRegex = Regex(
        "(?i)\"(pin|token|ticket|secret|password)\"\\s*:\\s*\"[^\"]*\""
    )
    private val shaLineRegex = Regex("(?i)SHA256:[0-9a-f]{16,}")

    fun sanitize(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw
            .replace("\r", " ")
            .replace("\n", " ")
            .replace(bearerRegex, "$1[REDACTED]")
            .replace(jsonSecretRegex) { mr -> "\"${mr.groupValues[1]}\":\"[REDACTED]\"" }
            .replace(kvSecretRegex) { mr -> "${mr.groupValues[1]}${mr.groupValues[2]}[REDACTED]" }
            .replace(shaLineRegex, "SHA256:[REDACTED]")
            .trim()
            .take(220)
    }

    fun record(
        category: DiagnosticCategory,
        severity: DiagnosticSeverity,
        code: String,
        message: String
    ) {
        val safeCode = sanitize(code).ifBlank { "EVENT" }.take(48)
        val safeMsg = sanitize(message).ifBlank { safeCode }
        val event = DiagnosticEvent(
            id = seq.getAndIncrement(),
            timestamp = System.currentTimeMillis(),
            category = category,
            severity = severity,
            code = safeCode,
            message = safeMsg
        )
        synchronized(lock) {
            if (buffer.size >= MAX_EVENTS) {
                buffer.removeFirst()
            }
            buffer.addLast(event)
            _events.value = buffer.toList().asReversed()
        }
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _events.value = emptyList()
        }
    }

    fun exportSummaryText(limit: Int = 50): String {
        val snapshot = synchronized(lock) {
            buffer.toList().takeLast(limit.coerceIn(1, MAX_EVENTS)).asReversed()
        }
        if (snapshot.isEmpty()) return "No diagnostic events recorded."
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
        return snapshot.joinToString("\n") { ev ->
            val t = fmt.format(Date(ev.timestamp))
            "[$t][${ev.severity.name}][${ev.category.name}] ${ev.code}: ${ev.message}"
        }
    }
}
