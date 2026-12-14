package com.orbit.launcher.workspace

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.CatalogSnapshot
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.core.SpringPhysics
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Spring-driven App Drawer overlay with Work/Private Space tabs, frequent strip,
 * 4-column RecyclerView, and Niagara-style EdgeAlphabetScrubber.
 */
class AppDrawerSheet @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val bgView = View(context)
    private val dragHandle = View(context)
    private val contentCol = LinearLayout(context)
    private val searchRow = LinearLayout(context)
    private val searchIcon = ImageView(context)
    private val searchLabel = TextView(context)
    private val settingsBtn = ImageView(context)
    private val profileRow = LinearLayout(context)
    private val bodyFrame = FrameLayout(context)
    private val recycler = RecyclerView(context)
    private val scrubber = EdgeAlphabetScrubber(context)
    private val letterBubble = TextView(context)
    private val privateLockCard = LinearLayout(context)
    private val privateLockTitle = TextView(context)
    private val privateLockBtn = TextView(context)

    private val adapter = DrawerAdapter()
    private var selectedProfile = ProfileKind.PERSONAL
    private var snapshot = CatalogSnapshot()
    private var launchCounts: Map<String, Int> = emptyMap()
    private var badgeCounts: Map<String, Int> = emptyMap()
    private var layout = OrbitLayout()
    private var prefs = OrbitPrefs()
    private var palette = OrbitTheme.resolve(context)
    private var iconPipeline: IconPipeline? = null
    private var visibleEntries: List<AppEntry> = emptyList()

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var dragDownX = 0f
    private var dragDownY = 0f
    private var dragDownRawX = 0f
    private var dragDownRawY = 0f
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

    val isOpen: Boolean get() = visibility == VISIBLE

    init {
        visibility = GONE
        isClickable = true

        addView(bgView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        contentCol.orientation = LinearLayout.VERTICAL
        contentCol.setPadding(dp(14), dp(12), dp(8), dp(12))

        contentCol.addView(
            dragHandle,
            LinearLayout.LayoutParams(dp(36), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(10)
            }
        )

        // Top search trigger bar
        searchRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(12), dp(10))
            setOnClickListener { onOpenPalette?.invoke() }
        }
        searchIcon.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_search))
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) }
        }
        searchLabel.apply {
            text = "Search apps, math, commands…"
            textSize = 14.5f
        }
        settingsBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_settings))
            setPadding(dp(6), dp(6), dp(6), dp(6))
            setOnClickListener { onOpenSettings?.invoke() }
        }
        searchRow.addView(searchIcon)
        searchRow.addView(searchLabel, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        searchRow.addView(settingsBtn, LinearLayout.LayoutParams(dp(32), dp(32)))
        contentCol.addView(searchRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
            marginEnd = dp(6)
        })

        // Profile filter chips (All / Work / Private)
        profileRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            visibility = GONE
        }
        contentCol.addView(profileRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        })

        // Private Space unlock prompt card
        privateLockCard.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            visibility = GONE
        }
        privateLockTitle.apply {
            text = "Private Space is locked"
            textSize = 14f
        }
        privateLockBtn.apply {
            text = "Unlock"
            textSize = 13f
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { onTogglePrivateSpace?.invoke(true) }
        }
        privateLockCard.addView(privateLockTitle, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        privateLockCard.addView(privateLockBtn)
        contentCol.addView(privateLockCard, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
            marginEnd = dp(6)
        })

        // Body: RecyclerView + EdgeAlphabetScrubber
        val lm = GridLayoutManager(context, prefs.gridColumns.coerceIn(4, 5)).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int =
                    if (adapter.isHeader(position)) spanCount else 1
            }
        }
        recycler.apply {
            layoutManager = lm
            adapter = this@AppDrawerSheet.adapter
            setHasFixedSize(true)
            itemAnimator = null
            overScrollMode = OVER_SCROLL_NEVER
            setPadding(0, 0, dp(24), dp(24))
            clipToPadding = false
        }
        bodyFrame.addView(recycler, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        scrubber.apply {
            setPadding(dp(2), dp(18), dp(2), dp(28))
            onSectionSelected = { ch, yPos ->
                showLetterBubble(ch, yPos)
                scrollToSection(ch)
            }
            onScrubEnded = {
                letterBubble.visibility = GONE
            }
        }
        bodyFrame.addView(
            scrubber,
            LayoutParams(dp(26), LayoutParams.MATCH_PARENT).apply {
                gravity = Gravity.END
            }
        )

        letterBubble.apply {
            textSize = 24f
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            visibility = GONE
        }
        bodyFrame.addView(
            letterBubble,
            LayoutParams(dp(56), dp(56)).apply {
                gravity = Gravity.END or Gravity.TOP
                marginEnd = dp(42)
            }
        )

        contentCol.addView(bodyFrame, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(contentCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        applyTheme(palette, prefs)
    }

    fun applySystemInsets(topInset: Int, bottomInset: Int) {
        contentCol.setPadding(dp(14), topInset + dp(12), dp(8), bottomInset + dp(12))
    }

    fun attach(iconPipeline: IconPipeline) {
        this.iconPipeline = iconPipeline
    }

    fun applyTheme(palette: OrbitPalette, prefs: OrbitPrefs) {
        this.palette = palette
        this.prefs = prefs
        val bgAlpha = when {
            !prefs.blurEnabled -> if (palette.isNightMode) 0xF0 else 0xF4
            palette.isNightMode -> 0xB4
            else -> 0xC4
        }
        bgView.setBackgroundColor((bgAlpha shl 24) or (palette.surface and 0x00FFFFFF))
        dragHandle.background = GradientDrawable().apply {
            cornerRadius = dp(2).toFloat()
            setColor((0x66 shl 24) or (palette.onSurfaceVariant and 0x00FFFFFF))
        }
        searchRow.background = OrbitUi.frostedCard(
            palette = palette,
            radiusPx = dp(26).toFloat(),
            strokePx = dp(1),
            elevated = true,
            blurActive = prefs.blurEnabled
        )
        searchIcon.setColorFilter(palette.primary)
        searchLabel.setTextColor(palette.onSurfaceVariant)
        settingsBtn.setColorFilter(palette.onSurfaceVariant)
        settingsBtn.background = OrbitUi.rippleCard(0x00000000, dp(16).toFloat(), palette)
        scrubber.applyPalette(palette)
        letterBubble.background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(palette.primaryContainer)
        }
        letterBubble.setTextColor(palette.onPrimaryContainer)
        privateLockCard.background = OrbitUi.frostedPanelDrawable(
            palette = palette,
            radiusPx = dp(20).toFloat(),
            strokePx = dp(1),
            elevated = false,
            blurActive = prefs.blurEnabled
        )
        privateLockTitle.setTextColor(palette.onSurface)
        privateLockBtn.background = OrbitUi.rippleCard(palette.primaryContainer, dp(14).toFloat(), palette)
        privateLockBtn.setTextColor(palette.onPrimaryContainer)
        rebuildProfileChips()
        adapter.notifyDataSetChanged()
    }

    fun submitData(
        snapshot: CatalogSnapshot,
        layout: OrbitLayout,
        prefs: OrbitPrefs,
        launchCounts: Map<String, Int>,
        badgeCounts: Map<String, Int>
    ) {
        this.snapshot = snapshot
        this.layout = layout
        this.prefs = prefs
        this.launchCounts = launchCounts
        this.badgeCounts = badgeCounts
        val desiredCols = prefs.gridColumns.coerceIn(4, 5)
        (recycler.layoutManager as? GridLayoutManager)?.let { lm ->
            if (lm.spanCount != desiredCols) {
                lm.spanCount = desiredCols
            }
        }
        rebuildProfileChips()
        rebuildVisibleList()
    }

    fun open(velocityY: Float = 0f) {
        PlatformCapabilities.requestHighRefreshRate(this)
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
        recycler.scrollToPosition(0)
        onBlurProgress?.invoke(1f)
        SpringPhysics.animate(bgView, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(contentCol, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(
            contentCol,
            DynamicAnimation.TRANSLATION_Y,
            0f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            startVelocity = velocityY,
            onEnd = { PlatformCapabilities.clearRefreshRateHint(this) }
        )
    }

    fun close(velocityY: Float = 0f) {
        if (visibility != VISIBLE) return
        PlatformCapabilities.requestHighRefreshRate(this)
        val h = (height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).toFloat()
        onBlurProgress?.invoke(0f)
        SpringPhysics.animate(bgView, DynamicAnimation.ALPHA, 0f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(contentCol, DynamicAnimation.ALPHA, 0f, stiffness = SpringForce.STIFFNESS_HIGH)
        SpringPhysics.animate(
            contentCol,
            DynamicAnimation.TRANSLATION_Y,
            h * 0.36f,
            stiffness = SpringForce.STIFFNESS_HIGH,
            startVelocity = velocityY,
            onEnd = { canceled ->
                PlatformCapabilities.clearRefreshRateHint(this)
                if (!canceled) {
                    visibility = GONE
                    translationY = 0f
                    alpha = 1f
                    bgView.alpha = 1f
                    contentCol.translationX = 0f
                    contentCol.translationY = 0f
                    contentCol.scaleX = 1f
                    contentCol.scaleY = 1f
                    contentCol.alpha = 1f
                    onClosed?.invoke()
                }
            }
        )
    }

    /**
     * Rapidly dismisses the App Drawer when handing an armed tile off into a live
     * Drawer-to-Home/Dock drag without interrupting the parent DragRootFrameLayout touch stream.
     */
    fun closeForDrag() {
        armedEntry = null
        armedTile = null
        pullingToClose = false
        if (visibility != VISIBLE) return
        SpringPhysics.cancel(bgView, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(contentCol, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(contentCol, DynamicAnimation.TRANSLATION_Y)
        onBlurProgress?.invoke(0f)
        visibility = GONE
        translationY = 0f
        alpha = 1f
        bgView.alpha = 1f
        contentCol.translationX = 0f
        contentCol.translationY = 0f
        contentCol.scaleX = 1f
        contentCol.scaleY = 1f
        contentCol.alpha = 1f
        onClosed?.invoke()
    }

    fun onPredictiveBackStart() {
        if (!isOpen) return
        PlatformCapabilities.requestHighRefreshRate(this)
        SpringPhysics.cancel(contentCol, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(contentCol, DynamicAnimation.TRANSLATION_Y)
        SpringPhysics.cancel(contentCol, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(contentCol, DynamicAnimation.SCALE_Y)
    }

    fun onPredictiveBackProgress(progress: Float, fromLeftEdge: Boolean) {
        if (!isOpen) return
        val p = progress.coerceIn(0f, 1f)
        val scale = 1f - 0.08f * p
        val dir = if (fromLeftEdge) 1f else -1f
        contentCol.scaleX = scale
        contentCol.scaleY = scale
        contentCol.translationX = dir * dp(26) * p
        contentCol.translationY = dp(32) * p
        contentCol.alpha = (1f - 0.35f * p).coerceIn(0.4f, 1f)
        bgView.alpha = (1f - 0.55f * p).coerceIn(0.25f, 1f)
        onBlurProgress?.invoke((1f - 0.65f * p).coerceIn(0.25f, 1f))
    }

    fun onPredictiveBackCancel() {
        if (!isOpen) return
        onBlurProgress?.invoke(1f)
        SpringPhysics.animate(bgView, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(contentCol, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(contentCol, DynamicAnimation.SCALE_X, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(contentCol, DynamicAnimation.SCALE_Y, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(contentCol, DynamicAnimation.TRANSLATION_X, 0f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(
            contentCol,
            DynamicAnimation.TRANSLATION_Y,
            0f,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onEnd = { PlatformCapabilities.clearRefreshRateHint(this) }
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Android 17 large-screen / foldable resizability: keep drawer grid ergonomically centered
        val maxContentW = dp(640)
        val lp = contentCol.layoutParams as? LayoutParams ?: return
        val desiredW = if (w > maxContentW) maxContentW else LayoutParams.MATCH_PARENT
        if (lp.width != desiredW) {
            lp.width = desiredW
            lp.gravity = Gravity.CENTER_HORIZONTAL
            contentCol.layoutParams = lp
        }
    }

    private var dragDownInHeader = false

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        if (armedTile != null && disallowIntercept) {
            // Keep RecyclerView from scrolling while armed, without setting FLAG_DISALLOW_INTERCEPT
            // on AppDrawerSheet or DragRootFrameLayout.
            return
        }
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
                            val downWinX = selfWin[0] + armedDownX
                            val downWinY = selfWin[1] + armedDownY
                            val offsetX = (downWinX - tileWin[0]).coerceIn(0f, tile.width.toFloat())
                            val offsetY = (downWinY - tileWin[1]).coerceIn(0f, tile.height.toFloat())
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
                dragDownX = ev.x
                dragDownY = ev.y
                dragDownRawX = ev.rawX
                dragDownRawY = ev.rawY
                dragDownInHeader = ev.y < contentCol.top + bodyFrame.top
                pullingToClose = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (armedTile != null) return false
                val dx = ev.rawX - dragDownRawX
                val dy = ev.rawY - dragDownRawY
                val canPull = dragDownInHeader || !recycler.canScrollVertically(-1)
                if (canPull && dy > touchSlop && dy > abs(dx) * 1.3f) {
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
                bgView.alpha = (1f - dy / (totalH * 0.65f)).coerceIn(0f, 1f)
                onBlurProgress?.invoke((1f - dy / (totalH * 0.65f)).coerceIn(0f, 1f))
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val dy = (event.rawY - dragDownRawY).coerceAtLeast(0f)
                pullingToClose = false
                if (dy > dp(72)) {
                    close()
                } else {
                    onBlurProgress?.invoke(1f)
                    SpringPhysics.animate(bgView, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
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

    private fun rebuildProfileChips() {
        val showTabs = snapshot.hasWorkProfile || snapshot.hasPrivateSpace
        profileRow.visibility = if (showTabs) VISIBLE else GONE
        if (!showTabs) {
            selectedProfile = ProfileKind.PERSONAL
            return
        }

        profileRow.removeAllViews()
        addChip("Personal", ProfileKind.PERSONAL)
        if (snapshot.hasWorkProfile) addChip("Work", ProfileKind.WORK)
        if (snapshot.hasPrivateSpace) {
            addChip(if (snapshot.isPrivateSpaceLocked) "Private 🔒" else "Private", ProfileKind.PRIVATE)
        }
    }

    private fun addChip(label: String, kind: ProfileKind) {
        val selected = selectedProfile == kind
        val chip = TextView(context).apply {
            text = label
            textSize = 13f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = OrbitUi.rippleCard(
                fillColor = if (selected) palette.primaryContainer else palette.surfaceContainerHigh,
                radiusPx = dp(18).toFloat(),
                palette = palette
            )
            setTextColor(if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant)
            setOnClickListener {
                selectedProfile = kind
                rebuildProfileChips()
                rebuildVisibleList()
            }
        }
        profileRow.addView(chip, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(8)
        })
    }

    private fun rebuildVisibleList() {
        val showPrivateLockPrompt = selectedProfile == ProfileKind.PRIVATE && snapshot.isPrivateSpaceLocked
        privateLockCard.visibility = if (showPrivateLockPrompt) VISIBLE else GONE

        val filtered = snapshot.apps.filter { entry ->
            entry.key.storageKey !in prefs.hiddenApps && entry.profile == selectedProfile
        }

        // Put top 4 most-used apps at top only in Personal view
        val topFrequent = if (selectedProfile == ProfileKind.PERSONAL && filtered.size > 8) {
            filtered.filter { (launchCounts[it.key.storageKey] ?: 0) > 0 }
                .sortedByDescending { launchCounts[it.key.storageKey] ?: 0 }
                .take(4)
        } else emptyList()

        visibleEntries = filtered
        val sections = buildList {
            if (topFrequent.isNotEmpty()) add('★')
            addAll(filtered.map { it.sortSection }.distinct())
        }
        scrubber.setAvailableSections(sections)

        val rows = ArrayList<DrawerRow>(filtered.size + topFrequent.size + 2)
        if (topFrequent.isNotEmpty()) {
            rows += DrawerRow.Header("hdr_freq", "Frequent")
            topFrequent.forEach { app ->
                rows += DrawerRow.App("freq_${app.key.storageKey}", app)
            }
            rows += DrawerRow.Header("hdr_all", "All Apps")
        }
        filtered.forEach { app ->
            rows += DrawerRow.App("all_${app.key.storageKey}", app)
        }
        adapter.submitList(rows)
    }

    private fun showLetterBubble(ch: Char, yPos: Float) {
        letterBubble.text = ch.toString()
        letterBubble.visibility = VISIBLE
        val clampedY = (yPos - dp(28)).coerceIn(0f, (bodyFrame.height - dp(56)).coerceAtLeast(0).toFloat())
        letterBubble.translationY = clampedY
    }

    private fun scrollToSection(ch: Char) {
        if (ch == '★') {
            (recycler.layoutManager as? GridLayoutManager)?.scrollToPositionWithOffset(0, 0)
            return
        }
        val listIdx = adapter.currentList.indexOfFirst {
            it is DrawerRow.App && it.id.startsWith("all_") && it.entry.sortSection == ch
        }
        if (listIdx >= 0) {
            (recycler.layoutManager as? GridLayoutManager)?.scrollToPositionWithOffset(listIdx, 0)
        }
    }

    private sealed interface DrawerRow {
        val id: String

        data class Header(override val id: String, val title: String) : DrawerRow
        data class App(override val id: String, val entry: AppEntry) : DrawerRow
    }

    private inner class DrawerAdapter : ListAdapter<DrawerRow, RecyclerView.ViewHolder>(
        object : DiffUtil.ItemCallback<DrawerRow>() {
            override fun areItemsTheSame(oldItem: DrawerRow, newItem: DrawerRow): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: DrawerRow, newItem: DrawerRow): Boolean =
                oldItem == newItem
        }
    ) {
        fun isHeader(position: Int): Boolean =
            position in 0 until itemCount && getItem(position) is DrawerRow.Header

        override fun getItemViewType(position: Int): Int =
            if (getItem(position) is DrawerRow.Header) TYPE_HEADER else TYPE_APP

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            if (viewType == TYPE_HEADER) {
                val tv = TextView(parent.context).apply {
                    textSize = 12.5f
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setPadding(dp(8), dp(10), dp(8), dp(6))
                    layoutParams = RecyclerView.LayoutParams(
                        RecyclerView.LayoutParams.MATCH_PARENT,
                        RecyclerView.LayoutParams.WRAP_CONTENT
                    )
                }
                return HeaderVH(tv)
            }
            val tile = IconTileView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(8)
                }
            }
            return DrawerVH(tile)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = getItem(position)) {
                is DrawerRow.Header -> (holder as HeaderVH).bind(row.title)
                is DrawerRow.App -> (holder as DrawerVH).bind(row.entry)
            }
        }
    }

    private inner class HeaderVH(private val tv: TextView) : RecyclerView.ViewHolder(tv) {
        fun bind(title: String) {
            tv.text = title
            tv.setTextColor(palette.primary)
        }
    }

    private inner class DrawerVH(private val tile: IconTileView) : RecyclerView.ViewHolder(tile) {
        fun bind(entry: AppEntry) {
            val pipeline = iconPipeline ?: return
            tile.bindApp(
                entry = entry,
                iconPipeline = pipeline,
                palette = palette,
                prefs = prefs,
                badgeCount = badgeCounts[entry.key.packageName] ?: 0,
                hasPopupWidget = layout.popupWidgets.containsKey(entry.key.storageKey),
                showLabel = true,
                iconSizeDp = 56,
                onSurfaceLabel = true
            )
            tile.enableLongPressDrag = onBeginDrawerDrag != null
            tile.onLongPressArmed = {
                if (isOpen && onBeginDrawerDrag != null) {
                    armedEntry = entry
                    armedTile = tile
                    recycler.requestDisallowInterceptTouchEvent(true)
                }
            }
            tile.onClick = { onAppClick?.invoke(entry, tile) }
            tile.onLongPress = { onAppLongPress?.invoke(entry, tile) }
            tile.onSwipeUp = { onAppSwipeUp?.invoke(entry, tile) }
        }
    }

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_APP = 1
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()
}
