package com.orbit.launcher.workspace

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.text.TextUtils
import android.util.AttributeSet
import android.util.SizeF
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.R
import com.orbit.launcher.core.FeedSectionId
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusTimerSession
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.ParkedCarSession
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.smartspace.ActiveNotificationItem
import com.orbit.launcher.smartspace.AudioOutputController
import com.orbit.launcher.smartspace.AudioOutputSnapshot
import com.orbit.launcher.smartspace.BluetoothDeviceBattery
import com.orbit.launcher.smartspace.CalendarEventItem
import com.orbit.launcher.smartspace.CatchUpCapsuleEngine
import com.orbit.launcher.smartspace.DepartureBrief
import com.orbit.launcher.smartspace.MediaInfo
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp
import com.orbit.launcher.widgets.OrbitWidgetHost
import com.orbit.launcher.widgets.OrbitWidgetHostView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.EnumMap
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Pure helpers for building system-backed AppWidget refresh payloads for the Feed pinned widget.
 */
internal object FeedWidgetRefresher {
    const val EXTRA_REFRESH_TS = "orbit_refresh_ts"

    fun buildRefreshOptions(existing: Bundle?, nowMs: Long): Bundle =
        (if (existing != null) Bundle(existing) else Bundle()).apply {
            putLong(EXTRA_REFRESH_TS, nowMs)
        }

    fun buildUpdateIntent(provider: ComponentName, widgetId: Int): Intent =
        Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).apply {
            component = provider
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(widgetId))
        }
}

/**
 * Left-swipe Cockpit Feed Pane.
 * Strictly dormant when off-screen: battery receiver and timer ticks run only while visible.
 */
class FeedPaneView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : ScrollView(context, attrs) {

    private val contentCol = LinearLayout(context)
    private val editBanner = LinearLayout(context)
    private val editHintText = TextView(context)
    internal val editResetBtn = TextView(context)
    internal val editDoneBtn = TextView(context)
    internal val sectionsContainer = LinearLayout(context)

    private val agendaCard = LinearLayout(context)
    private val agendaHeaderTitle = TextView(context)
    private val agendaList = LinearLayout(context)

    private val widgetCard = LinearLayout(context)
    private val widgetHeaderRow = LinearLayout(context)
    private val widgetHeaderTitle = TextView(context)
    internal val widgetRefreshBtn = ImageView(context)
    private val widgetStage = FrameLayout(context)
    private val widgetPlaceholder = TextView(context)

    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var widgetHost: OrbitWidgetHost? = null
    private var appWidgetManager: AppWidgetManager? = null
    private var boundWidgetId: Int = 0
    private var feedVisible = false
    private var editMode = false
    private var currentSectionOrder: List<FeedSectionId> = FeedSectionId.DEFAULT_ORDER
    private var appliedSectionOrder: List<FeedSectionId> = emptyList()
    private val sectionSlots = EnumMap<FeedSectionId, FeedSectionSlotView>(FeedSectionId::class.java)

    // Drag-to-reorder transient state
    private var dragStartRawY = 0f
    private var dragStartScrollY = 0
    private var dragOrderDirty = false

    var onMediaToggle: (() -> Unit)? = null
    var onMediaNext: (() -> Unit)? = null
    var onMediaOpen: (() -> Unit)? = null
    var onAddQuickNote: ((String, Boolean, List<String>, Boolean) -> Unit)? = null
    var onUpdateQuickNote: ((String, String, Boolean, List<String>, Boolean) -> Unit)? = null
    var onPickNoteImages: ((Int, (List<String>) -> Unit) -> Unit)? = null
    var onAttachLatestScreenshot: (((String?) -> Unit) -> Unit)? = null
    var onToggleNoteDone: ((String) -> Unit)? = null
    var onToggleNotePinned: ((String) -> Unit)? = null
    var onMakeNotesPrivate: ((List<String>) -> Unit)? = null
    var onOpenPrivateVault: (() -> Unit)? = null
    var onDeleteNote: ((String) -> Unit)? = null
    var onRemoveDigestPackage: ((String) -> Unit)? = null
    var onPickFeedWidget: (() -> Unit)? = null
    var onRemoveFeedWidget: (() -> Unit)? = null
    var onSectionOrderChanged: ((List<FeedSectionId>) -> Unit)? = null
    var onOpenAudioOutput: (() -> Unit)? = null
    var onRefreshAudioOutput: (() -> Unit)? = null
    var onOpenSettings: (() -> Unit)? = null
    var onSelectFocusMode: ((FocusMode) -> Unit)? = null
    var onStartQuickTimer: ((durationMs: Long, isPomodoro: Boolean) -> Unit)? = null
    var onToggleTimerPause: (() -> Unit)? = null
    var onExtendTimer: (() -> Unit)? = null
    var onStopTimer: (() -> Unit)? = null
    var onNextTimerPhase: (() -> Unit)? = null
    var onOpenParkedCarDetails: (() -> Unit)? = null
    var onParkedCarQuickMeter: ((Int) -> Unit)? = null
    var onParkedCarClear: (() -> Unit)? = null
    var parkedPhotoLoader: ((String) -> Bitmap?)? = null
    var onDepartureNavigate: ((String) -> Unit)? = null
    var onDepartureOpenEvent: ((Long) -> Unit)? = null
    var onDepartureDismiss: ((String) -> Unit)? = null

    private val noteEditorSheet: FeedNoteEditorSheet by lazy {
        FeedNoteEditorSheet(object : FeedNoteEditorSheet.Host {
            override val context get() = this@FeedPaneView.context
            override val palette get() = this@FeedPaneView.palette
            override fun postToView(action: () -> Unit) {
                this@FeedPaneView.post(action)
            }
            override fun onPickNoteImages(remaining: Int, callback: (List<String>) -> Unit) {
                onPickNoteImages?.invoke(remaining, callback)
            }
            override fun hasAttachLatestScreenshot(): Boolean = onAttachLatestScreenshot != null
            override fun onAttachLatestScreenshot(callback: (String?) -> Unit) {
                onAttachLatestScreenshot?.invoke(callback)
            }
            override fun onAddQuickNote(text: String, asTask: Boolean, attachments: List<String>, isPrivate: Boolean) {
                onAddQuickNote?.invoke(text, asTask, attachments, isPrivate)
            }
            override fun onUpdateQuickNote(id: String, text: String, asTask: Boolean, attachments: List<String>, isPrivate: Boolean) {
                onUpdateQuickNote?.invoke(id, text, asTask, attachments, isPrivate)
            }
        })
    }

    internal val headerSection = FeedHeaderStatusSection(
        context = context,
        thumbExecutor = thumbExecutor,
        postToUi = { r -> post(r) },
        onToggleEditMode = { setEditMode(!editMode) },
        onOpenSettings = { onOpenSettings?.invoke() },
        onDepartureNavigate = { onDepartureNavigate?.invoke(it) },
        onDepartureOpenEvent = { onDepartureOpenEvent?.invoke(it) },
        onDepartureDismiss = { onDepartureDismiss?.invoke(it) },
        onOpenParkedCarDetails = { onOpenParkedCarDetails?.invoke() },
        onParkedCarQuickMeter = { onParkedCarQuickMeter?.invoke(it) },
        onParkedCarClear = { onParkedCarClear?.invoke() },
        parkedPhotoLoader = { parkedPhotoLoader }
    )

    internal val controlsSection = FeedControlsSection(
        context = context,
        hostView = this,
        isFeedVisible = { feedVisible },
        onMediaOpen = { onMediaOpen?.invoke() },
        onMediaToggle = { onMediaToggle?.invoke() },
        onMediaNext = { onMediaNext?.invoke() },
        onOpenAudioOutput = {
            onOpenAudioOutput?.invoke() ?: AudioOutputController.openSystemOutputSwitcher(context)
        },
        onSelectFocusMode = { onSelectFocusMode?.invoke(it) },
        onStartQuickTimer = { d, p -> onStartQuickTimer?.invoke(d, p) },
        onToggleTimerPause = { onToggleTimerPause?.invoke() },
        onExtendTimer = { onExtendTimer?.invoke() },
        onStopTimer = { onStopTimer?.invoke() },
        onNextTimerPhase = { onNextTimerPhase?.invoke() }
    )

    private val digestSection = FeedDigestSectionView(
        context = context,
        onRemoveDigestPackage = { pkg -> onRemoveDigestPackage?.invoke(pkg) }
    )

    internal val notesSection = FeedNotesSectionView(
        context = context,
        noteEditorSheet = { noteEditorSheet },
        onToggleNoteDone = { onToggleNoteDone?.invoke(it) },
        onToggleNotePinned = { onToggleNotePinned?.invoke(it) },
        onMakeNotesPrivate = { ids -> onMakeNotesPrivate?.invoke(ids) },
        onOpenPrivateVault = { onOpenPrivateVault?.invoke() },
        onDeleteNote = { onDeleteNote?.invoke(it) }
    )

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            readBattery(intent)
        }
    }

    init {
        overScrollMode = OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        contentCol.orientation = LinearLayout.VERTICAL
        contentCol.setPadding(dp(16), dp(18), dp(16), dp(24))

        contentCol.addView(
            headerSection.headerRow,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
        )
        contentCol.addView(
            headerSection.statusStrip,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }
        )
        contentCol.addView(headerSection.departureCard, cardLp())
        contentCol.addView(headerSection.parkedCarCard, cardLp())

        buildEditBanner()
        contentCol.addView(editBanner, cardLp())

        buildAgendaCard()
        buildWidgetCard()

        registerSectionSlot(
            FeedSectionId.MEDIA,
            controlsSection.mediaCard,
            isDynamicHidden = { controlsSection.mediaCard.visibility != VISIBLE }
        )
        registerSectionSlot(FeedSectionId.AUDIO_OUTPUT, controlsSection.audioOutputCard)
        registerSectionSlot(FeedSectionId.FOCUS_MODE, controlsSection.focusCard)
        registerSectionSlot(FeedSectionId.FOCUS_TIMER, controlsSection.timerCard)
        registerSectionSlot(FeedSectionId.AGENDA, agendaCard)
        registerSectionSlot(
            FeedSectionId.QUIET_DIGEST,
            digestSection,
            isDynamicHidden = { digestSection.visibility != VISIBLE }
        )
        registerSectionSlot(FeedSectionId.NOTES, notesSection)
        registerSectionSlot(FeedSectionId.WIDGET, widgetCard)

        sectionsContainer.orientation = LinearLayout.VERTICAL
        sectionsContainer.clipChildren = false
        sectionsContainer.clipToPadding = false
        contentCol.clipChildren = false
        contentCol.clipToPadding = false
        contentCol.addView(
            sectionsContainer,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )
        updateSectionOrder(FeedSectionId.DEFAULT_ORDER)

        addView(contentCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        applyPalette(palette)
    }

    private fun buildEditBanner() {
        editBanner.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(10), dp(10))
            visibility = GONE
        }
        editHintText.apply {
            text = context.getString(R.string.ws_feed_reorder_hint)
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        editResetBtn.apply {
            text = context.getString(R.string.ws_reset_feed_order)
            textSize = 12f
            gravity = Gravity.CENTER
            minHeight = dp(36)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener {
                OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
                resetSectionOrder()
            }
        }
        editDoneBtn.apply {
            text = context.getString(R.string.ws_done_editing_feed)
            textSize = 12f
            gravity = Gravity.CENTER
            minHeight = dp(36)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setOnClickListener {
                OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
                setEditMode(false)
            }
        }
        editBanner.addView(editHintText, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        editBanner.addView(editResetBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
        editBanner.addView(editDoneBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    private fun registerSectionSlot(
        id: FeedSectionId,
        contentView: View,
        isDynamicHidden: () -> Boolean = { false }
    ) {
        val slot = FeedSectionSlotView(context, id, contentView, isDynamicHidden)
        slot.onMoveUp = { moveSection(id, -1) }
        slot.onMoveDown = { moveSection(id, +1) }
        attachDragReorder(slot)
        sectionSlots[id] = slot
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragReorder(slot: FeedSectionSlotView) {
        slot.dragHandle.setOnTouchListener { handle, event ->
            if (!editMode) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    requestDisallowInterceptTouchEvent(true)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    SpringPhysics.cancel(slot, DynamicAnimation.TRANSLATION_Y)
                    dragStartRawY = event.rawY
                    dragStartScrollY = scrollY
                    dragOrderDirty = false
                    slot.translationZ = dp(10).toFloat()
                    slot.scaleX = 1.02f
                    slot.scaleY = 1.02f
                    slot.alpha = 0.96f
                    OrbitUi.haptic(handle, HapticFeedbackConstants.LONG_PRESS)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (event.rawY - dragStartRawY) + (scrollY - dragStartScrollY)
                    slot.translationY = dy

                    val myLoc = IntArray(2)
                    getLocationOnScreen(myLoc)
                    val localY = event.rawY - myLoc[1]
                    val edgeZone = dp(64)
                    val step = dp(10)
                    if (localY < edgeZone && canScrollVertically(-1)) {
                        scrollBy(0, -step)
                    } else if (localY > height - edgeZone && canScrollVertically(1)) {
                        scrollBy(0, step)
                    }

                    val curIdx = sectionsContainer.indexOfChild(slot)
                    if (curIdx >= 0) {
                        val slotMidY = slot.top + slot.translationY + slot.height / 2f
                        if (curIdx > 0) {
                            val prev = sectionsContainer.getChildAt(curIdx - 1)
                            val prevMidY = prev.top + prev.height / 2f
                            if (slotMidY < prevMidY) {
                                swapDraggedSlot(slot, curIdx, curIdx - 1, -prev.height.toFloat())
                            }
                        }
                        val nextCheckIdx = sectionsContainer.indexOfChild(slot)
                        if (nextCheckIdx in 0 until sectionsContainer.childCount - 1) {
                            val next = sectionsContainer.getChildAt(nextCheckIdx + 1)
                            val nextMidY = next.top + next.height / 2f
                            if (slotMidY > nextMidY) {
                                swapDraggedSlot(slot, nextCheckIdx, nextCheckIdx + 1, next.height.toFloat())
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    requestDisallowInterceptTouchEvent(false)
                    parent?.requestDisallowInterceptTouchEvent(false)
                    SpringPhysics.animate(
                        slot,
                        DynamicAnimation.TRANSLATION_Y,
                        0f,
                        dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                        stiffness = SpringForce.STIFFNESS_MEDIUM
                    )
                    slot.scaleX = 1f
                    slot.scaleY = 1f
                    slot.translationZ = 0f
                    slot.alpha = 1f
                    syncAllSlotEditStates()
                    if (dragOrderDirty) {
                        dragOrderDirty = false
                        onSectionOrderChanged?.invoke(currentSectionOrder)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun swapDraggedSlot(slot: FeedSectionSlotView, fromIdx: Int, toIdx: Int, deltaRawY: Float) {
        val neighbor = sectionsContainer.getChildAt(toIdx) ?: return
        val nextOrder = FeedSectionId.moveIndex(currentSectionOrder, fromIdx, toIdx)
        if (nextOrder == currentSectionOrder) return
        currentSectionOrder = nextOrder
        appliedSectionOrder = nextOrder
        dragOrderDirty = true

        sectionsContainer.removeViewAt(fromIdx)
        sectionsContainer.addView(slot, toIdx, cardLp())
        dragStartRawY += deltaRawY
        slot.translationY = (slot.translationY - deltaRawY)

        neighbor.translationY = deltaRawY
        SpringPhysics.animate(
            neighbor,
            DynamicAnimation.TRANSLATION_Y,
            0f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
        OrbitUi.haptic(slot, HapticFeedbackConstants.CLOCK_TICK)
    }

    fun isEditMode(): Boolean = editMode

    fun setEditMode(enabled: Boolean) {
        if (editMode == enabled) return
        editMode = enabled
        headerSection.setEditMode(enabled)
        editBanner.visibility = if (enabled) VISIBLE else GONE
        syncAllSlotEditStates()
    }

    fun currentOrder(): List<FeedSectionId> = currentSectionOrder

    fun updateSectionOrder(order: List<FeedSectionId>) {
        val normalized = FeedSectionId.normalize(order)
        currentSectionOrder = normalized
        if (normalized == appliedSectionOrder && sectionsContainer.childCount == normalized.size) {
            syncAllSlotEditStates()
            return
        }
        appliedSectionOrder = normalized
        for (id in normalized) {
            val slot = sectionSlots[id] ?: continue
            (slot.parent as? ViewGroup)?.removeView(slot)
            sectionsContainer.addView(slot, cardLp())
        }
        syncAllSlotEditStates()
    }

    fun moveSection(id: FeedSectionId, delta: Int) {
        val next = FeedSectionId.move(currentSectionOrder, id, delta)
        if (next == currentSectionOrder) return
        OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
        updateSectionOrder(next)
        sectionSlots[id]?.let { moved ->
            moved.translationY = if (delta < 0) dp(18).toFloat() else -dp(18).toFloat()
            SpringPhysics.animate(
                moved,
                DynamicAnimation.TRANSLATION_Y,
                0f,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = SpringForce.STIFFNESS_MEDIUM
            )
        }
        onSectionOrderChanged?.invoke(next)
    }

    fun resetSectionOrder() {
        val defaults = FeedSectionId.DEFAULT_ORDER
        if (currentSectionOrder == defaults) return
        updateSectionOrder(defaults)
        onSectionOrderChanged?.invoke(defaults)
    }

    private fun syncAllSlotEditStates() {
        val total = currentSectionOrder.size
        currentSectionOrder.forEachIndexed { idx, id ->
            sectionSlots[id]?.setEditState(editMode, idx, total, palette)
        }
    }

    fun applySystemInsets(topInset: Int, bottomInset: Int) {
        contentCol.setPadding(dp(16), topInset + dp(16), dp(16), bottomInset + dp(24))
    }

    fun attachWidgetHost(host: OrbitWidgetHost, manager: AppWidgetManager) {
        this.widgetHost = host
        this.appWidgetManager = manager
    }

    fun onFeedVisible() {
        headerSection.refreshGreetingAndDate()
        if (feedVisible) return
        feedVisible = true
        val sticky = runCatching {
            ContextCompat.registerReceiver(
                context,
                batteryReceiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }.getOrNull()
        readBattery(sticky)
        headerSection.renderAllStatus()
        onRefreshAudioOutput?.invoke()
        controlsSection.renderTimerCard()
    }

    fun onFeedHidden() {
        if (editMode) setEditMode(false)
        if (!feedVisible) return
        feedVisible = false
        controlsSection.cancelTimerTick()
        runCatching { context.unregisterReceiver(batteryReceiver) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attachFeedWidgetCallbacks()
        if (feedVisible && windowVisibility == VISIBLE) controlsSection.renderTimerCard()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && feedVisible) controlsSection.renderTimerCard()
        else controlsSection.cancelTimerTick()
    }

    override fun onDetachedFromWindow() {
        controlsSection.cancelTimerTick()
        clearFeedWidgetCallbacks()
        super.onDetachedFromWindow()
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        val cardBg = (0xDA shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        val stroke = (0x2A shl 24) or (palette.outlineVariant and 0x00FFFFFF)
        listOf(agendaCard, widgetCard, editBanner).forEach { card ->
            card.background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(cardBg)
                setStroke(dp(1), stroke)
            }
        }
        editHintText.setTextColor(palette.onSurface)
        editResetBtn.setTextColor(palette.onSurface)
        editResetBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(14).toFloat(), palette)
        editDoneBtn.setTextColor(palette.onPrimaryContainer)
        editDoneBtn.background = OrbitUi.rippleCard(palette.primaryContainer, dp(14).toFloat(), palette)

        agendaHeaderTitle.setTextColor(palette.primary)
        widgetHeaderTitle.setTextColor(palette.primary)
        widgetRefreshBtn.setColorFilter(palette.primary)
        widgetRefreshBtn.background = OrbitUi.rippleCard(0x00000000, dp(24).toFloat(), palette)
        widgetPlaceholder.background = OrbitUi.rippleCard(0x00000000, dp(24).toFloat(), palette)
        widgetPlaceholder.setTextColor(palette.onSurfaceVariant)
        val widgetIcon = ContextCompat.getDrawable(context, R.drawable.ic_widgets)?.mutate()
        widgetIcon?.setBounds(0, 0, dp(18), dp(18))
        widgetIcon?.setTint(palette.primary)
        widgetPlaceholder.setCompoundDrawablesRelative(widgetIcon, null, null, null)

        headerSection.applyPalette(palette)
        controlsSection.applyPalette(palette)
        digestSection.applyPalette(palette)
        notesSection.applyPalette(palette)
        syncAllSlotEditStates()
    }

    fun updateFocusTimer(session: FocusTimerSession?) = controlsSection.updateFocusTimer(session)
    fun updateParkedCar(session: ParkedCarSession?) = headerSection.updateParkedCar(session)
    fun updateDepartureBrief(brief: DepartureBrief?) = headerSection.updateDepartureBrief(brief)
    fun updateFocusMode(mode: FocusMode) = controlsSection.updateFocusMode(mode)

    fun updateMedia(media: MediaInfo?) {
        controlsSection.updateMedia(media)
        sectionSlots[FeedSectionId.MEDIA]?.syncVisibility(editMode)
    }

    fun updateBluetooth(devices: List<BluetoothDeviceBattery>) = headerSection.updateBluetooth(devices)
    fun updateAudioOutput(snapshot: AudioOutputSnapshot) = controlsSection.updateAudioOutput(snapshot)

    fun updateNotes(notes: List<QuickNote>) {
        // Private notes live exclusively inside the Biometric Private Vault
        notesSection.update(notes.filterNot { it.isPrivate })
    }

    fun updateQuietDigest(
        notifications: List<ActiveNotificationItem>,
        prefs: OrbitPrefs,
        effectiveFocusMode: FocusMode
    ) {
        val partition = CatchUpCapsuleEngine.partition(notifications, prefs, effectiveFocusMode)
        digestSection.update(partition, effectiveFocusMode)
        sectionSlots[FeedSectionId.QUIET_DIGEST]?.syncVisibility(editMode)
    }

    fun updateAgenda(events: List<CalendarEventItem>) {
        agendaList.removeAllViews()
        if (events.isEmpty()) {
            agendaList.addView(TextView(context).apply {
                text = context.getString(R.string.ws_clear_schedule_for_the_next_24_hours)
                textSize = 13.5f
                setTextColor(palette.onSurfaceVariant)
            })
            return
        }
        val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
        for (ev in events.take(3)) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(context).apply {
                text = ev.title
                textSize = 14.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(palette.onSurface)
            })
            col.addView(TextView(context).apply {
                text = "${fmt.format(Date(ev.startMs))} – ${fmt.format(Date(ev.endMs))}"
                textSize = 12f
                setTextColor(palette.onSurfaceVariant)
            })
            row.addView(col, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            if (ev.meetingLink != null) {
                row.addView(TextView(context).apply {
                    text = context.getString(R.string.ws_join)
                    textSize = 12f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setPadding(dp(14), dp(6), dp(14), dp(6))
                    background = OrbitUi.rippleCard(palette.primaryContainer, dp(16).toFloat(), palette)
                    setTextColor(palette.onPrimaryContainer)
                    setOnClickListener {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(ev.meetingLink.url))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                })
            }
            agendaList.addView(row)
        }
    }

    private fun showFeedWidgetMenu() {
        OrbitUi.createBottomSheet(context, palette, context.getString(R.string.ws_dashboard_widget)) { sheet, col ->
            col.addView(
                OrbitUi.sheetActionRow(
                    context,
                    palette,
                    R.drawable.ic_refresh,
                    context.getString(R.string.ws_refresh_widget),
                    pos = OrbitUi.SegmentPos.TOP,
                    tintPrimary = true
                ) {
                    sheet.dismiss()
                    refreshFeedWidget(showFeedback = true)
                }
            )
            col.addView(
                OrbitUi.sheetActionRow(
                    context,
                    palette,
                    R.drawable.ic_widgets,
                    context.getString(R.string.ws_replace_widget),
                    pos = OrbitUi.SegmentPos.MIDDLE
                ) {
                    sheet.dismiss()
                    onPickFeedWidget?.invoke()
                }
            )
            col.addView(
                OrbitUi.sheetActionRow(
                    context,
                    palette,
                    R.drawable.ic_delete,
                    context.getString(R.string.ws_remove_widget),
                    pos = OrbitUi.SegmentPos.BOTTOM,
                    bottomMarginDp = 0
                ) {
                    sheet.dismiss()
                    onRemoveFeedWidget?.invoke()
                }
            )
        }.show()
    }

    private fun attachFeedWidgetCallbacks() {
        for (i in 1 until widgetStage.childCount) {
            val hv = widgetStage.getChildAt(i) as? OrbitWidgetHostView ?: continue
            hv.onWidgetLongPress = { showFeedWidgetMenu() }
        }
    }

    private fun clearFeedWidgetCallbacks() {
        for (i in 1 until widgetStage.childCount) {
            (widgetStage.getChildAt(i) as? OrbitWidgetHostView)?.clearCallbacks()
        }
    }

    fun updateFeedWidget(
        widgetId: Int,
        pendingBackup: com.orbit.launcher.core.WidgetProviderBackup? = null
    ) {
        if (widgetId == boundWidgetId && widgetId > 0 && widgetStage.childCount > 1) return
        boundWidgetId = widgetId
        clearFeedWidgetCallbacks()
        while (widgetStage.childCount > 1) widgetStage.removeViewAt(1)
        if (widgetId <= 0) {
            widgetHeaderRow.visibility = GONE
            widgetPlaceholder.visibility = VISIBLE
            widgetPlaceholder.text = if (pendingBackup != null) {
                val label = pendingBackup.label.ifBlank { "Widget" }
                "Tap to restore $label"
            } else {
                context.getString(R.string.ws_pin_a_dashboard_widget)
            }
            widgetStage.layoutParams = widgetStage.layoutParams.apply { height = LayoutParams.WRAP_CONTENT }
            return
        }
        widgetPlaceholder.text = context.getString(R.string.ws_pin_a_dashboard_widget)
        val host = widgetHost ?: run {
            widgetHeaderRow.visibility = GONE
            return
        }
        val mgr = appWidgetManager ?: run {
            widgetHeaderRow.visibility = GONE
            return
        }
        val info = runCatching { mgr.getAppWidgetInfo(widgetId) }.getOrNull() ?: run {
            widgetHeaderRow.visibility = GONE
            widgetPlaceholder.visibility = VISIBLE
            widgetStage.layoutParams = widgetStage.layoutParams.apply { height = LayoutParams.WRAP_CONTENT }
            return
        }
        val hostView = runCatching {
            host.createView(context.applicationContext, widgetId, info) as OrbitWidgetHostView
        }.getOrNull() ?: run {
            widgetHeaderRow.visibility = GONE
            return
        }

        val label = runCatching { info.loadLabel(context.packageManager)?.toString()?.trim() }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?: context.getString(R.string.ws_pinned_widget)
        widgetHeaderTitle.text = label
        widgetHeaderRow.visibility = VISIBLE
        widgetPlaceholder.visibility = GONE
        widgetStage.layoutParams = widgetStage.layoutParams.apply { height = dp(200) }
        widgetStage.addView(hostView, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        attachFeedWidgetCallbacks()
        val wDp = ((resources.displayMetrics.widthPixels - dp(48)) / resources.displayMetrics.density).roundToInt()
        runCatching { hostView.updateAppWidgetSize(Bundle(), listOf(SizeF(wDp.toFloat(), 200f))) }
    }

    /**
     * Re-binds the pinned Feed widget host view from AppWidgetService, signals a size-options
     * refresh, and sends an explicit `ACTION_APPWIDGET_UPDATE` broadcast to the provider.
     */
    fun refreshFeedWidget(showFeedback: Boolean = true): Boolean {
        val widgetId = boundWidgetId
        if (widgetId <= 0) return false
        OrbitUi.haptic(widgetRefreshBtn, HapticFeedbackConstants.KEYBOARD_TAP)
        if (runCatching { ValueAnimator.areAnimatorsEnabled() }.getOrDefault(true)) {
            widgetRefreshBtn.animate().cancel()
            widgetRefreshBtn.animate().rotationBy(360f).setDuration(420L).start()
        }

        val host = widgetHost ?: return false
        val mgr = appWidgetManager ?: return false
        val info = runCatching { mgr.getAppWidgetInfo(widgetId) }.getOrNull() ?: return false
        val hostView = runCatching {
            host.createView(context.applicationContext, widgetId, info) as OrbitWidgetHostView
        }.getOrNull()

        if (hostView != null) {
            clearFeedWidgetCallbacks()
            while (widgetStage.childCount > 1) widgetStage.removeViewAt(1)
            widgetPlaceholder.visibility = GONE
            widgetHeaderRow.visibility = VISIBLE
            widgetStage.layoutParams = widgetStage.layoutParams.apply { height = dp(200) }
            widgetStage.addView(hostView, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            attachFeedWidgetCallbacks()
            val wDp = ((resources.displayMetrics.widthPixels - dp(48)) / resources.displayMetrics.density).roundToInt()
            val existingOpts = runCatching { mgr.getAppWidgetOptions(widgetId) }.getOrNull()
            val refreshOpts = FeedWidgetRefresher.buildRefreshOptions(existingOpts, System.currentTimeMillis())
            runCatching { hostView.updateAppWidgetSize(refreshOpts, listOf(SizeF(wDp.toFloat(), 200f))) }
        }

        runCatching {
            context.sendBroadcast(FeedWidgetRefresher.buildUpdateIntent(info.provider, widgetId))
        }
        if (showFeedback) {
            Toast.makeText(context, R.string.ws_refreshing_widget, Toast.LENGTH_SHORT).show()
        }
        return true
    }

    private fun readBattery(intent: Intent?) {
        if (intent == null) return
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = if (level >= 0 && scale > 0) (level * 100f / scale).roundToInt() else -1
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        headerSection.setBatteryState(pct, charging)
    }

    private fun buildAgendaCard() {
        agendaCard.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        agendaHeaderTitle.apply {
            text = context.getString(R.string.ws_upcoming_agenda)
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, 0, 0, dp(8))
        }
        agendaCard.addView(agendaHeaderTitle)
        agendaList.orientation = LinearLayout.VERTICAL
        agendaCard.addView(agendaList)
    }

    private fun buildWidgetCard() {
        widgetCard.orientation = LinearLayout.VERTICAL

        widgetHeaderRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(4), dp(6), dp(2))
            visibility = GONE
            setOnLongClickListener {
                OrbitUi.haptic(it, HapticFeedbackConstants.LONG_PRESS)
                showFeedWidgetMenu()
                true
            }
        }
        widgetHeaderTitle.apply {
            text = context.getString(R.string.ws_pinned_widget)
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        widgetRefreshBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_refresh))
            setPadding(dp(14), dp(14), dp(14), dp(14))
            contentDescription = context.getString(R.string.ws_refresh_widget)
            setOnClickListener { refreshFeedWidget(showFeedback = true) }
        }
        widgetHeaderRow.addView(widgetHeaderTitle, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        widgetHeaderRow.addView(widgetRefreshBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        widgetCard.addView(widgetHeaderRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        widgetPlaceholder.apply {
            text = context.getString(R.string.ws_pin_a_dashboard_widget)
            textSize = 13.5f
            gravity = Gravity.CENTER
            compoundDrawablePadding = dp(8)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(16), dp(18), dp(16), dp(18))
            setOnClickListener { onPickFeedWidget?.invoke() }
        }
        widgetStage.addView(widgetPlaceholder, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        widgetCard.addView(widgetStage, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun cardLp(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }

    companion object {
        private val thumbExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "orbit-note-thumbs").apply { isDaemon = true }
        }
    }
}
