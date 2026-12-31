package com.orbit.launcher.workspace

import android.content.Context
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.orbit.launcher.R
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.FocusTimerMode
import com.orbit.launcher.core.FocusTimerSession
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.smartspace.AudioOutputController
import com.orbit.launcher.smartspace.AudioOutputSnapshot
import com.orbit.launcher.smartspace.AudioRouteKind
import com.orbit.launcher.smartspace.FocusTimerParser
import com.orbit.launcher.smartspace.MediaInfo
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp

/**
 * Owns the Feed Media player, Audio Output switcher, Focus Mode chips,
 * and live Focus/Pomodoro Timer card.
 */
internal class FeedControlsSection(
    private val context: Context,
    private val hostView: View,
    private val isFeedVisible: () -> Boolean,
    private val onMediaOpen: () -> Unit,
    private val onMediaToggle: () -> Unit,
    private val onMediaNext: () -> Unit,
    private val onOpenAudioOutput: () -> Unit,
    private val onSelectFocusMode: (FocusMode) -> Unit,
    private val onStartQuickTimer: (Long, Boolean) -> Unit,
    private val onToggleTimerPause: () -> Unit,
    private val onExtendTimer: () -> Unit,
    private val onStopTimer: () -> Unit,
    private val onNextTimerPhase: () -> Unit
) {
    val mediaCard = LinearLayout(context)
    val audioOutputCard = LinearLayout(context)
    val focusCard = LinearLayout(context)
    val timerCard = LinearLayout(context)

    private val mediaArt = ImageView(context)
    private val mediaTitle = TextView(context)
    private val mediaArtist = TextView(context)
    private val mediaPlayBtn = ImageView(context)
    private val mediaNextBtn = ImageView(context)

    private val audioOutputIcon = ImageView(context)
    internal val audioOutputLabel = TextView(context)
    internal val audioOutputTitle = TextView(context)
    private val audioSwitchBtn = TextView(context)

    private val focusTitle = TextView(context)
    internal val focusChipRow = AdaptiveChipRow(context)
    private val focusDescView = TextView(context)

    private val timerHeaderTitle = TextView(context)
    private val timerStatusBadge = TextView(context)
    internal val timerChipRow = AdaptiveChipRow(context)
    private val timerSubtitleView = TextView(context)
    private val timerStatusBadgeBg = GradientDrawable().apply { cornerRadius = context.dp(12).toFloat() }

    private var palette = OrbitTheme.resolve(context)
    private var latestAudioSnapshot = AudioOutputSnapshot()
    private var currentFocusMode: FocusMode = FocusMode.ALL
    private var currentFocusTimer: FocusTimerSession? = null
    private var timerTickScheduled = false

    private val timerTickRunnable = object : Runnable {
        override fun run() {
            timerTickScheduled = false
            val session = currentFocusTimer ?: return
            if (!isFeedVisible() || !hostView.isAttachedToWindow) return
            updateTimerHeaderAndSubtitle(session)
            if (!session.isPaused && !session.isCompleted(System.currentTimeMillis())) {
                scheduleTimerTick()
            } else if (session.isCompleted(System.currentTimeMillis())) {
                renderTimerCard()
            }
        }
    }

    init {
        buildMediaCard()
        buildAudioOutputCard()
        buildFocusCard()
        buildTimerCard()
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        val cardBg = (0xDA shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        val stroke = (0x2A shl 24) or (palette.outlineVariant and 0x00FFFFFF)
        listOf(focusCard, timerCard).forEach { card ->
            card.background = GradientDrawable().apply {
                cornerRadius = context.dp(24).toFloat()
                setColor(cardBg)
                setStroke(context.dp(1), stroke)
            }
        }
        mediaCard.background = OrbitUi.rippleCard(cardBg, context.dp(24).toFloat(), palette, strokeColor = stroke, strokePx = context.dp(1))
        audioOutputCard.background = OrbitUi.rippleCard(cardBg, context.dp(24).toFloat(), palette, strokeColor = stroke, strokePx = context.dp(1))
        focusTitle.setTextColor(palette.primary)
        focusDescView.setTextColor(palette.onSurfaceVariant)
        timerHeaderTitle.setTextColor(palette.primary)
        timerSubtitleView.setTextColor(palette.onSurfaceVariant)
        mediaTitle.setTextColor(palette.onSurface)
        mediaArtist.setTextColor(palette.onSurfaceVariant)
        mediaPlayBtn.background = OrbitUi.rippleCard(palette.primaryContainer, context.dp(24).toFloat(), palette)
        mediaPlayBtn.setColorFilter(palette.onPrimaryContainer)
        mediaNextBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, context.dp(24).toFloat(), palette)
        mediaNextBtn.setColorFilter(palette.onSurface)
        audioOutputIcon.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(palette.primaryContainer) }
        audioOutputIcon.setColorFilter(palette.onPrimaryContainer)
        audioOutputLabel.setTextColor(palette.primary)
        audioOutputTitle.setTextColor(palette.onSurface)
        audioSwitchBtn.background = OrbitUi.rippleCard(palette.primaryContainer, context.dp(16).toFloat(), palette)
        audioSwitchBtn.setTextColor(palette.onPrimaryContainer)
        renderAudioOutput()
        renderFocusChips()
        renderTimerCard()
    }

    fun updateMedia(media: MediaInfo?) {
        if (media == null) {
            mediaCard.visibility = View.GONE
            return
        }
        mediaCard.visibility = View.VISIBLE
        mediaTitle.text = media.title
        mediaArtist.text = media.artist.ifBlank { "Playing" }
        if (media.art != null) mediaArt.setImageBitmap(media.art)
        else mediaArt.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_sparkle))
        mediaPlayBtn.setImageDrawable(
            ContextCompat.getDrawable(context, if (media.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        )
    }

    fun updateAudioOutput(snapshot: AudioOutputSnapshot) {
        latestAudioSnapshot = snapshot
        renderAudioOutput()
    }

    fun updateFocusMode(mode: FocusMode) {
        if (currentFocusMode == mode) return
        currentFocusMode = mode
        renderFocusChips()
    }

    fun updateFocusTimer(session: FocusTimerSession?) {
        currentFocusTimer = session
        renderTimerCard()
    }

    fun cancelTimerTick() {
        if (!timerTickScheduled) return
        timerTickScheduled = false
        hostView.removeCallbacks(timerTickRunnable)
    }

    fun renderTimerCard() {
        val session = currentFocusTimer
        updateTimerHeaderAndSubtitle(session)
        timerChipRow.removeAllViews()
        if (session == null || session.durationMs <= 0L) {
            cancelTimerTick()
            addTimerPill("5m", false) { onStartQuickTimer(5L * 60_000L, false) }
            addTimerPill("10m", false) { onStartQuickTimer(10L * 60_000L, false) }
            addTimerPill("15m", false) { onStartQuickTimer(15L * 60_000L, false) }
            addTimerPill("25m Pomo", true) { onStartQuickTimer(25L * 60_000L, true) }
            return
        }
        if (session.isCompleted(System.currentTimeMillis())) {
            cancelTimerTick()
            val nextLabel = when (session.mode) {
                FocusTimerMode.POMODORO_FOCUS -> "${(session.breakDurationMs / 60_000L).coerceAtLeast(1)}m Break"
                FocusTimerMode.POMODORO_BREAK -> "Next Focus"
                FocusTimerMode.COUNTDOWN -> "Restart"
            }
            addTimerPill(nextLabel, true, onNextTimerPhase)
            addTimerPill("Done", false, onStopTimer)
        } else {
            addTimerPill(if (session.isPaused) "Resume" else "Pause", true, onToggleTimerPause)
            addTimerPill("+5m", false, onExtendTimer)
            addTimerPill("Stop", false, onStopTimer)
            if (!session.isPaused && isFeedVisible()) scheduleTimerTick() else cancelTimerTick()
        }
    }

    private fun scheduleTimerTick() {
        if (timerTickScheduled || !isFeedVisible() || !hostView.isAttachedToWindow || hostView.windowVisibility != View.VISIBLE) return
        val session = currentFocusTimer ?: return
        if (session.isPaused) return
        val remMs = session.remainingMs(System.currentTimeMillis())
        val delayMs = (remMs % 1000L).let { if (it == 0L) 1000L else it }.coerceIn(50L, 1000L)
        timerTickScheduled = true
        hostView.postDelayed(timerTickRunnable, delayMs)
    }

    private fun renderAudioOutput() {
        val activeName = latestAudioSnapshot.activeDeviceName.ifBlank {
            context.getString(R.string.ws_audio_output_default_device)
        }
        audioOutputTitle.text = activeName
        audioOutputCard.contentDescription = "${context.getString(R.string.ws_audio_output)} • $activeName"
        val activeKind = latestAudioSnapshot.devices.firstOrNull { it.isActive }?.kind ?: AudioRouteKind.PHONE
        audioOutputIcon.setImageDrawable(ContextCompat.getDrawable(context, OrbitUi.audioKindIconRes(activeKind, activeName)))
        audioOutputIcon.setColorFilter(palette.onPrimaryContainer)
    }

    private fun renderFocusChips() {
        focusDescView.text = FocusModeFilter.description(currentFocusMode)
        focusChipRow.removeAllViews()
        FocusMode.values().forEach { mode ->
            val selected = mode == currentFocusMode
            val label = FocusModeFilter.label(mode)
            val wrap = FrameLayout(context).apply {
                isClickable = true
                isFocusable = true
                contentDescription = label
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    updateFocusMode(mode)
                    onSelectFocusMode(mode)
                }
            }
            val chip = TextView(context).apply {
                text = label
                textSize = 12.5f
                gravity = Gravity.CENTER
                isSingleLine = true
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                isDuplicateParentStateEnabled = true
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
                background = OrbitUi.rippleCard(
                    if (selected) palette.primaryContainer else palette.surfaceContainerHighest,
                    context.dp(16).toFloat(),
                    palette
                )
                setTextColor(if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant)
            }
            wrap.addView(chip, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            focusChipRow.addView(wrap, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(48)))
        }
    }

    private fun updateTimerHeaderAndSubtitle(session: FocusTimerSession?) {
        if (session == null || session.durationMs <= 0L) {
            timerStatusBadge.visibility = View.GONE
            timerSubtitleView.text = context.getString(R.string.ws_shows_live_in_smartspace_or_type_timer_or_po)
            return
        }
        val nowMs = System.currentTimeMillis()
        val done = session.isCompleted(nowMs)
        val remMs = session.remainingMs(nowMs)
        val modeLabel = when (session.mode) {
            FocusTimerMode.POMODORO_FOCUS -> if (session.label.isNotBlank()) session.label else "Pomodoro Focus"
            FocusTimerMode.POMODORO_BREAK -> "Pomodoro Break"
            FocusTimerMode.COUNTDOWN -> if (session.label.isNotBlank()) session.label else "Countdown"
        }
        timerStatusBadge.visibility = View.VISIBLE
        timerStatusBadge.text = if (done) "Done" else FocusTimerParser.formatMmSs(remMs)
        timerStatusBadgeBg.setColor(if (done || !session.isPaused) palette.primaryContainer else palette.surfaceContainerHighest)
        if (timerStatusBadge.background !== timerStatusBadgeBg) timerStatusBadge.background = timerStatusBadgeBg
        timerStatusBadge.setTextColor(if (done || !session.isPaused) palette.onPrimaryContainer else palette.onSurfaceVariant)
        timerSubtitleView.text = when {
            done && session.mode == FocusTimerMode.POMODORO_FOCUS ->
                "$modeLabel finished • Ready for a ${(session.breakDurationMs / 60_000L).coerceAtLeast(1)}m break"
            done && session.mode == FocusTimerMode.POMODORO_BREAK ->
                "Break finished • Ready for next focus session"
            done -> "$modeLabel finished"
            session.isPaused -> "$modeLabel paused"
            else -> "$modeLabel running in Smartspace"
        }
    }

    private fun addTimerPill(label: String, accent: Boolean, onClick: () -> Unit) {
        val wrap = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            contentDescription = label
            setOnClickListener {
                OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                onClick()
            }
        }
        val chip = TextView(context).apply {
            text = label
            textSize = 12.5f
            gravity = Gravity.CENTER
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            isDuplicateParentStateEnabled = true
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
            background = OrbitUi.rippleCard(
                if (accent) palette.primaryContainer else palette.surfaceContainerHighest,
                context.dp(16).toFloat(),
                palette
            )
            setTextColor(if (accent) palette.onPrimaryContainer else palette.onSurface)
        }
        wrap.addView(chip, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        timerChipRow.addView(wrap, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(48)))
    }

    private fun buildMediaCard() {
        mediaCard.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(14), context.dp(14), context.dp(14), context.dp(14))
            visibility = View.GONE
            contentDescription = context.getString(R.string.ws_return_to_playing_media)
            setOnClickListener {
                OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
                onMediaOpen()
            }
        }
        mediaArt.apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, context.dp(14).toFloat())
                }
            }
            layoutParams = LinearLayout.LayoutParams(context.dp(52), context.dp(52)).apply { marginEnd = context.dp(12) }
        }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        mediaTitle.apply {
            textSize = 15f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        mediaArtist.apply {
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        col.addView(mediaTitle)
        col.addView(mediaArtist)
        mediaPlayBtn.apply {
            contentDescription = context.getString(R.string.cd_media_play_pause)
            setPadding(context.dp(12), context.dp(12), context.dp(12), context.dp(12))
            setOnClickListener {
                OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
                it.scaleX = 0.90f; it.scaleY = 0.90f
                SpringPhysics.releaseBounce(it)
                onMediaToggle()
            }
        }
        mediaNextBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_next))
            contentDescription = context.getString(R.string.cd_media_next)
            setPadding(context.dp(12), context.dp(12), context.dp(12), context.dp(12))
            setOnClickListener {
                OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
                onMediaNext()
            }
        }
        mediaCard.addView(mediaArt)
        mediaCard.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        mediaCard.addView(mediaPlayBtn, LinearLayout.LayoutParams(context.dp(48), context.dp(48)).apply { marginEnd = context.dp(6) })
        mediaCard.addView(mediaNextBtn, LinearLayout.LayoutParams(context.dp(48), context.dp(48)))
    }

    private fun buildAudioOutputCard() {
        val openSheet = {
            onOpenAudioOutput()
        }
        audioOutputCard.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(14), context.dp(8), context.dp(14), context.dp(8))
            setOnClickListener { openSheet() }
        }
        audioOutputIcon.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_phone))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
        }
        audioOutputLabel.apply {
            text = context.getString(R.string.ws_audio_output)
            textSize = 11.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        audioOutputTitle.apply {
            text = context.getString(R.string.ws_audio_output_default_device)
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(audioOutputLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(audioOutputTitle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        audioSwitchBtn.apply {
            text = context.getString(R.string.ws_switch)
            textSize = 12.5f
            gravity = Gravity.CENTER
            isDuplicateParentStateEnabled = true
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(14), context.dp(7), context.dp(14), context.dp(7))
        }
        val audioSwitchWrap = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            minimumWidth = context.dp(48)
            minimumHeight = context.dp(48)
            contentDescription = context.getString(R.string.cd_audio_output)
            setOnClickListener { openSheet() }
            addView(audioSwitchBtn, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        audioOutputCard.addView(audioOutputIcon, LinearLayout.LayoutParams(context.dp(36), context.dp(36)).apply { marginEnd = context.dp(12) })
        audioOutputCard.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        audioOutputCard.addView(audioSwitchWrap, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, context.dp(48)).apply { marginStart = context.dp(8) })
    }

    private fun buildFocusCard() {
        focusCard.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(14))
        }
        focusTitle.apply {
            text = context.getString(R.string.ws_focus_mode)
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, 0, 0, context.dp(4))
        }
        focusCard.addView(focusTitle)
        focusCard.addView(focusChipRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        focusDescView.apply {
            textSize = 12f
            setPadding(0, context.dp(4), 0, 0)
        }
        focusCard.addView(focusDescView)
        renderFocusChips()
    }

    private fun buildTimerCard() {
        timerCard.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(14))
        }
        val hdr = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, context.dp(4))
        }
        timerHeaderTitle.apply {
            text = context.getString(R.string.ws_focus_timer)
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        timerStatusBadge.apply {
            textSize = 12.5f
            fontFeatureSettings = "tnum"
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(10), context.dp(3), context.dp(10), context.dp(3))
            visibility = View.GONE
        }
        hdr.addView(timerHeaderTitle, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        hdr.addView(timerStatusBadge, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        timerCard.addView(hdr, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        timerCard.addView(timerChipRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        timerSubtitleView.apply {
            textSize = 12f
            setPadding(0, context.dp(4), 0, 0)
        }
        timerCard.addView(timerSubtitleView)
        renderTimerCard()
    }

    /**
     * Measures chip children at their natural widths first so longer labels never wrap mid-word
     * or truncate. When all chips fit on one row, distributes surplus width evenly across chips;
     * on narrow screens or large font scales, wraps cleanly onto multiple uniform-height rows.
     */
    internal class AdaptiveChipRow(context: Context) : ViewGroup(context) {
        private val horizontalSpacingPx = context.dp(6)
        private val verticalSpacingPx = context.dp(6)
        private val measuredRows = ArrayList<ArrayList<View>>()
        private val rowPool = ArrayList<ArrayList<View>>()
        private val measuredRowHeights = ArrayList<Int>()

        private fun obtainRow(): ArrayList<View> =
            if (rowPool.isNotEmpty()) rowPool.removeAt(rowPool.lastIndex) else ArrayList(4)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            for (row in measuredRows) {
                row.clear()
                rowPool.add(row)
            }
            measuredRows.clear()
            measuredRowHeights.clear()

            val maxW = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
            val availW = (maxW - paddingLeft - paddingRight).coerceAtLeast(1)

            var currentRow: ArrayList<View>? = null
            var rowW = 0
            val cwSpec = MeasureSpec.makeMeasureSpec(availW, MeasureSpec.AT_MOST)
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == View.GONE) continue
                val lpH = child.layoutParams?.height ?: LayoutParams.WRAP_CONTENT
                val chSpec = if (lpH > 0) {
                    MeasureSpec.makeMeasureSpec(lpH, MeasureSpec.EXACTLY)
                } else {
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                }
                child.measure(cwSpec, chSpec)
                val childW = child.measuredWidth
                if (currentRow == null || (currentRow.isNotEmpty() && rowW + horizontalSpacingPx + childW > availW)) {
                    currentRow = obtainRow()
                    measuredRows.add(currentRow)
                    rowW = 0
                }
                if (currentRow.isNotEmpty()) rowW += horizontalSpacingPx
                currentRow.add(child)
                rowW += childW
            }

            if (measuredRows.isEmpty()) {
                setMeasuredDimension(maxW, resolveSize(paddingTop + paddingBottom, heightMeasureSpec))
                return
            }

            if (measuredRows.size == 1) {
                val row = measuredRows[0]
                val naturalSum = row.sumOf { it.measuredWidth } + horizontalSpacingPx * (row.size - 1)
                val extra = (availW - naturalSum).coerceAtLeast(0)
                val baseExtra = extra / row.size
                val rem = extra % row.size
                val rowH = row.maxOf { it.measuredHeight }
                row.forEachIndexed { idx, child ->
                    val targetW = child.measuredWidth + baseExtra + if (idx < rem) 1 else 0
                    child.measure(
                        MeasureSpec.makeMeasureSpec(targetW, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(rowH, MeasureSpec.EXACTLY)
                    )
                }
                measuredRowHeights.add(rowH)
            } else {
                for (row in measuredRows) {
                    val rowH = row.maxOf { it.measuredHeight }
                    for (child in row) {
                        child.measure(
                            MeasureSpec.makeMeasureSpec(child.measuredWidth.coerceAtMost(availW), MeasureSpec.EXACTLY),
                            MeasureSpec.makeMeasureSpec(rowH, MeasureSpec.EXACTLY)
                        )
                    }
                    measuredRowHeights.add(rowH)
                }
            }

            val totalH = paddingTop + paddingBottom +
                measuredRowHeights.sum() +
                verticalSpacingPx * (measuredRows.size - 1)
            setMeasuredDimension(maxW, resolveSize(totalH, heightMeasureSpec))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            var y = paddingTop
            for (rowIndex in measuredRows.indices) {
                val row = measuredRows[rowIndex]
                val rowH = measuredRowHeights[rowIndex]
                var x = paddingLeft
                for (child in row) {
                    val w = child.measuredWidth
                    child.layout(x, y, x + w, y + rowH)
                    x += w + horizontalSpacingPx
                }
                y += rowH + verticalSpacingPx
            }
        }
    }
}
