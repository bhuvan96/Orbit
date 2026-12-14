package com.orbit.launcher.search

import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.QuickNote

/**
 * Normalizes Quick Capture notes and tasks with clean sentence-case capitalization
 * while preserving acronyms and intentional mixed-case tokens (e.g. IBKR, iPhone).
 */
object QuickNoteFormatter {

    fun capitalizeSentences(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val out = StringBuilder(trimmed.length)
        var capNext = true
        var sawTerminator = false

        for (i in trimmed.indices) {
            val ch = trimmed[i]
            when {
                ch == '\n' -> {
                    out.append(ch)
                    capNext = true
                    sawTerminator = false
                }
                ch == '.' || ch == '!' || ch == '?' -> {
                    out.append(ch)
                    sawTerminator = true
                }
                ch.isWhitespace() -> {
                    out.append(ch)
                    if (sawTerminator) {
                        capNext = true
                        sawTerminator = false
                    }
                }
                capNext && ch.isLetter() -> {
                    out.append(if (ch.isLowerCase()) ch.titlecaseChar() else ch)
                    capNext = false
                    sawTerminator = false
                }
                else -> {
                    out.append(ch)
                    if (ch.isLetterOrDigit()) {
                        capNext = false
                    }
                    sawTerminator = false
                }
            }
        }
        return out.toString()
    }
}

/**
 * Prefix quick-capture parser (`n <note>` or `t <task>`) + instant local note search.
 */
class QuickCaptureStore(private val store: OrbitStore) {

    fun parseCapture(query: String): SearchResult.QuickCaptureAction? {
        val trimmed = query.trimStart()
        val isNote = trimmed.startsWith("n ", ignoreCase = true)
        val isTask = trimmed.startsWith("t ", ignoreCase = true)
        if (!isNote && !isTask) return null

        val body = QuickNoteFormatter.capitalizeSentences(trimmed.substring(2))
        if (body.isEmpty()) return null
        return SearchResult.QuickCaptureAction(
            id = if (isTask) "capture_task" else "capture_note",
            text = body,
            isTask = isTask
        )
    }

    fun commitCapture(action: SearchResult.QuickCaptureAction) {
        store.addQuickNote(action.text, action.isTask)
    }

    fun searchNotes(query: String): List<SearchResult.NoteResult> {
        val q = query.trim().lowercase()
        if (q.length < 2) return emptyList()
        return store.notes.value
            .asSequence()
            .filter { it.text.lowercase().contains(q) }
            .take(4)
            .map { SearchResult.NoteResult("note_${it.id}", it) }
            .toList()
    }

    fun notes(): List<QuickNote> = store.notes.value
}
