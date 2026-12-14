package com.orbit.launcher.search

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.AlarmClock
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.AttributeSet
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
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
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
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
import com.orbit.launcher.core.PendingIntentHelper
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.smartspace.OrbitNotificationListener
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
    private val inputField = EditText(context)
    private val clearBtn = ImageView(context)

    private val adapter = PaletteAdapter()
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
    private var closing = false
    private val stripTilePool = ArrayList<IconTileView>(4)
    var onBlurProgress: ((Float) -> Unit)? = null
    var onClosed: (() -> Unit)? = null
    var onOpenAudioOutput: (() -> Unit)? = null
    var onSelectFocusMode: ((FocusMode) -> Unit)? = null
    var onSaveClipToNote: ((String) -> Unit)? = null
    var onLaunchApp: ((AppEntry, View) -> Unit)? = null

    val isOpen: Boolean get() = visibility == VISIBLE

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
            setPadding(dp(8), dp(2), dp(8), dp(2))
            setOnClickListener {
                clipboardVault?.clear()
                renderClipsStrip(visible = false)
            }
        }
        clipsTopRow.addView(clipsHeader, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        clipsTopRow.addView(clipsClearBtn)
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
                    primaryGoResult()?.let { executeResult(it, inputBar) }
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
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
            setPadding(dp(4), dp(4), dp(4), dp(4))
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
        adapter.notifyDataSetChanged()
        if (isOpen) {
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
        closing = false
        expandedNotifGroups.clear()
        lastRenderedQuery = ""
        if (visibility != VISIBLE) {
            visibility = VISIBLE
            alpha = 0f
            container.scaleX = 1f
            container.scaleY = 1f
            container.translationX = 0f
            container.translationY = dp(40).toFloat()
            SpringPhysics.animate(this, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
            SpringPhysics.animate(
                container,
                DynamicAnimation.TRANSLATION_Y,
                0f,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = SpringForce.STIFFNESS_MEDIUM,
                onEnd = { PlatformCapabilities.clearRefreshRateHint(this) }
            )
            onBlurProgress?.invoke(1f)
        }
        inputField.setText(initialQuery)
        inputField.setSelection(initialQuery.length)
        inputField.requestFocus()
        engine?.search(initialQuery) { results ->
            renderResults(initialQuery, results)
        }
        post {
            context.getSystemService(InputMethodManager::class.java)
                ?.showSoftInput(inputField, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun primaryGoResult(): SearchResult? {
        val instant = currentResults.firstOrNull { it.sectionRank == 0 }
        if (instant != null) return instant
        return currentResults.firstOrNull { it is SearchResult.AppResult }
            ?: currentResults.firstOrNull()
    }

    private fun renderResults(query: String, results: List<SearchResult>) {
        if (query != lastRenderedQuery) {
            expandedNotifGroups.clear()
            lastRenderedQuery = query
        }
        currentResults = results
        val pipeline = iconPipeline
        if (query.isBlank()) {
            val recentApps = results.filterIsInstance<SearchResult.AppResult>().take(4)
            adapter.submit(emptyList())
            resultsList.visibility = INVISIBLE
            bindAppsStripCard(title = "Recent Apps", apps = recentApps, pipeline = pipeline)
            renderClipsStrip(visible = true)
        } else {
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
            tile.onClick = { executeResult(item, tile) }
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
                setOnClickListener { handleClipTap(clip) }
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

    private fun handleClipTap(clip: ClipboardItem) {
        when (clip.kind) {
            ClipKind.LINK -> {
                val url = if (clip.text.startsWith("http", ignoreCase = true)) clip.text else "https://${clip.text}"
                appLauncher?.safeStartIntent(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                close()
            }
            ClipKind.PHONE -> {
                appLauncher?.safeStartIntent(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(clip.text)}")))
                close()
            }
            ClipKind.CODE, ClipKind.TEXT -> {
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Clip", clip.text))
                Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                close()
            }
        }
    }

    fun close() {
        if (visibility != VISIBLE || closing) return
        closing = true
        engine?.cancel()
        expandedNotifGroups.clear()
        lastRenderedQuery = ""
        context.getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(inputField.windowToken, 0)
        PlatformCapabilities.requestHighRefreshRate(this)
        onBlurProgress?.invoke(0f)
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
            onEnd = {
                PlatformCapabilities.clearRefreshRateHint(this)
                if (!closing) return@animate
                closing = false
                visibility = GONE
                alpha = 1f
                container.scaleX = 1f
                container.scaleY = 1f
                container.translationX = 0f
                container.translationY = 0f
                onClosed?.invoke()
            }
        )
    }

    fun onPredictiveBackStart() {
        if (!isOpen) return
        PlatformCapabilities.requestHighRefreshRate(this)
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
        alpha = (1f - 0.42f * p).coerceIn(0.35f, 1f)
        onBlurProgress?.invoke((1f - 0.65f * p).coerceIn(0.25f, 1f))
    }

    fun onPredictiveBackCancel() {
        if (!isOpen) return
        onBlurProgress?.invoke(1f)
        SpringPhysics.animate(this, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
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

    private fun executeResult(item: SearchResult, anchor: View) {
        when (item) {
            is SearchResult.Calculation -> {
                val cm = context.getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("Calculation", item.formattedResult))
                Toast.makeText(context, "Copied ${item.formattedResult}", Toast.LENGTH_SHORT).show()
                close()
            }
            is SearchResult.TimerAction -> {
                val intent = if (item.isTimer) {
                    Intent(AlarmClock.ACTION_SET_TIMER).apply {
                        putExtra(AlarmClock.EXTRA_LENGTH, item.durationSeconds)
                        putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    }
                } else {
                    Intent(AlarmClock.ACTION_SET_ALARM).apply {
                        putExtra(AlarmClock.EXTRA_HOUR, item.hour24)
                        putExtra(AlarmClock.EXTRA_MINUTES, item.minute)
                    }
                }
                appLauncher?.safeStartIntent(intent)
                close()
            }
            is SearchResult.QuickCaptureAction -> {
                quickCaptureStore?.commitCapture(item)
                Toast.makeText(
                    context,
                    if (item.isTask) "Task saved" else "Note saved",
                    Toast.LENGTH_SHORT
                ).show()
                close()
            }
            is SearchResult.SystemCommand -> {
                when (item.commandId) {
                    "audio_output" -> onOpenAudioOutput?.invoke() ?: SystemCommands.execute(context, item.commandId)
                    "focus_all" -> onSelectFocusMode?.invoke(FocusMode.ALL)
                    "focus_work" -> onSelectFocusMode?.invoke(FocusMode.WORK)
                    "focus_personal" -> onSelectFocusMode?.invoke(FocusMode.PERSONAL)
                    "focus_evening" -> onSelectFocusMode?.invoke(FocusMode.EVENING)
                    else -> SystemCommands.execute(context, item.commandId)
                }
                close()
            }
            is SearchResult.AppResult -> {
                val launchHandler = onLaunchApp
                if (launchHandler != null) {
                    close()
                    launchHandler(item.entry, anchor)
                } else {
                    appLauncher?.launch(item.entry, anchor)
                    close()
                }
            }
            is SearchResult.ShortcutResult -> {
                appLauncher?.launchShortcut(item.shortcut, anchor)
                findAppByPackage(item.shortcut.`package`)?.let { appLauncher?.recordLaunch(it) }
                close()
            }
            is SearchResult.NotificationResult -> {
                val launched = PendingIntentHelper.sendOrLaunchPackage(context, item.contentIntent, item.packageName)
                if (launched) {
                    findAppByPackage(item.packageName)?.let { appLauncher?.recordLaunch(it) }
                    if (item.packageName.isNotBlank()) {
                        OrbitNotificationListener.dismissPackageNotifications(
                            packageName = item.packageName,
                            fallbackKey = item.notificationKey.takeIf { item.autoCancel && it.isNotBlank() }
                        )
                    } else if (item.autoCancel && item.notificationKey.isNotBlank()) {
                        OrbitNotificationListener.dismissNotification(item.notificationKey)
                    }
                }
                close()
            }
            is SearchResult.NotificationGroup -> {
                toggleNotificationGroup(item.id, adapter.indexOf(item.id))
            }
            is SearchResult.ContactResult -> {
                val dial = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(item.phoneNumber)}"))
                appLauncher?.safeStartIntent(dial)
                close()
            }
            is SearchResult.NoteResult -> {
                val cm = context.getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("Note", item.note.text))
                Toast.makeText(context, "Copied note", Toast.LENGTH_SHORT).show()
                close()
            }
            is SearchResult.WebSearch -> {
                GoogleSearchHelper.searchQuery(context, item.query)
                close()
            }
        }
    }

    private fun findAppByPackage(packageName: String): AppEntry? {
        if (packageName.isBlank()) return null
        return appCatalog?.snapshot?.value?.apps?.firstOrNull { it.key.packageName == packageName }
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

    private object SearchResultDiffCallback : DiffUtil.ItemCallback<SearchResult>() {
        override fun areItemsTheSame(oldItem: SearchResult, newItem: SearchResult): Boolean =
            oldItem.id == newItem.id && oldItem::class == newItem::class

        override fun areContentsTheSame(oldItem: SearchResult, newItem: SearchResult): Boolean =
            oldItem == newItem
    }

    private inner class PaletteAdapter : ListAdapter<SearchResult, PaletteVH>(SearchResultDiffCallback) {

        fun submit(newItems: List<SearchResult>) {
            submitList(newItems)
        }

        fun indexOf(id: String): Int = currentList.indexOfFirst { it.id == id }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PaletteVH {
            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(6)
                }
            }
            return PaletteVH(card)
        }

        override fun onBindViewHolder(holder: PaletteVH, position: Int) {
            holder.bind(getItem(position))
        }
    }

    private inner class PaletteVH(val card: LinearLayout) : RecyclerView.ViewHolder(card) {
        private val cardBg = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
        }
        private val pillBg = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
        }
        private val headerRow = LinearLayout(card.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        private val expandedContainer = LinearLayout(card.context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = GONE
            setPadding(dp(10), 0, dp(10), dp(8))
        }
        private val icon = ImageView(card.context)
        private val col = LinearLayout(card.context).apply { orientation = LinearLayout.VERTICAL }
        private val title = TextView(card.context).apply {
            textSize = 15f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        private val subtitle = TextView(card.context).apply {
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val pill = TextView(card.context).apply {
            textSize = 11.5f
            maxLines = 1
            isSingleLine = true
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }

        init {
            card.background = cardBg
            pill.background = pillBg
            headerRow.addView(icon, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(10) })
            col.addView(title)
            col.addView(subtitle)
            headerRow.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            headerRow.addView(pill, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            })
            card.addView(headerRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            card.addView(expandedContainer, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

        fun bind(item: SearchResult) {
            cardBg.setColor(palette.surfaceContainerHigh)
            title.setTextColor(palette.onSurface)
            subtitle.setTextColor(palette.onSurfaceVariant)
            subtitle.maxLines = 1
            pillBg.setColor(palette.primaryContainer)
            pill.setTextColor(palette.onPrimaryContainer)
            if (expandedContainer.childCount > 0) {
                expandedContainer.removeAllViews()
            }
            expandedContainer.visibility = GONE
            icon.clearColorFilter()
            icon.setTag(R.id.orbit_icon_tag, null)

            when (item) {
                is SearchResult.Calculation -> {
                    setGlyph(R.drawable.ic_sparkle)
                    title.text = item.formattedResult
                    subtitle.text = item.subtitle
                    pill.text = "Copy"
                    pill.visibility = VISIBLE
                }
                is SearchResult.TimerAction -> {
                    setGlyph(R.drawable.ic_tune)
                    title.text = item.title
                    subtitle.text = item.subtitle
                    pill.text = "Start"
                    pill.visibility = VISIBLE
                }
                is SearchResult.QuickCaptureAction -> {
                    setGlyph(R.drawable.ic_note)
                    title.text = item.text
                    subtitle.text = if (item.isTask) "Save as local task" else "Save as quick note"
                    pill.text = "Save"
                    pill.visibility = VISIBLE
                }
                is SearchResult.SystemCommand -> {
                    setGlyph(if (item.commandId == "flashlight") R.drawable.ic_flashlight else R.drawable.ic_tune)
                    title.text = item.title
                    subtitle.text = item.subtitle
                    pill.text = "Run"
                    pill.visibility = VISIBLE
                }
                is SearchResult.AppResult -> {
                    icon.setPadding(0, 0, 0, 0)
                    iconPipeline?.bind(icon, item.entry, dp(44))
                    title.text = item.entry.label
                    subtitle.text = when (item.entry.profile) {
                        com.orbit.launcher.apps.ProfileKind.WORK -> "Work"
                        com.orbit.launcher.apps.ProfileKind.PRIVATE -> "Private Space"
                        else -> "App"
                    }
                    pill.visibility = GONE
                }
                is SearchResult.ShortcutResult -> {
                    setGlyph(R.drawable.ic_apps)
                    title.text = item.label
                    subtitle.text = item.appLabel
                    pill.text = "Shortcut"
                    pill.visibility = VISIBLE
                }
                is SearchResult.NotificationResult -> {
                    bindPackageIconOrGlyph(item.packageName, R.drawable.ic_sparkle)
                    title.text = item.title
                    if (!item.systemSummary.isNullOrBlank()) {
                        subtitle.maxLines = 2
                        subtitle.text = "✦ ${item.subtitle}"
                    } else if (!item.priorityTag.isNullOrBlank()) {
                        subtitle.text = "${item.priorityTag} · ${item.subtitle}"
                    } else {
                        subtitle.text = item.subtitle
                    }
                    pill.text = "Open"
                    pill.visibility = VISIBLE
                }
                is SearchResult.NotificationGroup -> {
                    bindPackageIconOrGlyph(item.packageName, R.drawable.ic_sparkle)
                    val expanded = item.id in expandedNotifGroups
                    title.text = "${item.appLabel} • ${item.entries.size} notifications"
                    subtitle.maxLines = if (expanded) 1 else 2
                    subtitle.text = if (expanded) {
                        "Tap a notification to open"
                    } else if (!item.systemSummary.isNullOrBlank()) {
                        "✦ ${item.systemSummary}"
                    } else {
                        val summary = item.entries
                            .map { it.title.ifBlank { it.text } }
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                            .ifBlank { "Tap to expand" }
                        if (!item.priorityTag.isNullOrBlank()) "${item.priorityTag} · $summary" else summary
                    }
                    pill.text = if (expanded) "Hide ▴" else "${item.entries.size} ▾"
                    pill.visibility = VISIBLE

                    if (expanded) {
                        expandedContainer.visibility = VISIBLE
                        val divider = View(card.context).apply {
                            setBackgroundColor((0x28 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
                        }
                        expandedContainer.addView(
                            divider,
                            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(1)).apply {
                                bottomMargin = dp(5)
                            }
                        )
                        val groupDismissKeys = item.entries
                            .filter { it.autoCancel && it.key.isNotBlank() }
                            .map { it.key }
                        item.entries.forEachIndexed { idx, entry ->
                            expandedContainer.addView(
                                buildExpandedNotificationRow(entry, groupDismissKeys),
                                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                                    if (idx < item.entries.lastIndex) bottomMargin = dp(4)
                                }
                            )
                        }
                    }
                }
                is SearchResult.ContactResult -> {
                    setGlyph(R.drawable.ic_info)
                    title.text = item.displayName
                    subtitle.text = item.phoneNumber
                    pill.text = "Dial"
                    pill.visibility = VISIBLE
                }
                is SearchResult.NoteResult -> {
                    setGlyph(R.drawable.ic_note)
                    title.text = item.note.text
                    subtitle.text = if (item.note.isTask) "Saved Task" else "Saved Note"
                    pill.text = "Copy"
                    pill.visibility = VISIBLE
                }
                is SearchResult.WebSearch -> {
                    icon.setImageDrawable(ContextCompat.getDrawable(card.context, R.drawable.ic_google_g))
                    icon.setPadding(dp(5), dp(5), dp(5), dp(5))
                    title.text = "Search Google for \"${item.query}\""
                    subtitle.text = "Open in Google Search"
                    pill.text = "Google"
                    pill.visibility = VISIBLE
                }
            }

            if (item is SearchResult.NotificationGroup) {
                headerRow.setOnClickListener {
                    toggleNotificationGroup(item.id, bindingAdapterPosition)
                }
            } else {
                headerRow.setOnClickListener { executeResult(item, card) }
            }
        }

        private fun buildExpandedNotificationRow(
            entry: NotificationEntry,
            groupDismissKeys: List<String>
        ): LinearLayout {
            val subRow = LinearLayout(card.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(palette.surfaceContainerHighest)
                }
            }
            val textCol = LinearLayout(card.context).apply {
                orientation = LinearLayout.VERTICAL
            }
            val entryTitle = TextView(card.context).apply {
                text = entry.title
                textSize = 13.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(palette.onSurface)
            }
            textCol.addView(entryTitle)
            val bodyText = entry.systemSummary?.takeIf { it.isNotBlank() }?.let { "✦ $it" } ?: entry.text
            if (bodyText.isNotBlank()) {
                val entryBody = TextView(card.context).apply {
                    text = bodyText
                    textSize = 12f
                    maxLines = if (!entry.systemSummary.isNullOrBlank()) 2 else 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(palette.onSurfaceVariant)
                }
                textCol.addView(entryBody)
            }
            val openPill = TextView(card.context).apply {
                text = "Open"
                textSize = 11f
                maxLines = 1
                isSingleLine = true
                setPadding(dp(9), dp(3), dp(9), dp(3))
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(palette.primaryContainer)
                }
                setTextColor(palette.onPrimaryContainer)
            }
            subRow.addView(textCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            subRow.addView(openPill, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            })
            subRow.setOnClickListener {
                val launched = PendingIntentHelper.sendOrLaunchPackage(context, entry.contentIntent, entry.packageName)
                if (launched) {
                    findAppByPackage(entry.packageName)?.let { appLauncher?.recordLaunch(it) }
                    if (entry.packageName.isNotBlank()) {
                        OrbitNotificationListener.dismissPackageNotifications(
                            packageName = entry.packageName,
                            fallbackKey = entry.key.takeIf { entry.autoCancel && it.isNotBlank() }
                        )
                    }
                    if (groupDismissKeys.isNotEmpty()) {
                        OrbitNotificationListener.dismissNotifications(groupDismissKeys)
                    }
                }
                close()
            }
            return subRow
        }

        private fun bindPackageIconOrGlyph(packageName: String, fallbackResId: Int) {
            val app = findAppByPackage(packageName)
            val pipeline = iconPipeline
            if (app != null && pipeline != null) {
                icon.setPadding(0, 0, 0, 0)
                pipeline.bind(icon, app, dp(34))
            } else {
                setGlyph(fallbackResId)
            }
        }

        private fun setGlyph(resId: Int) {
            icon.setImageDrawable(ContextCompat.getDrawable(card.context, resId))
            icon.setColorFilter(palette.primary)
            icon.setPadding(dp(7), dp(7), dp(7), dp(7))
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()
}
