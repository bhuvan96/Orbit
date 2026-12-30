package com.orbit.launcher.search

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ClipKind {
    LINK,
    PHONE,
    CODE,
    TEXT
}

data class ClipboardItem(
    val id: String,
    val text: String,
    val kind: ClipKind,
    val timestampMs: Long
)

/**
 * In-memory foreground-only Clipboard Vault with smart classification and strict
 * sensitive-content skipping (ClipDescription.EXTRA_IS_SENSITIVE).
 */
class ClipboardVault(private val maxItems: Int = 8) {

    private val entries = ArrayList<ClipboardItem>(maxItems)
    private var seq = 0L
    private var lastCapturedClipTimestamp: Long = 0L
    private val _latestItem = MutableStateFlow<ClipboardItem?>(null)
    val latestItem: StateFlow<ClipboardItem?> = _latestItem.asStateFlow()

    @Synchronized
    fun captureFromClipboard(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return false
        val desc = runCatching { cm.primaryClipDescription }.getOrNull() ?: return false
        if (isSensitiveClip(desc) || !isTextClip(desc)) return false
        val clipTimestamp = desc.timestamp
        if (clipTimestamp > 0L && clipTimestamp == lastCapturedClipTimestamp) return false
        val clip = runCatching { cm.primaryClip }.getOrNull() ?: return false
        if (clipTimestamp > 0L) {
            lastCapturedClipTimestamp = clipTimestamp
        }
        if (clip.itemCount <= 0) return false
        val text = clip.getItemAt(0)?.text?.toString()?.trim().orEmpty()
        if (text.length !in 2..280) return false
        if (clipTimestamp == 0L && entries.firstOrNull()?.text == text) return false
        recordText(text, nowMs)
        return true
    }

    private fun isTextClip(desc: ClipDescription): Boolean =
        desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
            desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)

    @Synchronized
    fun recordText(rawText: String, nowMs: Long = System.currentTimeMillis()) {
        val clean = rawText.trim()
        if (clean.length < 2 || clean.length > 280) return
        entries.removeAll { it.text == clean }
        val kind = classifyClip(clean)
        seq++
        entries.add(0, ClipboardItem(id = "clip_$seq", text = clean, kind = kind, timestampMs = nowMs))
        while (entries.size > maxItems) {
            entries.removeAt(entries.lastIndex)
        }
        _latestItem.value = entries.firstOrNull()
    }

    @Synchronized
    fun replaceItemText(
        id: String,
        newText: String,
        nowMs: Long = System.currentTimeMillis()
    ): ClipboardItem? {
        val clean = newText.trim()
        if (clean.length < 2 || clean.length > 280) return null
        val kind = classifyClip(clean)
        entries.removeAll { it.text == clean && it.id != id }
        val existingIdx = entries.indexOfFirst { it.id == id }
        return if (existingIdx >= 0) {
            val updated = entries[existingIdx].copy(
                text = clean,
                kind = kind,
                timestampMs = nowMs
            )
            entries[existingIdx] = updated
            _latestItem.value = entries.firstOrNull()
            updated
        } else {
            seq++
            val inserted = ClipboardItem(id = "clip_$seq", text = clean, kind = kind, timestampMs = nowMs)
            entries.add(0, inserted)
            while (entries.size > maxItems) {
                entries.removeAt(entries.lastIndex)
            }
            _latestItem.value = entries.firstOrNull()
            inserted
        }
    }

    @Synchronized
    fun items(): List<ClipboardItem> = entries.toList()

    @Synchronized
    fun clear() {
        entries.clear()
        _latestItem.value = null
    }

    @Synchronized
    fun remove(id: String) {
        entries.removeAll { it.id == id }
        _latestItem.value = entries.firstOrNull()
    }

    private fun isSensitiveClip(desc: ClipDescription): Boolean {
        val extras = desc.extras ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false)
        } else {
            extras.getBoolean("android.content.extra.IS_SENSITIVE", false)
        }
    }

    companion object {
        private val URL_REGEX = Regex("^(https?://|www\\.)\\S+", RegexOption.IGNORE_CASE)
        private val PHONE_REGEX = Regex("^[+(]?[0-9][0-9()\\s.-]{5,19}[0-9]$")
        private val CODE_REGEX = Regex("^[0-9]{4,8}$")

        fun classifyClip(raw: String): ClipKind {
            val s = raw.trim()
            if (s.isEmpty()) return ClipKind.TEXT
            if (URL_REGEX.matches(s)) return ClipKind.LINK
            if (CODE_REGEX.matches(s)) return ClipKind.CODE
            val digits = s.count { it.isDigit() }
            if (PHONE_REGEX.matches(s) && digits in 7..15) return ClipKind.PHONE
            return ClipKind.TEXT
        }
    }
}
