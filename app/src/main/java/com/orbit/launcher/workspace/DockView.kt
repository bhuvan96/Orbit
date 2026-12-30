package com.orbit.launcher.workspace

import com.orbit.launcher.ui.dp
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.core.AppRoutineHistogram
import com.orbit.launcher.core.DockSearchAction
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.SmartAppPredictor
import com.orbit.launcher.core.SmartFolderMode
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.WorkspaceItem
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Slot resolved for the Home dock: either user-pinned or dynamic bottom-right MRU / audio suggestion.
 */
sealed interface ResolvedDockSlot {
    data class Pinned(val item: WorkspaceItem) : ResolvedDockSlot
    data class RecentSuggestion(val entry: AppEntry, val isAudioContext: Boolean = false) : ResolvedDockSlot
}

object DockResolver {
    fun visiblePinnedCapacity(showRecentDockApp: Boolean, maxSlots: Int = 4): Int {
        val slotCap = maxSlots.coerceIn(2, 5)
        return if (showRecentDockApp) (slotCap - 1).coerceAtLeast(1) else slotCap
    }

    fun visiblePinnedItems(
        dockItems: List<WorkspaceItem>,
        showRecentDockApp: Boolean,
        maxSlots: Int = 4
    ): List<WorkspaceItem> = dockItems.take(visiblePinnedCapacity(showRecentDockApp, maxSlots))

    fun resolve(
        dockItems: List<WorkspaceItem>,
        catalogApps: List<AppEntry>,
        recentLaunches: List<String>,
        launchCounts: Map<String, Int>,
        hiddenApps: Set<String>,
        showRecentDockApp: Boolean,
        maxSlots: Int = 4,
        bluetoothAudioConnected: Boolean = false,
        activeMediaPackage: String? = null,
        audioAppPackages: Set<String> = emptySet(),
        routineStats: Map<String, AppRoutineHistogram> = emptyMap(),
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<ResolvedDockSlot> {
        val slotCap = maxSlots.coerceIn(2, 5)
        if (!showRecentDockApp) {
            return dockItems.take(slotCap).map { ResolvedDockSlot.Pinned(it) }
        }

        val pinned = dockItems.take(slotCap - 1)
        val pinnedKeys = pinned
            .filterIsInstance<WorkspaceItem.App>()
            .mapTo(HashSet()) { it.key.storageKey }
        val eligibleByKey = catalogApps
            .asSequence()
            .filter { it.key.storageKey !in hiddenApps && it.key.storageKey !in pinnedKeys }
            .associateBy { it.key.storageKey }

        if (bluetoothAudioConnected) {
            val activePkg = activeMediaPackage?.takeIf { it.isNotBlank() }
            val activeAudioEntry = if (activePkg != null) {
                eligibleByKey.values.firstOrNull { it.key.packageName == activePkg }
            } else {
                null
            }
            val audioEligible = eligibleByKey.values.filter { entry ->
                entry.isAudioApp ||
                    entry.key.packageName in audioAppPackages ||
                    (routineStats[entry.key.storageKey]?.audio ?: 0) > 0
            }
            val predictedAudioEntry = if (activeAudioEntry == null && audioEligible.isNotEmpty() && routineStats.isNotEmpty()) {
                val ctx = SmartAppPredictor.resolveContext(nowMs = nowMs, audioConnected = true, timeZone = timeZone)
                SmartAppPredictor.predict(
                    candidates = audioEligible,
                    launchCounts = launchCounts,
                    recentLaunches = recentLaunches,
                    routineStats = routineStats,
                    context = ctx,
                    limit = 1,
                    audioAppPackages = audioAppPackages
                ).apps.firstOrNull()
            } else {
                null
            }
            val recentAudioEntry = activeAudioEntry
                ?: predictedAudioEntry
                ?: recentLaunches.firstNotNullOfOrNull { key ->
                    val candidate = eligibleByKey[key]
                    if (candidate != null && (candidate.isAudioApp || candidate.key.packageName in audioAppPackages)) {
                        candidate
                    } else {
                        null
                    }
                }
                ?: eligibleByKey.values.firstOrNull {
                    it.isAudioApp || it.key.packageName in audioAppPackages
                }
            if (recentAudioEntry != null) {
                return pinned.map { ResolvedDockSlot.Pinned(it) } +
                    ResolvedDockSlot.RecentSuggestion(recentAudioEntry, isAudioContext = true)
            }
        }

        val recentEntry = recentLaunches.firstNotNullOfOrNull { eligibleByKey[it] }
            ?: if (routineStats.isNotEmpty()) {
                val ctx = SmartAppPredictor.resolveContext(
                    nowMs = nowMs,
                    audioConnected = bluetoothAudioConnected,
                    timeZone = timeZone
                )
                SmartAppPredictor.predict(
                    candidates = eligibleByKey.values.toList(),
                    launchCounts = launchCounts,
                    recentLaunches = recentLaunches,
                    routineStats = routineStats,
                    context = ctx,
                    limit = 1,
                    audioAppPackages = audioAppPackages
                ).apps.firstOrNull()
            } else {
                null
            }
            ?: eligibleByKey.values
                .asSequence()
                .filter { (launchCounts[it.key.storageKey] ?: 0) > 0 }
                .sortedWith(
                    compareByDescending<AppEntry> { launchCounts[it.key.storageKey] ?: 0 }
                        .thenBy { it.normalizedLabel }
                )
                .firstOrNull()

        val tail = when {
            recentEntry != null -> listOf(ResolvedDockSlot.RecentSuggestion(recentEntry, isAudioContext = false))
            dockItems.size >= slotCap -> listOf(ResolvedDockSlot.Pinned(dockItems[slotCap - 1]))
            else -> emptyList()
        }
        return pinned.map { ResolvedDockSlot.Pinned(it) } + tail
    }
}

/**
 * Pure JVM-testable merger that combines launcher-recorded recent launches with optional
 * Usage Access foreground timestamps so neither stale UsageStats nor missed non-launcher
 * app switches can override the true most recently used app.
 */
object RecentLaunchMerger {
    fun merge(
        launcherRecents: List<String>,
        routineStats: Map<String, AppRoutineHistogram>,
        usageEntries: List<Pair<String, Long>>,
        limit: Int = 20
    ): List<String> {
        if (usageEntries.isEmpty()) return launcherRecents.take(limit)
        if (launcherRecents.isEmpty()) return usageEntries.map { it.first }.distinct().take(limit)

        data class RankedRecent(
            val key: String,
            val timestampMs: Long,
            val launcherRank: Int,
            val usageRank: Int
        )

        val merged = LinkedHashMap<String, RankedRecent>(launcherRecents.size + usageEntries.size)
        launcherRecents.forEachIndexed { idx, key ->
            val ts = routineStats[key]?.lastLaunchMs ?: 0L
            merged.putIfAbsent(key, RankedRecent(key, ts, launcherRank = idx, usageRank = Int.MAX_VALUE))
        }
        usageEntries.forEachIndexed { idx, (key, usageTs) ->
            val existing = merged[key]
            if (existing == null) {
                merged[key] = RankedRecent(key, usageTs, launcherRank = Int.MAX_VALUE, usageRank = idx)
            } else {
                merged[key] = existing.copy(
                    timestampMs = maxOf(existing.timestampMs, usageTs),
                    usageRank = minOf(existing.usageRank, idx)
                )
            }
        }
        return merged.values
            .sortedWith(
                compareByDescending<RankedRecent> { it.timestampMs }
                    .thenBy { it.launcherRank }
                    .thenBy { it.usageRank }
            )
            .map { it.key }
            .take(limit)
    }

    /**
     * Maps device [RecentForegroundPackage] entries to catalog storage keys while preserving
     * Gemini vs Google Search separation when Gemini is hosted inside Google App.
     */
    fun mapForegroundEntriesToStorageKeys(
        entries: List<com.orbit.launcher.core.RecentForegroundPackage>,
        catalogApps: List<AppEntry>,
        launcherRecentsOrder: List<String>
    ): List<Pair<String, Long>> {
        if (entries.isEmpty() || catalogApps.isEmpty()) return emptyList()
        val launchRank = HashMap<String, Int>(launcherRecentsOrder.size)
        launcherRecentsOrder.forEachIndexed { idx, key -> launchRank.putIfAbsent(key, idx) }

        fun preferCandidate(existing: AppEntry?, candidate: AppEntry): Boolean {
            if (existing == null) return true
            val newRank = launchRank[candidate.key.storageKey] ?: Int.MAX_VALUE
            val oldRank = launchRank[existing.key.storageKey] ?: Int.MAX_VALUE
            return when {
                newRank != oldRank -> newRank < oldRank
                else -> candidate.profile == com.orbit.launcher.apps.ProfileKind.PERSONAL &&
                    existing.profile != com.orbit.launcher.apps.ProfileKind.PERSONAL
            }
        }

        val byPkg = HashMap<String, AppEntry>(catalogApps.size)
        var googleDefaultEntry: AppEntry? = null
        var googleHostedGeminiEntry: AppEntry? = null

        for (app in catalogApps) {
            val pkg = app.key.packageName
            if (preferCandidate(byPkg[pkg], app)) {
                byPkg[pkg] = app
            }
            if (pkg == com.orbit.launcher.core.UsageAccessSource.GOOGLE_APP_PACKAGE) {
                val isGemini = com.orbit.launcher.search.GoogleSearchHelper.isGeminiCandidate(
                    app.key.className,
                    app.label,
                    app.key.className
                )
                if (isGemini) {
                    if (preferCandidate(googleHostedGeminiEntry, app)) {
                        googleHostedGeminiEntry = app
                    }
                } else {
                    if (preferCandidate(googleDefaultEntry, app)) {
                        googleDefaultEntry = app
                    }
                }
            }
        }

        val bestByStorageKey = LinkedHashMap<String, Long>(entries.size)
        for (item in entries) {
            val resolvedEntry = when (item.packageName) {
                com.orbit.launcher.core.UsageAccessSource.GEMINI_APP_PACKAGE ->
                    byPkg[com.orbit.launcher.core.UsageAccessSource.GEMINI_APP_PACKAGE]
                        ?: googleHostedGeminiEntry
                com.orbit.launcher.core.UsageAccessSource.GOOGLE_APP_PACKAGE ->
                    if (com.orbit.launcher.core.UsageAccessSource.isHostedGeminiActivity(item.lastClassName)) {
                        byPkg[com.orbit.launcher.core.UsageAccessSource.GEMINI_APP_PACKAGE]
                            ?: googleHostedGeminiEntry
                            ?: googleDefaultEntry
                    } else {
                        googleDefaultEntry ?: byPkg[com.orbit.launcher.core.UsageAccessSource.GOOGLE_APP_PACKAGE]
                    }
                else -> byPkg[item.packageName]
            } ?: continue

            val key = resolvedEntry.key.storageKey
            val prev = bestByStorageKey[key]
            if (prev == null || item.lastForegroundMs > prev) {
                bestByStorageKey[key] = item.lastForegroundMs
            }
        }

        return bestByStorageKey.entries
            .sortedByDescending { it.value }
            .map { it.key to it.value }
    }
}

/**
 * Floating Monet-tinted Pixel Dock + bottom Orbit Command Pill.
 */
class DockView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private val dockRow = LinearLayout(context)
    private val searchPill = LinearLayout(context)
    private val googleBtn = ImageView(context)
    private val searchText = TextView(context)
    private val micBtn = ImageView(context)
    private val quickActionBtn = ImageView(context)
    private val geminiBtn = ImageView(context)

    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var activeSearchAction: DockSearchAction = DockSearchAction.LENS
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val winLoc = IntArray(2)
    private val dockTiles = ArrayList<IconTileView>(5)
    private val dockTileItems = ArrayList<WorkspaceItem?>(5)
    private val dockTilePool = HashMap<String, IconTileView>(6)
    private var lastDockSignature: String? = null
    private var lastResolvedSlots: List<ResolvedDockSlot> = emptyList()
    private var armedDockIdx = -1
    private var armedDownX = 0f
    private var armedDownY = 0f
    private var dropHighlighted = false
    private var hiddenDockItemId: String? = null

    var onAppClick: ((AppEntry, View) -> Unit)? = null
    var onAppLongPress: ((AppEntry, WorkspaceItem, View) -> Unit)? = null
    var onAppSwipeUp: ((AppEntry, View) -> Unit)? = null
    var onFolderClick: ((WorkspaceItem.Folder, View) -> Unit)? = null
    var onFolderLongPress: ((WorkspaceItem.Folder, View) -> Unit)? = null
    var onShortcutClick: ((WorkspaceItem.Shortcut, View) -> Unit)? = null
    var onShortcutLongPress: ((WorkspaceItem.Shortcut, View) -> Unit)? = null
    var onItemLongPressArmed: ((WorkspaceItem, AppEntry?, View) -> Unit)? = null
    var onItemLongPressRelease: (() -> Unit)? = null
    var onBeginDockDrag: ((WorkspaceItem, IconTileView, Float, Float, Float, Float) -> Boolean)? = null
    var isExternalDragActive: (() -> Boolean)? = null
    var onOpenPalette: ((String) -> Unit)? = null
    var onSearchBarTap: ((com.orbit.launcher.core.DockSearchProvider) -> Unit)? = null
    var onOpenGoogleSearch: (() -> Unit)? = null
    var onOpenVoiceSearch: (() -> Unit)? = null
    var onOpenGoogleLens: (() -> Unit)? = null
    var onQuickActionClick: ((DockSearchAction) -> Unit)? = null
    var onOpenGemini: (() -> Unit)? = null
    var onOpenGeminiLongPress: (() -> Unit)? = null
    var smartFolderResolver: ((SmartFolderMode) -> SmartFolderResolution)? = null
    private var activeSearchProvider: com.orbit.launcher.core.DockSearchProvider =
        com.orbit.launcher.core.DockSearchProvider.ORBIT_PALETTE

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        setPadding(dp(4), dp(6), dp(4), dp(4))

        dockRow.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(10), dp(8))
            clipChildren = false
            clipToPadding = false
        }
        addView(dockRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // Slimmer frosted search capsule with 48dp thumb-friendly icon targets
        searchPill.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), 0)
            minimumHeight = dp(48)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TAP)
                val customSearch = onSearchBarTap
                if (customSearch != null) {
                    customSearch.invoke(activeSearchProvider)
                } else {
                    onOpenPalette?.invoke("")
                }
            }
        }
        googleBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_google_g))
            contentDescription = context.getString(R.string.cd_search_google)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            isClickable = true
            isFocusable = true
            setPadding(dp(13), dp(12), dp(13), dp(12))
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TAP)
                onOpenGoogleSearch?.invoke()
            }
        }
        searchText.apply {
            text = context.getString(R.string.dock_search_hint)
            textSize = 14f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(2), 0, dp(4), 0)
        }
        micBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_mic))
            contentDescription = context.getString(R.string.cd_voice_search)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            isClickable = true
            isFocusable = true
            setPadding(dp(13), dp(12), dp(13), dp(12))
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TAP)
                onOpenVoiceSearch?.invoke()
            }
        }
        quickActionBtn.apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            isClickable = true
            isFocusable = true
            setPadding(dp(13), dp(12), dp(13), dp(12))
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TAP)
                val custom = onQuickActionClick
                if (custom != null) {
                    custom.invoke(activeSearchAction)
                } else {
                    onOpenGoogleLens?.invoke()
                }
            }
        }
        geminiBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_gemini))
            contentDescription = context.getString(R.string.ws_assistant)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            isClickable = true
            isFocusable = true
            setPadding(dp(13), dp(12), dp(13), dp(12))
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TAP)
                onOpenGemini?.invoke()
            }
            setOnLongClickListener {
                val lp = onOpenGeminiLongPress ?: return@setOnLongClickListener false
                OrbitUi.haptic(this, HapticPreset.LONG_PRESS)
                lp.invoke()
                true
            }
        }

        searchPill.addView(googleBtn, LayoutParams(dp(48), dp(48)))
        searchPill.addView(searchText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        searchPill.addView(micBtn, LayoutParams(dp(48), dp(48)))
        searchPill.addView(quickActionBtn, LayoutParams(dp(48), dp(48)))
        searchPill.addView(geminiBtn, LayoutParams(dp(48), dp(48)))

        addView(searchPill, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })

        applyQuickActionChip(activeSearchAction)
        applyPalette(palette)
    }

    private fun applyQuickActionChip(action: DockSearchAction) {
        activeSearchAction = action
        val iconRes = when (action) {
            DockSearchAction.LENS -> R.drawable.ic_lens
            DockSearchAction.ASSISTANT -> R.drawable.ic_gemini
            DockSearchAction.VOICE -> R.drawable.ic_mic
            DockSearchAction.SONG_SEARCH -> R.drawable.ic_music_note
            DockSearchAction.TRANSLATE -> R.drawable.ic_translate
            DockSearchAction.FLASHLIGHT -> R.drawable.ic_flashlight
            DockSearchAction.QUICK_NOTE -> R.drawable.ic_note
        }
        quickActionBtn.setImageDrawable(ContextCompat.getDrawable(context, iconRes))
        quickActionBtn.contentDescription = action.displayName
        // Avoid duplicating trailing mic or assistant buttons when already assigned as quick action
        micBtn.visibility = if (action == DockSearchAction.VOICE) GONE else VISIBLE
        geminiBtn.visibility = if (action == DockSearchAction.ASSISTANT) GONE else VISIBLE
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        applyDockRowBackground()

        searchPill.background = OrbitUi.frostedCard(
            palette = palette,
            radiusPx = dp(24).toFloat(),
            strokePx = dp(1),
            elevated = true
        )
        searchText.setTextColor(palette.onSurfaceVariant)
        googleBtn.background = OrbitUi.rippleCard(0x00000000, dp(15).toFloat(), palette)
        micBtn.setColorFilter(palette.onSurfaceVariant)
        micBtn.background = OrbitUi.rippleCard(0x00000000, dp(15).toFloat(), palette)
        quickActionBtn.setColorFilter(palette.onSurfaceVariant)
        quickActionBtn.background = OrbitUi.rippleCard(0x00000000, dp(15).toFloat(), palette)
        geminiBtn.setColorFilter(palette.onSurfaceVariant)
        geminiBtn.background = OrbitUi.rippleCard(0x00000000, dp(15).toFloat(), palette)
    }

    private fun applyDockRowBackground() {
        dockRow.background = GradientDrawable().apply {
            cornerRadius = dp(28).toFloat()
            setColor(OrbitUi.frostedSurfaceFill(palette, elevated = false))
            if (dropHighlighted) {
                setStroke(dp(2), (0xCC shl 24) or (palette.primary and 0x00FFFFFF))
            } else {
                setStroke(dp(1), OrbitUi.frostedStrokeColor(palette))
            }
        }
    }

    fun setDropHighlight(active: Boolean) {
        if (dropHighlighted == active) return
        dropHighlighted = active
        applyDockRowBackground()
    }

    fun setDragSourceHidden(itemId: String, hidden: Boolean) {
        hiddenDockItemId = if (hidden) itemId else null
        for (i in dockTileItems.indices) {
            if (dockTileItems[i]?.id == itemId) {
                dockTiles.getOrNull(i)?.alpha = if (hidden) 0f else 1f
            }
        }
    }

    fun isWindowPointInDock(windowX: Float, windowY: Float): Boolean {
        if (visibility != VISIBLE || !isShown) return false
        if (dockRow.visibility != VISIBLE || dockRow.width <= 0 || dockRow.height <= 0) return false
        dockRow.getLocationInWindow(winLoc)
        val pad = dp(18).toFloat()
        return windowX in (winLoc[0] - pad)..(winLoc[0] + dockRow.width + pad) &&
            windowY in (winLoc[1] - pad)..(winLoc[1] + dockRow.height + pad)
    }

    fun findDropInsertIndex(windowX: Float): Int {
        if (dockTiles.isEmpty()) return 0
        var insert = 0
        for (i in dockTiles.indices) {
            if (dockTileItems.getOrNull(i) == null) continue // Ignore tail MRU slot
            val t = dockTiles[i]
            t.getLocationInWindow(winLoc)
            val cx = winLoc[0] + t.width * 0.5f
            if (windowX > cx) insert = i + 1
        }
        return insert
    }

    fun getDockDropSlotWindowTopLeft(insertIndex: Int): Pair<Float, Float>? {
        if (dockRow.visibility != VISIBLE || dockRow.width <= 0) return null
        val sample = dockTiles.getOrNull(insertIndex.coerceIn(0, (dockTiles.size - 1).coerceAtLeast(0)))
        if (sample != null) {
            sample.getLocationInWindow(winLoc)
            return winLoc[0].toFloat() to winLoc[1].toFloat()
        }
        dockRow.getLocationInWindow(winLoc)
        return (winLoc[0] + dockRow.width * 0.5f - dp(32)) to (winLoc[1] + dp(8).toFloat())
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (isExternalDragActive?.invoke() == true) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                armedDockIdx = -1
                armedDownX = ev.x
                armedDownY = ev.y
            }
            MotionEvent.ACTION_MOVE -> {
                if (armedDockIdx >= 0) {
                    val dx = ev.x - armedDownX
                    val dy = ev.y - armedDownY
                    if (abs(dx) > touchSlop * 0.45f || abs(dy) > touchSlop * 0.45f) {
                        val src = armedDockIdx
                        armedDockIdx = -1
                        val tile = dockTiles.getOrNull(src)
                        val item = dockTileItems.getOrNull(src)
                        if (tile != null && item != null) {
                            tile.cancelPendingLongPress()
                            dockRow.getLocationInWindow(winLoc)
                            val selfWin = IntArray(2)
                            getLocationInWindow(selfWin)
                            val tileWin = IntArray(2)
                            tile.getLocationInWindow(tileWin)
                            val downWinX = selfWin[0] + armedDownX
                            val downWinY = selfWin[1] + armedDownY
                            val offsetX = (downWinX - tileWin[0]).coerceIn(0f, tile.width.toFloat())
                            val offsetY = (downWinY - tileWin[1]).coerceIn(0f, tile.height.toFloat())
                            if (onBeginDockDrag?.invoke(item, tile, ev.rawX, ev.rawY, offsetX, offsetY) == true) {
                                return true
                            }
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                armedDockIdx = -1
            }
        }
        return false
    }

    fun render(
        layout: OrbitLayout,
        catalog: AppCatalog,
        iconPipeline: IconPipeline,
        prefs: OrbitPrefs,
        badges: Map<String, Int>,
        recentLaunches: List<String> = emptyList(),
        launchCounts: Map<String, Int> = emptyMap(),
        routineStats: Map<String, com.orbit.launcher.core.AppRoutineHistogram> = emptyMap(),
        bluetoothAudioConnected: Boolean = false,
        activeMediaPackage: String? = null,
        audioAppPackages: Set<String> = emptySet()
    ) {
        searchPill.visibility = if (prefs.showDockSearchPill) VISIBLE else GONE
        if (activeSearchAction != prefs.dockSearchAction) {
            applyQuickActionChip(prefs.dockSearchAction)
        }
        if (activeSearchProvider != prefs.dockSearchProvider) {
            activeSearchProvider = prefs.dockSearchProvider
            searchText.text = when (prefs.dockSearchProvider) {
                com.orbit.launcher.core.DockSearchProvider.ORBIT_PALETTE ->
                    context.getString(R.string.dock_search_hint)
                else -> "Search with ${prefs.dockSearchProvider.displayName}"
            }
        }
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val viewWidthDp = (width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) / density
        val viewHeightDp = resources.displayMetrics.heightPixels / density
        val dockIconSizeDp = com.orbit.launcher.core.PhoneMetricsEngine.compute(
            widthDp = viewWidthDp,
            heightDp = viewHeightDp,
            gridColumns = prefs.gridColumns.coerceIn(4, 5),
            gridRows = prefs.gridRows.coerceIn(4, 6),
            showDockSearchPill = prefs.showDockSearchPill
        ).dockIconSizeDp.roundToInt()

        val slots = DockResolver.resolve(
            dockItems = layout.dock,
            catalogApps = catalog.snapshot.value.apps,
            recentLaunches = recentLaunches,
            launchCounts = launchCounts,
            routineStats = routineStats,
            hiddenApps = prefs.hiddenApps,
            showRecentDockApp = prefs.showRecentDockApp,
            maxSlots = prefs.gridColumns.coerceIn(4, 5),
            bluetoothAudioConnected = prefs.smartAudioDockEnabled && bluetoothAudioConnected,
            activeMediaPackage = activeMediaPackage,
            audioAppPackages = audioAppPackages
        )

        val resolvedPairs = ArrayList<Pair<ResolvedDockSlot, AppEntry?>>(slots.size)
        for (slot in slots) {
            when (slot) {
                is ResolvedDockSlot.Pinned -> when (val item = slot.item) {
                    is WorkspaceItem.App -> {
                        val entry = catalog.find(item.key) ?: continue
                        resolvedPairs += slot to entry
                    }
                    is WorkspaceItem.Folder -> resolvedPairs += slot to null
                    is WorkspaceItem.Shortcut -> {
                        val parent = catalog.snapshot.value.apps.firstOrNull {
                            it.key.packageName == item.packageName && it.key.userSerial == item.userSerial
                        } ?: catalog.snapshot.value.apps.firstOrNull { it.key.packageName == item.packageName }
                        resolvedPairs += slot to parent
                    }
                }
                is ResolvedDockSlot.RecentSuggestion -> resolvedPairs += slot to slot.entry
            }
        }

        if (resolvedPairs.isEmpty()) {
            dockRow.visibility = GONE
            if (dockTiles.isNotEmpty()) {
                dockRow.removeAllViews()
                dockTiles.clear()
                dockTileItems.clear()
            }
            lastDockSignature = ""
            lastResolvedSlots = emptyList()
            return
        }
        dockRow.visibility = VISIBLE

        val smartResByFolderId = HashMap<String, SmartFolderResolution>()
        for ((slot, _) in resolvedPairs) {
            val item = (slot as? ResolvedDockSlot.Pinned)?.item
            if (item is WorkspaceItem.Folder && item.smartMode != null) {
                smartFolderResolver?.invoke(item.smartMode)?.let { res ->
                    smartResByFolderId[item.id] = res
                }
            }
        }

        val sig = buildString {
            append(palette.paletteHash).append('|').append(prefs.showDockSearchPill).append('|')
            append(prefs.iconShape.name).append('|').append(prefs.themedIcons).append('|')
            append(prefs.autoMonochrome).append('|').append(prefs.dockSearchAction.name).append('|')
            append(prefs.dockSearchProvider.name).append('|').append(dockIconSizeDp).append('|')
            append(prefs.blurEnabled).append('|').append(prefs.blurStyle.name).append('|')
            for ((slot, entry) in resolvedPairs) {
                when (slot) {
                    is ResolvedDockSlot.Pinned -> when (val item = slot.item) {
                        is WorkspaceItem.App -> {
                            val key = entry!!.key.storageKey
                            append("P:").append(item.id).append(':').append(key)
                                .append(':').append(entry.isPaused)
                                .append(':').append(layout.hasPopupWidgetOrPending(key)).append(';')
                        }
                        is WorkspaceItem.Folder -> {
                            append("F:").append(item.id).append(':').append(item.title)
                                .append(':').append(item.isCoverFolder).append(':')
                                .append(item.smartMode?.name.orEmpty()).append(':')
                            val smartRes = smartResByFolderId[item.id]
                            if (smartRes != null) {
                                smartRes.apps.forEach { append(it.key.storageKey).append(',') }
                                append('|').append(smartRes.emptyLabel)
                            } else {
                                item.apps.forEach { append(it.storageKey).append(',') }
                            }
                            append(';')
                        }
                        is WorkspaceItem.Shortcut -> {
                            append("S:").append(item.id).append(':').append(item.packageName)
                                .append('/').append(item.shortcutId).append('@').append(item.userSerial)
                                .append(':').append(item.label).append(';')
                        }
                    }
                    is ResolvedDockSlot.RecentSuggestion -> {
                        val key = slot.entry.key.storageKey
                        append("R:").append(key).append(':').append(slot.isAudioContext)
                            .append(':').append(slot.entry.isPaused)
                            .append(':').append(layout.hasPopupWidgetOrPending(key)).append(';')
                    }
                }
            }
        }

        // Fast path: when dock structure and style haven't changed (e.g. badge, media tick, or audio status update),
        // update badges and hidden drag alpha in place without tearing down dock tiles.
        if (sig == lastDockSignature && dockTiles.size == resolvedPairs.size) {
            for (i in resolvedPairs.indices) {
                val (slot, entry) = resolvedPairs[i]
                val tile = dockTiles[i]
                val count = when (slot) {
                    is ResolvedDockSlot.Pinned -> when (val item = slot.item) {
                        is WorkspaceItem.App -> badges[entry!!.key.packageName] ?: 0
                        is WorkspaceItem.Folder -> smartResByFolderId[item.id]?.badgeCount
                            ?: item.apps.sumOf { badges[it.packageName] ?: 0 }
                        is WorkspaceItem.Shortcut -> badges[item.packageName] ?: 0
                    }
                    is ResolvedDockSlot.RecentSuggestion -> badges[slot.entry.key.packageName] ?: 0
                }
                tile.updateBadgeCount(count, palette)
                val itemId = dockTileItems.getOrNull(i)?.id
                tile.alpha = if (hiddenDockItemId != null && itemId == hiddenDockItemId) 0f else 1f
            }
            return
        }

        lastDockSignature = sig
        lastResolvedSlots = slots
        val previousTiles = ArrayList<IconTileView>(dockRow.childCount)
        for (i in 0 until dockRow.childCount) {
            (dockRow.getChildAt(i) as? IconTileView)?.let { previousTiles += it }
        }
        dockTiles.clear()
        dockTileItems.clear()
        armedDockIdx = -1

        val activePoolKeys = HashSet<String>(resolvedPairs.size * 2)
        for ((slot, resolvedApp) in resolvedPairs) {
            val idx = dockTiles.size
            val poolKey = when (slot) {
                is ResolvedDockSlot.Pinned -> "p_${slot.item.id}"
                is ResolvedDockSlot.RecentSuggestion -> "r_tail"
            }
            activePoolKeys += poolKey
            val tile = dockTilePool.getOrPut(poolKey) { IconTileView(context) }
            tile.cancelPendingLongPress()
            SpringPhysics.resetTransforms(tile)
            tile.alpha = 1f

            when (slot) {
                is ResolvedDockSlot.Pinned -> when (val item = slot.item) {
                    is WorkspaceItem.App -> {
                        val entry = resolvedApp ?: continue
                        val count = badges[entry.key.packageName] ?: 0
                        val hasPopup = layout.hasPopupWidgetOrPending(entry.key.storageKey)
                        tile.enableLongPressDrag = true
                        tile.useAnchoredPopupOnArm = (onItemLongPressArmed != null)
                        tile.onLongPressArmed = {
                            if (idx in dockTiles.indices) {
                                armedDockIdx = idx
                                parent?.requestDisallowInterceptTouchEvent(true)
                                onItemLongPressArmed?.invoke(item, entry, tile)
                            }
                        }
                        tile.onLongPressRelease = { onItemLongPressRelease?.invoke() }
                        tile.bindApp(
                            entry = entry,
                            iconPipeline = iconPipeline,
                            palette = palette,
                            prefs = prefs,
                            badgeCount = count,
                            hasPopupWidget = hasPopup,
                            showLabel = false,
                            iconSizeDp = dockIconSizeDp,
                            isSuggestedRecent = false
                        )
                        tile.onClick = { onAppClick?.invoke(entry, tile) }
                        tile.onLongPress = { onAppLongPress?.invoke(entry, item, tile) }
                        tile.onSwipeUp = { onAppSwipeUp?.invoke(entry, tile) }
                        dockTileItems += item
                    }

                    is WorkspaceItem.Folder -> {
                        val smartRes = smartResByFolderId[item.id]
                        val folderBadges = smartRes?.badgeCount
                            ?: item.apps.sumOf { badges[it.packageName] ?: 0 }
                        tile.enableLongPressDrag = true
                        tile.useAnchoredPopupOnArm = (onItemLongPressArmed != null)
                        tile.onLongPressArmed = {
                            if (idx in dockTiles.indices) {
                                armedDockIdx = idx
                                parent?.requestDisallowInterceptTouchEvent(true)
                                onItemLongPressArmed?.invoke(item, null, tile)
                            }
                        }
                        tile.onLongPressRelease = { onItemLongPressRelease?.invoke() }
                        tile.bindFolder(
                            folder = item,
                            catalog = catalog,
                            iconPipeline = iconPipeline,
                            palette = palette,
                            prefs = prefs,
                            badgeCount = folderBadges,
                            showLabel = false,
                            iconSizeDp = dockIconSizeDp,
                            overrideEntries = smartRes?.apps,
                            smartEmptyLabel = smartRes?.emptyLabel
                        )
                        if (item.isCoverFolder) {
                            tile.onClick = {
                                val first = smartRes?.apps?.firstOrNull()
                                    ?: item.apps.firstOrNull()?.let { catalog.find(it) }
                                if (first != null) onAppClick?.invoke(first, tile) else onFolderClick?.invoke(item, tile)
                            }
                            tile.onSwipeUp = { onFolderClick?.invoke(item, tile) }
                        } else {
                            tile.onClick = { onFolderClick?.invoke(item, tile) }
                            tile.onSwipeUp = null
                        }
                        tile.onLongPress = { onFolderLongPress?.invoke(item, tile) }
                        dockTileItems += item
                    }

                    is WorkspaceItem.Shortcut -> {
                        val count = badges[item.packageName] ?: 0
                        tile.enableLongPressDrag = true
                        tile.useAnchoredPopupOnArm = (onItemLongPressArmed != null)
                        tile.onLongPressArmed = {
                            if (idx in dockTiles.indices) {
                                armedDockIdx = idx
                                parent?.requestDisallowInterceptTouchEvent(true)
                                onItemLongPressArmed?.invoke(item, resolvedApp, tile)
                            }
                        }
                        tile.onLongPressRelease = { onItemLongPressRelease?.invoke() }
                        tile.bindShortcut(
                            shortcut = item,
                            parentEntry = resolvedApp,
                            iconPipeline = iconPipeline,
                            palette = palette,
                            prefs = prefs,
                            badgeCount = count,
                            showLabel = false,
                            iconSizeDp = dockIconSizeDp
                        )
                        tile.onClick = { onShortcutClick?.invoke(item, tile) }
                        tile.onLongPress = { onShortcutLongPress?.invoke(item, tile) }
                        tile.onSwipeUp = null
                        dockTileItems += item
                    }
                }

                is ResolvedDockSlot.RecentSuggestion -> {
                    val entry = slot.entry
                    val count = badges[entry.key.packageName] ?: 0
                    val hasPopup = layout.hasPopupWidgetOrPending(entry.key.storageKey)
                    tile.enableLongPressDrag = false
                    tile.onLongPressArmed = null
                    tile.bindApp(
                        entry = entry,
                        iconPipeline = iconPipeline,
                        palette = palette,
                        prefs = prefs,
                        badgeCount = count,
                        hasPopupWidget = hasPopup,
                        showLabel = false,
                        iconSizeDp = dockIconSizeDp,
                        isSuggestedRecent = true
                    )
                    if (slot.isAudioContext) {
                        tile.contentDescription = "${entry.label} (Audio connected)"
                    }
                    val syntheticItem = WorkspaceItem.App("recent_dock", entry.key)
                    tile.onClick = { onAppClick?.invoke(entry, tile) }
                    tile.onLongPress = { onAppLongPress?.invoke(entry, syntheticItem, tile) }
                    tile.onSwipeUp = { onAppSwipeUp?.invoke(entry, tile) }
                    dockTileItems += null
                }
            }
            if (hiddenDockItemId != null && dockTileItems.lastOrNull()?.id == hiddenDockItemId) {
                tile.alpha = 0f
            }
            dockTiles += tile
        }
        val orderUnchanged = previousTiles.size == dockTiles.size &&
            dockTiles.indices.all { i -> previousTiles[i] === dockTiles[i] }
        if (!orderUnchanged) {
            dockRow.removeAllViews()
            for (tile in dockTiles) {
                (tile.parent as? android.view.ViewGroup)?.removeView(tile)
                dockRow.addView(tile, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            }
        }
        dockTilePool.keys.retainAll(activePoolKeys)
    }

}
