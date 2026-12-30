package com.orbit.launcher.workspace

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.AppLauncher
import com.orbit.launcher.apps.CatalogSnapshot
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppRoutineHistogram
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.core.SmartAppPredictor
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.search.CommandPaletteEngine
import com.orbit.launcher.search.QuickCaptureStore
import com.orbit.launcher.search.SearchCommandActions
import com.orbit.launcher.search.SearchResult
import com.orbit.launcher.search.SharedSearchSession
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp
import kotlin.math.abs

/**
 * Thumb-first App Drawer overlay:
 * - Clean A–Z grid + right-edge alphabet scrubber in the main viewport
 * - Pinned compact Smart/Frequent app strip directly above profile tabs
 * - Personal / Work / Private Space profile chips
 * - Bottom inline interactive search bar powered by CommandPaletteEngine
 */
class AppDrawerSheet @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val bgView = View(context)
    private val dragHandle = View(context)
    private val contentCol = LinearLayout(context)

    private val bodyFrame = FrameLayout(context)
    private val recycler = RecyclerView(context)
    private val scrubber = EdgeAlphabetScrubber(context)
    private val letterBubble = TextView(context)
    private val searchResultsContainer = LinearLayout(context)
    private val searchResultsRecycler = RecyclerView(context)

    private val headerView: AppDrawerHeaderView = AppDrawerHeaderView(
        context = context,
        onQueryChanged = { handleQueryChanged(it) },
        onSubmitSearch = { anchor -> searchSession.executePrimaryGo(anchor) },
        onOpenSettings = { onOpenSettings?.invoke() },
        onUnlockPrivateSpace = { onTogglePrivateSpace?.invoke(true) }
    )

    private val adapter = AppDrawerListAdapter(
        iconPipelineProvider = { iconPipeline },
        paletteProvider = { palette },
        prefsProvider = { prefs },
        canBeginDrag = { onBeginDrawerDrag != null },
        isDrawerOpen = { isOpen },
        onArmTile = { entry, tile ->
            armedEntry = entry
            armedTile = tile
            recycler.requestDisallowInterceptTouchEvent(true)
        },
        onAppClick = { entry, tile -> onAppClick?.invoke(entry, tile) },
        onAppLongPress = { entry, tile -> onAppLongPress?.invoke(entry, tile) },
        onAppSwipeUp = { entry, tile -> onAppSwipeUp?.invoke(entry, tile) }
    )

    private var selectedProfile = ProfileKind.PERSONAL
    private var snapshot = CatalogSnapshot()
    private var launchCounts: Map<String, Int> = emptyMap()
    private var recentLaunches: List<String> = emptyList()
    private var routineStats: Map<String, AppRoutineHistogram> = emptyMap()
    private var badgeCounts: Map<String, Int> = emptyMap()
    private var audioConnected: Boolean = false
    private var audioAppPackages: Set<String> = emptySet()
    private var layout = OrbitLayout()
    private var prefs = OrbitPrefs()
    private var palette = OrbitTheme.resolve(context)
    private var iconPipeline: IconPipeline? = null

    private var visibleEntries: List<AppEntry> = emptyList()
    private var frequentEntries: List<AppEntry> = emptyList()
    private var sectionIndexMap: Map<Char, Int> = emptyMap()
    private var lastAppliedThemeKey: Int = 0

    private var systemTopInset: Int = 0
    private var systemBottomInset: Int = 0
    private var imeBottomInset: Int = 0

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var dragDownRawX = 0f
    private var dragDownRawY = 0f
    private var dragDownInHeader = false
    private var pullingToClose = false
    private var armedEntry: AppEntry? = null
    private var armedTile: IconTileView? = null
    private var armedDownX = 0f
    private var armedDownY = 0f

    var onBlurProgress: ((Float) -> Unit)? = null
    var onAppClick: ((AppEntry, View) -> Unit)? = null
    var onAppLongPress: ((AppEntry, View) -> Unit)? = null
    var onAppSwipeUp: ((AppEntry, View) -> Unit)? = null
    var onBeginDrawerDrag: ((AppEntry, IconTileView, Float, Float, Float, Float) -> Boolean)? = null
    var onOpenPalette: (() -> Unit)? = null
    var onOpenSettings: (() -> Unit)? = null
    var onTogglePrivateSpace: ((Boolean) -> Unit)? = null
    var onClosed: (() -> Unit)? = null

    private var closing = false
    val isOpen: Boolean get() = visibility == VISIBLE && !closing

    private val searchSession: SharedSearchSession = SharedSearchSession(
        context = context,
        paletteProvider = { palette },
        inputProvider = { headerView.searchInput },
        resultsListProvider = { searchResultsRecycler },
        onCloseSurface = { close() },
        drawerOverrideAction = { clearInlineSearch(hideKeyboard = true) }
    )

    init {
        visibility = GONE
        isClickable = true
        isFocusable = true

        addView(bgView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        contentCol.orientation = LinearLayout.VERTICAL
        contentCol.clipChildren = false
        contentCol.clipToPadding = false
        contentCol.setPadding(dp(14), dp(12), dp(8), dp(12))

        contentCol.addView(
            dragHandle,
            LinearLayout.LayoutParams(dp(36), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(8)
            }
        )
        contentCol.addView(
            headerView.privateLockCard,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
                marginEnd = dp(6)
            }
        )

        recycler.apply {
            layoutManager = GridLayoutManager(context, prefs.gridColumns.coerceIn(4, 5))
            adapter = this@AppDrawerSheet.adapter
            setHasFixedSize(true)
            itemAnimator = null
            recycledViewPool.setMaxRecycledViews(0, 32)
            setItemViewCacheSize(12)
            overScrollMode = OVER_SCROLL_NEVER
            setPadding(0, dp(2), dp(24), dp(12))
            clipToPadding = false
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING && headerView.searchInput.hasFocus()) {
                        headerView.hideSoftKeyboard()
                        headerView.searchInput.clearFocus()
                    }
                }
            })
        }
        bodyFrame.addView(recycler, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        scrubber.apply {
            setPadding(dp(2), dp(12), dp(2), dp(12))
            onSectionSelected = { ch, yPos ->
                showLetterBubble(ch, yPos)
                scrollToSection(ch)
            }
            onScrubEnded = { letterBubble.visibility = GONE }
        }
        bodyFrame.addView(
            scrubber,
            LayoutParams(dp(26), LayoutParams.MATCH_PARENT).apply { gravity = Gravity.END }
        )

        letterBubble.apply {
            textSize = 24f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            visibility = GONE
        }
        bodyFrame.addView(
            letterBubble,
            LayoutParams(dp(56), dp(56)).apply {
                gravity = Gravity.END or Gravity.TOP
                marginEnd = dp(42)
            }
        )

        searchResultsContainer.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            visibility = GONE
            setPadding(0, 0, dp(6), dp(8))
        }
        searchResultsRecycler.apply {
            layoutManager = LinearLayoutManager(context).apply {
                reverseLayout = true
                stackFromEnd = false
            }
            adapter = searchSession.adapter
            itemAnimator = null
            overScrollMode = OVER_SCROLL_NEVER
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(10))
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                        headerView.hideSoftKeyboard()
                    }
                }
            })
        }
        searchResultsContainer.addView(
            searchResultsRecycler,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                bottomMargin = dp(8)
            }
        )
        searchResultsContainer.addView(
            headerView.searchAppsCard,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )
        bodyFrame.addView(searchResultsContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        contentCol.addView(bodyFrame, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        contentCol.addView(
            headerView.bottomThumbChrome,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )
        addView(contentCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            if (bars.top > 0) systemTopInset = bars.top
            if (bars.bottom > 0) systemBottomInset = bars.bottom
            imeBottomInset = ime
            applyContentPadding()
            insets
        }

        applyTheme(palette, prefs)
    }

    private fun applyContentPadding() {
        val bottomPad = maxOf(systemBottomInset, imeBottomInset) + dp(10)
        contentCol.setPadding(dp(14), systemTopInset + dp(10), dp(8), bottomPad)
    }

    fun applySystemInsets(topInset: Int, bottomInset: Int) {
        if (systemTopInset == topInset && systemBottomInset == bottomInset) return
        systemTopInset = topInset
        systemBottomInset = bottomInset
        applyContentPadding()
    }

    fun attach(iconPipeline: IconPipeline) {
        this.iconPipeline = iconPipeline
        searchSession.setIconPipeline(iconPipeline)
    }

    fun attachSearch(
        engine: CommandPaletteEngine,
        appLauncher: AppLauncher,
        quickCaptureStore: QuickCaptureStore,
        appCatalog: AppCatalog
    ) {
        searchSession.attach(
            engine = engine,
            appLauncher = appLauncher,
            iconPipeline = iconPipeline,
            quickCaptureStore = quickCaptureStore,
            appCatalog = appCatalog
        )
    }

    fun setCommandActions(actions: SearchCommandActions) {
        searchSession.setActions(actions)
    }

    fun hasActiveSearch(): Boolean =
        DrawerChromeRules.resolveBackAction(
            query = headerView.searchInput.text?.toString().orEmpty(),
            searchInputFocused = headerView.searchInput.hasFocus()
        ) == DrawerBackAction.CLEAR_SEARCH

    fun handleBackPress(): Boolean {
        if (!isOpen) return false
        if (hasActiveSearch()) {
            clearInlineSearch(hideKeyboard = true)
            return true
        }
        return false
    }

    private fun clearInlineSearch(hideKeyboard: Boolean) {
        searchSession.cancelAndReset()
        searchSession.adapter.submit(emptyList())
        headerView.clearSearchAppsStrip()
        if (!headerView.searchInput.text.isNullOrEmpty()) {
            headerView.searchInput.setText("")
        }
        if (hideKeyboard) {
            headerView.hideSoftKeyboard()
            headerView.searchInput.clearFocus()
        }
        syncChromeVisibility()
    }

    fun applyTheme(palette: OrbitPalette, prefs: OrbitPrefs) {
        val themeKey = computeThemeKey(palette, prefs)
        val changed = themeKey != lastAppliedThemeKey
        this.palette = palette
        this.prefs = prefs
        if (!changed) return
        lastAppliedThemeKey = themeKey

        bgView.setBackgroundColor(
            OrbitUi.overlayScrimColor(palette, OrbitUi.OverlayScrimStyle.FULL_SHEET, prefs.blurEnabled)
        )
        dragHandle.background = GradientDrawable().apply {
            cornerRadius = dp(2).toFloat()
            setColor((0x66 shl 24) or (palette.onSurfaceVariant and 0x00FFFFFF))
        }
        headerView.applyTheme(palette, prefs)
        scrubber.applyPalette(palette)
        letterBubble.background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(palette.primaryContainer)
        }
        letterBubble.setTextColor(palette.onPrimaryContainer)
        rebuildProfileChips()
        if (isOpen) {
            bindFrequentStrip()
            if (adapter.itemCount > 0) {
                adapter.notifyItemRangeChanged(0, adapter.itemCount)
            }
            if (!headerView.searchInput.text.isNullOrBlank() && searchSession.results.isNotEmpty()) {
                renderInlineSearchResults(searchSession.results)
            }
            searchSession.notifyThemeChanged()
        }
    }

    private fun computeThemeKey(palette: OrbitPalette, prefs: OrbitPrefs): Int {
        var result = palette.paletteHash
        result = 31 * result + if (palette.isNightMode) 1 else 0
        result = 31 * result + if (prefs.blurEnabled) 1 else 0
        result = 31 * result + prefs.iconShape.ordinal
        result = 31 * result + if (prefs.themedIcons) 1 else 0
        result = 31 * result + if (prefs.autoMonochrome) 1 else 0
        result = 31 * result + prefs.gridColumns
        return result
    }

    fun submitData(
        snapshot: CatalogSnapshot,
        layout: OrbitLayout,
        prefs: OrbitPrefs,
        launchCounts: Map<String, Int>,
        badgeCounts: Map<String, Int>,
        recentLaunches: List<String> = emptyList(),
        routineStats: Map<String, AppRoutineHistogram> = emptyMap(),
        audioConnected: Boolean = false,
        audioAppPackages: Set<String> = emptySet()
    ) {
        this.snapshot = snapshot
        this.layout = layout
        this.prefs = prefs
        this.launchCounts = launchCounts
        this.recentLaunches = recentLaunches
        this.routineStats = routineStats
        this.badgeCounts = badgeCounts
        this.audioConnected = audioConnected
        this.audioAppPackages = audioAppPackages

        val desiredCols = prefs.gridColumns.coerceIn(4, 5)
        (recycler.layoutManager as? GridLayoutManager)?.let { lm ->
            if (lm.spanCount != desiredCols) lm.spanCount = desiredCols
        }
        rebuildProfileChips()
        rebuildVisibleList()
    }

    fun topPrewarmCandidatesBySize(gridLimit: Int = 16): Pair<List<AppEntry>, List<AppEntry>> =
        frequentEntries.take(5) to visibleEntries.take(gridLimit)

    fun open(velocityY: Float = 0f, focusSearch: Boolean = false) {
        PlatformCapabilities.requestHighRefreshRate(this)
        closing = false
        imeBottomInset = 0
        applyContentPadding()
        clearInlineSearch(hideKeyboard = !focusSearch)
        val h = (height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).toFloat()
        if (visibility != VISIBLE) {
            visibility = VISIBLE
            translationY = 0f
            alpha = 1f
            bgView.alpha = 0f
            contentCol.translationX = 0f
            contentCol.translationY = h * 0.36f
            contentCol.scaleX = 1f
            contentCol.scaleY = 1f
            contentCol.alpha = 0f
        }
        contentCol.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        recycler.scrollToPosition(0)
        SpringPhysics.animate(
            bgView,
            DynamicAnimation.ALPHA,
            1f,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onUpdate = { v -> if (!closing) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) }
        )
        SpringPhysics.animate(contentCol, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(
            contentCol,
            DynamicAnimation.TRANSLATION_Y,
            0f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            startVelocity = velocityY,
            onEnd = {
                contentCol.setLayerType(View.LAYER_TYPE_NONE, null)
                PlatformCapabilities.clearRefreshRateHint(this)
            }
        )
        if (focusSearch) {
            post {
                if (!isOpen) return@post
                headerView.searchInput.requestFocus()
                headerView.showSoftKeyboard()
            }
        }
    }

    fun close(velocityY: Float = 0f) {
        if (visibility != VISIBLE || closing) return
        closing = true
        clearInlineSearch(hideKeyboard = true)
        contentCol.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        PlatformCapabilities.requestHighRefreshRate(this)
        val h = (height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).toFloat()
        SpringPhysics.animate(
            bgView,
            DynamicAnimation.ALPHA,
            0f,
            stiffness = SpringForce.STIFFNESS_HIGH,
            onUpdate = { v -> if (closing) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) }
        )
        SpringPhysics.animate(contentCol, DynamicAnimation.ALPHA, 0f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(
            contentCol,
            DynamicAnimation.TRANSLATION_Y,
            h * 0.36f,
            stiffness = SpringForce.STIFFNESS_HIGH,
            startVelocity = velocityY,
            onEnd = { canceled ->
                contentCol.setLayerType(View.LAYER_TYPE_NONE, null)
                PlatformCapabilities.clearRefreshRateHint(this)
                if (!canceled && closing) {
                    resetAfterClose()
                }
            }
        )
    }

    fun closeForDrag() {
        armedEntry = null
        armedTile = null
        pullingToClose = false
        imeBottomInset = 0
        applyContentPadding()
        clearInlineSearch(hideKeyboard = true)
        if (visibility != VISIBLE) return
        closing = false
        SpringPhysics.cancel(bgView, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(contentCol, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(contentCol, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(contentCol, DynamicAnimation.TRANSLATION_Y)
        SpringPhysics.cancel(contentCol, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(contentCol, DynamicAnimation.SCALE_Y)
        resetAfterClose()
    }

    private fun resetAfterClose() {
        closing = false
        visibility = GONE
        translationY = 0f
        alpha = 1f
        bgView.alpha = 0f
        contentCol.setLayerType(View.LAYER_TYPE_NONE, null)
        contentCol.translationX = 0f
        contentCol.translationY = 0f
        contentCol.scaleX = 1f
        contentCol.scaleY = 1f
        contentCol.alpha = 1f
        onBlurProgress?.invoke(0f)
        onClosed?.invoke()
    }

    fun finishCloseImmediate() {
        if (!closing) return
        closeForDrag()
    }

    fun onPredictiveBackStart() {
        if (!isOpen || hasActiveSearch()) return
        contentCol.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        PlatformCapabilities.requestHighRefreshRate(this)
        SpringPhysics.cancel(contentCol, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(contentCol, DynamicAnimation.TRANSLATION_Y)
        SpringPhysics.cancel(contentCol, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(contentCol, DynamicAnimation.SCALE_Y)
    }

    fun onPredictiveBackProgress(progress: Float, fromLeftEdge: Boolean) {
        if (!isOpen || hasActiveSearch()) return
        val p = progress.coerceIn(0f, 1f)
        val scale = 1f - 0.08f * p
        val dir = if (fromLeftEdge) 1f else -1f
        contentCol.scaleX = scale
        contentCol.scaleY = scale
        contentCol.translationX = dir * dp(26) * p
        contentCol.translationY = dp(32) * p
        contentCol.alpha = (1f - 0.35f * p).coerceIn(0.4f, 1f)
        bgView.alpha = (1f - 0.55f * p).coerceIn(0.25f, 1f)
        onBlurProgress?.invoke(bgView.alpha)
    }

    fun onPredictiveBackCancel() {
        if (!isOpen || hasActiveSearch()) return
        SpringPhysics.animate(
            bgView,
            DynamicAnimation.ALPHA,
            1f,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onUpdate = { v -> if (!closing) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) }
        )
        SpringPhysics.animate(contentCol, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(contentCol, DynamicAnimation.SCALE_X, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(contentCol, DynamicAnimation.SCALE_Y, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(contentCol, DynamicAnimation.TRANSLATION_X, 0f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(
            contentCol,
            DynamicAnimation.TRANSLATION_Y,
            0f,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onEnd = {
                contentCol.setLayerType(View.LAYER_TYPE_NONE, null)
                PlatformCapabilities.clearRefreshRateHint(this)
            }
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val maxContentW = dp(640)
        val lp = contentCol.layoutParams as? LayoutParams ?: return
        val desiredW = if (w > maxContentW) maxContentW else LayoutParams.MATCH_PARENT
        if (lp.width != desiredW) {
            lp.width = desiredW
            lp.gravity = Gravity.CENTER_HORIZONTAL
            contentCol.layoutParams = lp
        }
    }

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        if (armedTile != null && disallowIntercept) return
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (isOpen) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    armedEntry = null
                    armedTile = null
                    armedDownX = ev.x
                    armedDownY = ev.y
                }
                MotionEvent.ACTION_MOVE -> {
                    val entry = armedEntry
                    val tile = armedTile
                    if (entry != null && tile != null) {
                        val dx = ev.x - armedDownX
                        val dy = ev.y - armedDownY
                        if (abs(dx) > touchSlop * 0.45f || abs(dy) > touchSlop * 0.45f) {
                            armedEntry = null
                            armedTile = null
                            tile.cancelPendingLongPress()
                            parent?.requestDisallowInterceptTouchEvent(false)
                            val selfWin = IntArray(2)
                            val tileWin = IntArray(2)
                            getLocationInWindow(selfWin)
                            tile.getLocationInWindow(tileWin)
                            val offsetX = (selfWin[0] + armedDownX - tileWin[0]).coerceIn(0f, tile.width.toFloat())
                            val offsetY = (selfWin[1] + armedDownY - tileWin[1]).coerceIn(0f, tile.height.toFloat())
                            if (onBeginDrawerDrag?.invoke(entry, tile, ev.rawX, ev.rawY, offsetX, offsetY) == true) {
                                val cancelEv = MotionEvent.obtain(ev)
                                cancelEv.action = MotionEvent.ACTION_CANCEL
                                super.dispatchTouchEvent(cancelEv)
                                cancelEv.recycle()
                                return true
                            }
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (armedTile != null) {
                        armedEntry = null
                        armedTile = null
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!isOpen) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragDownRawX = ev.rawX
                dragDownRawY = ev.rawY
                dragDownInHeader = ev.y < contentCol.top + bodyFrame.top + dp(12)
                pullingToClose = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (armedTile != null) return false
                val dx = ev.rawX - dragDownRawX
                val dy = ev.rawY - dragDownRawY
                val searching = !headerView.searchInput.text.isNullOrBlank()
                val canPull = dragDownInHeader || (!searching && !recycler.canScrollVertically(-1))
                if (canPull && dy > touchSlop && dy > abs(dx) * 1.3f) {
                    headerView.hideSoftKeyboard()
                    pullingToClose = true
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pullingToClose = false
                dragDownInHeader = false
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!pullingToClose) return super.onTouchEvent(event)
        val totalH = (height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).toFloat()
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dy = (event.rawY - dragDownRawY).coerceAtLeast(0f)
                contentCol.translationY = dy
                contentCol.alpha = (1f - dy / (totalH * 0.85f)).coerceIn(0.2f, 1f)
                val scrimAlpha = (1f - dy / (totalH * 0.65f)).coerceIn(0f, 1f)
                bgView.alpha = scrimAlpha
                onBlurProgress?.invoke(scrimAlpha)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val dy = (event.rawY - dragDownRawY).coerceAtLeast(0f)
                pullingToClose = false
                if (dy > dp(72)) {
                    close()
                } else {
                    SpringPhysics.animate(
                        bgView,
                        DynamicAnimation.ALPHA,
                        1f,
                        stiffness = SpringForce.STIFFNESS_MEDIUM,
                        onUpdate = { v -> if (!closing) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) }
                    )
                    SpringPhysics.animate(contentCol, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
                    SpringPhysics.animate(
                        contentCol,
                        DynamicAnimation.TRANSLATION_Y,
                        0f,
                        dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                        stiffness = SpringForce.STIFFNESS_MEDIUM
                    )
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun handleQueryChanged(query: String) {
        syncChromeVisibility()
        if (query.isBlank()) {
            searchSession.cancelAndReset()
            searchSession.adapter.submit(emptyList())
            headerView.clearSearchAppsStrip()
            return
        }
        searchSession.search(query) { results -> renderInlineSearchResults(results) }
    }

    private fun renderInlineSearchResults(results: List<SearchResult>) {
        searchSession.applyInlineCompletion(results)
        val appHits = results.filterIsInstance<SearchResult.AppResult>()
        val topAppStrip = appHits.take(4)
        val overflowApps = if (appHits.size > 4) appHits.drop(4) else emptyList()
        val otherHits = results.filterNot { it is SearchResult.AppResult } + overflowApps

        val hitByKey = topAppStrip.associateBy { it.entry.key.storageKey }
        headerView.bindSearchAppsStrip(
            entries = topAppStrip.map { it.entry },
            iconPipeline = iconPipeline,
            palette = palette,
            prefs = prefs,
            layout = layout,
            badgeCounts = badgeCounts,
            canBeginDrag = onBeginDrawerDrag != null,
            isDrawerOpen = { isOpen },
            onArmTile = { entry, tile ->
                armedEntry = entry
                armedTile = tile
            },
            onClick = { entry, tile ->
                hitByKey[entry.key.storageKey]?.let { searchSession.executeResult(it, tile) }
            },
            onLongPress = { entry, tile -> onAppLongPress?.invoke(entry, tile) },
            onSwipeUp = { entry, tile -> onAppSwipeUp?.invoke(entry, tile) }
        )
        if (otherHits.isEmpty()) {
            searchSession.adapter.submit(emptyList())
            searchResultsRecycler.visibility = INVISIBLE
        } else {
            searchResultsRecycler.visibility = VISIBLE
            searchSession.adapter.submit(otherHits)
            searchResultsRecycler.scrollToPosition(0)
        }
    }

    private fun syncChromeVisibility() {
        val query = headerView.searchInput.text?.toString().orEmpty()
        val hasTabs = snapshot.hasWorkProfile || snapshot.hasPrivateSpace
        val chrome = DrawerChromeRules.compute(
            query = query,
            hasFrequentApps = frequentEntries.isNotEmpty(),
            hasProfileTabs = hasTabs,
            selectedProfile = selectedProfile,
            isPrivateSpaceLocked = snapshot.isPrivateSpaceLocked
        )
        recycler.visibility = if (chrome.showBrowseGrid) VISIBLE else GONE
        scrubber.visibility = if (chrome.showScrubber) VISIBLE else GONE
        if (!chrome.showScrubber) letterBubble.visibility = GONE
        searchResultsContainer.visibility = if (chrome.showSearchResults) VISIBLE else GONE
        headerView.frequentCard.visibility = if (chrome.showFrequentStrip) VISIBLE else GONE
        headerView.profileRow.visibility = if (chrome.showProfileChips) VISIBLE else GONE
        headerView.privateLockCard.visibility = if (chrome.showPrivateLockCard) VISIBLE else GONE
        headerView.clearSearchBtn.visibility = if (chrome.showClearButton) VISIBLE else GONE
        headerView.slashBtn.visibility = if (chrome.showSlashButton) VISIBLE else GONE
    }

    private fun rebuildProfileChips() {
        selectedProfile = headerView.rebuildProfileChips(
            snapshot = snapshot,
            selectedProfile = selectedProfile,
            palette = palette,
            onSelect = { kind ->
                selectedProfile = kind
                rebuildProfileChips()
                rebuildVisibleList()
                recycler.scrollToPosition(0)
            }
        )
        syncChromeVisibility()
    }

    private fun rebuildVisibleList() {
        val filtered = snapshot.apps.filter { entry ->
            val matchesProfile = if (selectedProfile == ProfileKind.PERSONAL) {
                entry.profile == ProfileKind.PERSONAL || entry.profile == ProfileKind.CLONE
            } else {
                entry.profile == selectedProfile
            }
            entry.key.storageKey !in prefs.hiddenApps && matchesProfile
        }
        visibleEntries = filtered

        val slotLimit = prefs.gridColumns.coerceIn(4, 5)
        val prediction = SmartAppPredictor.predict(
            candidates = filtered,
            launchCounts = launchCounts,
            recentLaunches = recentLaunches,
            routineStats = routineStats,
            context = SmartAppPredictor.resolveContext(
                nowMs = System.currentTimeMillis(),
                audioConnected = prefs.smartAudioDockEnabled && audioConnected
            ),
            limit = slotLimit,
            audioAppPackages = audioAppPackages
        )
        frequentEntries = prediction.apps
        headerView.frequentHeader.text = DrawerChromeRules.formatSmartStripTitle(prediction.contextLabel)
        bindFrequentStrip()

        scrubber.setAvailableSections(filtered.map { it.sortSection }.distinct())

        val sectionMap = LinkedHashMap<Char, Int>()
        val rows = ArrayList<DrawerRow>(filtered.size)
        filtered.forEachIndexed { idx, app ->
            sectionMap.putIfAbsent(app.sortSection, idx)
            rows += DrawerRow.App(
                id = "all_${app.key.storageKey}",
                entry = app,
                badgeCount = badgeCounts[app.key.packageName] ?: 0,
                hasPopupWidget = layout.hasPopupWidgetOrPending(app.key.storageKey)
            )
        }
        sectionIndexMap = sectionMap
        adapter.submitList(rows)
        syncChromeVisibility()
    }

    private fun bindFrequentStrip() {
        headerView.bindFrequentStrip(
            entries = frequentEntries,
            iconPipeline = iconPipeline,
            palette = palette,
            prefs = prefs,
            layout = layout,
            badgeCounts = badgeCounts,
            canBeginDrag = onBeginDrawerDrag != null,
            isDrawerOpen = { isOpen },
            onArmTile = { entry, tile ->
                armedEntry = entry
                armedTile = tile
            },
            onClick = { entry, tile -> onAppClick?.invoke(entry, tile) },
            onLongPress = { entry, tile -> onAppLongPress?.invoke(entry, tile) },
            onSwipeUp = { entry, tile -> onAppSwipeUp?.invoke(entry, tile) }
        )
    }

    private fun showLetterBubble(ch: Char, yPos: Float) {
        letterBubble.text = ch.toString()
        letterBubble.visibility = VISIBLE
        val clampedY = (yPos - dp(28)).coerceIn(0f, (bodyFrame.height - dp(56)).coerceAtLeast(0).toFloat())
        letterBubble.translationY = clampedY
    }

    private fun scrollToSection(ch: Char) {
        val listIdx = sectionIndexMap[ch] ?: -1
        if (listIdx >= 0) {
            (recycler.layoutManager as? GridLayoutManager)?.scrollToPositionWithOffset(listIdx, 0)
        }
    }
}
