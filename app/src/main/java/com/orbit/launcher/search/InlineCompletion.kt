package com.orbit.launcher.search

import android.content.Context
import android.graphics.Canvas
import android.text.Layout
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.appcompat.widget.AppCompatEditText
import kotlin.math.abs

/**
 * Pure Kotlin Spotlight-style inline ghost completion resolver.
 * Given the user's current raw input and ranked Command Palette results, returns only
 * the untyped suffix of the highest-priority prefix match (e.g. `"doo"` + `"DoorDash"` -> `"rDash"`).
 */
object InlineCompletionResolver {

    /** Preserves explicit `? ` or `g ` prefixes when filling a Google suggestion into the input bar. */
    fun formatFilledSuggestion(currentInput: String, suggestion: String): String {
        val trimmedStart = currentInput.trimStart()
        return when {
            trimmedStart.startsWith("?") -> "? $suggestion"
            trimmedStart.startsWith("g ", ignoreCase = true) -> "g $suggestion"
            else -> suggestion
        }
    }

    fun resolveSuffix(
        rawInput: String,
        results: List<SearchResult>,
        previousFullCompletion: String? = null
    ): String? {
        if (rawInput.isEmpty() || rawInput[0].isWhitespace()) return null

        // 1. Snippet prefix completion (`;addr` -> `ress`)
        if (rawInput.startsWith(";")) {
            val triggerPrefix = rawInput.substring(1)
            if (triggerPrefix.isNotEmpty()) {
                for (result in results) {
                    if (result is SearchResult.SnippetResult) {
                        val full = ";${result.snippet.trigger}"
                        if (full.length > rawInput.length && full.startsWith(rawInput, ignoreCase = true)) {
                            return full.substring(rawInput.length)
                        }
                    }
                }
            }
            return null
        }

        // 2. Explicit `? <prompt>` or `g <prompt>` Google Search completion
        val questionPrefix = extractExplicitGooglePrefix(rawInput)
        if (questionPrefix != null) {
            val (prefix, queryPart) = questionPrefix
            if (queryPart.isEmpty()) return null
            findSuggestionSuffix(queryPart, results)?.let { return it }
            return carryOverSuffix(rawInput, previousFullCompletion, expectedPrefix = prefix)
        }

        // 3. Top AppResult prefix match (Apple Spotlight behavior: `"doo"` -> `"rDash"` for DoorDash)
        val topApp = results.firstOrNull { it is SearchResult.AppResult } as? SearchResult.AppResult
        if (topApp != null) {
            val label = topApp.entry.label
            if (label.length > rawInput.length && label.startsWith(rawInput, ignoreCase = true)) {
                return label.substring(rawInput.length)
            }
        }

        // 4. Secondary prefix matches (SystemCommand, Shortcut, Contact)
        for (result in results) {
            val candidate = when (result) {
                is SearchResult.SystemCommand -> result.title
                is SearchResult.ShortcutResult -> result.label
                is SearchResult.ContactResult -> result.displayName
                else -> null
            } ?: continue
            if (candidate.length > rawInput.length && candidate.startsWith(rawInput, ignoreCase = true)) {
                return candidate.substring(rawInput.length)
            }
        }

        // 5. Live Google Search suggestion prefix match (for 4+ char Google-only queries)
        findSuggestionSuffix(rawInput, results)?.let { return it }

        // 6. Seamless carry-over while typing into an already-matched completion (zero flicker while async refreshes)
        return carryOverSuffix(rawInput, previousFullCompletion, expectedPrefix = "")
    }

    private fun findSuggestionSuffix(queryPart: String, results: List<SearchResult>): String? {
        for (result in results) {
            if (result is SearchResult.WebSuggestion && !result.isDirectAnswer && result.url.isNullOrBlank()) {
                val candidate = result.query
                if (candidate.length > queryPart.length && candidate.startsWith(queryPart, ignoreCase = true)) {
                    return candidate.substring(queryPart.length)
                }
            }
        }
        return null
    }

    private fun extractExplicitGooglePrefix(rawInput: String): Pair<String, String>? {
        if (rawInput.startsWith("?")) {
            val afterQ = rawInput.substring(1)
            val leadingSpaces = afterQ.takeWhile { it == ' ' }
            val prefix = "?$leadingSpaces"
            return prefix to rawInput.substring(prefix.length)
        }
        if (rawInput.length >= 2 && (rawInput[0] == 'g' || rawInput[0] == 'G') && rawInput[1] == ' ') {
            val afterG = rawInput.substring(1)
            val leadingSpaces = afterG.takeWhile { it == ' ' }
            val prefix = "${rawInput[0]}$leadingSpaces"
            return prefix to rawInput.substring(prefix.length)
        }
        return null
    }

    private fun carryOverSuffix(
        rawInput: String,
        previousFullCompletion: String?,
        expectedPrefix: String
    ): String? {
        if (previousFullCompletion.isNullOrEmpty()) return null
        if (expectedPrefix.isNotEmpty() && !previousFullCompletion.startsWith(expectedPrefix, ignoreCase = true)) {
            return null
        }
        return if (
            previousFullCompletion.length > rawInput.length &&
            previousFullCompletion.startsWith(rawInput, ignoreCase = true)
        ) {
            previousFullCompletion.substring(rawInput.length)
        } else {
            null
        }
    }
}

/**
 * Single-line EditText that renders a greyed-out inline autocomplete suffix directly in [onDraw]
 * without mutating the Editable buffer, keeping Android IME composing text, swipe-typing, and
 * cursor movement completely glitch-free.
 */
class InlineGhostEditText @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : AppCompatEditText(context, attrs) {

    private val ghostPaint = TextPaint()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var ghostSuffix: String? = null
    private var ghostColor: Int = 0x80888888.toInt()
    private var lastGhostStartX: Float = -1f
    private var lastGhostEndX: Float = -1f
    private var touchDownX: Float = 0f
    private var touchDownY: Float = 0f
    private var touchDownOnGhost: Boolean = false

    fun setGhostColor(color: Int) {
        if (ghostColor != color) {
            ghostColor = color
            invalidate()
        }
    }

    fun setGhostSuffix(suffix: String?) {
        val normalized = suffix?.takeIf { it.isNotEmpty() }
        if (ghostSuffix != normalized) {
            ghostSuffix = normalized
            if (normalized == null) {
                lastGhostStartX = -1f
                lastGhostEndX = -1f
            }
            invalidate()
        }
    }

    fun acceptGhostSuffix(): Boolean {
        val suffix = ghostSuffix ?: return false
        val current = text?.toString().orEmpty()
        if (current.isEmpty()) return false
        val full = current + suffix
        ghostSuffix = null
        lastGhostStartX = -1f
        lastGhostEndX = -1f
        setText(full)
        setSelection(full.length)
        return true
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        if (ghostSuffix != null) {
            invalidate()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchDownX = event.x
                touchDownY = event.y
                val contentX = event.x + scrollX
                touchDownOnGhost = !ghostSuffix.isNullOrEmpty() &&
                    isCursorAtEnd() &&
                    lastGhostStartX >= 0f &&
                    lastGhostEndX > lastGhostStartX &&
                    contentX >= lastGhostStartX
            }
            MotionEvent.ACTION_MOVE -> {
                if (touchDownOnGhost &&
                    (abs(event.x - touchDownX) > touchSlop || abs(event.y - touchDownY) > touchSlop)
                ) {
                    touchDownOnGhost = false
                }
            }
            MotionEvent.ACTION_UP -> {
                if (touchDownOnGhost) {
                    touchDownOnGhost = false
                    val handled = super.onTouchEvent(event)
                    if (!ghostSuffix.isNullOrEmpty() && isCursorAtEnd()) {
                        acceptGhostSuffix()
                    }
                    return handled
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                touchDownOnGhost = false
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if ((keyCode == KeyEvent.KEYCODE_TAB || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) &&
            !ghostSuffix.isNullOrEmpty() &&
            isCursorAtEnd()
        ) {
            if (acceptGhostSuffix()) return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun isCursorAtEnd(): Boolean {
        val len = text?.length ?: 0
        return len > 0 && selectionStart == len && selectionEnd == len
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        lastGhostStartX = -1f
        lastGhostEndX = -1f
        val suffix = ghostSuffix ?: return
        val currentText = text ?: return
        val textLen = currentText.length
        if (textLen == 0 || !isCursorAtEnd()) return
        val textLayout = layout ?: return
        if (textLayout.lineCount <= 0) return
        if (textLayout.getParagraphDirection(0) != Layout.DIR_LEFT_TO_RIGHT) return

        val textEndX = compoundPaddingLeft + textLayout.getPrimaryHorizontal(textLen)
        val maxRight = (scrollX + width - compoundPaddingRight).toFloat()
        val availableWidth = maxRight - textEndX
        if (availableWidth <= 4f) return

        ghostPaint.set(paint)
        ghostPaint.color = ghostColor

        val vspace = height - compoundPaddingTop - compoundPaddingBottom
        val verticalOffset: Float = when (gravity and Gravity.VERTICAL_GRAVITY_MASK) {
            Gravity.CENTER_VERTICAL -> ((vspace - textLayout.height) / 2f).coerceAtLeast(0f)
            Gravity.BOTTOM -> (vspace - textLayout.height).toFloat().coerceAtLeast(0f)
            else -> 0f
        }
        val baselineY = compoundPaddingTop + verticalOffset + textLayout.getLineBaseline(0).toFloat()
        val ellipsized = TextUtils.ellipsize(suffix, ghostPaint, availableWidth, TextUtils.TruncateAt.END)
        if (ellipsized.isNotEmpty()) {
            canvas.drawText(ellipsized, 0, ellipsized.length, textEndX, baselineY, ghostPaint)
            lastGhostStartX = textEndX
            lastGhostEndX = textEndX + ghostPaint.measureText(ellipsized, 0, ellipsized.length)
        }
    }
}
