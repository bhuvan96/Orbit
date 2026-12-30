package com.orbit.launcher.edge

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.DynamicColors
import com.orbit.launcher.AppGraph
import com.orbit.launcher.OrbitAccessibilityService
import com.orbit.launcher.R
import com.orbit.launcher.SettingsActivity
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.search.ClipboardItem
import com.orbit.launcher.search.InlineGhostEditText
import com.orbit.launcher.search.SearchCommandActions
import com.orbit.launcher.search.SearchResult
import com.orbit.launcher.search.SharedSearchSession
import com.orbit.launcher.smartspace.AudioOutputController
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Root ViewGroup whose class name (`EdgeFlickPanelRootView`) is explicitly whitelisted in
 * [OrbitAccessibilityService.shouldIgnoreWindowStateEvent] so opening the overlay never mimics
 * an app switch for Mindful Timer or Keep-Active.
 */
internal class EdgeFlickPanelRootView(
    context: Context,
    private val onWindowFocusGained: () -> Unit,
    private val onBackPressed: () -> Unit
) : FrameLayout(context) {

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) {
            onWindowFocusGained()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN) return true
            if (event.action == KeyEvent.ACTION_UP) {
                onBackPressed()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }
}

/**
 * Floating frosted glass Edge Overlay shown over any app when flicking or tapping the edge pill.
 * Contains an inline Search / Calculator / Quick-Note bar powered by [AppGraph.commandPaletteEngine],
 * fresh OTP quick-copy, predicted/pinned quick apps, live Clipboard Vault, and utility shortcuts.
 */
class EdgePanelOverlay(
    context: Context,
    private val graph: AppGraph,
    private val onDismissed: () -> Unit,
    private val splitSuggestion: SplitPairSuggestion? = null,
    private val onLaunchSplitPair: (String, String) -> Unit = { _, _ -> },
    private val onDismissSplitPair: (String, String) -> Unit = { _, _ -> },
    private val onPinText: (String, String) -> Unit = { _, _ -> },
    private val onPinLatestScreenshot: () -> Unit = {},
    private val onStartMultiPasteQueue: (List<ClipboardItem>) -> Unit = {},
    private val canPinScreenshot: Boolean = false,
    private val onSavePlaceCaptureScreen: (placeName: String, targetPackage: String, matchAnyBranch: Boolean) -> Unit = { _, _, _ -> },
    private val onSavePlaceAppOrShortcut: (placeName: String, targetPackage: String, shortcutId: String, shortcutLabel: String, matchAnyBranch: Boolean) -> Unit = { _, _, _, _, _ -> },
    private val onAddPlaceBranchHere: (existingCardId: String) -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(WindowManager::class.java)

    private var rootView: EdgeFlickPanelRootView? = null
    private var cardView: LinearLayout? = null
    private var searchBarView: LinearLayout? = null
    private var searchInputView: InlineGhostEditText? = null
    private var clearBtnView: ImageView? = null
    private var resultsWrapView: View? = null
    private var resultsRecyclerView: RecyclerView? = null
    private var dashboardScrollView: ScrollView? = null
    private var qrContainerView: LinearLayout? = null
    private var savePlaceContainerView: LinearLayout? = null
    private var activeForegroundPackage: String? = null
    private var searchSession: SharedSearchSession? = null
    private var activeSide: EdgeSide = EdgeSide.RIGHT
    private var activePalette: OrbitPalette? = null

    private val clipboardQueueView: EdgeClipboardQueueView by lazy {
        EdgeClipboardQueueView(
            appContext = appContext,
            graph = graph,
            host = object : EdgeClipboardQueueView.Host {
                override fun dismiss(immediate: Boolean) = this@EdgePanelOverlay.dismiss(immediate = immediate)
                override fun onPinText(title: String, text: String) = this@EdgePanelOverlay.onPinText(title, text)
                override fun onStartMultiPasteQueue(items: List<ClipboardItem>) =
                    this@EdgePanelOverlay.onStartMultiPasteQueue(items)
                override fun onShowQr(
                    rawText: String,
                    title: String,
                    clipboardItemId: String?,
                    ctx: Context,
                    palette: OrbitPalette
                ) {
                    placeAndQrController.showQrView(rawText, title, clipboardItemId, ctx, palette) { ctx.dp(it) }
                }
                override fun onHandleClipTap(item: ClipboardItem) {
                    searchSession?.executor?.handleClipTap(item)
                }
            }
        )
    }

    private val placeAndQrController: EdgePlaceAndQrController by lazy {
        EdgePlaceAndQrController(object : EdgePlaceAndQrController.Host {
            override val appContext get() = this@EdgePanelOverlay.appContext
            override val graph get() = this@EdgePanelOverlay.graph
            override val qrContainer get() = this@EdgePanelOverlay.qrContainerView
            override val savePlaceContainer get() = this@EdgePanelOverlay.savePlaceContainerView
            override fun prepareInlineSubView() {
                searchInputView?.let { hideKeyboard(it) }
                searchBarView?.visibility = View.GONE
                resultsWrapView?.visibility = View.GONE
                dashboardScrollView?.visibility = View.GONE
                qrContainerView?.visibility = View.GONE
            }
            override fun restoreMainView(refreshClipboard: Boolean) {
                searchBarView?.visibility = View.VISIBLE
                val hasQuery = !searchInputView?.text.isNullOrBlank()
                if (hasQuery) {
                    resultsWrapView?.visibility = View.VISIBLE
                    resultsRecyclerView?.visibility = View.VISIBLE
                    dashboardScrollView?.visibility = View.GONE
                } else {
                    resultsWrapView?.visibility = View.VISIBLE
                    resultsRecyclerView?.visibility = View.GONE
                    dashboardScrollView?.visibility = View.VISIBLE
                }
                if (refreshClipboard) {
                    activePalette?.let { pal ->
                        rootView?.let { r -> clipboardQueueView.refresh(r.context, pal) }
                    }
                }
            }
            override fun dismissOverlay(immediate: Boolean) = dismiss(immediate = immediate)
            override fun pinText(title: String, text: String) = onPinText(title, text)
            override fun savePlaceCaptureScreen(placeName: String, targetPackage: String, matchAnyBranch: Boolean) =
                onSavePlaceCaptureScreen(placeName, targetPackage, matchAnyBranch)
            override fun savePlaceAppOrShortcut(
                placeName: String,
                targetPackage: String,
                shortcutId: String,
                shortcutLabel: String,
                matchAnyBranch: Boolean
            ) = onSavePlaceAppOrShortcut(placeName, targetPackage, shortcutId, shortcutLabel, matchAnyBranch)
            override fun addPlaceBranchHere(existingCardId: String) = onAddPlaceBranchHere(existingCardId)
        })
    }

    @Volatile
    private var isAttached = false

    @Volatile
    private var isDismissing = false

    val isShowing: Boolean get() = isAttached

    fun show(currentForegroundPackage: String?): Boolean {
        if (isAttached) return true
        if (!Settings.canDrawOverlays(appContext) || windowManager == null) {
            return false
        }

        val prefs = graph.store.prefs.value
        activeSide = prefs.edgeFlickSide
        activeForegroundPackage = currentForegroundPackage

        val themedCtx = DynamicColors.wrapContextIfAvailable(
            ContextThemeWrapper(appContext, R.style.Theme_Orbit_Settings)
        )
        val palette = OrbitTheme.resolve(themedCtx)
        activePalette = palette

        val supportsCrossWindowBlur = prefs.blurEnabled &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { windowManager.isCrossWindowBlurEnabled }.getOrDefault(false)

        val root = EdgeFlickPanelRootView(
            context = themedCtx,
            onWindowFocusGained = {
                if (isAttached && !isDismissing) {
                    if (graph.clipboardVault.captureFromClipboard(appContext)) {
                        clipboardQueueView.refresh(themedCtx, palette)
                    }
                }
            },
            onBackPressed = {
                val qrVisible = qrContainerView?.visibility == View.VISIBLE
                val savePlaceVisible = savePlaceContainerView?.visibility == View.VISIBLE
                val input = searchInputView
                when {
                    qrVisible -> placeAndQrController.closeQrView()
                    savePlaceVisible -> placeAndQrController.closeSavePlaceView()
                    input != null && !input.text.isNullOrEmpty() -> {
                        input.setText("")
                        hideKeyboard(input)
                    }
                    else -> dismiss(immediate = false)
                }
            }
        ).apply {
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
            val scrimColor = when {
                supportsCrossWindowBlur && palette.isNightMode -> 0x44080A0F
                supportsCrossWindowBlur -> 0x34EDF0F7
                palette.isNightMode -> 0xC6080A0F.toInt()
                else -> 0xBCE8ECF4.toInt()
            }
            setBackgroundColor(scrimColor)
            setOnClickListener {
                dismiss(immediate = false)
            }
        }

        val card = LinearLayout(themedCtx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = false
            setPadding(themedCtx.dp(14), themedCtx.dp(10), themedCtx.dp(14), themedCtx.dp(14))
            elevation = themedCtx.dp(18).toFloat()
            background = OrbitUi.frostedPanelDrawable(
                palette = palette,
                radiusPx = themedCtx.dp(28).toFloat(),
                strokePx = themedCtx.dp(1),
                elevated = true,
                blurActive = supportsCrossWindowBlur
            )
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }

        val headerRow = EdgeQuickPinFooterView.buildHeaderRow(
            ctx = themedCtx,
            palette = palette,
            side = activeSide,
            onDismiss = { dismiss(immediate = false) }
        )
        card.addView(
            headerRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = themedCtx.dp(8)
            }
        )

        val searchInput = InlineGhostEditText(themedCtx).apply {
            hint = appContext.getString(R.string.ws_search_math_snippets_n_note)
            background = null
            textSize = 14.5f
            maxLines = 1
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setTextColor(palette.onSurface)
            setHintTextColor(palette.onSurfaceVariant)
            setGhostColor((0x84 shl 24) or (palette.onSurfaceVariant and 0x00FFFFFF))
        }
        searchInputView = searchInput

        val clearBtn = ImageView(themedCtx).apply {
            setImageDrawable(ContextCompat.getDrawable(themedCtx, R.drawable.ic_close))
            setColorFilter(palette.onSurfaceVariant)
            contentDescription = appContext.getString(R.string.ws_clear_search)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(themedCtx.dp(8), themedCtx.dp(8), themedCtx.dp(8), themedCtx.dp(8))
            visibility = View.GONE
            setOnClickListener { searchInput.setText("") }
        }
        clearBtnView = clearBtn

        val searchIcon = ImageView(themedCtx).apply {
            setImageDrawable(ContextCompat.getDrawable(themedCtx, R.drawable.ic_search))
            setColorFilter(palette.primary)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        val searchBar = LinearLayout(themedCtx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(themedCtx.dp(12), themedCtx.dp(6), themedCtx.dp(6), themedCtx.dp(6))
            background = GradientDrawable().apply {
                cornerRadius = themedCtx.dp(18).toFloat()
                setColor(palette.surfaceContainerHighest)
                setStroke(themedCtx.dp(1), OrbitUi.frostedStrokeColor(palette, subtle = true))
            }
            addView(searchIcon, LinearLayout.LayoutParams(themedCtx.dp(18), themedCtx.dp(18)).apply {
                marginEnd = themedCtx.dp(8)
            })
            addView(searchInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(clearBtn, LinearLayout.LayoutParams(themedCtx.dp(36), themedCtx.dp(36)))
        }
        searchBarView = searchBar
        card.addView(
            searchBar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = themedCtx.dp(10)
            }
        )

        val resultsRecycler = RecyclerView(themedCtx).apply {
            layoutManager = LinearLayoutManager(themedCtx)
            overScrollMode = View.OVER_SCROLL_NEVER
            itemAnimator = null
            visibility = View.GONE
        }
        resultsRecyclerView = resultsRecycler

        val session = createSearchSession(themedCtx, palette, searchInput, resultsRecycler)
        searchSession = session
        resultsRecycler.adapter = session.adapter

        searchInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                session.executePrimaryGo(searchBar)
                true
            } else {
                false
            }
        }

        val dashboardCol = buildDashboardColumn(themedCtx, palette, prefs, currentForegroundPackage, searchInput)
        val dashboardScroll = object : ScrollView(themedCtx) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxH = (themedCtx.resources.displayMetrics.heightPixels * 0.58f).roundToInt()
                val mode = MeasureSpec.getMode(heightMeasureSpec)
                val size = MeasureSpec.getSize(heightMeasureSpec)
                val cappedH = if (mode == MeasureSpec.UNSPECIFIED) maxH else min(size, maxH)
                super.onMeasure(
                    widthMeasureSpec,
                    MeasureSpec.makeMeasureSpec(cappedH, MeasureSpec.AT_MOST)
                )
            }
        }.apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            addView(
                dashboardCol,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        dashboardScrollView = dashboardScroll

        val resultsWrap = object : FrameLayout(themedCtx) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxH = themedCtx.dp(272)
                val mode = MeasureSpec.getMode(heightMeasureSpec)
                val size = MeasureSpec.getSize(heightMeasureSpec)
                val cappedH = if (mode == MeasureSpec.UNSPECIFIED) maxH else min(size, maxH)
                super.onMeasure(
                    widthMeasureSpec,
                    MeasureSpec.makeMeasureSpec(cappedH, MeasureSpec.AT_MOST)
                )
            }
        }.apply {
            addView(
                resultsRecycler,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        resultsWrapView = resultsWrap

        val qrContainer = LinearLayout(themedCtx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
        }
        qrContainerView = qrContainer

        val savePlaceContainer = LinearLayout(themedCtx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        savePlaceContainerView = savePlaceContainer

        card.addView(resultsWrap, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.addView(dashboardScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.addView(qrContainer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.addView(savePlaceContainer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val q = s?.toString().orEmpty()
                clearBtn.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
                if (q.isBlank()) {
                    graph.commandPaletteEngine.cancel()
                    session.clearInlineCompletion()
                    session.adapter.submit(emptyList())
                    resultsRecycler.visibility = View.GONE
                    dashboardScroll.visibility = View.VISIBLE
                    return
                }
                dashboardScroll.visibility = View.GONE
                resultsRecycler.visibility = View.VISIBLE
                session.search(q) { results ->
                    if (!isAttached || isDismissing) return@search
                    if (searchInput.text?.toString().orEmpty() != q) return@search
                    val filtered = filterHiddenResults(results, graph.store.prefs.value.hiddenApps)
                    session.adapter.submit(filtered)
                    session.applyInlineCompletion(filtered)
                }
            }

            override fun afterTextChanged(s: Editable?) = Unit
        })

        val screenW = themedCtx.resources.displayMetrics.widthPixels
        val cardWidth = min(themedCtx.dp(348), (screenW - themedCtx.dp(28)).coerceAtLeast(themedCtx.dp(260)))
        val cardGravity = Gravity.CENTER_VERTICAL or
            if (activeSide == EdgeSide.RIGHT) Gravity.END else Gravity.START
        root.addView(
            card,
            FrameLayout.LayoutParams(cardWidth, FrameLayout.LayoutParams.WRAP_CONTENT, cardGravity).apply {
                marginStart = themedCtx.dp(14)
                marginEnd = themedCtx.dp(14)
                topMargin = themedCtx.dp(24)
                bottomMargin = themedCtx.dp(24)
            }
        )

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, maxOf(ime, bars.bottom))
            insets
        }

        val params = buildOverlayLayoutParams(themedCtx, palette, supportsCrossWindowBlur)
        val enterShiftX = themedCtx.dp(if (activeSide == EdgeSide.RIGHT) 26 else -26).toFloat()
        root.alpha = 0f
        card.scaleX = 0.90f
        card.scaleY = 0.90f
        card.translationX = enterShiftX

        val added = runCatching {
            windowManager.addView(root, params)
            true
        }.getOrDefault(false)
        if (!added) return false

        rootView = root
        cardView = card
        isAttached = true
        isDismissing = false

        clipboardQueueView.refresh(themedCtx, palette)

        ViewCompat.requestApplyInsets(root)
        SpringPhysics.animate(root, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_X, 1f, dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_Y, 1f, dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(card, DynamicAnimation.TRANSLATION_X, 0f, dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY, stiffness = SpringForce.STIFFNESS_MEDIUM)
        return true
    }

    private fun createSearchSession(
        themedCtx: Context,
        palette: OrbitPalette,
        searchInput: InlineGhostEditText,
        resultsRecycler: RecyclerView
    ): SharedSearchSession = SharedSearchSession(
        context = themedCtx,
        paletteProvider = { activePalette ?: palette },
        inputProvider = { searchInput },
        resultsListProvider = { resultsRecycler },
        onCloseSurface = { dismiss(immediate = true) }
    ).apply {
        attach(
            engine = graph.commandPaletteEngine,
            appLauncher = graph.appLauncher,
            iconPipeline = graph.iconPipeline,
            quickCaptureStore = graph.quickCapture,
            appCatalog = graph.catalog
        )
        setActions(
            SearchCommandActions(
                onOpenAudioOutput = {
                    dismiss(immediate = true)
                    AudioOutputController.openSystemOutputSwitcher(appContext)
                },
                onSelectFocusMode = { mode ->
                    graph.store.updatePrefs { it.copy(focusMode = mode) }
                    Toast.makeText(appContext, "Focus: ${FocusModeFilter.label(mode)}", Toast.LENGTH_SHORT).show()
                },
                onCycleFocusMode = {
                    val modes = FocusMode.values()
                    val cur = graph.store.prefs.value.focusMode
                    val next = modes[(cur.ordinal + 1) % modes.size]
                    graph.store.updatePrefs { it.copy(focusMode = next) }
                    Toast.makeText(appContext, "Focus: ${FocusModeFilter.label(next)}", Toast.LENGTH_SHORT).show()
                },
                onToggleEditMode = { openOrbitHome() },
                onJumpToPage = { _ -> openOrbitHome() },
                onOpenFeed = { openOrbitHome() },
                onOpenDrawer = { openOrbitHome() },
                onOpenPrivateVault = {
                    Toast.makeText(appContext, R.string.ws_open_private_vault_from_orbit_home, Toast.LENGTH_SHORT).show()
                },
                onManageSnippets = {
                    Toast.makeText(appContext, R.string.ws_manage_snippets_from_orbit_home_search, Toast.LENGTH_SHORT).show()
                },
                onPinShortcut = { shortcut ->
                    val pinned = graph.appLauncher.pinDynamicShortcut(shortcut)
                    Toast.makeText(
                        appContext,
                        if (pinned) "Pinned ${shortcut.shortLabel}" else "Pin shortcuts from Orbit Home",
                        Toast.LENGTH_SHORT
                    ).show()
                },
                onLaunchApp = { entry, _ ->
                    dismiss(immediate = true)
                    graph.appLauncher.launchFromOverlay(entry)
                },
                onExecuteTimerCommand = { cmd ->
                    val msg = graph.focusTimer.execute(cmd)
                    Toast.makeText(appContext, msg, Toast.LENGTH_SHORT).show()
                    msg
                },
                onManageBangs = {
                    Toast.makeText(
                        appContext,
                        "Manage custom bangs from Orbit Home or Settings > Backup",
                        Toast.LENGTH_SHORT
                    ).show()
                },
                onToggleSetting = { item, checked ->
                    item.quickToggle?.let { qt ->
                        graph.store.updatePrefs { qt.write(it, checked) }
                    }
                }
            )
        )
    }

    private fun buildDashboardColumn(
        themedCtx: Context,
        palette: OrbitPalette,
        prefs: com.orbit.launcher.core.OrbitPrefs,
        currentForegroundPackage: String?,
        searchInput: InlineGhostEditText
    ): LinearLayout {
        val dashboardCol = LinearLayout(themedCtx).apply { orientation = LinearLayout.VERTICAL }
        val bottomGapLp = {
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = themedCtx.dp(10) }
        }

        val freshOtp = EdgeFlickPolicy.selectFreshOtp(
            snapshot = OrbitNotificationListener.snapshot.value,
            hiddenApps = prefs.hiddenApps,
            nowMs = System.currentTimeMillis()
        )
        if (freshOtp != null && !freshOtp.otpCode.isNullOrBlank()) {
            dashboardCol.addView(
                EdgeAppsStripView.buildOtpCard(
                    ctx = themedCtx,
                    palette = palette,
                    code = freshOtp.otpCode,
                    appLabel = freshOtp.appLabel,
                    onCopyOtp = ::copyOtpAndDismiss
                ),
                bottomGapLp()
            )
        }

        if (splitSuggestion != null) {
            EdgeAppsStripView.buildSplitNudgeBanner(
                ctx = themedCtx,
                graph = graph,
                palette = palette,
                suggestion = splitSuggestion,
                hiddenApps = prefs.hiddenApps,
                onLaunchSplitPair = { a, b ->
                    dismiss(immediate = true)
                    onLaunchSplitPair(a, b)
                },
                onDismissSplitPair = onDismissSplitPair
            )?.let { banner -> dashboardCol.addView(banner, bottomGapLp()) }
        }

        dashboardCol.addView(
            EdgeAppsStripView.buildQuickAppsSection(
                ctx = themedCtx,
                graph = graph,
                palette = palette,
                currentForegroundPackage = currentForegroundPackage,
                onLaunchApp = { app ->
                    dismiss(immediate = true)
                    graph.appLauncher.launchFromOverlay(app)
                }
            ),
            bottomGapLp()
        )

        dashboardCol.addView(clipboardQueueView.buildSection(themedCtx, palette), bottomGapLp())

        EdgeQuickPinFooterView.buildQuickPinSection(
            ctx = themedCtx,
            graph = graph,
            palette = palette,
            canPinScreenshot = canPinScreenshot,
            onPinLatestScreenshot = onPinLatestScreenshot,
            onPinText = onPinText,
            onShowQr = { rawText, title, ctx, pal ->
                placeAndQrController.showQrView(rawText, title, null, ctx, pal) { ctx.dp(it) }
            },
            onDismissImmediate = { dismiss(immediate = true) }
        )?.let { quickPinSection -> dashboardCol.addView(quickPinSection, bottomGapLp()) }

        dashboardCol.addView(
            EdgeQuickPinFooterView.buildUtilityFooter(
                ctx = themedCtx,
                palette = palette,
                searchInput = searchInput,
                onFocusAndShowKeyboard = ::focusAndShowKeyboard,
                onOpenPlace = { ctx, pal ->
                    placeAndQrController.showSavePlaceView(activeForegroundPackage, ctx, pal) { ctx.dp(it) }
                },
                onOpenHome = ::openOrbitHome,
                onOpenSettings = {
                    dismiss(immediate = true)
                    graph.appLauncher.safeStartIntent(
                        Intent(appContext, SettingsActivity::class.java)
                            .putExtra(SettingsActivity.EXTRA_INITIAL_PAGE, "gestures")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            ),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        return dashboardCol
    }

    private fun buildOverlayLayoutParams(
        themedCtx: Context,
        palette: OrbitPalette,
        supportsCrossWindowBlur: Boolean
    ): WindowManager.LayoutParams {
        var windowFlags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_DIM_BEHIND
        if (supportsCrossWindowBlur) {
            windowFlags = windowFlags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            windowFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
            dimAmount = if (supportsCrossWindowBlur) {
                if (palette.isNightMode) 0.24f else 0.14f
            } else {
                0.42f
            }
            if (supportsCrossWindowBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                blurBehindRadius = themedCtx.dp(24)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    fun dismiss(immediate: Boolean = false) {
        if (!isAttached) return
        if (immediate) {
            finishRemove()
            return
        }
        if (isDismissing) return
        isDismissing = true

        graph.commandPaletteEngine.cancel()
        searchInputView?.let { hideKeyboard(it) }

        val root = rootView
        val card = cardView
        if (root == null || card == null) {
            finishRemove()
            return
        }

        val dpShift = (24 * root.resources.displayMetrics.density) *
            if (activeSide == EdgeSide.RIGHT) 1f else -1f

        SpringPhysics.cancel(root, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_X)
        root.animate().alpha(0f).setDuration(130L).withEndAction { finishRemove() }.start()
        card.animate().translationX(dpShift).scaleX(0.94f).scaleY(0.94f).setDuration(130L).start()
    }

    private fun finishRemove() {
        graph.commandPaletteEngine.cancel()
        searchInputView?.let { hideKeyboard(it) }
        placeAndQrController.clear()
        clipboardQueueView.clear()
        val root = rootView
        rootView = null
        cardView = null
        searchBarView = null
        searchInputView = null
        clearBtnView = null
        resultsWrapView = null
        resultsRecyclerView = null
        dashboardScrollView = null
        qrContainerView = null
        savePlaceContainerView?.removeAllViews()
        savePlaceContainerView = null
        activeForegroundPackage = null
        searchSession = null
        isAttached = false
        isDismissing = false
        if (root != null) {
            runCatching { windowManager?.removeViewImmediate(root) }
        }
        onDismissed()
    }

    private fun copyOtpAndDismiss(anchor: View, rawCode: String) {
        OrbitUi.haptic(anchor, HapticPreset.CONFIRM)
        appContext.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("Verification Code", rawCode.trim()))
        Toast.makeText(appContext, R.string.ws_copied_otp, Toast.LENGTH_SHORT).show()
        dismiss(immediate = true)
    }

    private fun openOrbitHome() {
        dismiss(immediate = true)
        if (!OrbitAccessibilityService.goHome()) {
            graph.appLauncher.safeStartIntent(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    private fun filterHiddenResults(results: List<SearchResult>, hiddenApps: Set<String>): List<SearchResult> {
        if (hiddenApps.isEmpty()) return results
        val hiddenPkgs = hiddenApps.mapNotNullTo(HashSet(hiddenApps.size)) { key ->
            key.substringBefore('/').substringBefore('|').trim().takeIf { it.isNotEmpty() }
        }
        return results.filter { result ->
            when (result) {
                is SearchResult.AppResult -> result.entry.key.storageKey !in hiddenApps &&
                    result.entry.key.packageName !in hiddenPkgs
                is SearchResult.ShortcutResult -> result.shortcut.`package` !in hiddenPkgs
                is SearchResult.NotificationResult -> result.packageName !in hiddenPkgs
                is SearchResult.NotificationGroup -> result.packageName !in hiddenPkgs
                is SearchResult.NoteResult -> !result.note.isPrivate
                else -> true
            }
        }
    }

    private fun focusAndShowKeyboard(input: View) {
        input.requestFocus()
        input.post {
            if (!isAttached) return@post
            appContext.getSystemService(InputMethodManager::class.java)
                ?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideKeyboard(input: View) {
        runCatching {
            appContext.getSystemService(InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(input.windowToken, 0)
        }
    }
}
