package com.orbit.launcher.search

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.util.AttributeSet
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.AppLauncher
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.workspace.IconTileView
import kotlin.math.roundToInt

/**
 * Hardware-blurred Raycast-style Command Palette overlay.
 * Thumb-comfortable bottom input bar with results growing cleanly above it.
 */
class CommandPaletteOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val scrim = View(context)
    private val container = LinearLayout(context)
    private val resultsList = RecyclerView(context)
    private val recentCard = LinearLayout(context)
    private val recentHeader = TextView(context)
    private val recentRow = LinearLayout(context)
    private val clipsCard = LinearLayout(context)
    private val clipsHeader = TextView(context)
    private val clipsClearBtn = TextView(context)
    private val clipsScroll = HorizontalScrollView(context)
    private val clipsRow = LinearLayout(context)
    private val inputBar = LinearLayout(context)
    private val searchIcon = ImageView(context)
    private val inputField = InlineGhostEditText(context)
    private val clearBtn = ImageView(context)

    private var engine: CommandPaletteEngine? = null
    private var appLauncher: AppLauncher? = null
    private var iconPipeline: IconPipeline? = null
    private var quickCaptureStore: QuickCaptureStore? = null
    private var appCatalog: AppCatalog? = null
    private var clipboardVault: ClipboardVault? = null
    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var prefs: OrbitPrefs = OrbitPrefs()

    private var currentResults: List<SearchResult> = emptyList()
    private val expandedNotifGroups = HashSet<String>()
    private var lastRenderedQuery: String = ""
    private var lastInlineCompletion: String? = null
    private var closing = false
    private val stripTilePool = ArrayList<IconTileView>(4)
    var onBlurProgress: ((Float) -> Unit)? = null
    var onClosed: (() -> Unit)? = null
    var onOpenAudioOutput: (() -> Unit)? = null
    var onSelectFocusMode: ((FocusMode) -> Unit)? = null
    var onCycleFocusMode: (() -> Unit)? = null
    var onToggleEditMode: (() -> Unit)? = null
    var onJumpToPage: ((Int) -> Unit)? = null
    var onOpenFeed: (() -> Unit)? = null
    var onOpenDrawer: (() -> Unit)? = null
    var onOpenPrivateVault: (() -> Unit)? = null
    var onManageSnippets: (() -> Unit)? = null
    var onPinShortcut: ((android.content.pm.ShortcutInfo) -> Unit)? = null
    var onSaveClipToNote: ((String) -> Unit)? = null
    var onLaunchApp: ((AppEntry, View) -> Unit)? = null

    val isOpen: Boolean get() = visibility == VISIBLE && !closing

    private val executor = CommandPaletteExecutor(
        context = context,
        appLauncherProvider = { appLauncher },
        quickCaptureStoreProvider = { quickCaptureStore },
        appCatalogProvider = { appCatalog },
        onClose = { close() },
        onToggleNotificationGroup = { groupId ->
            toggleNotificationGroup(groupId, adapter.indexOf(groupId))
        },
        onOpenAudioOutputProvider = { onOpenAudioOutput },
        onSelectFocusModeProvider = { onSelectFocusMode },
        onCycleFocusModeProvider = { onCycleFocusMode },
        onToggleEditModeProvider = { onToggleEditMode },
        onJumpToPageProvider = { onJumpToPage },
        onOpenFeedProvider = { onOpenFeed },
        onOpenDrawerProvider = { onOpenDrawer },
        onOpenPrivateVaultProvider = { onOpenPrivateVault },
        onManageSnippetsProvider = { onManageSnippets },
        onLaunchAppProvider = { onLaunchApp }
    )

    private val adapter: CommandPaletteAdapter = CommandPaletteAdapter(
        paletteProvider = { palette },
        iconPipelineProvider = { iconPipeline },
        findAppByPackage = { pkg, userSerial -> executor.findAppByPackage(pkg, userSerial) },
        isGroupExpanded = { it in expandedNotifGroups },
        onResultClick = { item, anchor -> executor.executeResult(item, anchor) },
        onToggleNotificationGroup = { groupId, position -> toggleNotificationGroup(groupId, position) },
        onExpandedNotificationClick = { entry, groupDismissKeys ->
            executor.executeExpandedNotification(entry, groupDismissKeys)
        },
        onPinShortcutResult = { result ->
            onPinShortcut?.invoke(result.shortcut)
            close()
        },
        onFillSuggestion = { suggestion ->
            val current = inputField.text?.toString().orEmpty()
            val filled = if (current.trimStart().startsWith("?")) "? $suggestion" else suggestion
            inputField.setText(filled)
            inputField.setSelection(filled.length)
            inputField.requestFocus()
        }
    )

    init {
        visibility = GONE
        isClickable = true
        isFocusable = true

        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        scrim.setOnClickListener { close() }

        container.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            setPadding(dp(14), dp(48), dp(14), dp(16))
            setOnClickListener { close() }
        }

        resultsList.apply {
            layoutManager = LinearLayoutManager(context).apply {
                reverseLayout = true
                stackFromEnd = false
            }
            adapter = this@CommandPaletteOverlay.adapter
            itemAnimator = null
            overScrollMode = OVER_SCROLL_NEVER
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(10))
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                        context.getSystemService(InputMethodManager::class.java)
                            ?.hideSoftInputFromWindow(inputField.windowToken, 0)
                    }
                }
            })
        }
        container.addView(
            resultsList,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                bottomMargin = dp(10)
            }
        )

        recentCard.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setPadding(dp(14), dp(12), dp(14), dp(10))
            visibility = GONE
        }
        recentHeader.apply {
            text = "Recent Apps"
            textSize = 12f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        recentRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        recentCard.addView(
            recentHeader,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
                marginStart = dp(4)
            }
        )
        recentCard.addView(recentRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        container.addView(
            recentCard,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        )

        clipsCard.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setPadding(dp(14), dp(10), dp(14), dp(10))
            visibility = GONE
        }
        val clipsTopRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        clipsHeader.apply {
            text = "Clipboard Vault"
            textSize = 12f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        clipsClearBtn.apply {
            text = "Clear"
            textSize = 11.5f
            gravity = Gravity.CENTER
            isDuplicateParentStateEnabled = true
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        val clipsClearWrap = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            contentDescription = "Clear clipboard vault"
            setOnClickListener {
                clipboardVault?.clear()
                renderClipsStrip(visible = false)
            }
            addView(
                clipsClearBtn,
                FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            )
        }
        clipsTopRow.addView(clipsHeader, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        clipsTopRow.addView(clipsClearWrap, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
        clipsScroll.apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
        }
        clipsRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        clipsScroll.addView(clipsRow)
        clipsCard.addView(clipsTopRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(6)
        })
        clipsCard.addView(clipsScroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        container.addView(
            clipsCard,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        )

        inputBar.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(12), dp(10))
        }
        searchIcon.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_search))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(10) }
        }
        inputField.apply {
            hint = context.getString(R.string.search_hint)
            background = null
            textSize = 16f
            maxLines = 1
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_GO ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                ) {
                    CommandPaletteExecutor.selectPrimaryGoResult(currentResults)?.let {
                        executor.executeResult(it, inputBar)
                    }
                    true
                } else false
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    val q = s?.toString().orEmpty()
                    clearBtn.visibility = if (q.isEmpty()) GONE else VISIBLE
                    engine?.search(q) { results ->
                        renderResults(q, results)
                    }
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        clearBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_close))
            contentDescription = "Clear search query"
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            visibility = GONE
            setOnClickListener { inputField.setText("") }
        }

        inputBar.addView(searchIcon)
        inputBar.addView(inputField, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        inputBar.addView(clearBtn)
        container.addView(inputBar, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        addView(container, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            container.setPadding(dp(14), bars.top + dp(6), dp(14), maxOf(ime, bars.bottom) + dp(10))
            insets
        }

        applyTheme(palette, prefs)
    }

    fun attach(
        engine: CommandPaletteEngine,
        appLauncher: AppLauncher,
        iconPipeline: IconPipeline,
        quickCaptureStore: QuickCaptureStore,
        appCatalog: AppCatalog? = null,
        clipboardVault: ClipboardVault? = null
    ) {
        this.engine = engine
        this.appLauncher = appLauncher
        this.iconPipeline = iconPipeline
        this.quickCaptureStore = quickCaptureStore
        this.appCatalog = appCatalog
        this.clipboardVault = clipboardVault
    }

    fun applyTheme(palette: OrbitPalette, prefs: OrbitPrefs) {
        this.palette = palette
        this.prefs = prefs
        scrim.setBackgroundColor(if (palette.isNightMode) 0x92080A0F.toInt() else 0x80EDF0F7.toInt())
        inputBar.background = OrbitUi.frostedPanelDrawable(
            palette = palette,
            radiusPx = dp(28).toFloat(),
            strokePx = dp(1),
            elevated = true,
            blurActive = prefs.blurEnabled
        )
        recentCard.background = OrbitUi.frostedPanelDrawable(
            palette = palette,
            radiusPx = dp(24).toFloat(),
            strokePx = dp(1),
            elevated = false,
            blurActive = prefs.blurEnabled
        )
        clipsCard.background = OrbitUi.frostedPanelDrawable(
            palette = palette,
            radiusPx = dp(22).toFloat(),
            strokePx = dp(1),
            elevated = false,
            blurActive = prefs.blurEnabled
        )
        recentHeader.setTextColor(palette.onSurfaceVariant)
        clipsHeader.setTextColor(palette.onSurfaceVariant)
        clipsClearBtn.setTextColor(palette.primary)
        clipsClearBtn.background = OrbitUi.rippleCard(0x00000000, dp(10).toFloat(), palette)
        searchIcon.setColorFilter(palette.primary)
        clearBtn.setColorFilter(palette.onSurfaceVariant)
        inputField.setTextColor(palette.onSurface)
        inputField.setHintTextColor(palette.onSurfaceVariant)
        inputField.setGhostColor((0x84 shl 24) or (palette.onSurfaceVariant and 0x00FFFFFF))
        if (isOpen) {
            if (adapter.itemCount > 0) {
                adapter.notifyDataSetChanged()
            }
            renderResults(inputField.text?.toString().orEmpty(), currentResults)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val maxContentW = dp(600)
        val lp = container.layoutParams as? LayoutParams ?: return
        val desiredW = if (w > maxContentW) maxContentW else LayoutParams.MATCH_PARENT
        if (lp.width != desiredW) {
            lp.width = desiredW
            lp.gravity = Gravity.CENTER_HORIZONTAL
            container.layoutParams = lp
        }
    }

    fun open(initialQuery: String = "") {
        PlatformCapabilities.requestHighRefreshRate(this)
        SystemCommands.ensureTorchObserver(context)
        val wasClosing = closing
        closing = false
        scrim.isClickable = true
        expandedNotifGroups.clear()
        lastRenderedQuery = ""
        lastInlineCompletion = null
        inputField.setGhostSuffix(null)
        if (visibility != VISIBLE || wasClosing) {
            if (visibility != VISIBLE) {
                visibility = VISIBLE
                alpha = 0f
                container.scaleX = 1f
                container.scaleY = 1f
                container.translationX = 0f
                container.translationY = dp(40).toFloat()
            }
            SpringPhysics.animate(
                this,
                DynamicAnimation.ALPHA,
                1f,
                stiffness = SpringForce.STIFFNESS_MEDIUM,
                onUpdate = { v -> if (!closing) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) }
            )
            SpringPhysics.animate(
                container,
                DynamicAnimation.TRANSLATION_Y,
                0f,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = SpringForce.STIFFNESS_MEDIUM,
                onEnd = { PlatformCapabilities.clearRefreshRateHint(this) }
            )
        }
        inputField.setText(initialQuery)
        inputField.setSelection(initialQuery.length)
        inputField.requestFocus()
        engine?.search(initialQuery) { results ->
            renderResults(initialQuery, results)
        }
        post {
            if (!isOpen) return@post
            context.getSystemService(InputMethodManager::class.java)
                ?.showSoftInput(inputField, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun renderResults(query: String, results: List<SearchResult>) {
        if (query != lastRenderedQuery) {
            expandedNotifGroups.clear()
            lastRenderedQuery = query
        }
        currentResults = results
        val pipeline = iconPipeline
        if (query.isBlank()) {
            lastInlineCompletion = null
            inputField.setGhostSuffix(null)
            val recentApps = results.filterIsInstance<SearchResult.AppResult>().take(4)
            adapter.submit(emptyList())
            resultsList.visibility = INVISIBLE
            bindAppsStripCard(title = "Recent Apps", apps = recentApps, pipeline = pipeline)
            renderClipsStrip(visible = true)
        } else {
            val rawInput = inputField.text?.toString().orEmpty()
            val suffix = InlineCompletionResolver.resolveSuffix(
                rawInput = rawInput,
                results = results,
                previousFullCompletion = lastInlineCompletion
            )
            lastInlineCompletion = if (suffix != null) rawInput + suffix else null
            inputField.setGhostSuffix(suffix)
            renderClipsStrip(visible = false)
            val appHits = results.filterIsInstance<SearchResult.AppResult>().take(4)
            val otherHits = results.filterNot { it is SearchResult.AppResult }
            bindAppsStripCard(title = "Apps", apps = appHits, pipeline = pipeline)
            if (otherHits.isEmpty()) {
                adapter.submit(emptyList())
                resultsList.visibility = INVISIBLE
            } else {
                resultsList.visibility = VISIBLE
                adapter.submit(otherHits)
                resultsList.scrollToPosition(0)
            }
        }
    }

    private fun bindAppsStripCard(
        title: String,
        apps: List<SearchResult.AppResult>,
        pipeline: IconPipeline?
    ) {
        if (apps.isEmpty()) {
            recentCard.visibility = GONE
            recentRow.removeAllViews()
            return
        }
        recentHeader.text = title
        recentCard.visibility = VISIBLE
        while (stripTilePool.size < apps.size) {
            stripTilePool += IconTileView(context)
        }
        recentRow.removeAllViews()
        apps.forEachIndexed { idx, item ->
            val tile = stripTilePool[idx]
            if (pipeline != null) {
                tile.bindApp(
                    entry = item.entry,
                    iconPipeline = pipeline,
                    palette = palette,
                    prefs = prefs,
                    badgeCount = 0,
                    hasPopupWidget = false,
                    showLabel = true,
                    iconSizeDp = 52,
                    onSurfaceLabel = true
                )
            }
            tile.onClick = { executor.executeResult(item, tile) }
            recentRow.addView(tile, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun renderClipsStrip(visible: Boolean) {
        clipsRow.removeAllViews()
        val items = if (visible) clipboardVault?.items().orEmpty() else emptyList()
        if (items.isEmpty()) {
            clipsCard.visibility = GONE
            return
        }
        clipsCard.visibility = VISIBLE
        items.forEachIndexed { idx, clip ->
            val tag = when (clip.kind) {
                ClipKind.LINK -> "Link"
                ClipKind.PHONE -> "Call"
                ClipKind.CODE -> "Code"
                ClipKind.TEXT -> "Clip"
            }
            val preview = if (clip.text.length > 26) clip.text.take(25) + "…" else clip.text
            val chip = TextView(context).apply {
                text = "$tag · $preview"
                textSize = 12.5f
                maxLines = 1
                setPadding(dp(12), dp(7), dp(12), dp(7))
                background = OrbitUi.rippleCard(
                    fillColor = if (clip.kind == ClipKind.TEXT) palette.surfaceContainerHighest else palette.primaryContainer,
                    radiusPx = dp(16).toFloat(),
                    palette = palette
                )
                setTextColor(
                    if (clip.kind == ClipKind.TEXT) palette.onSurface else palette.onPrimaryContainer
                )
                setOnClickListener { executor.handleClipTap(clip) }
                setOnLongClickListener {
                    onSaveClipToNote?.invoke(clip.text)
                    Toast.makeText(context, "Saved clip to Quick Notes", Toast.LENGTH_SHORT).show()
                    true
                }
            }
            clipsRow.addView(chip, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                if (idx < items.lastIndex) marginEnd = dp(8)
            })
        }
    }

    fun close() {
        if (visibility != VISIBLE || closing) return
        closing = true
        scrim.isClickable = false
        engine?.cancel()
        expandedNotifGroups.clear()
        lastRenderedQuery = ""
        lastInlineCompletion = null
        inputField.setGhostSuffix(null)
        inputField.clearFocus()
        context.getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(inputField.windowToken, 0)
        PlatformCapabilities.requestHighRefreshRate(this)
        SpringPhysics.animate(
            container,
            DynamicAnimation.TRANSLATION_Y,
            dp(36).toFloat(),
            stiffness = SpringForce.STIFFNESS_HIGH
        )
        SpringPhysics.animate(
            this,
            DynamicAnimation.ALPHA,
            0f,
            stiffness = SpringForce.STIFFNESS_HIGH,
            onUpdate = { v -> if (closing) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) },
            onEnd = { canceled ->
                PlatformCapabilities.clearRefreshRateHint(this)
                if (canceled || !closing) return@animate
                closing = false
                visibility = GONE
                alpha = 1f
                container.scaleX = 1f
                container.scaleY = 1f
                container.translationX = 0f
                container.translationY = 0f
                onBlurProgress?.invoke(0f)
                onClosed?.invoke()
            }
        )
    }

    fun finishCloseImmediate() {
        if (!closing) return
        SpringPhysics.cancel(this, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(container, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(container, DynamicAnimation.TRANSLATION_Y)
        SpringPhysics.cancel(container, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(container, DynamicAnimation.SCALE_Y)
        PlatformCapabilities.clearRefreshRateHint(this)
        closing = false
        visibility = GONE
        alpha = 1f
        container.scaleX = 1f
        container.scaleY = 1f
        container.translationX = 0f
        container.translationY = 0f
        onBlurProgress?.invoke(0f)
        onClosed?.invoke()
    }

    fun onPredictiveBackStart() {
        if (!isOpen) return
        PlatformCapabilities.requestHighRefreshRate(this)
        SpringPhysics.cancel(this, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(container, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(container, DynamicAnimation.TRANSLATION_Y)
        SpringPhysics.cancel(container, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(container, DynamicAnimation.SCALE_Y)
    }

    fun onPredictiveBackProgress(progress: Float, fromLeftEdge: Boolean) {
        if (!isOpen) return
        val p = progress.coerceIn(0f, 1f)
        val scale = 1f - 0.08f * p
        val dir = if (fromLeftEdge) 1f else -1f
        container.scaleX = scale
        container.scaleY = scale
        container.translationX = dir * dp(24) * p
        container.translationY = dp(24) * p
        val nextAlpha = (1f - 0.38f * p).coerceIn(0.4f, 1f)
        alpha = nextAlpha
        onBlurProgress?.invoke(nextAlpha)
    }

    fun onPredictiveBackCancel() {
        if (!isOpen) return
        SpringPhysics.animate(
            this,
            DynamicAnimation.ALPHA,
            1f,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onUpdate = { v -> if (!closing) onBlurProgress?.invoke(v.coerceIn(0f, 1f)) }
        )
        SpringPhysics.animate(container, DynamicAnimation.SCALE_X, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(container, DynamicAnimation.SCALE_Y, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(container, DynamicAnimation.TRANSLATION_X, 0f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(
            container,
            DynamicAnimation.TRANSLATION_Y,
            0f,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onEnd = { PlatformCapabilities.clearRefreshRateHint(this) }
        )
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
            adapter.notifyItemChanged(position)
            if (expanded) {
                resultsList.post { resultsList.scrollToPosition(position) }
            }
        } else {
            adapter.notifyDataSetChanged()
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()
}
