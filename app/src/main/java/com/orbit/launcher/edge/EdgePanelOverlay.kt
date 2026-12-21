package com.orbit.launcher.edge

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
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
import com.orbit.launcher.apps.IconRenderStyle
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.ShareHelper
import com.orbit.launcher.core.SmartAppPredictor
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.search.ClipKind
import com.orbit.launcher.search.ClipboardItem
import com.orbit.launcher.search.InlineGhostEditText
import com.orbit.launcher.search.SearchCommandActions
import com.orbit.launcher.search.SearchResult
import com.orbit.launcher.search.SharedSearchSession
import com.orbit.launcher.smartspace.AudioOutputController
import com.orbit.launcher.smartspace.InstantPlaceCardEngine
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.smartspace.SmartspacePrioritizer
import com.orbit.launcher.smartspace.hasExternalMediaAudioConnected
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
    private var clipboardItemsContainer: LinearLayout? = null
    private var clipboardQueueBtn: TextView? = null
    private var clipboardClearBtn: TextView? = null
    private var clipboardQueueFooter: LinearLayout? = null
    private var clipboardStartQueueBtn: TextView? = null
    private var searchSession: SharedSearchSession? = null
    private var activeSide: EdgeSide = EdgeSide.RIGHT
    private var activePalette: OrbitPalette? = null
    private var activeQrBitmap: Bitmap? = null
    private var queueSelectionMode: Boolean = false
    private val selectedQueueIds = ArrayList<String>(MultiPasteQueueState.MAX_ITEMS)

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
        val density = themedCtx.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val supportsCrossWindowBlur = prefs.blurEnabled &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { windowManager.isCrossWindowBlurEnabled }.getOrDefault(false)

        val root = EdgeFlickPanelRootView(
            context = themedCtx,
            onWindowFocusGained = {
                if (isAttached && !isDismissing) {
                    graph.clipboardVault.captureFromClipboard(appContext)
                    refreshClipboardSection(themedCtx, palette, ::dp)
                }
            },
            onBackPressed = {
                val qrVisible = qrContainerView?.visibility == View.VISIBLE
                val savePlaceVisible = savePlaceContainerView?.visibility == View.VISIBLE
                val input = searchInputView
                when {
                    qrVisible -> closeQrView()
                    savePlaceVisible -> closeSavePlaceView()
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
            setPadding(dp(14), dp(10), dp(14), dp(14))
            elevation = dp(18).toFloat()
            background = OrbitUi.frostedPanelDrawable(
                palette = palette,
                radiusPx = dp(28).toFloat(),
                strokePx = dp(1),
                elevated = true,
                blurActive = supportsCrossWindowBlur
            )
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }

        // Top handle grabber + swipe-outward-to-dismiss + compact badge + close button
        val headerRow = buildHeaderRow(themedCtx, palette, activeSide, ::dp)
        card.addView(
            headerRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(8)
            }
        )

        // Inline Search / Calculator / Quick-Note Bar
        lateinit var searchBar: LinearLayout
        lateinit var searchInput: InlineGhostEditText
        lateinit var clearBtn: ImageView
        lateinit var resultsRecycler: RecyclerView
        lateinit var dashboardScroll: ScrollView

        searchInput = InlineGhostEditText(themedCtx).apply {
            hint = "Search, math, ;snippets, n note..."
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

        clearBtn = ImageView(themedCtx).apply {
            setImageDrawable(ContextCompat.getDrawable(themedCtx, R.drawable.ic_close))
            setColorFilter(palette.onSurfaceVariant)
            contentDescription = "Clear search"
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(8), dp(8), dp(8), dp(8))
            visibility = View.GONE
            setOnClickListener { searchInput.setText("") }
        }
        clearBtnView = clearBtn

        val searchIcon = ImageView(themedCtx).apply {
            setImageDrawable(ContextCompat.getDrawable(themedCtx, R.drawable.ic_search))
            setColorFilter(palette.primary)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        searchBar = LinearLayout(themedCtx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(palette.surfaceContainerHighest)
                setStroke(dp(1), OrbitUi.frostedStrokeColor(palette, subtle = true))
            }
            addView(searchIcon, LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                marginEnd = dp(8)
            })
            addView(searchInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(clearBtn, LinearLayout.LayoutParams(dp(36), dp(36)))
        }
        searchBarView = searchBar
        card.addView(
            searchBar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
        )

        resultsRecycler = RecyclerView(themedCtx).apply {
            layoutManager = LinearLayoutManager(themedCtx)
            overScrollMode = View.OVER_SCROLL_NEVER
            itemAnimator = null
            visibility = View.GONE
        }
        resultsRecyclerView = resultsRecycler

        val session = SharedSearchSession(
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
                        Toast.makeText(appContext, "Open Private Vault from Orbit Home", Toast.LENGTH_SHORT).show()
                    },
                    onManageSnippets = {
                        Toast.makeText(appContext, "Manage snippets from Orbit Home search", Toast.LENGTH_SHORT).show()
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
                        graph.appLauncher.launch(entry, sourceView = null)
                    },
                    onExecuteTimerCommand = { cmd ->
                        val msg = graph.focusTimer.execute(cmd)
                        Toast.makeText(appContext, msg, Toast.LENGTH_SHORT).show()
                        msg
                    }
                )
            )
        }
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

        // Dashboard Scroll Body
        val dashboardCol = LinearLayout(themedCtx).apply {
            orientation = LinearLayout.VERTICAL
        }

        // 1. Fresh OTP Card (when available & non-hidden)
        val freshOtp = EdgeFlickPolicy.selectFreshOtp(
            snapshot = OrbitNotificationListener.snapshot.value,
            hiddenApps = prefs.hiddenApps,
            nowMs = System.currentTimeMillis()
        )
        if (freshOtp != null && !freshOtp.otpCode.isNullOrBlank()) {
            dashboardCol.addView(
                buildOtpCard(themedCtx, palette, freshOtp.otpCode, freshOtp.appLabel, ::dp),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(10)
                }
            )
        }

        // 1b. Smart Bounce Split-Screen Nudge (when alternating between 2 apps rapidly)
        if (splitSuggestion != null) {
            buildSplitNudgeBanner(themedCtx, palette, splitSuggestion, prefs.hiddenApps, ::dp)?.let { banner ->
                dashboardCol.addView(
                    banner,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = dp(10)
                    }
                )
            }
        }

        // 2. Quick Apps Section (Pinned + Contextual Predicted)
        dashboardCol.addView(
            buildQuickAppsSection(themedCtx, palette, currentForegroundPackage, ::dp),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
        )

        // 3. Clipboard Vault Section
        val clipSection = buildClipboardSection(themedCtx, palette, ::dp)
        dashboardCol.addView(
            clipSection,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
        )

        // 3b. Quick Pin Strip (Non-private Notes & Latest Screenshot)
        buildQuickPinSection(themedCtx, palette, ::dp)?.let { quickPinSection ->
            dashboardCol.addView(
                quickPinSection,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(10)
                }
            )
        }

        // 4. Utility Footer Row
        dashboardCol.addView(
            buildUtilityFooter(
                ctx = themedCtx,
                palette = palette,
                searchInput = searchInput,
                dp = ::dp
            ),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        dashboardScroll = object : ScrollView(themedCtx) {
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

        // Bounded RecyclerView height for inline search results
        val resultsWrap = object : FrameLayout(themedCtx) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxH = dp(272)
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

        card.addView(
            resultsWrap,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        card.addView(
            dashboardScroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        card.addView(
            qrContainer,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        card.addView(
            savePlaceContainer,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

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
        val cardWidth = min(dp(348), (screenW - dp(28)).coerceAtLeast(dp(260)))
        val cardGravity = Gravity.CENTER_VERTICAL or
            if (activeSide == EdgeSide.RIGHT) Gravity.END else Gravity.START
        root.addView(
            card,
            FrameLayout.LayoutParams(cardWidth, FrameLayout.LayoutParams.WRAP_CONTENT, cardGravity).apply {
                marginStart = dp(14)
                marginEnd = dp(14)
                topMargin = dp(24)
                bottomMargin = dp(24)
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

        var windowFlags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_DIM_BEHIND
        if (supportsCrossWindowBlur) {
            windowFlags = windowFlags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        }

        val params = WindowManager.LayoutParams(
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
                blurBehindRadius = dp(24)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val enterShiftX = dp(if (activeSide == EdgeSide.RIGHT) 26 else -26).toFloat()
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

        // Capture clipboard as soon as our overlay window receives focus
        graph.clipboardVault.captureFromClipboard(appContext)
        refreshClipboardSection(themedCtx, palette, ::dp)

        ViewCompat.requestApplyInsets(root)
        SpringPhysics.animate(root, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(
            card,
            DynamicAnimation.SCALE_X,
            1f,
            dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
        SpringPhysics.animate(
            card,
            DynamicAnimation.SCALE_Y,
            1f,
            dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
        SpringPhysics.animate(
            card,
            DynamicAnimation.TRANSLATION_X,
            0f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
        return true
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

        root.animate()
            .alpha(0f)
            .setDuration(130L)
            .withEndAction { finishRemove() }
            .start()
        card.animate()
            .translationX(dpShift)
            .scaleX(0.94f)
            .scaleY(0.94f)
            .setDuration(130L)
            .start()
    }

    private fun finishRemove() {
        graph.commandPaletteEngine.cancel()
        searchInputView?.let { hideKeyboard(it) }
        qrContainerView?.removeAllViews()
        val oldQr = activeQrBitmap
        activeQrBitmap = null
        if (oldQr != null && !oldQr.isRecycled) {
            oldQr.recycle()
        }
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
        clipboardItemsContainer = null
        clipboardQueueBtn = null
        clipboardClearBtn = null
        clipboardQueueFooter = null
        clipboardStartQueueBtn = null
        queueSelectionMode = false
        selectedQueueIds.clear()
        searchSession = null
        isAttached = false
        isDismissing = false
        if (root != null) {
            runCatching { windowManager?.removeViewImmediate(root) }
        }
        onDismissed()
    }

    private fun buildHeaderRow(
        ctx: Context,
        palette: OrbitPalette,
        side: EdgeSide,
        dp: (Int) -> Int
    ): View {
        var swipeStartX = 0f
        var swipeActive = false
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(2))
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        swipeStartX = ev.rawX
                        swipeActive = true
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!swipeActive) return@setOnTouchListener false
                        val dx = ev.rawX - swipeStartX
                        val outward = if (side == EdgeSide.RIGHT) dx else -dx
                        if (outward > dp(36)) {
                            swipeActive = false
                            OrbitUi.haptic(this, HapticPreset.TICK)
                            dismiss(immediate = false)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        swipeActive = false
                        false
                    }
                    else -> false
                }
            }
        }

        val badge = TextView(ctx).apply {
            text = "ORBIT EDGE"
            textSize = 10.5f
            letterSpacing = 0.08f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.primary)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor((0x20 shl 24) or (palette.primary and 0x00FFFFFF))
            }
        }

        val pillWrap = FrameLayout(ctx)
        val pill = View(ctx).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                setColor((0x55 shl 24) or (palette.onSurfaceVariant and 0x00FFFFFF))
            }
        }
        pillWrap.addView(pill, FrameLayout.LayoutParams(dp(32), dp(4), Gravity.CENTER))

        val closeBtn = ImageView(ctx).apply {
            setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_close))
            setColorFilter(palette.onSurfaceVariant)
            contentDescription = "Close Edge Panel"
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = OrbitUi.rippleCard(0x00000000, dp(14).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TICK)
                dismiss(immediate = false)
            }
        }

        container.addView(badge, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        container.addView(pillWrap, LinearLayout.LayoutParams(0, dp(24), 1f))
        container.addView(closeBtn, LinearLayout.LayoutParams(dp(30), dp(30)))
        return container
    }

    private fun buildOtpCard(
        ctx: Context,
        palette: OrbitPalette,
        code: String,
        appLabel: String,
        dp: (Int) -> Int
    ): View {
        val spaced = EdgeFlickPolicy.formatOtpCodeSpaced(code)
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = OrbitUi.rippleCard(palette.primaryContainer, dp(18).toFloat(), palette)
            setOnClickListener {
                copyOtpAndDismiss(this, code)
            }
        }

        val icon = ImageView(ctx).apply {
            setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_lock))
            setColorFilter(palette.onPrimaryContainer)
        }
        card.addView(icon, LinearLayout.LayoutParams(dp(20), dp(20)).apply {
            marginEnd = dp(10)
        })

        val textCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        textCol.addView(TextView(ctx).apply {
            text = spaced
            textSize = 16.5f
            typeface = Typeface.MONOSPACE
            setTextColor(palette.onPrimaryContainer)
        })
        if (appLabel.isNotBlank()) {
            textCol.addView(TextView(ctx).apply {
                text = "Code from $appLabel"
                textSize = 11.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor((0xCC shl 24) or (palette.onPrimaryContainer and 0x00FFFFFF))
            })
        }
        card.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val copyChip = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor((0x24 shl 24) or (palette.onPrimaryContainer and 0x00FFFFFF))
            }
            addView(ImageView(ctx).apply {
                setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_copy))
                setColorFilter(palette.onPrimaryContainer)
            }, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(4) })
            addView(TextView(ctx).apply {
                text = "Copy"
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
            })
        }
        card.addView(copyChip)
        return card
    }

    private fun copyOtpAndDismiss(anchor: View, rawCode: String) {
        OrbitUi.haptic(anchor, HapticPreset.CONFIRM)
        appContext.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("Verification Code", rawCode.trim()))
        Toast.makeText(appContext, "Copied OTP", Toast.LENGTH_SHORT).show()
        dismiss(immediate = true)
    }

    private fun buildQuickAppsSection(
        ctx: Context,
        palette: OrbitPalette,
        currentForegroundPackage: String?,
        dp: (Int) -> Int
    ): View {
        val prefs = graph.store.prefs.value
        val allApps = graph.catalog.snapshot.value.apps
        val visibleApps = allApps.filter { it.key.storageKey !in prefs.hiddenApps }
        val predCtx = SmartAppPredictor.resolveContext(
            nowMs = System.currentTimeMillis(),
            audioConnected = graph.audioOutputSource.snapshot.value.hasExternalMediaAudioConnected()
        )
        val predResult = SmartAppPredictor.predict(
            candidates = visibleApps,
            launchCounts = graph.store.launchCounts.value,
            recentLaunches = graph.store.recentLaunches.value,
            routineStats = graph.store.routineStats.value,
            context = predCtx,
            limit = 8
        )
        val resolved = EdgeFlickPolicy.resolveQuickApps(
            allApps = allApps,
            pinnedKeys = prefs.edgeFlickPinnedApps,
            predicted = predResult.apps,
            hiddenApps = prefs.hiddenApps,
            currentForegroundPackage = currentForegroundPackage,
            limit = EdgeFlickPolicy.MAX_PINNED_APPS
        )

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        val header = TextView(ctx).apply {
            text = if (predResult.isContextual) "Apps • ${predResult.contextLabel}" else "Quick Apps"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurfaceVariant)
            setPadding(dp(2), 0, dp(2), dp(6))
        }
        container.addView(header)

        if (resolved.isEmpty()) {
            container.addView(TextView(ctx).apply {
                text = "Apps loading..."
                textSize = 12f
                setTextColor(palette.onSurfaceVariant)
            })
            return container
        }

        graph.iconPipeline.updateStyle(IconRenderStyle.from(prefs, palette))

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        resolved.forEachIndexed { index, app ->
            val tile = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(2), dp(6), dp(2), dp(6))
                background = OrbitUi.rippleCard(0x00000000, dp(14).toFloat(), palette)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    dismiss(immediate = true)
                    graph.appLauncher.launch(app, sourceView = null)
                }
            }
            val iconView = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = app.label
            }
            graph.iconPipeline.bind(iconView, app, dp(44))
            val labelView = TextView(ctx).apply {
                text = app.label
                textSize = 10.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setTextColor(palette.onSurface)
                setPadding(0, dp(4), 0, 0)
            }
            tile.addView(iconView, LinearLayout.LayoutParams(dp(44), dp(44)))
            tile.addView(labelView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            row.addView(
                tile,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index < resolved.lastIndex) marginEnd = dp(4)
                }
            )
        }
        container.addView(row)
        return container
    }

    private fun buildSplitNudgeBanner(
        ctx: Context,
        palette: OrbitPalette,
        suggestion: SplitPairSuggestion,
        hiddenApps: Set<String>,
        dp: (Int) -> Int
    ): View? {
        val hiddenPkgs = SmartspacePrioritizer.extractHiddenPackages(hiddenApps)
        if (suggestion.appAPackage in hiddenPkgs || suggestion.appBPackage in hiddenPkgs) {
            return null
        }
        val apps = graph.catalog.snapshot.value.apps
        val entryA = apps.firstOrNull {
            it.key.packageName == suggestion.appAPackage && it.key.storageKey !in hiddenApps
        } ?: return null
        val entryB = apps.firstOrNull {
            it.key.packageName == suggestion.appBPackage && it.key.storageKey !in hiddenApps
        } ?: return null

        graph.iconPipeline.updateStyle(IconRenderStyle.from(graph.store.prefs.value, palette))

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor((0x20 shl 24) or (palette.primary and 0x00FFFFFF))
                setStroke(dp(1), (0x44 shl 24) or (palette.primary and 0x00FFFFFF))
            }
        }

        val iconA = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val iconB = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        graph.iconPipeline.bind(iconA, entryA, dp(24))
        graph.iconPipeline.bind(iconB, entryB, dp(24))

        card.addView(iconA, LinearLayout.LayoutParams(dp(24), dp(24)))
        card.addView(iconB, LinearLayout.LayoutParams(dp(24), dp(24)).apply {
            marginStart = dp(4)
            marginEnd = dp(8)
        })

        card.addView(TextView(ctx).apply {
            text = "Split: ${entryA.label} + ${entryB.label}"
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        card.addView(TextView(ctx).apply {
            text = "Pair"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onPrimaryContainer)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = OrbitUi.rippleCard(palette.primaryContainer, dp(10).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.CONFIRM)
                dismiss(immediate = true)
                onLaunchSplitPair(suggestion.appAPackage, suggestion.appBPackage)
            }
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = dp(6)
        })

        card.addView(ImageView(ctx).apply {
            setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_close))
            setColorFilter(palette.onSurfaceVariant)
            contentDescription = "Dismiss split suggestion"
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(5), dp(5), dp(5), dp(5))
            background = OrbitUi.rippleCard(0x00000000, dp(10).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TICK)
                card.visibility = View.GONE
                onDismissSplitPair(suggestion.appAPackage, suggestion.appBPackage)
            }
        }, LinearLayout.LayoutParams(dp(26), dp(26)).apply {
            marginStart = dp(4)
        })

        return card
    }

    private fun buildClipboardSection(
        ctx: Context,
        palette: OrbitPalette,
        dp: (Int) -> Int
    ): View {
        val section = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(6))
        }
        val header = TextView(ctx).apply {
            text = "Clipboard"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurfaceVariant)
        }
        val queueBtn = TextView(ctx).apply {
            text = "Queue"
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TICK)
                queueSelectionMode = !queueSelectionMode
                selectedQueueIds.clear()
                refreshClipboardSection(ctx, palette, dp)
            }
        }
        clipboardQueueBtn = queueBtn

        val clearBtn = TextView(ctx).apply {
            text = "Clear"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.primary)
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = OrbitUi.rippleCard(0x00000000, dp(10).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TICK)
                queueSelectionMode = false
                selectedQueueIds.clear()
                graph.clipboardVault.clear()
                refreshClipboardSection(ctx, palette, dp)
            }
        }
        clipboardClearBtn = clearBtn

        topRow.addView(header, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        topRow.addView(queueBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            marginEnd = dp(4)
        })
        topRow.addView(clearBtn)
        section.addView(topRow)

        val itemsCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        clipboardItemsContainer = itemsCol
        section.addView(itemsCol)

        val queueFooter = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, dp(6), 0, 0)
        }
        val startQueueBtn = TextView(ctx).apply {
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener {
                val allById = graph.clipboardVault.items().associateBy { it.id }
                val ordered = selectedQueueIds.mapNotNull { allById[it] }
                if (ordered.size < 2) {
                    Toast.makeText(appContext, "Select at least 2 items for queue", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                OrbitUi.haptic(this, HapticPreset.CONFIRM)
                dismiss(immediate = true)
                onStartMultiPasteQueue(ordered)
            }
        }
        val cancelQueueBtn = TextView(ctx).apply {
            text = "Cancel"
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurfaceVariant)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(12).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TICK)
                queueSelectionMode = false
                selectedQueueIds.clear()
                refreshClipboardSection(ctx, palette, dp)
            }
        }
        queueFooter.addView(startQueueBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        queueFooter.addView(cancelQueueBtn)
        clipboardQueueFooter = queueFooter
        clipboardStartQueueBtn = startQueueBtn
        section.addView(queueFooter)

        refreshClipboardSection(ctx, palette, dp)
        return section
    }

    private fun refreshClipboardSection(
        ctx: Context,
        palette: OrbitPalette,
        dp: (Int) -> Int
    ) {
        val container = clipboardItemsContainer ?: return
        container.removeAllViews()
        val items = graph.clipboardVault.items().take(MultiPasteQueueState.MAX_ITEMS)
        if (items.size < 2) {
            queueSelectionMode = false
            selectedQueueIds.clear()
        } else {
            val validIds = items.mapTo(HashSet(items.size)) { it.id }
            selectedQueueIds.retainAll(validIds)
        }

        clipboardClearBtn?.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        clipboardQueueBtn?.apply {
            visibility = if (items.size >= 2) View.VISIBLE else View.GONE
            if (queueSelectionMode) {
                setTextColor(palette.onPrimaryContainer)
                background = OrbitUi.rippleCard(palette.primaryContainer, dp(10).toFloat(), palette)
            } else {
                setTextColor(palette.primary)
                background = OrbitUi.rippleCard((0x1C shl 24) or (palette.primary and 0x00FFFFFF), dp(10).toFloat(), palette)
            }
        }

        if (queueSelectionMode) {
            clipboardQueueFooter?.visibility = View.VISIBLE
            val ready = selectedQueueIds.size >= 2
            clipboardStartQueueBtn?.apply {
                text = if (ready) "Start Queue (${selectedQueueIds.size})" else "Select 2–5 items (${selectedQueueIds.size}/5)"
                setTextColor(if (ready) palette.onPrimaryContainer else palette.onSurfaceVariant)
                background = OrbitUi.rippleCard(
                    if (ready) palette.primaryContainer else palette.surfaceContainerHighest,
                    dp(12).toFloat(),
                    palette
                )
            }
        } else {
            clipboardQueueFooter?.visibility = View.GONE
        }

        if (items.isEmpty()) {
            container.addView(TextView(ctx).apply {
                text = "Copy text in any app to see it here"
                textSize = 12f
                setTextColor(palette.onSurfaceVariant)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor((0x66 shl 24) or (palette.surfaceContainerHighest and 0x00FFFFFF))
                }
            })
            return
        }

        val resolvedIntent = if (!queueSelectionMode && graph.store.prefs.value.clipboardIntentChipEnabled) {
            ClipboardIntentResolver.resolve(items.first(), graph.store.fxCache.value)
        } else {
            null
        }
        if (resolvedIntent != null) {
            val latestItem = items.first()
            val intentIconRes = when (resolvedIntent.action) {
                is ClipboardIntentAction.CleanAndShare -> R.drawable.ic_share
                is ClipboardIntentAction.InstantAnswer -> R.drawable.ic_sparkle
                is ClipboardIntentAction.NavigateAddress -> R.drawable.ic_north_west
                is ClipboardIntentAction.PinCode -> R.drawable.ic_pin
                is ClipboardIntentAction.ShowQr -> R.drawable.ic_qr_code
            }
            val triggerIntentAction = {
                when (val act = resolvedIntent.action) {
                    is ClipboardIntentAction.CleanAndShare -> {
                        OrbitUi.haptic(container, HapticPreset.CONFIRM)
                        graph.clipboardVault.replaceItemText(latestItem.id, act.cleanedUrl)
                        appContext.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("Cleaned URL", act.cleanedUrl))
                        dismiss(immediate = true)
                        ShareHelper.shareText(appContext, act.cleanedUrl, "Share Clean Link")
                    }
                    is ClipboardIntentAction.InstantAnswer -> {
                        OrbitUi.haptic(container, HapticPreset.CONFIRM)
                        appContext.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("Answer", act.answer))
                        Toast.makeText(appContext, "Copied ${act.answer}", Toast.LENGTH_SHORT).show()
                    }
                    is ClipboardIntentAction.NavigateAddress -> {
                        OrbitUi.haptic(container, HapticPreset.TAP)
                        dismiss(immediate = true)
                        if (!ClipboardIntentResolver.launchAddressNavigation(appContext, act.address)) {
                            Toast.makeText(appContext, "No maps app available", Toast.LENGTH_SHORT).show()
                        }
                    }
                    is ClipboardIntentAction.PinCode -> {
                        OrbitUi.haptic(container, HapticPreset.CONFIRM)
                        dismiss(immediate = true)
                        onPinText(act.label, act.code)
                    }
                    is ClipboardIntentAction.ShowQr -> {
                        OrbitUi.haptic(container, HapticPreset.TAP)
                        showQrView(
                            rawText = act.content,
                            title = if (act.isWifi) "Wi-Fi QR" else "Clipboard QR",
                            clipboardItemId = latestItem.id,
                            ctx = ctx,
                            palette = palette,
                            dp = dp
                        )
                    }
                }
            }
            val intentBanner = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(8), dp(8), dp(8))
                background = OrbitUi.rippleCard(
                    fillColor = (0x24 shl 24) or (palette.primary and 0x00FFFFFF),
                    radiusPx = dp(14).toFloat(),
                    palette = palette,
                    strokeColor = (0x55 shl 24) or (palette.primary and 0x00FFFFFF),
                    strokePx = dp(1)
                )
                setOnClickListener { triggerIntentAction() }
            }
            intentBanner.addView(ImageView(ctx).apply {
                setImageDrawable(ContextCompat.getDrawable(ctx, intentIconRes))
                setColorFilter(palette.primary)
            }, LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                marginEnd = dp(8)
            })
            val bannerTextCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
            }.apply {
                addView(TextView(ctx).apply {
                    text = resolvedIntent.title
                    textSize = 13f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.onSurface)
                })
                addView(TextView(ctx).apply {
                    text = resolvedIntent.subtitle
                    textSize = 11f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(palette.onSurfaceVariant)
                })
            }
            intentBanner.addView(bannerTextCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            })
            intentBanner.addView(TextView(ctx).apply {
                text = resolvedIntent.chipLabel
                textSize = 11f
                maxLines = 1
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
                setPadding(dp(9), dp(5), dp(9), dp(5))
                background = OrbitUi.rippleCard(palette.primaryContainer, dp(11).toFloat(), palette)
                setOnClickListener { triggerIntentAction() }
            })
            container.addView(intentBanner, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
            })
        }

        items.forEachIndexed { index, item ->
            val iconRes = when (item.kind) {
                ClipKind.LINK -> R.drawable.ic_open_in_new
                ClipKind.PHONE -> R.drawable.ic_phone
                ClipKind.CODE -> R.drawable.ic_lock
                ClipKind.TEXT -> R.drawable.ic_copy
            }
            val queueOrder = if (queueSelectionMode) selectedQueueIds.indexOf(item.id) else -1
            val rowBgColor = if (queueOrder >= 0) {
                (0x28 shl 24) or (palette.primary and 0x00FFFFFF)
            } else {
                palette.surfaceContainerHighest
            }

            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(7), dp(8), dp(7))
                background = OrbitUi.rippleCard(rowBgColor, dp(14).toFloat(), palette)
                setOnClickListener {
                    if (queueSelectionMode) {
                        OrbitUi.haptic(this, HapticPreset.TICK)
                        if (selectedQueueIds.contains(item.id)) {
                            selectedQueueIds.remove(item.id)
                        } else if (selectedQueueIds.size < MultiPasteQueueState.MAX_ITEMS) {
                            selectedQueueIds.add(item.id)
                        } else {
                            Toast.makeText(
                                appContext,
                                "Queue limit is ${MultiPasteQueueState.MAX_ITEMS} items",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        refreshClipboardSection(ctx, palette, dp)
                    } else {
                        OrbitUi.haptic(this, HapticPreset.TAP)
                        appContext.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("Clip", item.text))
                        Toast.makeText(appContext, "Copied", Toast.LENGTH_SHORT).show()
                        dismiss(immediate = true)
                    }
                }
            }

            if (queueSelectionMode) {
                val badge = TextView(ctx).apply {
                    text = if (queueOrder >= 0) "${queueOrder + 1}" else ""
                    textSize = 11f
                    gravity = Gravity.CENTER
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.onPrimaryContainer)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        if (queueOrder >= 0) {
                            setColor(palette.primaryContainer)
                        } else {
                            setColor(Color.TRANSPARENT)
                            setStroke(dp(1), palette.outlineVariant)
                        }
                    }
                }
                row.addView(badge, LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                    marginEnd = dp(8)
                })
            } else {
                row.addView(ImageView(ctx).apply {
                    setImageDrawable(ContextCompat.getDrawable(ctx, iconRes))
                    setColorFilter(palette.primary)
                }, LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                    marginEnd = dp(8)
                })
            }

            row.addView(TextView(ctx).apply {
                text = item.text.replace('\n', ' ')
                textSize = 13f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(palette.onSurface)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            if (!queueSelectionMode) {
                val cleanResult = if (item.kind == ClipKind.LINK) LinkCleaner.clean(item.text) else null
                if (cleanResult != null && cleanResult.isDirty) {
                    row.addView(TextView(ctx).apply {
                        text = "Clean"
                        textSize = 11f
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextColor(palette.onPrimaryContainer)
                        setPadding(dp(8), dp(4), dp(8), dp(4))
                        background = OrbitUi.rippleCard(palette.primaryContainer, dp(10).toFloat(), palette)
                        setOnClickListener {
                            OrbitUi.haptic(this, HapticPreset.CONFIRM)
                            graph.clipboardVault.replaceItemText(item.id, cleanResult.cleaned)
                            appContext.getSystemService(ClipboardManager::class.java)
                                ?.setPrimaryClip(ClipData.newPlainText("Cleaned URL", cleanResult.cleaned))
                            Toast.makeText(
                                appContext,
                                "Cleaned ${cleanResult.removedCount} tracker(s) & copied",
                                Toast.LENGTH_SHORT
                            ).show()
                            refreshClipboardSection(ctx, palette, dp)
                        }
                    }, LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginStart = dp(6)
                    })
                } else if (item.kind == ClipKind.LINK || item.kind == ClipKind.PHONE) {
                    val pillLabel = if (item.kind == ClipKind.LINK) "Open" else "Call"
                    row.addView(TextView(ctx).apply {
                        text = pillLabel
                        textSize = 11f
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextColor(palette.onPrimaryContainer)
                        setPadding(dp(8), dp(4), dp(8), dp(4))
                        background = OrbitUi.rippleCard(palette.primaryContainer, dp(10).toFloat(), palette)
                        setOnClickListener {
                            OrbitUi.haptic(this, HapticPreset.TAP)
                            searchSession?.executor?.handleClipTap(item)
                        }
                    }, LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginStart = dp(6)
                    })
                }

                row.addView(ImageView(ctx).apply {
                    setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_qr_code))
                    setColorFilter(palette.onSurfaceVariant)
                    contentDescription = "Show QR code"
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    setPadding(dp(5), dp(5), dp(5), dp(5))
                    background = OrbitUi.rippleCard(0x00000000, dp(10).toFloat(), palette)
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticPreset.TAP)
                        showQrView(item.text, "Clipboard QR", item.id, ctx, palette, dp)
                    }
                }, LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                    marginStart = dp(4)
                })

                row.addView(ImageView(ctx).apply {
                    setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_pin))
                    setColorFilter(palette.onSurfaceVariant)
                    contentDescription = "Pin floating card"
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    setPadding(dp(5), dp(5), dp(5), dp(5))
                    background = OrbitUi.rippleCard(0x00000000, dp(10).toFloat(), palette)
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticPreset.CONFIRM)
                        dismiss(immediate = true)
                        onPinText("Pinned Clip", item.text)
                    }
                }, LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                    marginStart = dp(2)
                })
            }

            container.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (index < items.lastIndex) bottomMargin = dp(5)
            })
        }
    }

    private fun buildQuickPinSection(
        ctx: Context,
        palette: OrbitPalette,
        dp: (Int) -> Int
    ): View? {
        val publicNotes = graph.store.notes.value
            .asSequence()
            .filter { !it.isPrivate && it.text.isNotBlank() }
            .take(3)
            .toList()
        if (!canPinScreenshot && publicNotes.isEmpty()) return null

        val section = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        section.addView(TextView(ctx).apply {
            text = "Pin Over Apps"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurfaceVariant)
            setPadding(dp(2), 0, dp(2), dp(6))
        })

        val chipsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        if (canPinScreenshot) {
            val shotChip = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(7), dp(10), dp(7))
                background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(14).toFloat(), palette)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.CONFIRM)
                    dismiss(immediate = true)
                    onPinLatestScreenshot()
                }
            }
            shotChip.addView(ImageView(ctx).apply {
                setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_image))
                setColorFilter(palette.primary)
            }, LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginEnd = dp(6) })
            shotChip.addView(TextView(ctx).apply {
                text = "Latest Screenshot"
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurface)
            })
            chipsRow.addView(shotChip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (publicNotes.isNotEmpty()) marginEnd = dp(6)
            })
        }

        publicNotes.forEachIndexed { idx, note ->
            val noteChip = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(6), dp(6), dp(6))
                background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(14).toFloat(), palette)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.CONFIRM)
                    dismiss(immediate = true)
                    onPinText(if (note.isTask) "Pinned Task" else "Pinned Note", note.text)
                }
            }
            noteChip.addView(ImageView(ctx).apply {
                setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_pin))
                setColorFilter(palette.primary)
            }, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(5) })
            noteChip.addView(TextView(ctx).apply {
                text = note.text.replace('\n', ' ')
                textSize = 12f
                maxLines = 1
                maxWidth = dp(148)
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(palette.onSurface)
            })
            noteChip.addView(ImageView(ctx).apply {
                setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_qr_code))
                setColorFilter(palette.onSurfaceVariant)
                contentDescription = "Note QR code"
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(4), dp(4), dp(4), dp(4))
                background = OrbitUi.rippleCard(0x00000000, dp(8).toFloat(), palette)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    showQrView(note.text, "Note QR", null, ctx, palette, dp)
                }
            }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginStart = dp(4) })

            chipsRow.addView(noteChip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (idx < publicNotes.lastIndex) marginEnd = dp(6)
            })
        }

        val hScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(chipsRow)
        }
        section.addView(hScroll)
        return section
    }

    private fun showQrView(
        rawText: String,
        title: String,
        clipboardItemId: String?,
        ctx: Context,
        palette: OrbitPalette,
        dp: (Int) -> Int
    ) {
        val qrBox = qrContainerView ?: return
        searchInputView?.let { hideKeyboard(it) }
        searchBarView?.visibility = View.GONE
        resultsWrapView?.visibility = View.GONE
        dashboardScrollView?.visibility = View.GONE
        qrBox.removeAllViews()
        qrBox.visibility = View.VISIBLE

        var currentText = rawText.trim()

        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(8))
        }
        headerRow.addView(TextView(ctx).apply {
            text = "$title • 100% Offline"
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        qrBox.addView(headerRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        val qrImageWrap = FrameLayout(ctx).apply {
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.WHITE)
            }
        }
        val qrImageView = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        qrImageWrap.addView(qrImageView, FrameLayout.LayoutParams(dp(196), dp(196), Gravity.CENTER))
        qrBox.addView(qrImageWrap, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(8)
        })

        val previewText = TextView(ctx).apply {
            textSize = 12f
            maxLines = 2
            gravity = Gravity.CENTER
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(palette.onSurfaceVariant)
        }
        qrBox.addView(previewText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = dp(8)
        })

        val cleanBannerBtn = TextView(ctx).apply {
            textSize = 11.5f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onPrimaryContainer)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = OrbitUi.rippleCard(palette.primaryContainer, dp(12).toFloat(), palette)
            visibility = View.GONE
        }
        qrBox.addView(cleanBannerBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(8)
        })

        fun renderQrState() {
            previewText.text = currentText
            val matrix = QrCodeEncoder.encode(currentText)
            val prevBmp = activeQrBitmap
            if (matrix != null) {
                val bmp = QrCodeEncoder.renderBitmap(matrix, dp(196))
                qrImageView.setImageBitmap(bmp)
                activeQrBitmap = bmp
                qrImageWrap.visibility = View.VISIBLE
            } else {
                qrImageView.setImageDrawable(null)
                activeQrBitmap = null
                qrImageWrap.visibility = View.GONE
                previewText.text = "Text exceeds 271-byte offline QR limit\n$currentText"
            }
            if (prevBmp != null && prevBmp != activeQrBitmap && !prevBmp.isRecycled) {
                prevBmp.recycle()
            }

            val clean = LinkCleaner.clean(currentText)
            if (clean.isDirty) {
                cleanBannerBtn.visibility = View.VISIBLE
                cleanBannerBtn.text = "Clean ${clean.removedCount} Tracker(s)"
                cleanBannerBtn.setOnClickListener {
                    OrbitUi.haptic(it, HapticPreset.CONFIRM)
                    currentText = clean.cleaned
                    if (clipboardItemId != null) {
                        graph.clipboardVault.replaceItemText(clipboardItemId, clean.cleaned)
                    }
                    appContext.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("Cleaned URL", clean.cleaned))
                    Toast.makeText(appContext, "Link cleaned & QR updated", Toast.LENGTH_SHORT).show()
                    renderQrState()
                }
            } else {
                cleanBannerBtn.visibility = View.GONE
            }
        }
        renderQrState()

        val actionRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val backBtn = TextView(ctx).apply {
            text = "Back"
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(12).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TICK)
                closeQrView()
            }
        }
        val copyBtn = TextView(ctx).apply {
            text = "Copy"
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(12).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.CONFIRM)
                appContext.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("QR Text", currentText))
                Toast.makeText(appContext, "Copied", Toast.LENGTH_SHORT).show()
            }
        }
        val pinBtn = TextView(ctx).apply {
            text = "Pin"
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onPrimaryContainer)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = OrbitUi.rippleCard(palette.primaryContainer, dp(12).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.CONFIRM)
                dismiss(immediate = true)
                onPinText("Pinned Reference", currentText)
            }
        }

        actionRow.addView(backBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        actionRow.addView(copyBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        actionRow.addView(pinBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        qrBox.addView(actionRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
    }

    private fun closeQrView() {
        val qrBox = qrContainerView ?: return
        qrBox.removeAllViews()
        qrBox.visibility = View.GONE
        val bmp = activeQrBitmap
        activeQrBitmap = null
        if (bmp != null && !bmp.isRecycled) {
            bmp.recycle()
        }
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
        activePalette?.let { pal ->
            rootView?.let { r ->
                val d = r.resources.displayMetrics.density
                refreshClipboardSection(r.context, pal) { v -> (v * d).roundToInt() }
            }
        }
    }

    private fun buildUtilityFooter(
        ctx: Context,
        palette: OrbitPalette,
        searchInput: InlineGhostEditText,
        dp: (Int) -> Int
    ): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val actions = listOf(
            Triple(R.drawable.ic_note, "Note") {
                searchInput.hint = "n Save a quick note or t task..."
                searchInput.setText("n ")
                searchInput.setSelection(searchInput.text?.length ?: 0)
                focusAndShowKeyboard(searchInput)
            },
            Triple(R.drawable.ic_sparkle, "Calc") {
                searchInput.hint = "Try 15% of 84 or 50 usd to eur"
                searchInput.setText("")
                focusAndShowKeyboard(searchInput)
            },
            Triple(R.drawable.ic_pin, "Place") {
                showSavePlaceView(activeForegroundPackage, ctx, palette, dp)
            },
            Triple(R.drawable.ic_apps, "Home") {
                openOrbitHome()
            },
            Triple(R.drawable.ic_settings, "Settings") {
                dismiss(immediate = true)
                graph.appLauncher.safeStartIntent(
                    Intent(appContext, SettingsActivity::class.java)
                        .putExtra(SettingsActivity.EXTRA_INITIAL_PAGE, "gestures")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        )

        actions.forEachIndexed { idx, (iconRes, label, onClick) ->
            val pill = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(8), dp(4), dp(8))
                background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(14).toFloat(), palette)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    onClick()
                }
            }
            pill.addView(ImageView(ctx).apply {
                setImageDrawable(ContextCompat.getDrawable(ctx, iconRes))
                setColorFilter(palette.primary)
            }, LinearLayout.LayoutParams(dp(18), dp(18)))
            pill.addView(TextView(ctx).apply {
                text = label
                textSize = 10.5f
                maxLines = 1
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurface)
                setPadding(0, dp(3), 0, 0)
            })
            row.addView(pill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx < actions.lastIndex) marginEnd = dp(5)
            })
        }
        return row
    }

    private fun showSavePlaceView(
        fgPackage: String?,
        ctx: Context,
        palette: OrbitPalette,
        dp: (Int) -> Int
    ) {
        val box = savePlaceContainerView ?: return
        searchInputView?.let { hideKeyboard(it) }
        searchBarView?.visibility = View.GONE
        resultsWrapView?.visibility = View.GONE
        dashboardScrollView?.visibility = View.GONE
        qrContainerView?.visibility = View.GONE
        box.removeAllViews()
        box.visibility = View.VISIBLE

        val cleanPkg = fgPackage?.trim()?.takeIf { it.isNotEmpty() && it != appContext.packageName }.orEmpty()
        val resolvedAppLabel = if (cleanPkg.isNotEmpty()) {
            graph.catalog.snapshot.value.apps.firstOrNull { it.key.packageName == cleanPkg }?.label
                ?: runCatching {
                    val ai = appContext.packageManager.getApplicationInfo(cleanPkg, 0)
                    appContext.packageManager.getApplicationLabel(ai).toString()
                }.getOrNull().orEmpty()
        } else {
            ""
        }
        val defaultName = resolvedAppLabel.ifBlank { "" }
        val passiveFix = InstantPlaceCardEngine.readPassiveLocation(appContext)
        val hasFine = InstantPlaceCardEngine.hasFineLocationPermission(appContext)
        var matchAnyBranch = graph.store.prefs.value.onlineFeaturesEnabled

        // Header row with title + Back button
        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(8))
        }
        headerRow.addView(TextView(ctx).apply {
            text = "Save Instant Place"
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(TextView(ctx).apply {
            text = "Back"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(10).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TICK)
                closeSavePlaceView()
            }
        })
        box.addView(headerRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        val maxBodyH = (ctx.resources.displayMetrics.heightPixels * 0.54f).roundToInt()
        val bodyScroll = object : ScrollView(ctx) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val mode = MeasureSpec.getMode(heightMeasureSpec)
                val size = MeasureSpec.getSize(heightMeasureSpec)
                val cappedH = if (mode == MeasureSpec.UNSPECIFIED) maxBodyH else min(size, maxBodyH)
                super.onMeasure(
                    widthMeasureSpec,
                    MeasureSpec.makeMeasureSpec(cappedH, MeasureSpec.AT_MOST)
                )
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val bodyCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        bodyScroll.addView(bodyCol, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ))
        box.addView(bodyScroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        // Editable place name
        val nameInput = EditText(ctx).apply {
            setText(defaultName)
            hint = "Place name (e.g. Costco)"
            textSize = 14f
            maxLines = 1
            isSingleLine = true
            setTextColor(palette.onSurface)
            setHintTextColor(palette.onSurfaceVariant)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(palette.surfaceContainerHighest)
                setStroke(dp(1), OrbitUi.frostedStrokeColor(palette, subtle = true))
            }
        }
        bodyCol.addView(nameInput, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) })

        // Location status + Any Branch toggle row
        val statusRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(8))
        }
        val locStatusText = when {
            passiveFix != null && hasFine -> "Current location ready (350m)"
            passiveFix != null -> "Current location ready (1500m)"
            else -> "No location fix yet — Maps/Any Branch"
        }
        statusRow.addView(TextView(ctx).apply {
            text = locStatusText
            textSize = 11f
            setTextColor(palette.onSurfaceVariant)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })

        val anyBranchChip = TextView(ctx).apply {
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(9), dp(5), dp(9), dp(5))
        }
        fun renderAnyBranchChip() {
            anyBranchChip.text = if (matchAnyBranch) "Any Branch: ON" else "Any Branch: OFF"
            anyBranchChip.setTextColor(if (matchAnyBranch) palette.onPrimaryContainer else palette.onSurfaceVariant)
            anyBranchChip.background = OrbitUi.rippleCard(
                if (matchAnyBranch) palette.primaryContainer else palette.surfaceContainerHighest,
                dp(10).toFloat(),
                palette
            )
        }
        renderAnyBranchChip()
        anyBranchChip.setOnClickListener {
            OrbitUi.haptic(it, HapticPreset.TICK)
            matchAnyBranch = !matchAnyBranch
            renderAnyBranchChip()
        }
        statusRow.addView(anyBranchChip)
        bodyCol.addView(statusRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        fun currentPlaceName(): String {
            val typed = nameInput.text?.toString()?.trim().orEmpty()
            return typed.ifBlank { defaultName.ifBlank { cleanPkg.ifBlank { "My Place" } } }
        }

        fun buildActionOptionRow(
            iconRes: Int,
            title: String,
            subtitle: String,
            highlight: Boolean = false,
            onClick: () -> Unit
        ): View {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = OrbitUi.rippleCard(
                    if (highlight) palette.primaryContainer else palette.surfaceContainerHighest,
                    dp(14).toFloat(),
                    palette
                )
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.CONFIRM)
                    onClick()
                }
            }
            val fgColor = if (highlight) palette.onPrimaryContainer else palette.onSurface
            val subColor = if (highlight) palette.onPrimaryContainer else palette.onSurfaceVariant
            row.addView(ImageView(ctx).apply {
                setImageDrawable(ContextCompat.getDrawable(ctx, iconRes))
                setColorFilter(if (highlight) palette.onPrimaryContainer else palette.primary)
            }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(10) })
            val textCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            textCol.addView(TextView(ctx).apply {
                text = title
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(fgColor)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            textCol.addView(TextView(ctx).apply {
                text = subtitle
                textSize = 11f
                setTextColor(subColor)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            return row
        }

        // If a card already exists for this app or name and we have a passive fix, offer 1-tap Add Branch
        val existingCard = InstantPlaceCardEngine.findExistingCardForQuickSave(
            cards = graph.store.placeCards.value,
            targetPackage = cleanPkg,
            placeName = defaultName
        )
        if (existingCard != null && passiveFix != null) {
            bodyCol.addView(
                buildActionOptionRow(
                    iconRes = R.drawable.ic_pin,
                    title = "+ Add this location as another branch",
                    subtitle = "Adds current pin to \"${existingCard.name}\"",
                    highlight = true
                ) {
                    dismiss(immediate = true)
                    onAddPlaceBranchHere(existingCard.id)
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            )
        }

        // Option 1: Capture QR / Pass directly from screen (no Gallery clutter)
        bodyCol.addView(
            buildActionOptionRow(
                iconRes = R.drawable.ic_qr_code,
                title = "Capture QR / Pass on Screen",
                subtitle = "Saves current screen offline • No Google Photos clutter",
                highlight = existingCard == null
            ) {
                val chosenName = currentPlaceName()
                dismiss(immediate = true)
                onSavePlaceCaptureScreen(chosenName, cleanPkg, matchAnyBranch)
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        )

        // Option 2: Foreground app shortcuts (if any)
        if (cleanPkg.isNotEmpty()) {
            val shortcuts = loadForegroundAppShortcuts(cleanPkg)
            shortcuts.forEach { sc ->
                val scLabel = (sc.shortLabel ?: sc.longLabel)?.toString()?.trim()
                    .orEmpty()
                    .ifBlank { sc.id }
                bodyCol.addView(
                    buildActionOptionRow(
                        iconRes = R.drawable.ic_sparkle,
                        title = "Shortcut: $scLabel",
                        subtitle = "Jumps directly via ${resolvedAppLabel.ifBlank { cleanPkg }} shortcut"
                    ) {
                        val chosenName = currentPlaceName()
                        dismiss(immediate = true)
                        onSavePlaceAppOrShortcut(chosenName, cleanPkg, sc.id, scLabel, matchAnyBranch)
                    },
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                )
            }

            // Option 3: Open foreground app
            bodyCol.addView(
                buildActionOptionRow(
                    iconRes = R.drawable.ic_apps,
                    title = "Open ${resolvedAppLabel.ifBlank { cleanPkg }}",
                    subtitle = "1-tap launch whenever you're nearby"
                ) {
                    val chosenName = currentPlaceName()
                    dismiss(immediate = true)
                    onSavePlaceAppOrShortcut(chosenName, cleanPkg, "", "", matchAnyBranch)
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(4) }
            )
        }
    }

    private fun closeSavePlaceView() {
        val box = savePlaceContainerView ?: return
        box.removeAllViews()
        box.visibility = View.GONE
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
    }

    private fun loadForegroundAppShortcuts(packageName: String): List<ShortcutInfo> {
        val la = appContext.getSystemService(LauncherApps::class.java) ?: return emptyList()
        if (!la.hasShortcutHostPermission()) return emptyList()
        val query = LauncherApps.ShortcutQuery().apply {
            setPackage(packageName)
            setQueryFlags(
                LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC
            )
        }
        return runCatching {
            la.getShortcuts(query, Process.myUserHandle()).orEmpty().take(3)
        }.getOrDefault(emptyList())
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
