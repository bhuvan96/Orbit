package com.orbit.launcher.core

import android.content.Context
import android.os.Build
import android.util.Log
import com.orbit.launcher.BuildConfig
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lightweight, privacy-safe, in-memory diagnostics logger.
 *
 * Guarantees:
 * - Zero disk I/O and zero background flushing (zero battery overhead).
 * - Bounded 120-entry ring buffer guarded by an internal lock.
 * - Redacts OTPs/long digit runs, email addresses, and URL query strings before storing.
 * - Emits to [Log] only on debug builds; safe to invoke in plain JVM unit tests.
 */
object OrbitLog {

    const val MAX_ENTRIES = 120
    const val MAX_MESSAGE_CHARS = 160

    enum class Level { DEBUG, INFO, WARN, ERROR }

    data class Entry(
        val timestampMs: Long,
        val level: Level,
        val tag: String,
        val message: String,
        val errorType: String? = null
    )

    private val lock = Any()
    private val buffer = ArrayDeque<Entry>(MAX_ENTRIES)

    private val emailRegex = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val urlQueryRegex = Regex("(https?://[^\\s?#]+)\\?[^\\s#]*")
    private val longDigitsRegex = Regex("\\b\\d{4,}\\b")
    private val whitespaceRegex = Regex("\\s+")

    fun sanitize(raw: String): String {
        if (raw.isEmpty()) return ""
        val cleaned = raw
            .replace(urlQueryRegex, "$1?[redacted]")
            .replace(emailRegex, "[email]")
            .replace(longDigitsRegex, "[digits]")
            .replace(whitespaceRegex, " ")
            .trim()
        return if (cleaned.length <= MAX_MESSAGE_CHARS) cleaned else cleaned.take(MAX_MESSAGE_CHARS - 1) + "…"
    }

    fun d(tag: String, message: String) = record(Level.DEBUG, tag, message, null)

    fun i(tag: String, message: String) = record(Level.INFO, tag, message, null)

    fun w(tag: String, message: String, error: Throwable? = null) = record(Level.WARN, tag, message, error)

    fun e(tag: String, message: String, error: Throwable? = null) = record(Level.ERROR, tag, message, error)

    inline fun <T> runLogged(tag: String, op: String, block: () -> T): Result<T> =
        runCatching(block).onFailure { err ->
            w(tag, "$op failed", err)
        }

    fun entries(): List<Entry> = synchronized(lock) { buffer.toList() }

    fun clear() {
        synchronized(lock) { buffer.clear() }
    }

    fun exportReport(context: Context? = null): String {
        val snapshot = entries()
        val sb = StringBuilder(512)
        sb.append("Orbit Diagnostics Report\n")
        sb.append("Version: ").append(BuildConfig.VERSION_NAME)
            .append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
        if (context != null) {
            sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" • SDK ").append(Build.VERSION.SDK_INT).append('\n')
        }
        sb.append("Entries: ").append(snapshot.size).append('\n')
        if (snapshot.isEmpty()) {
            sb.append("(No events recorded in this session)\n")
            return sb.toString()
        }
        val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        for (entry in snapshot) {
            sb.append(fmt.format(Date(entry.timestampMs)))
                .append(" [").append(entry.level.name.first()).append("] ")
                .append(entry.tag).append(": ").append(entry.message)
            if (!entry.errorType.isNullOrBlank()) {
                sb.append(" (").append(entry.errorType).append(')')
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    private fun record(level: Level, tag: String, message: String, error: Throwable?) {
        val safeTag = tag.trim().take(28).ifEmpty { "Orbit" }
        val safeMessage = sanitize(message)
        val errorType = error?.javaClass?.simpleName?.takeIf { it.isNotBlank() }
        val entry = Entry(
            timestampMs = System.currentTimeMillis(),
            level = level,
            tag = safeTag,
            message = safeMessage,
            errorType = errorType
        )
        synchronized(lock) {
            if (buffer.size >= MAX_ENTRIES) {
                buffer.removeFirst()
            }
            buffer.addLast(entry)
        }
        if (BuildConfig.DEBUG) {
            runCatching {
                val androidTag = "Orbit/$safeTag"
                val line = if (errorType != null) "$safeMessage ($errorType)" else safeMessage
                when (level) {
                    Level.DEBUG -> Log.d(androidTag, line)
                    Level.INFO -> Log.i(androidTag, line)
                    Level.WARN -> Log.w(androidTag, line)
                    Level.ERROR -> Log.e(androidTag, line)
                }
            }
        }
    }
}
