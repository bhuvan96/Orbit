package com.orbit.launcher.workspace

import android.content.Context
import android.content.pm.ShortcutInfo
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.AttributeSet
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.AppLauncher
import com.orbit.launcher.apps.CatalogSnapshot
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppRoutineHistogram
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.core.SmartAppPredictor
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.search.CommandPaletteAdapter
import com.orbit.launcher.search.CommandPaletteEngine
import com.orbit.launcher.search.CommandPaletteExecutor
import com.orbit.launcher.search.InlineCompletionResolver
import com.orbit.launcher.search.InlineGhostEditText
import com.orbit.launcher.search.QuickCaptureStore
import com.orbit.launcher.search.SearchResult
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Thumb-first App Drawer overlay:
 * - Clean A–Z grid + right-edge alphabet scrubber in the main viewport
 * - Pinned compact Smart/Frequent app strip directly above profile tabs
 * - Personal / Work / Private Space profile chips
 * - Bottom inline interactive search bar ("Search apps, math, commands…") powered by
 *   CommandPaletteEngine with bottom-stacked instant results and smooth IME lifting.
 */
class AppDrawerSheet @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val bgView = View(context)
    private val dragHandle = View(context)
    private val contentCol = LinearLayout(context)

    // Upper viewport: A-Z browse grid + scrubber OR inline instant search results
    private val privateLockCard = LinearLayout(context)
    private val privateLockTitle = TextView(context)
    private val privateLockBtn = TextView(context)
    private val bodyFrame = FrameLayout(context)
    private val recycler = RecyclerView(context)
    private val scrubber = EdgeAlphabetScrubber(context)
    private val letterBubble = TextView(context)

    // Inline search layer inside bodyFrame
    private val searchResultsContainer = LinearLayout(context)
    private val searchResultsRecycler = RecyclerView(context)
    private val searchAppsCard = LinearLayout(context)
    private val searchAppsHeader = TextView(context)
    private val searchAppsRow = LinearLayout(context)

    // Bottom thumb-zone chrome: Frequent/Smart -> Personal/Work/Private -> Inline Search Bar
    private val bottomThumbChrome = LinearLayout(context)
    private val frequentCard = LinearLayout(context)
    private val frequentHeader = TextView(context)
    private val frequentRow = LinearLayout(context)
    private val profileRow = LinearLayout(context)
    private val searchRow = LinearLayout(context)
    private val searchIcon = ImageView(context)
    private val searchInput = InlineGhostEditText(context)
    private val slashBtn = TextView(context)
    private val clearSearchBtn = ImageView(context)
    private val settingsBtn = ImageView(context)

    private val adapter = DrawerAdapter()
    private val frequentTilePool = ArrayList<IconTileView>(5)
    private val searchAppTilePool = ArrayList<IconTileView>(4)
    private val expandedNotifGroups = HashSet<String>()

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
    private var commandEngine: CommandPaletteEngine? = null
    private var appLauncher: AppLauncher? = null
    private var quickCaptureStore: QuickCaptureStore? = null
    private var appCatalog: AppCatalog? = null

    private var visibleEntries: List<AppEntry> = emptyList()
    private var frequentEntries: List<AppEntry> = emptyList()
    private var currentSearchResults: List<SearchResult> = emptyList()
    private var lastSearchQuery: String = ""
    private var lastInlineCompletion: String? = null
    private var lastAppliedThemeKey: Int = 0
    private var lastProfileChipKey: Int = 0

    private var systemTopInset: Int = 0
    private var systemBottomInset: Int = 0
    private var imeBottomInset: Int = 0

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var dragDownX = 0f
    private var dragDownY = 0f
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
    var onOpenAudioOutput: (() -> Unit)? = null
    var onSelectFocusMode: ((FocusMode) -> Unit)? = null
    var onCycleFocusMode: (() -> Unit)? = null
    var onToggleEditMode: (() -> Unit)? = null
    var onJumpToPage: ((Int) -> Unit)? = null
    var onOpenFeed: (() -> Unit)? = null
    var onPinShortcut: ((ShortcutInfo) -> Unit)? = null

    private var closing = false
    val isOpen: Boolean get() = visibility == VISIBLE && !closing

    private val searchExecutor = CommandPaletteExecutor(
        context = context,
        appLauncherProvider = { appLauncher },
        quickCaptureStoreProvider = { quickCaptureStore },
        appCatalogProvider = { appCatalog },
        onClose = { close() },
        onToggleNotificationGroup = { groupId ->
            toggleNotificationGroup(groupId, searchAdapter.indexOf(groupId))
        },
        onOpenAudioOutputProvider = { onOpenAudioOutput },
        onSelectFocusModeProvider = { onSelectFocusMode },
        onCycleFocusModeProvider = { onCycleFocusMode },
        onToggleEditModeProvider = { onToggleEditMode },
        onJumpToPageProvider = { onJumpToPage },
        onOpenFeedProvider = { onOpenFeed },
        onOpenDrawerProvider = { { clearInlineSearch(hideKeyboard = true) } },
        onLaunchAppProvider = { onAppClick }
    )

    private val searchAdapter: CommandPaletteAdapter = CommandPaletteAdapter(
        paletteProvider = { palette },
        iconPipelineProvider = { iconPipeline },
        findAppByPackage = { pkg, userSerial -> searchExecutor.findAppByPackage(pkg, userSerial) },
        isGroupExpanded = { it in expandedNotifGroups },
        onResultClick = { item, anchor -> searchExecutor.executeResult(item, anchor) },
        onToggleNotificationGroup = { groupId, position -> toggleNotificationGroup(groupId, position) },
        onExpandedNotificationClick = { entry, groupDismissKeys ->
            searchExecutor.executeExpandedNotification(entry, groupDismissKeys)
        },
        onPinShortcutResult = { result ->
            onPinShortcut?.invoke(result.shortcut)
            close()
        },
        onFillSuggestion = { suggestion ->
            val current = searchInput.text?.toString().orEmpty()
            val filled = InlineCompletionResolver.formatFilledSuggestion(current, suggestion)
            searchInput.setText(filled)
            searchInput.setSelection(filled.length)
            searchInput.requestFocus()
        }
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

        // 1. Slim top pull handle
        contentCol.addView(
            dragHandle,
            LinearLayout.LayoutParams(dp(36), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(8)
            }
        )

        // 2. Private Space unlock card (shown only when Private tab is locked)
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
            bottomMargin = dp(8)
            marginEnd = dp(6)
        })

        // 3. Main scrollable body (A-Z grid + scrubber OR bottom-stacked inline search results)
        val lm = GridLayoutManager(context, prefs.gridColumns.coerceIn(4, 5))
        recycler.apply {
            layoutManager = lm
            adapter = this@AppDrawerSheet.adapter
            setHasFixedSize(true)
            itemAnimator = null
            overScrollMode = OVER_SCROLL_NEVER
            setPadding(0, dp(2), dp(24), dp(12))
            clipToPadding = false
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING && searchInput.hasFocus()) {
                        hideSoftKeyboard()
                        searchInput.clearFocus()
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

        // Inline search results container (bottom-anchored so #1 match sits above thumb search bar)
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
            adapter = searchAdapter
            itemAnimator = null
            overScrollMode = OVER_SCROLL_NEVER
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(10))
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                        hideSoftKeyboard()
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

        searchAppsCard.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setPadding(dp(12), dp(10), dp(12), dp(8))
            visibility = GONE
        }
        searchAppsHeader.apply {
            text = "Apps"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        searchAppsRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        searchAppsCard.addView(
            searchAppsHeader,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(4)
                marginStart = dp(4)
            }
        )
        searchAppsCard.addView(
            searchAppsRow,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )
        searchResultsContainer.addView(
            searchAppsCard,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )
        bodyFrame.addView(searchResultsContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        contentCol.addView(bodyFrame, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        // 4. Bottom thumb-zone chrome: Frequent/Smart -> Profile chips -> Inline Search Bar
        bottomThumbChrome.apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, dp(6), dp(6), 0)
        }

        // 4a. Pinned compact Frequent / Smart Predictions strip
        frequentCard.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            clipChildren = false
            clipToPadding = false
            setPadding(dp(12), dp(8), dp(12), dp(6))
            visibility = GONE
        }
        frequentHeader.apply {
            text = "★ Frequent"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        frequentRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        frequentCard.addView(
            frequentHeader,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(4)
                marginStart = dp(4)
            }
        )
        frequentCard.addView(
            frequentRow,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )
        bottomThumbChrome.addView(
            frequentCard,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        )

        // 4b. Personal / Work / Private profile chips directly above search bar
        profileRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            visibility = GONE
        }
        bottomThumbChrome.addView(
            profileRow,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        )

        // 4c. Bottom inline interactive search capsule
        searchRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52)
            setPadding(dp(14), dp(2), dp(4), dp(2))
            setOnClickListener {
                searchInput.requestFocus()
                showSoftKeyboard()
            }
        }
        searchIcon.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_search))
            contentDescription = "Search"
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) }
        }
        searchInput.apply {
            hint = context.getString(R.string.search_hint)
            background = null
            textSize = 15f
            maxLines = 1
            isSingleLine = true
            minHeight = dp(48)
            gravity = Gravity.CENTER_VERTICAL
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setOnEditorActionListener { _, actionId, event ->
                val isSubmit = actionId == EditorInfo.IME_ACTION_SEARCH ||
                    actionId == EditorInfo.IME_ACTION_GO ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                if (isSubmit) {
                    CommandPaletteExecutor.selectPrimaryGoResult(currentSearchResults)?.let { hit ->
                        searchExecutor.executeResult(hit, searchRow)
                    }
                    true
                } else {
                    false
                }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    handleQueryChanged(s?.toString().orEmpty())
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        slashBtn.apply {
            text = "/"
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            contentDescription = "Run slash command"
            setOnClickListener {
                searchInput.setText("/")
                searchInput.setSelection(1)
                searchInput.requestFocus()
                showSoftKeyboard()
            }
        }
        clearSearchBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_close))
            contentDescription = "Clear search"
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(12), dp(12), dp(12), dp(12))
            visibility = GONE
            setOnClickListener {
                searchInput.setText("")
                searchInput.requestFocus()
            }
        }
        settingsBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_settings))
            contentDescription = "Launcher settings"
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener { onOpenSettings?.invoke() }
        }
        searchRow.addView(searchIcon)
        searchRow.addView(searchInput, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        searchRow.addView(slashBtn, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(2) })
        searchRow.addView(clearSearchBtn, LinearLayout.LayoutParams(dp(44), dp(48)))
        searchRow.addView(settingsBtn, LinearLayout.LayoutParams(dp(44), dp(48)))
        bottomThumbChrome.addView(
            searchRow,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )

        contentCol.addView(
            bottomThumbChrome,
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
    }

    fun attachSearch(
        engine: CommandPaletteEngine,
        appLauncher: AppLauncher,
        quickCaptureStore: QuickCaptureStore,
        appCatalog: AppCatalog
    ) {
        this.commandEngine = engine
        this.appLauncher = appLauncher
        this.quickCaptureStore = quickCaptureStore
        this.appCatalog = appCatalog
    }

    fun hasActiveSearch(): Boolean =
        DrawerChromeRules.resolveBackAction(
            query = searchInput.text?.toString().orEmpty(),
            searchInputFocused = searchInput.hasFocus()
        ) == DrawerBackAction.CLEAR_SEARCH

    /**
     * Two-step Back handling for the thumb-first drawer:
     * 1. If inline search is active or focused, clear query + hide keyboard and stay in browse mode.
     * 2. Otherwise return false so the caller dismisses the drawer.
     */
    fun handleBackPress(): Boolean {
        if (!isOpen) return false
        if (hasActiveSearch()) {
            clearInlineSearch(hideKeyboard = true)
            return true
        }
        return false
    }

    private fun clearInlineSearch(hideKeyboard: Boolean) {
        commandEngine?.cancel()
        expandedNotifGroups.clear()
        currentSearchResults = emptyList()
        lastSearchQuery = ""
        searchAdapter.submit(emptyList())
        searchAppsRow.removeAllViews()
        searchAppsCard.visibility = GONE
        lastInlineCompletion = null
        searchInput.setGhostSuffix(null)
        if (!searchInput.text.isNullOrEmpty()) {
            searchInput.setText("")
        }
        if (hideKeyboard) {
            hideSoftKeyboard()
            searchInput.clearFocus()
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
        frequentCard.background = OrbitUi.frostedPanelDrawable(
            palette = palette,
            radiusPx = dp(22).toFloat(),
            strokePx = dp(1),
            elevated = false,
            blurActive = prefs.blurEnabled
        )
        frequentHeader.setTextColor(palette.primary)
        searchAppsCard.background = OrbitUi.frostedPanelDrawable(
            palette = palette,
            radiusPx = dp(22).toFloat(),
            strokePx = dp(1),
            elevated = false,
            blurActive = prefs.blurEnabled
        )
        searchAppsHeader.setTextColor(palette.onSurfaceVariant)
        searchRow.background = OrbitUi.frostedCard(
            palette = palette,
            radiusPx = dp(26).toFloat(),
            strokePx = dp(1),
            elevated = true,
            blurActive = prefs.blurEnabled
        )
        searchIcon.setColorFilter(palette.primary)
        searchInput.setTextColor(palette.onSurface)
        searchInput.setHintTextColor(palette.onSurfaceVariant)
        searchInput.setGhostColor((0x84 shl 24) or (palette.onSurfaceVariant and 0x00FFFFFF))
        slashBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(12).toFloat(), palette)
        slashBtn.setTextColor(palette.primary)
        clearSearchBtn.setColorFilter(palette.onSurfaceVariant)
        clearSearchBtn.background = OrbitUi.rippleCard(0x00000000, dp(19).toFloat(), palette)
        settingsBtn.setColorFilter(palette.onSurfaceVariant)
        settingsBtn.background = OrbitUi.rippleCard(0x00000000, dp(20).toFloat(), palette)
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
        lastProfileChipKey = 0
        rebuildProfileChips()
        if (isOpen) {
            bindFrequentStrip()
            if (adapter.itemCount > 0) {
                adapter.notifyItemRangeChanged(0, adapter.itemCount)
            }
            if (searchAdapter.itemCount > 0) {
                searchAdapter.notifyItemRangeChanged(0, searchAdapter.itemCount)
            }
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
            if (lm.spanCount != desiredCols) {
                lm.spanCount = desiredCols
            }
        }
        rebuildProfileChips()
        rebuildVisibleList()
    }

    /**
     * Returns separate prewarm lists matching actual tile icon sizes:
     * (frequentStripEntries at 44dp, firstViewportGridEntries at 54dp).
     */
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
            onEnd = { PlatformCapabilities.clearRefreshRateHint(this) }
        )
        if (focusSearch) {
            post {
                if (!isOpen) return@post
                searchInput.requestFocus()
                showSoftKeyboard()
            }
        }
    }

    fun close(velocityY: Float = 0f) {
        if (visibility != VISIBLE || closing) return
        closing = true
        clearInlineSearch(hideKeyboard = true)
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
                PlatformCapabilities.clearRefreshRateHint(this)
                if (!canceled && closing) {
                    closing = false
                    visibility = GONE
                    translationY = 0f
                    alpha = 1f
                    bgView.alpha = 0f
                    contentCol.translationX = 0f
                    contentCol.translationY = 0f
                    contentCol.scaleX = 1f
                    contentCol.scaleY = 1f
                    contentCol.alpha = 1f
                    onBlurProgress?.invoke(0f)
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
        imeBottomInset = 0
        applyContentPadding()
        clearInlineSearch(hideKeyboard = true)
        if (visibility != VISIBLE) return
        closing = false
        SpringPhysics.cancel(bgView, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(contentCol, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(contentCol, DynamicAnimation.TRANSLATION_Y)
        visibility = GONE
        translationY = 0f
        alpha = 1f
        bgView.alpha = 0f
        contentCol.translationX = 0f
        contentCol.translationY = 0f
        contentCol.scaleX = 1f
        contentCol.scaleY = 1f
        contentCol.alpha = 1f
        onBlurProgress?.invoke(0f)
        onClosed?.invoke()
    }

    fun onPredictiveBackStart() {
        if (!isOpen || hasActiveSearch()) return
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
            onEnd = { PlatformCapabilities.clearRefreshRateHint(this) }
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
                dragDownInHeader = ev.y < contentCol.top + bodyFrame.top + dp(12)
                pullingToClose = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (armedTile != null) return false
                val dx = ev.rawX - dragDownRawX
                val dy = ev.rawY - dragDownRawY
                val searching = !searchInput.text.isNullOrBlank()
                val canPull = dragDownInHeader || (!searching && !recycler.canScrollVertically(-1))
                if (canPull && dy > touchSlop && dy > abs(dx) * 1.3f) {
                    hideSoftKeyboard()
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
        if (query != lastSearchQuery) {
            expandedNotifGroups.clear()
            lastSearchQuery = query
        }
        syncChromeVisibility()
        if (query.isBlank()) {
            commandEngine?.cancel()
            currentSearchResults = emptyList()
            lastInlineCompletion = null
            searchInput.setGhostSuffix(null)
            searchAdapter.submit(emptyList())
            searchAppsRow.removeAllViews()
            searchAppsCard.visibility = GONE
            return
        }
        commandEngine?.search(query) { results ->
            renderInlineSearchResults(results)
        }
    }

    private fun renderInlineSearchResults(results: List<SearchResult>) {
        currentSearchResults = results
        val rawInput = searchInput.text?.toString().orEmpty()
        val suffix = InlineCompletionResolver.resolveSuffix(
            rawInput = rawInput,
            results = results,
            previousFullCompletion = lastInlineCompletion
        )
        lastInlineCompletion = if (suffix != null) rawInput + suffix else null
        searchInput.setGhostSuffix(suffix)
        val appHits = results.filterIsInstance<SearchResult.AppResult>()
        val topAppStrip = appHits.take(4)
        val overflowApps = if (appHits.size > 4) appHits.drop(4) else emptyList()
        val otherHits = results.filterNot { it is SearchResult.AppResult } + overflowApps

        bindSearchAppsStrip(topAppStrip)
        if (otherHits.isEmpty()) {
            searchAdapter.submit(emptyList())
            searchResultsRecycler.visibility = INVISIBLE
        } else {
            searchResultsRecycler.visibility = VISIBLE
            searchAdapter.submit(otherHits)
            searchResultsRecycler.scrollToPosition(0)
        }
    }

    private fun bindSearchAppsStrip(apps: List<SearchResult.AppResult>) {
        val pipeline = iconPipeline
        if (apps.isEmpty() || pipeline == null) {
            searchAppsCard.visibility = GONE
            searchAppsRow.removeAllViews()
            return
        }
        searchAppsCard.visibility = VISIBLE
        while (searchAppTilePool.size < apps.size) {
            searchAppTilePool += IconTileView(context)
        }
        searchAppsRow.removeAllViews()
        apps.forEachIndexed { idx, item ->
            val tile = searchAppTilePool[idx]
            tile.cancelPendingLongPress()
            SpringPhysics.resetTransforms(tile)
            tile.alpha = 1f
            tile.bindApp(
                entry = item.entry,
                iconPipeline = pipeline,
                palette = palette,
                prefs = prefs,
                badgeCount = badgeCounts[item.entry.key.packageName] ?: 0,
                hasPopupWidget = layout.popupWidgets.containsKey(item.entry.key.storageKey),
                showLabel = true,
                iconSizeDp = 46,
                onSurfaceLabel = true
            )
            tile.enableLongPressDrag = onBeginDrawerDrag != null
            tile.onLongPressArmed = {
                if (isOpen && onBeginDrawerDrag != null) {
                    armedEntry = item.entry
                    armedTile = tile
                }
            }
            tile.onClick = { searchExecutor.executeResult(item, tile) }
            tile.onLongPress = { onAppLongPress?.invoke(item.entry, tile) }
            tile.onSwipeUp = { onAppSwipeUp?.invoke(item.entry, tile) }
            searchAppsRow.addView(tile, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun syncChromeVisibility() {
        val query = searchInput.text?.toString().orEmpty()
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
        frequentCard.visibility = if (chrome.showFrequentStrip) VISIBLE else GONE
        profileRow.visibility = if (chrome.showProfileChips) VISIBLE else GONE
        privateLockCard.visibility = if (chrome.showPrivateLockCard) VISIBLE else GONE
        clearSearchBtn.visibility = if (chrome.showClearButton) VISIBLE else GONE
        slashBtn.visibility = if (chrome.showSlashButton) VISIBLE else GONE
    }

    private fun rebuildProfileChips() {
        val showTabs = snapshot.hasWorkProfile || snapshot.hasPrivateSpace
        if (!showTabs) {
            selectedProfile = ProfileKind.PERSONAL
            syncChromeVisibility()
            return
        }
        if (selectedProfile == ProfileKind.WORK && !snapshot.hasWorkProfile) {
            selectedProfile = ProfileKind.PERSONAL
        } else if (selectedProfile == ProfileKind.PRIVATE && !snapshot.hasPrivateSpace) {
            selectedProfile = ProfileKind.PERSONAL
        }
        val key = (selectedProfile.ordinal * 31) +
            (if (snapshot.hasWorkProfile) 2 else 0) +
            (if (snapshot.hasPrivateSpace) 4 else 0) +
            (if (snapshot.isPrivateSpaceLocked) 8 else 0) +
            (palette.paletteHash * 17)
        if (key == lastProfileChipKey && profileRow.childCount > 0) {
            syncChromeVisibility()
            return
        }
        lastProfileChipKey = key

        profileRow.removeAllViews()
        addChip("Personal", ProfileKind.PERSONAL)
        if (snapshot.hasWorkProfile) addChip("Work", ProfileKind.WORK)
        if (snapshot.hasPrivateSpace) {
            addChip(if (snapshot.isPrivateSpaceLocked) "Private 🔒" else "Private", ProfileKind.PRIVATE)
        }
        syncChromeVisibility()
    }

    private fun addChip(label: String, kind: ProfileKind) {
        val selected = selectedProfile == kind
        val chip = TextView(context).apply {
            text = label
            textSize = 13f
            minHeight = dp(38)
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = OrbitUi.rippleCard(
                fillColor = if (selected) palette.primaryContainer else palette.surfaceContainerHigh,
                radiusPx = dp(19).toFloat(),
                palette = palette
            )
            setTextColor(if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant)
            setOnClickListener {
                if (selectedProfile != kind) {
                    selectedProfile = kind
                    lastProfileChipKey = 0
                    rebuildProfileChips()
                    rebuildVisibleList()
                    recycler.scrollToPosition(0)
                }
            }
        }
        profileRow.addView(
            chip,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            }
        )
    }

    private fun rebuildVisibleList() {
        val filtered = snapshot.apps.filter { entry ->
            entry.key.storageKey !in prefs.hiddenApps && entry.profile == selectedProfile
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
        frequentHeader.text = DrawerChromeRules.formatSmartStripTitle(prediction.contextLabel)
        bindFrequentStrip()

        val sections = filtered.map { it.sortSection }.distinct()
        scrubber.setAvailableSections(sections)

        val rows = ArrayList<DrawerRow>(filtered.size)
        filtered.forEach { app ->
            rows += DrawerRow.App(
                id = "all_${app.key.storageKey}",
                entry = app,
                badgeCount = badgeCounts[app.key.packageName] ?: 0,
                hasPopupWidget = layout.popupWidgets.containsKey(app.key.storageKey)
            )
        }
        adapter.submitList(rows)
        syncChromeVisibility()
    }

    private fun bindFrequentStrip() {
        val pipeline = iconPipeline
        if (frequentEntries.isEmpty() || pipeline == null) {
            frequentRow.removeAllViews()
            return
        }
        while (frequentTilePool.size < frequentEntries.size) {
            frequentTilePool += IconTileView(context)
        }
        frequentRow.removeAllViews()
        frequentEntries.forEachIndexed { idx, entry ->
            val tile = frequentTilePool[idx]
            tile.cancelPendingLongPress()
            SpringPhysics.resetTransforms(tile)
            tile.alpha = 1f
            tile.bindApp(
                entry = entry,
                iconPipeline = pipeline,
                palette = palette,
                prefs = prefs,
                badgeCount = badgeCounts[entry.key.packageName] ?: 0,
                hasPopupWidget = layout.popupWidgets.containsKey(entry.key.storageKey),
                showLabel = true,
                iconSizeDp = 44,
                onSurfaceLabel = true
            )
            tile.enableLongPressDrag = onBeginDrawerDrag != null
            tile.onLongPressArmed = {
                if (isOpen && onBeginDrawerDrag != null) {
                    armedEntry = entry
                    armedTile = tile
                }
            }
            tile.onClick = { onAppClick?.invoke(entry, tile) }
            tile.onLongPress = { onAppLongPress?.invoke(entry, tile) }
            tile.onSwipeUp = { onAppSwipeUp?.invoke(entry, tile) }
            frequentRow.addView(tile, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun toggleNotificationGroup(groupId: String, position: Int) {
        val expanded = if (groupId in expandedNotifGroups) {
            expandedNotifGroups.remove(groupId)
            false
        } else {
            expandedNotifGroups.add(groupId)
            true
        }
        if (position != RecyclerView.NO_POSITION) {
            searchAdapter.notifyItemChanged(position)
            if (expanded) {
                searchResultsRecycler.post { searchResultsRecycler.scrollToPosition(position) }
            }
        } else if (searchAdapter.itemCount > 0) {
            searchAdapter.notifyItemRangeChanged(0, searchAdapter.itemCount)
        }
    }

    private fun showSoftKeyboard() {
        context.getSystemService(InputMethodManager::class.java)
            ?.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideSoftKeyboard() {
        context.getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(searchInput.windowToken, 0)
    }

    private fun showLetterBubble(ch: Char, yPos: Float) {
        letterBubble.text = ch.toString()
        letterBubble.visibility = VISIBLE
        val clampedY = (yPos - dp(28)).coerceIn(0f, (bodyFrame.height - dp(56)).coerceAtLeast(0).toFloat())
        letterBubble.translationY = clampedY
    }

    private fun scrollToSection(ch: Char) {
        val listIdx = adapter.currentList.indexOfFirst {
            it is DrawerRow.App && it.entry.sortSection == ch
        }
        if (listIdx >= 0) {
            (recycler.layoutManager as? GridLayoutManager)?.scrollToPositionWithOffset(listIdx, 0)
        }
    }

    private sealed interface DrawerRow {
        val id: String
        data class App(
            override val id: String,
            val entry: AppEntry,
            val badgeCount: Int,
            val hasPopupWidget: Boolean
        ) : DrawerRow
    }

    private inner class DrawerAdapter : ListAdapter<DrawerRow, DrawerVH>(
        object : DiffUtil.ItemCallback<DrawerRow>() {
            override fun areItemsTheSame(oldItem: DrawerRow, newItem: DrawerRow): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: DrawerRow, newItem: DrawerRow): Boolean =
                oldItem == newItem
        }
    ) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DrawerVH {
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

        override fun onBindViewHolder(holder: DrawerVH, position: Int) {
            val row = getItem(position) as DrawerRow.App
            holder.bind(row.entry, row.badgeCount, row.hasPopupWidget)
        }
    }

    private inner class DrawerVH(private val tile: IconTileView) : RecyclerView.ViewHolder(tile) {
        fun bind(entry: AppEntry, badgeCount: Int, hasPopupWidget: Boolean) {
            val pipeline = iconPipeline ?: return
            tile.bindApp(
                entry = entry,
                iconPipeline = pipeline,
                palette = palette,
                prefs = prefs,
                badgeCount = badgeCount,
                hasPopupWidget = hasPopupWidget,
                showLabel = true,
                iconSizeDp = 54,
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

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()
}
