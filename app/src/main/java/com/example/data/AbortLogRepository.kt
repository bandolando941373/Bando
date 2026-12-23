package com.example.data

import com.example.model.AbortLogEntry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-wide ring buffer of shot abort & gate-block events so users can inspect,
 * screenshot, copy, or share exactly why Auto Shot paused or aborted.
 */
object AbortLogRepository {
    private const val MAX_ENTRIES = 120

    private val lock = Any()
    private val buffer = ArrayDeque<AbortLogEntry>(MAX_ENTRIES)
    private val _entries = MutableStateFlow<List<AbortLogEntry>>(emptyList())
    val entries: StateFlow<List<AbortLogEntry>> = _entries.asStateFlow()

    fun record(
        reason: String,
        gateSummary: String,
        aimErrorDeg: Float? = null,
        targetLabel: String? = null,
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        val entry = AbortLogEntry(
            timestampMs = timestampMs,
            reason = reason,
            gateSummary = gateSummary,
            aimErrorDeg = aimErrorDeg,
            targetLabel = targetLabel,
        )
        synchronized(lock) {
            // Deduplicate identical consecutive reason within 2 seconds so logs stay readable
            val last = buffer.firstOrNull()
            if (last != null && last.reason == entry.reason && (timestampMs - last.timestampMs) < 2000L) {
                return
            }
            if (buffer.size >= MAX_ENTRIES) {
                buffer.removeLast()
            }
            buffer.addFirst(entry)
            _entries.value = buffer.toList()
        }
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _entries.value = emptyList()
        }
    }

    fun formatAsText(entries: List<AbortLogEntry> = _entries.value): String {
        if (entries.isEmpty()) return "CueSight Abort Log — empty"
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
        return buildString {
            appendLine("CueSight Abort Log (${entries.size} entries)")
            appendLine("----------------------------------------")
            for (e in entries) {
                val time = fmt.format(Date(e.timestampMs))
                val target = e.targetLabel?.let { " [#$it]" }.orEmpty()
                val err = e.aimErrorDeg?.let { " err=${"%.1f".format(it)}°" }.orEmpty()
                appendLine("$time$target$err — ${e.reason}")
                appendLine("  Gates: ${e.gateSummary}")
            }
        }
    }
}
