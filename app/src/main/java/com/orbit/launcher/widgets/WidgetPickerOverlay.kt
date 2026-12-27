package com.orbit.launcher.widgets

import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.orbit.launcher.R
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * In-window Material 3 Expressive Widget Studio overlay hosted inside DragRootFrameLayout.
 * Sharing the Activity Window with WorkspaceDragController enables continuous single-gesture
 * long-press (260ms) drag-out of any widget card directly onto the Home grid or onto an
 * existing widget to auto-stack — alongside one-tap WidgetPlacementOverlay placement.
 */
class WidgetPickerOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val scrimView = View(context)
    private val sheetContainer = LinearLayout(context)
    private val handlePill = View(context)
    private val headerRow = LinearLayout(context)
    private val titleView = TextView(context)
    private val subtitleView = TextView(context)
    private val closeBtn = ImageView(context)
    private val searchBox = EditText(context)
    private val chipScroll = HorizontalScrollView(context)
    private val chipRow = LinearLayout(context)
    private val togglePill = TextView(context)
    private val recycler = RecyclerView(context)

    private val mainHandler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loadJob: Job? = null

    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var topInsetPx: Int = 0
    private var bottomInsetPx: Int = 0
    private var open: Boolean = false
    private var visibilityToken: Int = 0
    private var activeLongPressRunnable: Runnable? = null

    private var featuredChoices: List<WidgetChoice> = emptyList()
    private var groupedAll: List<WidgetAppGroup> = emptyList()
    private var matchingGroups: List<WidgetAppGroup> = emptyList()
    private var activeGroups: List<WidgetAppGroup> = emptyList()
    private var showingAll: Boolean = true
    private var selectedCategory: WidgetCategory = WidgetCategory.ALL
    private val expandedPackages = HashSet<String>()

    private var activeOnBeginDragOut: ((AppWidgetProviderInfo, Bitmap?, Int, Int, Float, Float) -> Boolean)? = null
    private var activeOnPicked: ((AppWidgetProviderInfo) -> Unit)? = null

    var onBlurProgress: ((Float) -> Unit)? = null
    var onClosed: (() -> Unit)? = null

    val isOpen: Boolean get() = open

    private val pickerAdapter = WidgetPickerListAdapter(
        paletteProvider = { palette },
        onTogglePackage = { pkg ->
            if (pkg in expandedPackages) expandedPackages.remove(pkg) else expandedPackages.add(pkg)
            rebuildRows(searchBox.text?.toString().orEmpty())
        },
        onAttachDragOutOrTap = ::attachDragOutOrTap
    )

    init {
        visibility = GONE
        elevation = dp(24).toFloat()
        isClickable = true
        isFocusable = true

        scrimView.apply {
            setBackgroundColor(0x66000000)
            setOnClickListener { dismiss() }
        }
        addView(scrimView, LayoutParams(MATCH, MATCH))

        sheetContainer.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            clipToOutline = true
            setPadding(dp(18), dp(10), dp(18), dp(12))
        }

        handlePill.contentDescription = context.getString(R.string.ws_widget_studio_sheet_handle)
        sheetContainer.addView(
            handlePill,
            LinearLayout.LayoutParams(dp(38), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(10)
            }
        )

        headerRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleStack = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        titleView.apply {
            text = context.getString(R.string.ws_widget_studio)
            textSize = 21f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        subtitleView.apply {
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titleStack.addView(titleView)
        titleStack.addView(subtitleView)

        closeBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_close))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = context.getString(R.string.cd_close_widget_picker)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener {
                OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                dismiss()
            }
        }
        headerRow.addView(titleStack, LinearLayout.LayoutParams(0, WRAP, 1f).apply {
            marginEnd = dp(8)
        })
        headerRow.addView(closeBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        sheetContainer.addView(
            headerRow,
            LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(10) }
        )

        searchBox.apply {
            hint = context.getString(R.string.ws_search_app_or_widget_name)
            textSize = 15f
            isSingleLine = true
            setPadding(dp(16), dp(11), dp(16), dp(11))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (open) rebuildRows(s?.toString().orEmpty())
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        sheetContainer.addView(
            searchBox,
            LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) }
        )

        chipScroll.apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
        }
        chipRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        chipScroll.addView(chipRow)
        sheetContainer.addView(
            chipScroll,
            LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(10) }
        )

        togglePill.apply {
            textSize = 12.5f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            minimumHeight = dp(36)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            visibility = GONE
            setOnClickListener {
                showingAll = !showingAll
                chipScroll.visibility = if (showingAll) VISIBLE else GONE
                activeGroups = if (showingAll) groupedAll else matchingGroups
                text = if (showingAll && matchingGroups.isNotEmpty()) {
                    "Show only ${matchingGroups.first().appName}"
                } else {
                    "Browse all ${groupedAll.size} apps"
                }
                rebuildRows(searchBox.text?.toString().orEmpty())
            }
        }
        sheetContainer.addView(
            togglePill,
            LinearLayout.LayoutParams(WRAP, WRAP).apply { bottomMargin = dp(10) }
        )

        recycler.apply {
            layoutManager = LinearLayoutManager(context)
            overScrollMode = OVER_SCROLL_NEVER
            clipToPadding = false
            adapter = pickerAdapter
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    if (newState != RecyclerView.SCROLL_STATE_IDLE) cancelPendingLongPress()
                }
            })
        }
        sheetContainer.addView(recycler, LinearLayout.LayoutParams(MATCH, 0, 1f))

        addView(
            sheetContainer,
            LayoutParams(MATCH, MATCH, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = dp(64)
                marginStart = dp(4)
                marginEnd = dp(4)
                bottomMargin = dp(6)
            }
        )

        applyPalette(palette)
    }

    fun applyInsets(topPx: Int, bottomPx: Int) {
        topInsetPx = topPx
        bottomInsetPx = bottomPx
        val lp = sheetContainer.layoutParams as LayoutParams
        val targetTop = topPx + dp(56)
        val targetBottom = bottomPx + dp(6)
        if (lp.topMargin != targetTop || lp.bottomMargin != targetBottom) {
            lp.topMargin = targetTop
            lp.bottomMargin = targetBottom
            sheetContainer.layoutParams = lp
        }
        recycler.setPadding(0, 0, 0, dp(16))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val availW = MeasureSpec.getSize(widthMeasureSpec)
        val maxSheetW = dp(600)
        val lp = sheetContainer.layoutParams as LayoutParams
        val targetW = if (availW > maxSheetW + dp(8)) maxSheetW else MATCH
        if (lp.width != targetW) {
            lp.width = targetW
            sheetContainer.layoutParams = lp
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun applyPalette(newPalette: OrbitPalette, blurActive: Boolean = OrbitUi.blurEnabled) {
        WidgetPreviewLoader.onNightModeChanged(newPalette.isNightMode)
        palette = newPalette
        scrimView.setBackgroundColor(OrbitUi.overlayScrimColor(palette, OrbitUi.OverlayScrimStyle.MODAL_CARD, blurActive))
        sheetContainer.background = GradientDrawable().apply {
            cornerRadius = dp(28).toFloat()
            setColor(palette.surface)
            setStroke(dp(1), (0x2A shl 24) or (palette.outlineVariant and 0x00FFFFFF))
        }
        sheetContainer.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        sheetContainer.clipToOutline = true
        handlePill.background = GradientDrawable().apply {
            cornerRadius = dp(2).toFloat()
            setColor((0x66 shl 24) or (palette.onSurfaceVariant and 0x00FFFFFF))
        }
        titleView.setTextColor(palette.onSurface)
        subtitleView.setTextColor(palette.onSurfaceVariant)
        closeBtn.setColorFilter(palette.onSurfaceVariant)
        closeBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(24).toFloat(), palette)
        searchBox.setTextColor(palette.onSurface)
        searchBox.setHintTextColor(palette.onSurfaceVariant)
        searchBox.background = GradientDrawable().apply {
            cornerRadius = dp(22).toFloat()
            setColor(palette.surfaceContainerHighest)
            setStroke(dp(1), (0x26 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
        }
        togglePill.setTextColor(palette.primary)
        togglePill.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(16).toFloat(), palette)
        if (open) {
            renderCategoryChips()
            rebuildRows(searchBox.text?.toString().orEmpty())
        }
    }

    fun open(
        filterPackage: String? = null,
        onBeginDragOut: ((info: AppWidgetProviderInfo, previewBitmap: Bitmap?, colSpan: Int, rowSpan: Int, rawX: Float, rawY: Float) -> Boolean)? = null,
        onPicked: (AppWidgetProviderInfo) -> Unit
    ) {
        cancelPendingLongPress()
        loadJob?.cancel()
        loadJob = null
        activeOnBeginDragOut = onBeginDragOut
        activeOnPicked = onPicked
        applyPalette(OrbitTheme.resolve(context))

        val token = ++visibilityToken
        open = true
        visibility = VISIBLE
        bringToFront()

        cancelSheetSprings()
        sheetContainer.scaleX = 1f
        sheetContainer.scaleY = 1f
        sheetContainer.translationX = 0f

        val startShift = (height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels) * 0.24f
        scrimView.alpha = 0f
        sheetContainer.alpha = 0.2f
        sheetContainer.translationY = startShift

        loadInstalledWidgetsAsync(filterPackage, token)

        SpringPhysics.animate(
            scrimView,
            DynamicAnimation.ALPHA,
            1f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onUpdate = { v -> if (open && token == visibilityToken) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) }
        )
        SpringPhysics.animate(sheetContainer, DynamicAnimation.ALPHA, 1f, dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(
            sheetContainer,
            DynamicAnimation.TRANSLATION_Y,
            0f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = 460f,
            onEnd = { canceled -> if (!canceled && token == visibilityToken) sheetContainer.translationY = 0f }
        )
    }

    fun dismiss() {
        if (!open && visibility != VISIBLE) return
        cancelPendingLongPress()
        loadJob?.cancel()
        loadJob = null
        hideKeyboard()
        open = false
        activeOnBeginDragOut = null
        activeOnPicked = null
        val token = ++visibilityToken
        cancelSheetSprings()

        val exitShift = dp(180).toFloat()
        SpringPhysics.animate(
            scrimView,
            DynamicAnimation.ALPHA,
            0f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onUpdate = { v -> if (token == visibilityToken) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) }
        )
        SpringPhysics.animate(sheetContainer, DynamicAnimation.TRANSLATION_Y, exitShift, dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY, stiffness = 520f)
        SpringPhysics.animate(
            sheetContainer,
            DynamicAnimation.ALPHA,
            0f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onEnd = { canceled ->
                if (canceled || token != visibilityToken) return@animate
                resetAfterClose()
                onBlurProgress?.invoke(0f)
                onClosed?.invoke()
            }
        )
    }

    fun dismissImmediate() {
        val wasOpen = open || visibility == VISIBLE
        cancelPendingLongPress()
        loadJob?.cancel()
        loadJob = null
        hideKeyboard()
        open = false
        visibilityToken++
        activeOnBeginDragOut = null
        activeOnPicked = null
        cancelSheetSprings()
        resetAfterClose()
        if (wasOpen) {
            onBlurProgress?.invoke(0f)
            onClosed?.invoke()
        }
    }

    private fun resetAfterClose() {
        visibility = GONE
        sheetContainer.translationX = 0f
        sheetContainer.translationY = 0f
        sheetContainer.scaleX = 1f
        sheetContainer.scaleY = 1f
        sheetContainer.alpha = 1f
        scrimView.alpha = 1f
        PlatformCapabilities.clearRefreshRateHint(this)
    }

    fun onPredictiveBackStart() {
        if (!open) return
        PlatformCapabilities.requestHighRefreshRate(this)
        cancelPendingLongPress()
        cancelSheetSprings()
    }

    fun onPredictiveBackProgress(progress: Float, fromLeftEdge: Boolean) {
        if (!open) return
        val p = progress.coerceIn(0f, 1f)
        val scale = 1f - 0.06f * p
        val dir = if (fromLeftEdge) 1f else -1f
        sheetContainer.scaleX = scale
        sheetContainer.scaleY = scale
        sheetContainer.translationX = dir * dp(22) * p
        sheetContainer.translationY = dp(36) * p
        sheetContainer.alpha = (1f - 0.25f * p).coerceIn(0.5f, 1f)
        scrimView.alpha = (1f - 0.55f * p).coerceIn(0.25f, 1f)
        onBlurProgress?.invoke(scrimView.alpha)
    }

    fun onPredictiveBackCancel() {
        if (!open) return
        val token = visibilityToken
        SpringPhysics.animate(sheetContainer, DynamicAnimation.SCALE_X, 1f, stiffness = 520f)
        SpringPhysics.animate(sheetContainer, DynamicAnimation.SCALE_Y, 1f, stiffness = 520f)
        SpringPhysics.animate(sheetContainer, DynamicAnimation.TRANSLATION_X, 0f, stiffness = 520f)
        SpringPhysics.animate(sheetContainer, DynamicAnimation.TRANSLATION_Y, 0f, stiffness = 520f)
        SpringPhysics.animate(sheetContainer, DynamicAnimation.ALPHA, 1f, stiffness = 520f)
        SpringPhysics.animate(
            scrimView,
            DynamicAnimation.ALPHA,
            1f,
            stiffness = 520f,
            onUpdate = { v -> if (open && token == visibilityToken) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) },
            onEnd = { _ -> PlatformCapabilities.clearRefreshRateHint(this) }
        )
    }

    private fun cancelSheetSprings() {
        SpringPhysics.cancel(scrimView, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(sheetContainer, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(sheetContainer, DynamicAnimation.TRANSLATION_Y)
        SpringPhysics.cancel(sheetContainer, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(sheetContainer, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(sheetContainer, DynamicAnimation.ALPHA)
    }

    private fun loadInstalledWidgetsAsync(filterPackage: String?, token: Int) {
        featuredChoices = emptyList()
        groupedAll = emptyList()
        matchingGroups = emptyList()
        activeGroups = emptyList()
        expandedPackages.clear()
        selectedCategory = WidgetCategory.ALL
        showingAll = filterPackage == null
        titleView.text = if (filterPackage != null) "Choose Pop-up Widget" else "Widget Studio"
        subtitleView.text = context.getString(R.string.ws_loading_widgets)
        chipScroll.visibility = if (showingAll) VISIBLE else GONE
        togglePill.visibility = GONE
        searchBox.setText("")
        renderCategoryChips()
        pickerAdapter.submitList(emptyList())

        loadJob = scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                WidgetPreviewLoader.queryInstalledWidgets(context, filterPackage)
            }
            if (!open || token != visibilityToken) return@launch

            featuredChoices = loaded.featured
            groupedAll = loaded.groupedAll
            matchingGroups = loaded.matchingGroups

            val hasAppSpecificMatch = filterPackage != null && matchingGroups.isNotEmpty()
            showingAll = filterPackage == null || !hasAppSpecificMatch
            selectedCategory = WidgetCategory.ALL
            activeGroups = if (showingAll) groupedAll else matchingGroups
            expandedPackages.clear()
            if (!showingAll && matchingGroups.size == 1) {
                expandedPackages.add(matchingGroups.first().packageName)
            }

            titleView.text = if (filterPackage != null) "Choose Pop-up Widget" else "Widget Studio"
            subtitleView.text = when {
                filterPackage != null && hasAppSpecificMatch ->
                    "${matchingGroups.first().widgets.size} widgets for ${matchingGroups.first().appName}"
                activeOnBeginDragOut != null ->
                    "${groupedAll.size} apps • Tap to add or hold & drag onto Home"
                else ->
                    "${groupedAll.size} apps • Tap any widget to place & resize on Home"
            }

            chipScroll.visibility = if (showingAll) VISIBLE else GONE
            if (hasAppSpecificMatch) {
                togglePill.visibility = VISIBLE
                togglePill.text = "Browse all ${groupedAll.size} apps"
            } else {
                togglePill.visibility = GONE
            }

            renderCategoryChips()
            rebuildRows(searchBox.text?.toString().orEmpty())
            recycler.scrollToPosition(0)
        }
    }

    private fun renderCategoryChips() {
        chipRow.removeAllViews()
        WidgetCategory.entries.forEachIndexed { idx, cat ->
            val isSelected = cat == selectedCategory
            val chip = TextView(context).apply {
                text = cat.displayName
                textSize = 12.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                minimumHeight = dp(36)
                setPadding(dp(14), dp(6), dp(14), dp(6))
                setTextColor(if (isSelected) palette.onPrimary else palette.onSurfaceVariant)
                background = OrbitUi.rippleCard(
                    fillColor = if (isSelected) palette.primary else palette.surfaceContainerHighest,
                    radiusPx = dp(18).toFloat(),
                    palette = palette
                )
                setOnClickListener {
                    if (selectedCategory != cat) {
                        OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                        selectedCategory = cat
                        renderCategoryChips()
                        rebuildRows(searchBox.text?.toString().orEmpty())
                    }
                }
            }
            chipRow.addView(
                chip,
                LinearLayout.LayoutParams(WRAP, WRAP).apply {
                    if (idx > 0) marginStart = dp(8)
                }
            )
        }
    }

    private fun rebuildRows(queryRaw: String) {
        val q = queryRaw.trim().lowercase()
        val categoryFiltered = if (!showingAll || selectedCategory == WidgetCategory.ALL) {
            activeGroups
        } else {
            activeGroups.mapNotNull { g ->
                val matching = g.widgets.filter { selectedCategory in it.categories }
                if (matching.isEmpty()) null else g.copy(widgets = matching)
            }
        }

        val visibleGroups = if (q.isEmpty()) {
            categoryFiltered
        } else {
            categoryFiltered.mapNotNull { group ->
                val appMatch = group.appName.lowercase().contains(q)
                val matchedWidgets = if (appMatch) {
                    group.widgets
                } else {
                    group.widgets.filter { it.label.lowercase().contains(q) }
                }
                if (matchedWidgets.isEmpty()) null else group.copy(widgets = matchedWidgets)
            }
        }

        val palHash = palette.paletteHash
        val out = ArrayList<PickerRow>(visibleGroups.size * 2 + 1)
        if (showingAll &&
            q.isEmpty() &&
            featuredChoices.isNotEmpty() &&
            (selectedCategory == WidgetCategory.ALL || selectedCategory == WidgetCategory.FEATURED)
        ) {
            out += PickerRow.FeaturedCarousel(featuredChoices, palHash)
        }
        visibleGroups.forEachIndexed { idx, group ->
            val expanded = q.isNotEmpty() ||
                (!showingAll && visibleGroups.size == 1) ||
                group.packageName in expandedPackages
            val segPos = OrbitUi.SegmentPos.forIndex(idx, visibleGroups.size)
            out += PickerRow.AppHeader(group, expanded, segPos, palHash)
            if (expanded) {
                group.widgets.forEach { w ->
                    out += PickerRow.WidgetPreviewCard(w, palHash)
                }
            }
        }
        pickerAdapter.submitList(out)
    }

    private fun attachDragOutOrTap(
        targetView: View,
        stageView: FrameLayout,
        choice: WidgetChoice
    ) {
        val dragOut = activeOnBeginDragOut
        if (dragOut == null) {
            targetView.setOnTouchListener(null)
            targetView.setOnClickListener {
                val cb = activeOnPicked
                dismiss()
                cb?.invoke(choice.info)
            }
            return
        }

        var downRawX = 0f
        var downRawY = 0f
        var dragStarted = false

        targetView.setOnClickListener {
            if (!dragStarted) {
                val cb = activeOnPicked
                dismiss()
                cb?.invoke(choice.info)
            }
        }
        targetView.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    dragStarted = false
                    cancelPendingLongPress()
                    val r = Runnable {
                        if (!open) return@Runnable
                        val cb = activeOnBeginDragOut
                        val bmp = WidgetPreviewLoader.captureViewBitmap(stageView)
                        val started = cb?.invoke(
                            choice.info,
                            bmp,
                            choice.colSpan,
                            choice.rowSpan,
                            downRawX,
                            downRawY
                        ) == true
                        if (started) {
                            dragStarted = true
                            OrbitUi.haptic(v, HapticFeedbackConstants.LONG_PRESS)
                            dismissImmediate()
                        }
                    }
                    activeLongPressRunnable = r
                    mainHandler.postDelayed(r, 260L)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(ev.rawX - downRawX) > touchSlop || abs(ev.rawY - downRawY) > touchSlop) {
                        cancelPendingLongPress()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> cancelPendingLongPress()
            }
            false
        }
    }

    private fun cancelPendingLongPress() {
        activeLongPressRunnable?.let { mainHandler.removeCallbacks(it) }
        activeLongPressRunnable = null
    }

    private fun hideKeyboard() {
        searchBox.clearFocus()
        runCatching {
            context.getSystemService(InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(windowToken, 0)
        }
    }

    override fun onDetachedFromWindow() {
        cancelPendingLongPress()
        loadJob?.cancel()
        loadJob = null
        WidgetPreviewLoader.evictAll()
        cancelSheetSprings()
        PlatformCapabilities.clearRefreshRateHint(this)
        super.onDetachedFromWindow()
    }

    companion object {
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

        fun trimMemory(level: Int) {
            WidgetPreviewLoader.trimMemory(level)
        }
    }
}
