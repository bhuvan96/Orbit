package com.orbit.launcher

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.lifecycle.lifecycleScope
import com.google.android.material.materialswitch.MaterialSwitch
import com.orbit.launcher.apps.IconRenderStyle
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.edge.EdgeFlickPolicy
import com.orbit.launcher.edge.EdgeSide
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.HomeGestureAction
import com.orbit.launcher.core.HomeGestureResolver
import com.orbit.launcher.core.HomeGestureSlot
import com.orbit.launcher.core.InstantPlaceCard
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.PlaceBranchPin
import com.orbit.launcher.core.PlaceCardActionType
import com.orbit.launcher.core.SmartspacePosition
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.UsageAccessSource
import com.orbit.launcher.keepactive.KeepActiveLaunchSheet
import com.orbit.launcher.screenshot.ScreenshotHelper
import com.orbit.launcher.search.SnippetManagerSheet
import com.orbit.launcher.smartspace.InstantPlaceCardEngine
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.smartspace.PlacePassStore
import com.orbit.launcher.workspace.AppPickerSheet
import com.orbit.launcher.workspace.PrivateVaultController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Material 3 Expressive Settings Hub with clean categorized sub-pages,
 * smooth in-place navigation, interactive Focus & Mindful Pause picker,
 * and portable .orbit.json backup/restore.
 */
class SettingsActivity : AppCompatActivity() {

    private enum class SettingsPage(val title: String) {
        HUB("Orbit Settings"),
        APPEARANCE("Icons & Appearance"),
        HOME_LAYOUT("Home & Layout"),
        GESTURES("Gestures & Shortcuts"),
        SMARTSPACE("Smartspace & Feed"),
        FOCUS_MINDFUL("Focus & Mindful Pause"),
        PERMISSIONS("Permissions & Privacy"),
        BACKUP("Backup & Hidden Apps")
    }

    private lateinit var graph: AppGraph
    private lateinit var rootScroll: ScrollView
    private lateinit var contentCol: LinearLayout
    private lateinit var ui: SettingsComponents
    private lateinit var palette: OrbitPalette
    private lateinit var privateVaultController: PrivateVaultController
    private var currentPage: SettingsPage = SettingsPage.HUB
    private var pendingPlacePassImageCallback: ((Uri) -> Unit)? = null

    private val pickPlacePassImageLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        val cb = pendingPlacePassImageCallback
        pendingPlacePassImageCallback = null
        if (uri != null) {
            cb?.invoke(uri)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        graph.smartspace.refreshPermissions()
        graph.screenshotWatcher.start()
        rebuildUi()
    }

    private val roleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        rebuildUi()
    }

    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val payload = graph.store.exportBackupJson()
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(payload.toByteArray(Charsets.UTF_8))
                    } ?: error("Cannot write output stream")
                }
            }
            if (result.isSuccess) {
                Toast.makeText(this@SettingsActivity, getString(R.string.backup_exported_toast), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this@SettingsActivity, getString(R.string.backup_export_failed_toast), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val parsed = withContext(Dispatchers.IO) {
                val raw = SettingsSystemHelper.readBoundedUtf8(
                    this@SettingsActivity,
                    uri,
                    OrbitBackupManager.MAX_BACKUP_BYTES
                ) ?: return@withContext null
                val existingFiles = com.orbit.launcher.core.NoteAttachmentStore.listExistingFileNames(this@SettingsActivity)
                OrbitBackupManager.decodeBackup(raw, existingAttachmentNames = existingFiles)
            }
            if (parsed == null) {
                Toast.makeText(this@SettingsActivity, getString(R.string.backup_invalid_toast), Toast.LENGTH_SHORT).show()
                return@launch
            }
            val oldWidgetIds = OrbitBackupManager.collectBoundAppWidgetIds(graph.store.layout.value)
            graph.store.restoreFromBackup(parsed)
            for (widgetId in oldWidgetIds) {
                runCatching { graph.widgetHost.deleteAppWidgetId(widgetId) }
            }
            Toast.makeText(this@SettingsActivity, getString(R.string.backup_restored_toast), Toast.LENGTH_SHORT).show()
            rebuildUi()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        graph = (application as OrbitApp).graph

        rootScroll = ScrollView(this).apply {
            overScrollMode = android.view.View.OVER_SCROLL_NEVER
        }
        contentCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(18), dp(28))
        }
        ui = SettingsComponents(this, contentCol) { palette }
        privateVaultController = PrivateVaultController(
            activity = this,
            store = graph.store,
            iconPipeline = graph.iconPipeline,
            paletteProvider = { palette },
            appsProvider = { graph.catalog.snapshot.value.apps },
            onLaunchApp = { entry, anchor -> graph.appLauncher.launch(entry, anchor) }
        )
        rootScroll.addView(
            contentCol,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        setContentView(rootScroll)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackProgressed(backEvent: BackEventCompat) {
                if (currentPage != SettingsPage.HUB) {
                    val p = backEvent.progress.coerceIn(0f, 1f)
                    val dir = if (backEvent.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
                    contentCol.translationX = dir * dp(28) * p
                    contentCol.alpha = 1f - 0.16f * p
                }
            }

            override fun handleOnBackCancelled() {
                if (currentPage != SettingsPage.HUB) {
                    SpringPhysics.animate(contentCol, DynamicAnimation.TRANSLATION_X, 0f)
                    SpringPhysics.animate(contentCol, DynamicAnimation.ALPHA, 1f)
                }
            }

            override fun handleOnBackPressed() {
                contentCol.translationX = 0f
                contentCol.alpha = 1f
                if (currentPage != SettingsPage.HUB) {
                    navigateTo(SettingsPage.HUB)
                } else {
                    finish()
                }
            }
        })

        applyInitialPageIntent(intent)

        ViewCompat.setOnApplyWindowInsetsListener(rootScroll) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            contentCol.setPadding(dp(18), bars.top + dp(12), dp(18), bars.bottom + dp(24))
            insets
        }
        ViewCompat.requestApplyInsets(rootScroll)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyInitialPageIntent(intent)
        rebuildUi()
    }

    private fun applyInitialPageIntent(intent: Intent?) {
        val raw = intent?.getStringExtra(EXTRA_INITIAL_PAGE)?.lowercase() ?: return
        currentPage = when (raw) {
            "backup" -> SettingsPage.BACKUP
            "gestures" -> SettingsPage.GESTURES
            "appearance" -> SettingsPage.APPEARANCE
            "layout" -> SettingsPage.HOME_LAYOUT
            "focus" -> SettingsPage.FOCUS_MINDFUL
            "permissions" -> SettingsPage.PERMISSIONS
            "smartspace" -> SettingsPage.SMARTSPACE
            else -> SettingsPage.HUB
        }
    }

    override fun onResume() {
        super.onResume()
        graph.smartspace.refreshPermissions()
        graph.edgeFlickController.syncState()
        graph.parkedCarController.syncRegistration()
        rebuildUi()
    }

    override fun onStop() {
        if (::privateVaultController.isInitialized) privateVaultController.lock()
        super.onStop()
    }

    private fun navigateTo(page: SettingsPage) {
        if (currentPage == page) return
        val forward = page != SettingsPage.HUB
        currentPage = page
        rootScroll.scrollTo(0, 0)
        rebuildUi()
        contentCol.alpha = 0f
        contentCol.translationX = dp(if (forward) 18 else -18).toFloat()
        SpringPhysics.animate(contentCol, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(
            contentCol,
            DynamicAnimation.TRANSLATION_X,
            0f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
    }

    private fun rebuildUi() {
        palette = OrbitTheme.resolve(this)
        rootScroll.setBackgroundColor(palette.surface)
        val prefs = graph.store.prefs.value
        val pageCount = graph.store.layout.value.effectivePages().size
        contentCol.removeAllViews()

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(14))
        }
        val backBtn = ImageView(this).apply {
            setImageDrawable(ContextCompat.getDrawable(this@SettingsActivity, R.drawable.ic_arrow_back))
            setColorFilter(palette.onSurface)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = OrbitUi.rippleCard(palette.surfaceContainerHigh, dp(20).toFloat(), palette)
            setOnClickListener {
                if (currentPage != SettingsPage.HUB) navigateTo(SettingsPage.HUB) else finish()
            }
        }
        val header = TextView(this).apply {
            text = currentPage.title
            textSize = 23f
            setTextColor(palette.onSurface)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        topBar.addView(backBtn, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
        topBar.addView(header, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        contentCol.addView(topBar)

        when (currentPage) {
            SettingsPage.HUB -> renderHub(prefs, pageCount)
            SettingsPage.APPEARANCE -> renderAppearancePage(prefs)
            SettingsPage.HOME_LAYOUT -> renderHomeLayoutPage(prefs, pageCount)
            SettingsPage.GESTURES -> renderGesturesPage(prefs)
            SettingsPage.SMARTSPACE -> renderSmartspacePage(prefs)
            SettingsPage.FOCUS_MINDFUL -> renderFocusPage(prefs)
            SettingsPage.PERMISSIONS -> renderPermissionsPage(prefs)
            SettingsPage.BACKUP -> renderBackupPage(prefs)
        }
    }

    private fun renderHub(prefs: OrbitPrefs, pageCount: Int) {
        if (!SettingsSystemHelper.isDefaultHome(this)) {
            ui.addActionRow(
                iconRes = R.drawable.ic_apps,
                title = "Set Orbit as Default Home",
                subtitle = "Required for Home button & seamless gestures",
                chipText = "Set Default",
                chipAccent = true,
                pos = OrbitUi.SegmentPos.SINGLE
            ) {
                requestDefaultHome()
            }
        }

        val grantedCount = SettingsSystemHelper.countGrantedPermissions(this)
        val themeSummary = when {
            prefs.themedIcons && prefs.autoMonochrome -> "Universal themed"
            prefs.themedIcons -> "Themed icons"
            else -> "Full color"
        }
        val categories = listOf(
            HubCategory(
                page = SettingsPage.APPEARANCE,
                iconRes = R.drawable.ic_wallpaper,
                title = "Icons & Appearance",
                subtitle = "${SettingsSystemHelper.iconShapeLabel(prefs.iconShape)} • $themeSummary • ${if (prefs.blurEnabled) "Frosted blur" else "Solid"}"
            ),
            HubCategory(
                page = SettingsPage.HOME_LAYOUT,
                iconRes = R.drawable.ic_apps,
                title = "Home & Layout",
                subtitle = "${prefs.gridColumns}×${prefs.gridRows} grid • $pageCount screens • ${if (prefs.showHomeLabels) "Labels on" else "Icon-only"}"
            ),
            HubCategory(
                page = SettingsPage.GESTURES,
                iconRes = R.drawable.ic_tune,
                title = "Gestures & Shortcuts",
                subtitle = "6 Home gestures • Swipe down: ${
                    HomeGestureResolver.actionSummary(prefs, HomeGestureSlot.SWIPE_DOWN) { key ->
                        resolveAppLabel(key)
                    }
                }"
            ),
            HubCategory(
                page = SettingsPage.SMARTSPACE,
                iconRes = R.drawable.ic_sparkle,
                title = "Smartspace & Feed",
                subtitle = "Calendar, Media, OTP, Screenshots & Feed page"
            ),
            HubCategory(
                page = SettingsPage.FOCUS_MINDFUL,
                iconRes = R.drawable.ic_shield,
                title = "Focus & Mindful Pause",
                subtitle = "Mode: ${FocusModeFilter.label(prefs.focusMode)} • ${prefs.mindfulPackages.size} Mindful apps"
            ),
            HubCategory(
                page = SettingsPage.PERMISSIONS,
                iconRes = R.drawable.ic_lock,
                title = "Permissions, Online & Privacy",
                subtitle = "$grantedCount/7 active • ${if (prefs.onlineFeaturesEnabled) "Online opt-in ON" else "100% offline"}"
            ),
            HubCategory(
                page = SettingsPage.BACKUP,
                iconRes = R.drawable.ic_share,
                title = "Vault, Snippets & Backup",
                subtitle = "${prefs.hiddenApps.size} hidden • ${graph.store.snippets.value.size} snippets • .orbit.json"
            )
        )

        categories.forEachIndexed { idx, cat ->
            ui.addHubRow(
                iconRes = cat.iconRes,
                title = cat.title,
                subtitle = cat.subtitle,
                pos = OrbitUi.SegmentPos.forIndex(idx, categories.size)
            ) {
                navigateTo(cat.page)
            }
        }
    }

    private fun renderAppearancePage(prefs: OrbitPrefs) {
        ui.addIconShapePicker(prefs.iconShape, OrbitUi.SegmentPos.TOP) { shape ->
            graph.store.updatePrefs { it.copy(iconShape = shape) }
            syncIconPipelineStyle()
        }

        var themedSwitchRef: MaterialSwitch? = null
        var autoMonoSwitchRef: MaterialSwitch? = null
        var syncingSwitches = false

        themedSwitchRef = ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = "Material You Themed Icons",
            subtitle = "Tint icons with your live wallpaper palette across Home, Dock & Drawer",
            checked = prefs.themedIcons,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            if (syncingSwitches) return@addSwitch
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            graph.store.updatePrefs { it.copy(themedIcons = on) }
            syncIconPipelineStyle()
            autoMonoSwitchRef?.alpha = if (on) 1f else 0.55f
        }

        autoMonoSwitchRef = ui.addSwitch(
            iconRes = R.drawable.ic_apps,
            title = "Universal Auto-Monochrome",
            subtitle = "Extract crisp monochrome glyphs for apps without native themed icons",
            checked = prefs.autoMonochrome,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            if (syncingSwitches) return@addSwitch
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            val enableThemed = on && !graph.store.prefs.value.themedIcons
            graph.store.updatePrefs {
                it.copy(
                    autoMonochrome = on,
                    themedIcons = if (enableThemed) true else it.themedIcons
                )
            }
            if (enableThemed) {
                syncingSwitches = true
                themedSwitchRef?.isChecked = true
                syncingSwitches = false
                autoMonoSwitchRef?.alpha = 1f
            }
            syncIconPipelineStyle()
        }
        autoMonoSwitchRef.alpha = if (prefs.themedIcons) 1f else 0.55f

        ui.addSwitch(
            iconRes = R.drawable.ic_tune,
            title = "Show Home App Labels",
            subtitle = "Turn off for a clean Android 17 minimalist icon-only Home grid",
            checked = prefs.showHomeLabels,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            graph.store.updatePrefs { it.copy(showHomeLabels = on) }
        }

        ui.addDockSearchActionPicker(prefs.dockSearchAction, OrbitUi.SegmentPos.MIDDLE) { action ->
            graph.store.updatePrefs { it.copy(dockSearchAction = action) }
        }

        ui.addSwitch(
            iconRes = R.drawable.ic_wallpaper,
            title = "Wallpaper Parallax & Depth",
            subtitle = "Continuous wallpaper glide across screens & zoom-out depth behind overlays",
            checked = prefs.wallpaperParallaxEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            graph.store.updatePrefs { it.copy(wallpaperParallaxEnabled = on) }
        }

        ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = "Frosted Glass & Blur Effects",
            subtitle = "Android 17 translucent surfaces & hardware blur behind Search, Drawer & Sheets",
            checked = prefs.blurEnabled,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) { on ->
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            graph.store.updatePrefs { it.copy(blurEnabled = on) }
        }
    }

    private fun renderHomeLayoutPage(prefs: OrbitPrefs, pageCount: Int) {
        ui.addGridSizeSelector(prefs.gridColumns, prefs.gridRows, OrbitUi.SegmentPos.TOP) { c, r ->
            graph.store.updatePrefs { it.copy(gridColumns = c, gridRows = r) }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_widgets,
            title = "Home Screens ($pageCount)",
            subtitle = "Long-press Home background to add or manage pages",
            chipText = if (pageCount > 1) "$pageCount pages" else "1 page",
            chipAccent = pageCount > 1,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            Toast.makeText(this, "Long-press empty Home screen › Add Screen or swipe icons to edge", Toast.LENGTH_SHORT).show()
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_search,
            title = "Bottom Search Pill",
            subtitle = "Show Pixel Search & Google bar inside the Dock",
            checked = prefs.showDockSearchPill,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(showDockSearchPill = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_apps,
            title = "Recent App in Dock",
            subtitle = "Auto-suggest most recently used app in bottom-right slot",
            checked = prefs.showRecentDockApp,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(showRecentDockApp = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_headphones,
            title = "Context-Aware Audio Dock",
            subtitle = "Surface your music app in Dock when Bluetooth audio connects",
            checked = prefs.smartAudioDockEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(smartAudioDockEnabled = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_tune,
            title = "Haptic Feedback",
            subtitle = "Crisp Pixel vibration feedback on gestures and actions",
            checked = prefs.hapticsEnabled,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) { on ->
            graph.store.updatePrefs { it.copy(hapticsEnabled = on) }
        }
    }

    private fun renderGesturesPage(prefs: OrbitPrefs) {
        val slots = HomeGestureSlot.values()
        slots.forEachIndexed { idx, slot ->
            val resolvedAction = HomeGestureResolver.resolve(prefs, slot)
            val summary = HomeGestureResolver.actionSummary(prefs, slot) { key -> resolveAppLabel(key) }
            ui.addActionRow(
                iconRes = gestureSlotIconRes(slot),
                title = slot.displayName,
                subtitle = gestureSlotDescription(slot),
                chipText = summary,
                chipAccent = resolvedAction != HomeGestureAction.NONE,
                pos = OrbitUi.SegmentPos.forIndex(idx, slots.size)
            ) {
                showGestureActionPicker(slot, prefs)
            }
        }

        ui.addActionRow(
            iconRes = R.drawable.ic_video_call,
            title = "Picture-in-Picture & Mini-Players",
            subtitle = "Pixel gesture PiP guide, app PiP permissions & Smartspace quick-resume",
            chipText = "Guide",
            chipAccent = true,
            pos = OrbitUi.SegmentPos.TOP
        ) {
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            showPipHelperSheet()
        }

        ui.addActionRow(
            iconRes = R.drawable.ic_reorder,
            title = "Reset Gestures to Defaults",
            subtitle = "Restore Orbit's recommended bindings for all 6 Home gestures",
            chipText = "Reset",
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            graph.store.updatePrefs { HomeGestureResolver.resetToDefaults(it) }
            Toast.makeText(this, "Home gestures reset to defaults", Toast.LENGTH_SHORT).show()
            rebuildUi()
        }

        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = "Pinned App Shortcuts",
            subtitle = "Long-press any app icon to pin quick shortcuts directly to Home",
            chipText = "Tip",
            chipAccent = false,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) {
            Toast.makeText(this, "Long-press any app icon to pin shortcuts to Home", Toast.LENGTH_SHORT).show()
        }

        renderEdgeFlickSection(prefs)
    }

    private fun renderEdgeFlickSection(prefs: OrbitPrefs) {
        ui.addSectionHeader("Edge Flick Overlay (Over Any App)")
        val overlayGranted = Settings.canDrawOverlays(this)
        ui.addSwitch(
            iconRes = R.drawable.ic_chevron_right,
            title = "Edge Flick Overlay",
            subtitle = if (overlayGranted) {
                "Flick inward or tap the slim edge pill in any app for instant Search, OTPs & Clipboard"
            } else {
                "Requires Display Over Other Apps permission to float over any app"
            },
            checked = prefs.edgeFlickEnabled,
            pos = OrbitUi.SegmentPos.TOP
        ) { on ->
            graph.store.updatePrefs { it.copy(edgeFlickEnabled = on) }
            if (on && !Settings.canDrawOverlays(this)) {
                Toast.makeText(
                    this,
                    "Grant Display Over Other Apps to activate Edge Flick",
                    Toast.LENGTH_LONG
                ).show()
                runCatching {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
            } else {
                graph.edgeFlickController.syncState(previewPulse = on)
            }
        }

        ui.addActionRow(
            iconRes = R.drawable.ic_reorder,
            title = "Edge Side",
            subtitle = "Which screen edge hosts the subtle trigger pill",
            chipText = if (prefs.edgeFlickSide == EdgeSide.RIGHT) "Right" else "Left",
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            val next = if (prefs.edgeFlickSide == EdgeSide.RIGHT) EdgeSide.LEFT else EdgeSide.RIGHT
            graph.store.updatePrefs { it.copy(edgeFlickSide = next) }
            graph.edgeFlickController.syncState(previewPulse = true)
            rebuildUi()
        }

        val posLabel = when {
            prefs.edgeFlickVerticalPercent <= 25 -> "Top (${prefs.edgeFlickVerticalPercent}%)"
            prefs.edgeFlickVerticalPercent <= 38 -> "Upper (${prefs.edgeFlickVerticalPercent}%)"
            prefs.edgeFlickVerticalPercent <= 54 -> "Middle (${prefs.edgeFlickVerticalPercent}%)"
            else -> "Lower (${prefs.edgeFlickVerticalPercent}%)"
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = "Handle Position",
            subtitle = "Keep above Pixel's Back-gesture zone or move closer to thumb",
            chipText = posLabel,
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            val nextPos = when (prefs.edgeFlickVerticalPercent) {
                in 0..25 -> 32
                in 26..38 -> 48
                in 39..54 -> 64
                else -> 22
            }
            graph.store.updatePrefs { it.copy(edgeFlickVerticalPercent = nextPos) }
            graph.edgeFlickController.syncState(previewPulse = true)
            rebuildUi()
        }

        val sizeLabel = when {
            prefs.edgeFlickHeightDp <= 64 -> "Compact (${prefs.edgeFlickHeightDp}dp)"
            prefs.edgeFlickHeightDp <= 90 -> "Standard (${prefs.edgeFlickHeightDp}dp)"
            else -> "Tall (${prefs.edgeFlickHeightDp}dp)"
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_widgets,
            title = "Handle Size",
            subtitle = "Vertical touch length of the edge trigger pill",
            chipText = sizeLabel,
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            val nextSize = when (prefs.edgeFlickHeightDp) {
                in 0..64 -> 78
                in 65..90 -> 104
                else -> 60
            }
            graph.store.updatePrefs { it.copy(edgeFlickHeightDp = nextSize) }
            graph.edgeFlickController.syncState(previewPulse = true)
            rebuildUi()
        }

        val opacityLabel = when {
            prefs.edgeFlickOpacityPercent <= 38 -> "Subtle (${prefs.edgeFlickOpacityPercent}%)"
            prefs.edgeFlickOpacityPercent <= 62 -> "Medium (${prefs.edgeFlickOpacityPercent}%)"
            else -> "Bold (${prefs.edgeFlickOpacityPercent}%)"
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_sparkle,
            title = "Handle Visibility",
            subtitle = "Resting translucency of the edge pill over other apps",
            chipText = opacityLabel,
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            val nextOpacity = when (prefs.edgeFlickOpacityPercent) {
                in 0..38 -> 52
                in 39..62 -> 76
                else -> 32
            }
            graph.store.updatePrefs { it.copy(edgeFlickOpacityPercent = nextOpacity) }
            graph.edgeFlickController.syncState(previewPulse = true)
            rebuildUi()
        }

        ui.addActionRow(
            iconRes = R.drawable.ic_apps,
            title = "Pinned Quick Apps (${prefs.edgeFlickPinnedApps.size}/${EdgeFlickPolicy.MAX_PINNED_APPS})",
            subtitle = "Pin up to 5 favorite apps; remaining slots fill with Smart Predictions",
            chipText = "Choose",
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            val allApps = graph.catalog.snapshot.value.apps
            val preselected = allApps
                .filter { it.key.storageKey in prefs.edgeFlickPinnedApps }
                .mapTo(LinkedHashSet()) { it.key }
            AppPickerSheet.show(
                context = this,
                title = "Edge Flick Quick Apps",
                actionLabel = "Save",
                apps = allApps,
                iconPipeline = graph.iconPipeline,
                showTitleInput = false,
                preselectedKeys = preselected,
                allowEmptyConfirm = true
            ) { _, picked ->
                val keys = picked.map { it.storageKey }
                if (keys.size > EdgeFlickPolicy.MAX_PINNED_APPS) {
                    Toast.makeText(
                        this,
                        "Capped to ${EdgeFlickPolicy.MAX_PINNED_APPS} pinned apps",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                val capped = keys.take(EdgeFlickPolicy.MAX_PINNED_APPS)
                graph.store.updatePrefs { it.copy(edgeFlickPinnedApps = capped) }
                rebuildUi()
            }
        }

        ui.addSwitch(
            iconRes = R.drawable.ic_visibility_off,
            title = "Auto-Hide in Landscape",
            subtitle = "Hide edge pill during fullscreen videos & games",
            checked = prefs.edgeFlickHideInLandscape,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(edgeFlickHideInLandscape = on) }
            graph.edgeFlickController.syncState()
        }

        ui.addSwitch(
            iconRes = R.drawable.ic_next,
            title = "Flick-Up Cmd+Tab",
            subtitle = "Flick up or diagonally inward-up on the Edge pill to jump straight to your previous app",
            checked = prefs.edgeFlickCmdTabEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(edgeFlickCmdTabEnabled = on) }
            graph.edgeFlickController.syncState()
        }

        ui.addSwitch(
            iconRes = R.drawable.ic_split_screen,
            title = "Smart Split-Screen Nudge",
            subtitle = "Offer 1-tap Split-Screen inside Edge Panel when bouncing rapidly between two apps",
            checked = prefs.edgeFlickSplitNudgeEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(edgeFlickSplitNudgeEnabled = on) }
            graph.edgeFlickController.syncState()
        }

        ui.addSwitch(
            iconRes = R.drawable.ic_copy,
            title = "Intent-Aware Clipboard Actions",
            subtitle = "Surface 1-tap Clean & Share, Calc/Temp, Maps, Pin Card & QR chips on Edge Flick and Home",
            checked = prefs.clipboardIntentChipEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(clipboardIntentChipEnabled = on) }
        }

        ui.addActionRow(
            iconRes = R.drawable.ic_open_in_new,
            title = "Preview Edge Panel",
            subtitle = "Open the floating Edge Panel right now to test Search, OTP & Clipboard",
            chipText = "Try Now",
            chipAccent = true,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) {
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            if (Settings.canDrawOverlays(this)) {
                graph.edgeFlickController.openPanel(fromPreview = true)
            } else {
                Toast.makeText(
                    this,
                    "Enable Display Over Other Apps to preview Edge Panel",
                    Toast.LENGTH_LONG
                ).show()
                runCatching {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
            }
        }
    }

    private fun showPipHelperSheet() {
        SettingsPipGuideSheet.show(this, palette) {
            navigateTo(SettingsPage.SMARTSPACE)
        }
    }

    private fun showGestureActionPicker(slot: HomeGestureSlot, prefs: OrbitPrefs) {
        val activeAction = HomeGestureResolver.resolve(prefs, slot)
        val actions = HomeGestureAction.values()
        val sheet = OrbitUi.createBottomSheet(
            context = this,
            palette = palette,
            title = slot.displayName,
            subtitle = "Choose what happens on ${gestureSlotDescription(slot).lowercase()}",
            scrollable = true
        ) { dialog, col ->
            actions.forEachIndexed { idx, action ->
                val isSelected = action == activeAction
                val subtitle = gestureActionSubtitle(action, isSelected, prefs, slot)
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    isClickable = true
                    isFocusable = true
                    setPadding(dp(14), dp(11), dp(14), dp(11))
                    val pos = OrbitUi.SegmentPos.forIndex(idx, actions.size)
                    background = OrbitUi.segmentedCard(
                        fillColor = if (isSelected) palette.primaryContainer else palette.surfaceContainerHighest,
                        pos = pos,
                        largePx = dp(20).toFloat(),
                        smallPx = dp(6).toFloat(),
                        palette = palette
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = if (idx == actions.lastIndex) 0 else dp(2)
                    }
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticPreset.TAP)
                        dialog.dismiss()
                        if (action == HomeGestureAction.OPEN_APP) {
                            val currentTarget = HomeGestureResolver.appTargetKey(prefs, slot)
                            AppPickerSheet.show(
                                context = this@SettingsActivity,
                                title = "Launch App on ${slot.displayName}",
                                actionLabel = "Assign",
                                apps = graph.catalog.snapshot.value.apps,
                                iconPipeline = graph.iconPipeline,
                                preselectedKeys = setOfNotNull(currentTarget),
                                singleSelect = true
                            ) { _, picked ->
                                val target = picked.firstOrNull() ?: return@show
                                graph.store.updatePrefs {
                                    HomeGestureResolver.withGesture(it, slot, HomeGestureAction.OPEN_APP, target)
                                }
                                rebuildUi()
                            }
                        } else {
                            graph.store.updatePrefs {
                                HomeGestureResolver.withGesture(it, slot, action)
                            }
                            rebuildUi()
                        }
                    }
                }
                val icon = ImageView(this).apply {
                    setImageDrawable(ContextCompat.getDrawable(this@SettingsActivity, gestureActionIconRes(action)))
                    setColorFilter(if (isSelected) palette.onPrimaryContainer else palette.primary)
                }
                val textCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                textCol.addView(TextView(this).apply {
                    text = action.displayName
                    textSize = 15f
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setTextColor(if (isSelected) palette.onPrimaryContainer else palette.onSurface)
                })
                textCol.addView(TextView(this).apply {
                    text = subtitle
                    textSize = 12f
                    setTextColor(if (isSelected) palette.onPrimaryContainer else palette.onSurfaceVariant)
                })
                row.addView(icon, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(12) })
                row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (isSelected) {
                    val check = ImageView(this).apply {
                        setImageDrawable(ContextCompat.getDrawable(this@SettingsActivity, R.drawable.ic_check))
                        setColorFilter(palette.onPrimaryContainer)
                    }
                    row.addView(check, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(8) })
                }
                col.addView(row)
            }
        }
        sheet.show()
    }

    private fun resolveAppLabel(key: AppKey): String? =
        graph.catalog.snapshot.value.apps.firstOrNull { it.key == key }?.label

    private fun gestureSlotDescription(slot: HomeGestureSlot): String = when (slot) {
        HomeGestureSlot.SWIPE_UP -> "Single-finger swipe up on Home"
        HomeGestureSlot.SWIPE_DOWN -> "Single-finger swipe down on Home"
        HomeGestureSlot.DOUBLE_TAP -> "Double-tap empty Home space"
        HomeGestureSlot.TWO_FINGER_DOWN -> "Two-finger swipe down on Home"
        HomeGestureSlot.TWO_FINGER_UP -> "Two-finger swipe up on Home"
        HomeGestureSlot.PINCH_IN -> "Two-finger pinch inward on Home"
    }

    private fun gestureSlotIconRes(slot: HomeGestureSlot): Int = when (slot) {
        HomeGestureSlot.SWIPE_UP -> R.drawable.ic_chevron_up
        HomeGestureSlot.SWIPE_DOWN -> R.drawable.ic_search
        HomeGestureSlot.DOUBLE_TAP -> R.drawable.ic_lock
        HomeGestureSlot.TWO_FINGER_DOWN -> R.drawable.ic_tune
        HomeGestureSlot.TWO_FINGER_UP -> R.drawable.ic_shield
        HomeGestureSlot.PINCH_IN -> R.drawable.ic_reorder
    }

    private fun gestureActionIconRes(action: HomeGestureAction): Int = when (action) {
        HomeGestureAction.NONE -> R.drawable.ic_close
        HomeGestureAction.APP_DRAWER -> R.drawable.ic_apps
        HomeGestureAction.COMMAND_PALETTE -> R.drawable.ic_search
        HomeGestureAction.NOTIFICATION_SHADE -> R.drawable.ic_sparkle
        HomeGestureAction.QUICK_SETTINGS -> R.drawable.ic_tune
        HomeGestureAction.LOCK_SCREEN -> R.drawable.ic_lock
        HomeGestureAction.RECENT_APPS -> R.drawable.ic_widgets
        HomeGestureAction.TAKE_SCREENSHOT -> R.drawable.ic_wallpaper
        HomeGestureAction.TOGGLE_FLASHLIGHT -> R.drawable.ic_flashlight
        HomeGestureAction.AUDIO_OUTPUT -> R.drawable.ic_speaker
        HomeGestureAction.VOICE_SEARCH -> R.drawable.ic_mic
        HomeGestureAction.GOOGLE_LENS -> R.drawable.ic_lens
        HomeGestureAction.EDIT_MODE -> R.drawable.ic_reorder
        HomeGestureAction.CYCLE_FOCUS_MODE -> R.drawable.ic_shield
        HomeGestureAction.ORBIT_SETTINGS -> R.drawable.ic_settings
        HomeGestureAction.OPEN_PRIVATE_VAULT -> R.drawable.ic_lock
        HomeGestureAction.OPEN_APP -> R.drawable.ic_apps
    }

    private fun gestureActionSubtitle(
        action: HomeGestureAction,
        isSelected: Boolean,
        prefs: OrbitPrefs,
        slot: HomeGestureSlot
    ): String = if (action == HomeGestureAction.OPEN_APP) {
        val chosen = if (isSelected) HomeGestureResolver.appTargetKey(prefs, slot)?.let(::resolveAppLabel) else null
        if (!chosen.isNullOrBlank()) "Currently launches $chosen (tap to change)" else action.subtitle
    } else {
        action.subtitle
    }

    private fun renderSmartspacePage(prefs: OrbitPrefs) {
        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = "Smartspace Position",
            subtitle = if (prefs.smartspacePosition == SmartspacePosition.BOTTOM) {
                "Anchored right above Dock for one-handed thumb reach"
            } else {
                "Classic top-of-screen placement"
            },
            chipText = prefs.smartspacePosition.displayName,
            chipAccent = true,
            pos = OrbitUi.SegmentPos.TOP
        ) {
            val next = if (prefs.smartspacePosition == SmartspacePosition.TOP) {
                SmartspacePosition.BOTTOM
            } else {
                SmartspacePosition.TOP
            }
            graph.store.updatePrefs { it.copy(smartspacePosition = next) }
            rebuildUi()
        }

        ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = "Dashboard Feed Page",
            subtitle = "Swipe left from Home for Media, Agenda, Notes & Battery",
            checked = prefs.showFeedPage,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(showFeedPage = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_calendar,
            title = "Calendar Smartspace",
            subtitle = "Live meeting countdowns with instant Meet / Teams / Zoom Join",
            checked = prefs.smartspaceShowCalendar,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowCalendar = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_headphones,
            title = "Media & Now Playing",
            subtitle = "Active playback controls + Pixel ambient song detection",
            checked = prefs.smartspaceShowMedia,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowMedia = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = "Live Activities & Priority Alerts",
            subtitle = "Rides, sports, timers, calls & top 2 dismissable alerts",
            checked = prefs.smartspaceShowNotifications,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowNotifications = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_alarm,
            title = "Next Alarm",
            subtitle = "Show upcoming alarm within the next 12 hours",
            checked = prefs.smartspaceShowAlarm,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowAlarm = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_battery,
            title = "Charging ETA & Low Battery",
            subtitle = "Surface charge time remaining or low-battery warning (≤15%)",
            checked = prefs.smartspaceShowBattery,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowBattery = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_bluetooth,
            title = "Bluetooth Accessory Battery",
            subtitle = "Earbuds & watch battery level when connected",
            checked = prefs.smartspaceShowBluetooth,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowBluetooth = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_wallpaper,
            title = "Screenshot Quick Actions",
            subtitle = "Show Copy and Copy & Delete notification actions",
            checked = prefs.screenshotActionsEnabled,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) { on ->
            graph.store.updatePrefs { it.copy(screenshotActionsEnabled = on) }
            graph.screenshotWatcher.syncRegistration()
        }

        ui.addSectionHeader("Contextual Intelligence (Zero Battery)")
        ui.addSwitch(
            iconRes = R.drawable.ic_qr_code,
            title = "Instant Place Cards",
            subtitle = "Surface Costco/gym apps or offline full-brightness passes near saved spots or before Calendar events",
            checked = prefs.instantPlaceCardsEnabled,
            pos = OrbitUi.SegmentPos.TOP
        ) { on ->
            graph.store.updatePrefs { it.copy(instantPlaceCardsEnabled = on) }
            graph.smartspace.refreshPassiveLocation()
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_pin,
            title = "Manage Place Cards (${graph.store.placeCards.value.size})",
            subtitle = "Add memberships, QR codes, or pass images for locations or Calendar events",
            chipText = "Manage",
            chipAccent = true,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            showPlaceCardsManagerSheet()
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_delivery,
            title = "Pickup & Locker Code Radar",
            subtitle = "Extract locker PINs, order pickup #s & flight gates into a 1-tap bright display card (2h TTL)",
            checked = prefs.pickupRadarEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(pickupRadarEnabled = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_image,
            title = "Smart Screenshot Radar",
            subtitle = "Show a quick-action pill on Home return for screenshots taken in the last 90 seconds",
            checked = prefs.screenshotRadarEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(screenshotRadarEnabled = on) }
            if (on && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
                !ScreenshotHelper.hasMediaReadPermission(this)
            ) {
                permissionLauncher.launch(arrayOf(Manifest.permission.READ_MEDIA_IMAGES))
            }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_flight,
            title = "Contextual Ghost Actions",
            subtitle = "Temporary 1-tap cards for travel events, connected headphones & Work Focus",
            checked = prefs.ghostActionsEnabled,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) { on ->
            graph.store.updatePrefs { it.copy(ghostActionsEnabled = on) }
        }

        ui.addSectionHeader("Smart Parked Car (Zero GPS)")
        ui.addSwitch(
            iconRes = R.drawable.ic_ride,
            title = "Auto-Detect Parked Car",
            subtitle = "Drops a Parked Card when your Car Bluetooth disconnects and clears on reconnect",
            checked = prefs.parkedCarEnabled,
            pos = OrbitUi.SegmentPos.TOP
        ) { on ->
            graph.store.updatePrefs { it.copy(parkedCarEnabled = on) }
            if (on && !graph.parkedCarController.hasBluetoothPermission()) {
                permissionLauncher.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT))
            }
            graph.parkedCarController.syncRegistration()
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_bluetooth,
            title = "Car Bluetooth Device",
            subtitle = "Filter which paired Bluetooth device triggers Parked Car alerts",
            chipText = prefs.parkedCarDeviceName.ifBlank { "Auto-detect" },
            chipAccent = prefs.parkedCarDeviceName.isNotBlank(),
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            if (!graph.parkedCarController.hasBluetoothPermission()) {
                permissionLauncher.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT))
                return@addActionRow
            }
            val bonded = graph.parkedCarController.listBondedBluetoothDeviceNames()
            val palette = OrbitTheme.resolve(this)
            OrbitUi.createBottomSheet(
                context = this,
                palette = palette,
                title = "Car Bluetooth Device",
                subtitle = "Choose your car (e.g. Hyundai Tucson) or keep Auto-detect"
            ) { dialog, col ->
                val options = listOf("" to "Auto-detect Any Car Bluetooth") + bonded.map { it to it }
                options.forEachIndexed { idx, (storedVal, label) ->
                    val pos = when {
                        options.size == 1 -> OrbitUi.SegmentPos.SINGLE
                        idx == 0 -> OrbitUi.SegmentPos.TOP
                        idx == options.lastIndex -> OrbitUi.SegmentPos.BOTTOM
                        else -> OrbitUi.SegmentPos.MIDDLE
                    }
                    col.addView(
                        OrbitUi.sheetActionRow(
                            context = this,
                            palette = palette,
                            iconRes = R.drawable.ic_bluetooth,
                            title = label,
                            pos = pos,
                            tintPrimary = prefs.parkedCarDeviceName == storedVal,
                            bottomMarginDp = if (idx == options.lastIndex) 0 else 2
                        ) {
                            dialog.dismiss()
                            graph.store.updatePrefs { it.copy(parkedCarDeviceName = storedVal) }
                            graph.parkedCarController.syncRegistration()
                            rebuildUi()
                        }
                    )
                }
            }.show()
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_add,
            title = "Drop Test Parked Card",
            subtitle = "Test level/pillar notes, photo snap, and meter alerts right now",
            chipText = "Drop",
            chipAccent = true,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) {
            val deviceLabel = prefs.parkedCarDeviceName.ifBlank { "Hyundai Tucson" }
            if (!prefs.parkedCarEnabled) {
                graph.store.updatePrefs { it.copy(parkedCarEnabled = true) }
            }
            graph.parkedCarController.recordCarParked(deviceLabel)
            Toast.makeText(this, "Parked card added to Smartspace & Feed", Toast.LENGTH_SHORT).show()
            rebuildUi()
        }
    }

    private fun renderFocusPage(prefs: OrbitPrefs) {
        ui.addFocusModeCard(prefs.focusMode, OrbitUi.SegmentPos.TOP) { mode ->
            graph.store.updatePrefs { it.copy(focusMode = mode) }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_shield,
            title = "Mindful Pause Apps (${prefs.mindfulPackages.size})",
            subtitle = "Show a 2-second breathing check-in & timed unlock (5m / 15m) before opening",
            chipText = "Choose",
            chipAccent = true,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            val allApps = graph.catalog.snapshot.value.apps
            val preselected = allApps.filter { it.key.packageName in prefs.mindfulPackages }.mapTo(LinkedHashSet()) { it.key }
            AppPickerSheet.show(
                context = this,
                title = "Mindful Pause Apps",
                actionLabel = "Save",
                apps = allApps,
                iconPipeline = graph.iconPipeline,
                showTitleInput = false,
                preselectedKeys = preselected,
                allowEmptyConfirm = true
            ) { _, picked ->
                val pkgs = picked.mapTo(HashSet()) { it.packageName }
                graph.store.updatePrefs { it.copy(mindfulPackages = pkgs) }
                if (pkgs.isNotEmpty() &&
                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                }
                rebuildUi()
            }
        }
        val overlayOn = Settings.canDrawOverlays(this)
        ui.addActionRow(
            iconRes = R.drawable.ic_shield,
            title = "Blurred In-App Mindful Check-In",
            subtitle = if (overlayOn) {
                "Active — blurs timed apps when time's up & catches deep links/Recents (60s away reset)"
            } else {
                "Enable 'Display over other apps' to blur apps on time's up & deep links instead of notifying"
            },
            chipText = if (overlayOn) "Active" else "Enable",
            chipAccent = !overlayOn,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            }
        }
        val accOn = OrbitAccessibilityService.isEnabled(this)
        ui.addSwitch(
            iconRes = R.drawable.ic_timer,
            title = "Auto-Return Home on Timer End",
            subtitle = if (accOn) {
                "Fallback if Blurred Check-In is off: automatically return to Orbit Home"
            } else {
                "Requires Orbit Accessibility (used only if Blurred Check-In is off)"
            },
            checked = prefs.mindfulAutoReturnHome,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(mindfulAutoReturnHome = on) }
            graph.mindfulTimer.syncAutoReturnHomePreference(on)
            if (on && !OrbitAccessibilityService.isEnabled(this)) {
                Toast.makeText(this, "Enable Orbit Accessibility in Permissions for Auto-Return Home", Toast.LENGTH_LONG).show()
            }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_headphones,
            title = "Context-Aware Audio Dock",
            subtitle = "Auto-surface music app in Dock when Bluetooth audio connects",
            checked = prefs.smartAudioDockEnabled,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) { on ->
            graph.store.updatePrefs { it.copy(smartAudioDockEnabled = on) }
        }

        // Phase 9: Event-Driven Context Modes (Individual Opt-In Toggles, Zero Polling)
        ui.addSectionHeader("Context Modes (Zero Polling)")
        ui.addSwitch(
            iconRes = R.drawable.ic_headphones,
            title = "Audio / Commute Mode",
            subtitle = "Surface audio & media apps in Smart Dock when headphones or car connect",
            checked = prefs.contextAudioModeEnabled,
            pos = OrbitUi.SegmentPos.TOP
        ) { on ->
            graph.store.updatePrefs { it.copy(contextAudioModeEnabled = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_calendar,
            title = "Meeting / Work Focus Mode",
            subtitle = "Auto-activate Work Focus during active calendar meetings (event-driven)",
            checked = prefs.contextMeetingModeEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(contextMeetingModeEnabled = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_shield,
            title = "Night Wind-Down Mode",
            subtitle = "Auto-monochrome icons & stricter Mindful Pause during Wind-Down hours",
            checked = prefs.contextWindDownEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(contextWindDownEnabled = on) }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_alarm,
            title = "Wind-Down Schedule",
            subtitle = "Active between ${formatHour24(prefs.windDownStartHour)} and ${formatHour24(prefs.windDownEndHour)}",
            chipText = "${prefs.windDownStartHour}:00–${prefs.windDownEndHour}:00",
            chipAccent = prefs.contextWindDownEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            val nextStart = when (prefs.windDownStartHour) {
                20 -> 21
                21 -> 22
                22 -> 23
                else -> 20
            }
            val nextEnd = when (prefs.windDownEndHour) {
                5 -> 6
                6 -> 7
                else -> 5
            }
            graph.store.updatePrefs { it.copy(windDownStartHour = nextStart, windDownEndHour = nextEnd) }
            rebuildUi()
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_ride,
            title = "Before You Leave Card",
            subtitle = "Morning unplug & 15m pre-event departure brief fusing battery, Watch/Buds, weather & Maps",
            checked = prefs.departureCardEnabled,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) { on ->
            graph.store.updatePrefs { it.copy(departureCardEnabled = on) }
        }

        // Keep-Active Presence Mode controls
        ui.addSectionHeader("Keep-Active Mode (Pocket-Safe)")
        ui.addActionRow(
            iconRes = R.drawable.ic_timer,
            title = "Start Keep-Active for an App",
            subtitle = "Pick Webex, Teams, or any app to keep active on a timer",
            chipText = "Launch",
            chipAccent = true,
            pos = OrbitUi.SegmentPos.TOP
        ) {
            val allApps = graph.catalog.snapshot.value.apps
            AppPickerSheet.show(
                context = this,
                title = "Choose App to Keep Active",
                actionLabel = "Continue",
                apps = allApps,
                iconPipeline = graph.iconPipeline,
                showTitleInput = false,
                preselectedKeys = emptySet(),
                allowEmptyConfirm = false,
                singleSelect = true
            ) { _, picked ->
                val key = picked.firstOrNull() ?: return@show
                val entry = allApps.firstOrNull { it.key == key } ?: return@show
                KeepActiveLaunchSheet.show(this, entry, graph.store)
            }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = "Micro-Scroll Pulse Interval",
            subtitle = "Gentle zero-tap scroll frequency while target app is open",
            chipText = "Every ${prefs.keepActivePulseIntervalMinutes}m",
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            val next = when (prefs.keepActivePulseIntervalMinutes) {
                1 -> 2
                2 -> 3
                3 -> 4
                else -> 1
            }
            graph.store.updatePrefs { it.copy(keepActivePulseIntervalMinutes = next) }
            rebuildUi()
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_shield,
            title = "Pocket Touch-Lock Shield",
            subtitle = if (Settings.canDrawOverlays(this)) {
                "OLED pure-black overlay blocks accidental pocket touches"
            } else {
                "Requires Display Over Other Apps permission"
            },
            checked = prefs.keepActivePocketShield,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(keepActivePocketShield = on) }
            if (on && !Settings.canDrawOverlays(this)) {
                runCatching {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                    )
                }
            }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = "Gentle Micro-Scroll Pulse",
            subtitle = "Briefly pulses the active app so status stays Green/Active",
            checked = prefs.keepActiveMicroScroll,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(keepActiveMicroScroll = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_lock,
            title = "Auto-Lock Screen When Done",
            subtitle = "Returns Home & locks screen safely at 0:00 (ideal for pocket)",
            checked = prefs.keepActiveLockOnFinish,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) { on ->
            graph.store.updatePrefs { it.copy(keepActiveLockOnFinish = on) }
        }

        ui.addSectionHeader("Compulsive-Check Guard (Smart Auto-Mindful)")
        ui.addSwitch(
            iconRes = R.drawable.ic_shield,
            title = "Auto-Pause Rapid Micro-Checks",
            subtitle = "Temporarily enables Mindful Pause for 1h after repeated <30s opens in 12m (zero content read)",
            checked = prefs.compulsiveCheckGuardEnabled,
            pos = OrbitUi.SegmentPos.TOP
        ) { on ->
            graph.store.updatePrefs { it.copy(compulsiveCheckGuardEnabled = on) }
            if (on && !OrbitAccessibilityService.isRunning()) {
                Toast.makeText(
                    this,
                    "Enable Orbit Accessibility Service so Orbit can detect rapid app switches",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = "Micro-Check Threshold",
            subtitle = "Trigger temporary 1h Mindful Pause after this many quick checks in 12m",
            chipText = "${prefs.compulsiveCheckThreshold} checks",
            chipAccent = prefs.compulsiveCheckGuardEnabled,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) {
            val next = when (prefs.compulsiveCheckThreshold) {
                3 -> 4
                4 -> 5
                else -> 3
            }
            graph.store.updatePrefs { it.copy(compulsiveCheckThreshold = next) }
            rebuildUi()
        }
    }

    private fun renderPermissionsPage(prefs: OrbitPrefs) {
        // ---- Phase 9: Opt-In Online Features & Passive Coarse Location (Default OFF) ----
        ui.addSectionHeader("Online Features & Passive Location (Opt-In)")
        ui.addSwitch(
            iconRes = R.drawable.ic_weather,
            title = "Enable Online Features",
            subtitle = "Default OFF. Keyless HTTPS only for Weather, FX & ? Answers — zero tracking or background polling",
            checked = prefs.onlineFeaturesEnabled,
            pos = OrbitUi.SegmentPos.TOP
        ) { on ->
            graph.store.updatePrefs { it.copy(onlineFeaturesEnabled = on) }
            if (on && graph.store.prefs.value.onlineWeatherEnabled) {
                lifecycleScope.launch { graph.onlineFeaturesEngine.refreshWeatherIfNeeded(force = false) }
            }
            rebuildUi()
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_weather,
            title = "Weather Above Day & Date",
            subtitle = "Open-Meteo 45m cache shown directly above the date header (refreshes on Home resume)",
            checked = prefs.onlineWeatherEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(onlineWeatherEnabled = on) }
            if (on && graph.store.prefs.value.onlineFeaturesEnabled) {
                lifecycleScope.launch { graph.onlineFeaturesEngine.refreshWeatherIfNeeded(force = false) }
            }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = "Temperature Unit",
            subtitle = "Display header weather in Fahrenheit or Celsius",
            chipText = if (prefs.weatherUseFahrenheit) "°F" else "°C",
            chipAccent = prefs.onlineFeaturesEnabled && prefs.onlineWeatherEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            graph.store.updatePrefs { it.copy(weatherUseFahrenheit = !it.weatherUseFahrenheit) }
            rebuildUi()
        }
        val coarseGranted = SettingsSystemHelper.hasPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
        ui.addSwitch(
            iconRes = R.drawable.ic_weather,
            title = "Passive Coarse Location",
            subtitle = if (coarseGranted) {
                "Reads last-known cell/Wi-Fi only (~1 km rounded, zero GPS radio wake)"
            } else {
                "Optional: allow coarse location for automatic local weather (never uses GPS)"
            },
            checked = prefs.passiveLocationEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(passiveLocationEnabled = on) }
            if (on && !coarseGranted) {
                permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION))
            } else if (on && graph.store.prefs.value.onlineFeaturesEnabled) {
                lifecycleScope.launch { graph.onlineFeaturesEngine.refreshWeatherIfNeeded(force = true) }
            }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_search,
            title = "Manual Weather City",
            subtitle = prefs.manualWeatherCity.ifBlank { "Set a city if you prefer zero location permissions" },
            chipText = if (prefs.manualWeatherCity.isBlank()) "Set City" else "Change",
            chipAccent = prefs.onlineFeaturesEnabled && prefs.onlineWeatherEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            showManualCitySheet(prefs)
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = "Google Suggestions & Live Currency",
            subtitle = "Live Google search suggestions for ? <prompt> or when Google is the only result (4+ chars), plus 6h ECB FX",
            checked = prefs.onlineAnswersEnabled,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) { on ->
            graph.store.updatePrefs { it.copy(onlineAnswersEnabled = on) }
        }

        // ---- Phase 9: Optional Usage Access ----
        ui.addSectionHeader("Usage Access (Optional)")
        val usageGranted = UsageAccessSource.hasPermission(this)
        ui.addSwitch(
            iconRes = R.drawable.ic_timer,
            title = "Real Screen-Time & Smart MRU Dock",
            subtitle = "Shows today's real usage in Mindful Pause & improves recent Dock slot (on-demand only)",
            checked = prefs.usageAccessEnabled,
            pos = OrbitUi.SegmentPos.TOP
        ) { on ->
            graph.store.updatePrefs { it.copy(usageAccessEnabled = on) }
            if (on && !usageGranted) {
                UsageAccessSource.openSettings(this)
            }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_shield,
            title = "Usage Access Permission",
            subtitle = if (usageGranted) "Granted — queried only on Mindful Pause & Home resume" else "Tap Allow to enable Android Usage Access for Orbit",
            chipText = if (usageGranted) "Granted" else "Allow",
            chipAccent = !usageGranted,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) {
            UsageAccessSource.openSettings(this)
        }

        ui.addSectionHeader("System Permissions")
        val isHome = SettingsSystemHelper.isDefaultHome(this)
        ui.addActionRow(
            iconRes = R.drawable.ic_apps,
            title = "Default Home Launcher",
            subtitle = if (isHome) "Orbit is your active Home app" else "Required for Home button & app shortcuts",
            chipText = if (isHome) "Active" else "Set Default",
            chipAccent = !isHome,
            pos = OrbitUi.SegmentPos.TOP
        ) {
            requestDefaultHome()
        }

        val notifOn = OrbitNotificationListener.isEnabled(this)
        ui.addActionRow(
            iconRes = R.drawable.ic_sparkle,
            title = "Notification Access",
            subtitle = "Powers live activities, Smartspace alerts, media controls & unread dots",
            chipText = if (notifOn) "Granted" else "Enable",
            chipAccent = !notifOn,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        val overlayOn = Settings.canDrawOverlays(this)
        ui.addActionRow(
            iconRes = R.drawable.ic_shield,
            title = "Display Over Other Apps",
            subtitle = "Optional OLED Pocket Touch-Lock Shield for Keep-Active mode",
            chipText = if (overlayOn) "Granted" else "Allow",
            chipAccent = !overlayOn,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            }
        }

        val calGranted = SettingsSystemHelper.hasPermission(this, Manifest.permission.READ_CALENDAR)
        ui.addActionRow(
            iconRes = R.drawable.ic_calendar,
            title = "Calendar Access",
            subtitle = "Reads local calendar instances for upcoming meetings",
            chipText = if (calGranted) "Granted" else "Allow",
            chipAccent = !calGranted,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            permissionLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR))
        }

        val contactsGranted = SettingsSystemHelper.hasPermission(this, Manifest.permission.READ_CONTACTS)
        ui.addActionRow(
            iconRes = R.drawable.ic_phone,
            title = "Contacts Access",
            subtitle = "Enables instant people search in Command Palette",
            chipText = if (contactsGranted) "Granted" else "Allow",
            chipAccent = !contactsGranted,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            permissionLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS))
        }

        val btGranted = SettingsSystemHelper.hasPermission(this, Manifest.permission.BLUETOOTH_CONNECT) &&
            SettingsSystemHelper.hasPermission(this, Manifest.permission.BLUETOOTH_SCAN)
        ui.addActionRow(
            iconRes = R.drawable.ic_bluetooth,
            title = "Bluetooth Devices",
            subtitle = "Enables 1-tap audio output switching & watch battery",
            chipText = if (btGranted) "Granted" else "Allow",
            chipAccent = !btGranted,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN
                )
            )
        }

        val accOn = OrbitAccessibilityService.isEnabled(this)
        ui.addActionRow(
            iconRes = R.drawable.ic_lock,
            title = "Accessibility Screen Lock",
            subtitle = "Strictly locks screen on double-tap (reads zero content)",
            chipText = if (accOn) "Active" else "Enable",
            chipAccent = !accOn,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        val screenshotGranted = ScreenshotHelper.hasScreenshotPermissions(this)
        ui.addActionRow(
            iconRes = R.drawable.ic_wallpaper,
            title = "Screenshot Actions",
            subtitle = if (screenshotGranted) {
                "Enabled — shows Copy & Copy & Delete when capturing"
            } else {
                "Tap Allow (choose 'Allow all' for photos) to detect screenshots"
            },
            chipText = if (screenshotGranted) "Granted" else "Allow",
            chipAccent = !screenshotGranted,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.POST_NOTIFICATIONS
                )
            )
        }

        val silentDeleteOn = ScreenshotHelper.hasSilentDeleteAccess(this)
        ui.addActionRow(
            iconRes = R.drawable.ic_delete,
            title = "Silent Screenshot Delete",
            subtitle = if (silentDeleteOn) {
                "Copy & Delete removes screenshots immediately in 1 tap"
            } else {
                "Allow media management to delete screenshots without prompting"
            },
            chipText = if (silentDeleteOn) "Granted" else "Enable",
            chipAccent = !silentDeleteOn,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) {
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_REQUEST_MANAGE_MEDIA,
                        Uri.parse("package:$packageName")
                    )
                )
            }.onFailure {
                Toast.makeText(this, "Open Apps › Special app access › Media management", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun renderBackupPage(prefs: OrbitPrefs) {
        ui.addSectionHeader("Private Vault, Snippets & Quiet Digest")
        ui.addActionRow(
            iconRes = R.drawable.ic_lock,
            title = "Open Private Vault",
            subtitle = "Biometric-locked hidden apps (${prefs.hiddenApps.size}) & private notes (${graph.store.notes.value.count { it.isPrivate }})",
            chipText = "Unlock",
            chipAccent = true,
            pos = OrbitUi.SegmentPos.TOP
        ) {
            privateVaultController.requestUnlock()
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_note,
            title = "Text Snippets (${graph.store.snippets.value.size})",
            subtitle = "Manage reusable ;trigger snippets for Command Palette",
            chipText = "Manage",
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            SnippetManagerSheet.show(this, palette, graph.store)
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = "Catch-Up Capsule (Focus Digest)",
            subtitle = "Group non-urgent alerts in Feed during Work/Evening Focus while VIPs & OTPs punch through",
            checked = prefs.catchUpCapsuleEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(catchUpCapsuleEnabled = on) }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_sparkle,
            title = "Quiet Digest Apps (${prefs.digestOnlyPackages.size})",
            subtitle = "Apps routed quietly to Feed instead of Smartspace",
            chipText = if (prefs.digestOnlyPackages.isEmpty()) "None" else "Clear All",
            chipAccent = prefs.digestOnlyPackages.isNotEmpty(),
            pos = OrbitUi.SegmentPos.BOTTOM
        ) {
            if (prefs.digestOnlyPackages.isNotEmpty()) {
                graph.store.updatePrefs { it.copy(digestOnlyPackages = emptySet()) }
                Toast.makeText(this, "Quiet Digest apps restored to Smartspace", Toast.LENGTH_SHORT).show()
                rebuildUi()
            } else {
                Toast.makeText(this, "Long-press a Smartspace alert › tap Digest to quiet an app", Toast.LENGTH_SHORT).show()
            }
        }

        ui.addSectionHeader("Backup & Restore")
        ui.addActionRow(
            iconRes = R.drawable.ic_share,
            title = "Export Orbit Backup",
            subtitle = "Save layout, snippets & public notes to .orbit.json (Private Vault stays local)",
            chipText = "Export",
            chipAccent = true,
            pos = OrbitUi.SegmentPos.TOP
        ) {
            exportBackupLauncher.launch("orbit-backup.orbit.json")
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = "Restore Orbit Backup",
            subtitle = "Load saved layout, preferences, snippets & public notes from a backup file",
            chipText = "Import",
            chipAccent = false,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) {
            importBackupLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
        }
    }

    private fun showPlaceCardsManagerSheet() {
        val currentCards = graph.store.placeCards.value
        OrbitUi.createBottomSheet(
            context = this,
            palette = palette,
            title = "Instant Place Cards",
            subtitle = "Zero-GPS unlock check using OS passive location + Calendar events"
        ) { dialog, col ->
            col.addView(
                OrbitUi.sheetActionRow(
                    context = this,
                    palette = palette,
                    iconRes = R.drawable.ic_add,
                    title = "Add Place Card",
                    subtitle = "Save current location or Calendar keywords + App / QR / Pass Image",
                    pos = OrbitUi.SegmentPos.SINGLE,
                    tintPrimary = true,
                    bottomMarginDp = if (currentCards.isEmpty()) 0 else 10
                ) {
                    dialog.dismiss()
                    showAddPlaceCardDialog()
                }
            )

            if (currentCards.isEmpty()) {
                col.addView(TextView(this).apply {
                    text = "No Place Cards yet. Add Costco, Ace Pickleball Club, or any gym/venue!"
                    textSize = 13f
                    setTextColor(palette.onSurfaceVariant)
                    setPadding(dp(4), dp(8), dp(4), dp(4))
                })
            } else {
                currentCards.forEachIndexed { idx, card ->
                    val pos = when {
                        currentCards.size == 1 -> OrbitUi.SegmentPos.SINGLE
                        idx == 0 -> OrbitUi.SegmentPos.TOP
                        idx == currentCards.lastIndex -> OrbitUi.SegmentPos.BOTTOM
                        else -> OrbitUi.SegmentPos.MIDDLE
                    }
                    val actionSummary = when (card.actionType) {
                        PlaceCardActionType.APP -> if (card.targetShortcutId.isNotBlank()) {
                            "Shortcut: ${card.targetShortcutLabel.ifBlank { card.targetPackage }}"
                        } else {
                            card.targetPackage.ifBlank { "No app" }
                        }
                        PlaceCardActionType.QR_TEXT -> "Offline QR"
                        PlaceCardActionType.PASS_IMAGE -> "Pass image"
                    }
                    val totalPins = (if (card.latitude != null && card.longitude != null) 1 else 0) + card.extraPins.size
                    val triggerSummary = listOfNotNull(
                        if (totalPins == 1) "${card.radiusMeters}m" else if (totalPins > 1) "$totalPins locations • ${card.radiusMeters}m" else null,
                        if (card.matchAnyBranchOnline) "Any branch" else null,
                        if (card.calendarKeywords.isNotEmpty()) card.calendarKeywords.joinToString(",") else null
                    ).joinToString(" • ").ifBlank { "Calendar / Nav match" }

                    col.addView(
                        OrbitUi.sheetActionRow(
                            context = this,
                            palette = palette,
                            iconRes = if (card.actionType == PlaceCardActionType.APP) R.drawable.ic_apps else R.drawable.ic_qr_code,
                            title = if (card.enabled) card.name else "${card.name} (Paused)",
                            subtitle = "$actionSummary • $triggerSummary",
                            pos = pos,
                            tintPrimary = card.enabled,
                            bottomMarginDp = if (idx == currentCards.lastIndex) 0 else 2
                        ) {
                            val opts = arrayOf(
                                if (card.enabled) "Pause Card" else "Enable Card",
                                "+ Add Another Branch",
                                if (card.matchAnyBranchOnline) "Any Branch Online: ON (tap to turn OFF)" else "Any Branch Online: OFF (tap to turn ON)",
                                "Delete Card"
                            )
                            androidx.appcompat.app.AlertDialog.Builder(this)
                                .setTitle(card.name)
                                .setItems(opts) { _, which ->
                                    when (which) {
                                        0 -> {
                                            graph.store.upsertPlaceCard(card.copy(enabled = !card.enabled))
                                            dialog.dismiss()
                                            rebuildUi()
                                            showPlaceCardsManagerSheet()
                                        }
                                        1 -> {
                                            dialog.dismiss()
                                            showAddBranchDialog(card)
                                        }
                                        2 -> {
                                            val nextOnline = !card.matchAnyBranchOnline
                                            graph.store.upsertPlaceCard(card.copy(matchAnyBranchOnline = nextOnline))
                                            if (nextOnline && !graph.store.prefs.value.onlineFeaturesEnabled) {
                                                Toast.makeText(this, "Enable Online Features in Permissions for Any Branch check", Toast.LENGTH_LONG).show()
                                            }
                                            dialog.dismiss()
                                            rebuildUi()
                                            showPlaceCardsManagerSheet()
                                        }
                                        3 -> {
                                            PlacePassStore.deletePassImage(this, card.passImageFileName)
                                            graph.store.deletePlaceCard(card.id)
                                            dialog.dismiss()
                                            rebuildUi()
                                            showPlaceCardsManagerSheet()
                                        }
                                    }
                                }
                                .setNegativeButton("Close", null)
                                .show()
                        }
                    )
                }
            }
        }.show()
    }

    private fun showAddPlaceCardDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(4))
        }
        val nameInput = android.widget.EditText(this).apply {
            hint = "Place name (e.g. Costco, Ace Pickleball)"
            isSingleLine = true
        }
        val subtitleInput = android.widget.EditText(this).apply {
            hint = "Subtitle / note (optional)"
            isSingleLine = true
        }
        val keywordsInput = android.widget.EditText(this).apply {
            hint = "Calendar keywords (comma-separated)"
            isSingleLine = true
        }
        val locationLookupInput = android.widget.EditText(this).apply {
            hint = "Paste Google Maps link, address, or place + city"
            isSingleLine = true
        }
        box.addView(nameInput)
        box.addView(subtitleInput)
        box.addView(keywordsInput)
        box.addView(locationLookupInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })

        var capturedLat: Double? = null
        var capturedLon: Double? = null
        var radiusMeters = if (InstantPlaceCardEngine.hasFineLocationPermission(this)) 350 else 1500
        var matchAnyBranch = false
        var selectedType = PlaceCardActionType.APP
        var selectedPackage = ""
        var pickedImageUri: Uri? = null

        val locBtn = TextView(this).apply {
            text = "Use Current Passive Location"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(palette.onPrimaryContainer)
            background = OrbitUi.rippleCard(palette.primaryContainer, dp(12).toFloat(), palette)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val findLocBtn = TextView(this).apply {
            text = "Find Location from Link / Address"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(palette.onPrimaryContainer)
            background = OrbitUi.rippleCard(palette.primaryContainer, dp(12).toFloat(), palette)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        findLocBtn.setOnClickListener {
            val query = locationLookupInput.text?.toString()?.trim().orEmpty()
            if (query.isEmpty()) {
                Toast.makeText(this, "Paste a Google Maps link, address, or place + city", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            findLocBtn.text = "Finding…"
            findLocBtn.isEnabled = false
            lifecycleScope.launch {
                val resolved = InstantPlaceCardEngine.resolveLocationInput(this@SettingsActivity, query)
                findLocBtn.text = "Find Location from Link / Address"
                findLocBtn.isEnabled = true
                if (resolved != null) {
                    capturedLat = resolved.latitude
                    capturedLon = resolved.longitude
                    val coordStr = String.format(
                        java.util.Locale.US,
                        "%.4f, %.4f",
                        resolved.latitude,
                        resolved.longitude
                    )
                    locBtn.text = if (!resolved.label.isNullOrBlank()) {
                        "Saved (${resolved.label}: $coordStr)"
                    } else {
                        "Saved ($coordStr)"
                    }
                    if (nameInput.text?.toString()?.trim().isNullOrEmpty() && !resolved.label.isNullOrBlank()) {
                        nameInput.setText(resolved.label)
                    }
                    Toast.makeText(this@SettingsActivity, "Location found", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(
                        this@SettingsActivity,
                        "Could not resolve — try adding city/zip or pasting a Google Maps link",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        val radiusBtn = TextView(this).apply {
            text = "Radius: ${radiusMeters}m"
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTextColor(palette.onSurface)
            background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(12).toFloat(), palette)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener {
                radiusMeters = when (radiusMeters) {
                    300 -> 800
                    800 -> 1500
                    1500 -> 3000
                    else -> 300
                }
                text = "Radius: ${radiusMeters}m"
            }
        }
        locBtn.setOnClickListener {
            if (!InstantPlaceCardEngine.hasFineLocationPermission(this) &&
                !InstantPlaceCardEngine.hasCoarseLocationPermission(this)
            ) {
                permissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
                Toast.makeText(this, "Grant Location, then tap again (optional if using Calendar)", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val fix = InstantPlaceCardEngine.readPassiveLocation(this)
            if (fix != null) {
                capturedLat = fix.latitude
                capturedLon = fix.longitude
                locBtn.text = "Saved (${String.format(java.util.Locale.US, "%.4f, %.4f", fix.latitude, fix.longitude)})"
            } else {
                Toast.makeText(this, "No recent passive fix yet — Calendar / Nav still work", Toast.LENGTH_LONG).show()
            }
        }
        val anyBranchBtn = TextView(this).apply {
            text = "Any Branch Anywhere (Online on Unlock): OFF"
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTextColor(palette.onSurface)
            background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(12).toFloat(), palette)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener {
                matchAnyBranch = !matchAnyBranch
                text = if (matchAnyBranch) {
                    "Any Branch Anywhere (Online on Unlock): ON"
                } else {
                    "Any Branch Anywhere (Online on Unlock): OFF"
                }
                setTextColor(if (matchAnyBranch) palette.onPrimaryContainer else palette.onSurface)
                background = OrbitUi.rippleCard(
                    if (matchAnyBranch) palette.primaryContainer else palette.surfaceContainerHighest,
                    dp(12).toFloat(),
                    palette
                )
            }
        }
        box.addView(findLocBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })
        box.addView(locBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })
        box.addView(radiusBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })
        box.addView(anyBranchBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })

        val qrInput = android.widget.EditText(this).apply {
            hint = "QR code content (e.g. member ID or URL)"
            isSingleLine = true
            visibility = android.view.View.GONE
        }
        val targetActionBtn = TextView(this).apply {
            text = "Choose App to Launch…"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(palette.onPrimaryContainer)
            background = OrbitUi.rippleCard(palette.primaryContainer, dp(12).toFloat(), palette)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val modeBtn = TextView(this).apply {
            text = "Action: Open App (tap to switch)"
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTextColor(palette.onSurface)
            background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(12).toFloat(), palette)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener {
                selectedType = when (selectedType) {
                    PlaceCardActionType.APP -> PlaceCardActionType.QR_TEXT
                    PlaceCardActionType.QR_TEXT -> PlaceCardActionType.PASS_IMAGE
                    PlaceCardActionType.PASS_IMAGE -> PlaceCardActionType.APP
                }
                when (selectedType) {
                    PlaceCardActionType.APP -> {
                        text = "Action: Open App (tap to switch)"
                        qrInput.visibility = android.view.View.GONE
                        targetActionBtn.visibility = android.view.View.VISIBLE
                        targetActionBtn.text = if (selectedPackage.isNotBlank()) "App: $selectedPackage" else "Choose App to Launch…"
                    }
                    PlaceCardActionType.QR_TEXT -> {
                        text = "Action: Offline QR Code (tap to switch)"
                        qrInput.visibility = android.view.View.VISIBLE
                        targetActionBtn.visibility = android.view.View.GONE
                    }
                    PlaceCardActionType.PASS_IMAGE -> {
                        text = "Action: Pass Image (tap to switch)"
                        qrInput.visibility = android.view.View.GONE
                        targetActionBtn.visibility = android.view.View.VISIBLE
                        targetActionBtn.text = if (pickedImageUri != null) "Pass Image Selected" else "Pick Pass / QR Image…"
                    }
                }
            }
        }
        targetActionBtn.setOnClickListener {
            when (selectedType) {
                PlaceCardActionType.APP -> {
                    val allApps = graph.catalog.snapshot.value.apps
                    AppPickerSheet.show(
                        context = this,
                        title = "Choose App for Place Card",
                        actionLabel = "Select",
                        apps = allApps,
                        iconPipeline = graph.iconPipeline,
                        showTitleInput = false,
                        preselectedKeys = emptySet(),
                        allowEmptyConfirm = false,
                        singleSelect = true
                    ) { _, picked ->
                        val pkg = picked.firstOrNull()?.packageName ?: return@show
                        selectedPackage = pkg
                        targetActionBtn.text = "App: ${resolveAppLabel(picked.first())}"
                    }
                }
                PlaceCardActionType.PASS_IMAGE -> {
                    pendingPlacePassImageCallback = { uri ->
                        pickedImageUri = uri
                        targetActionBtn.text = "Pass Image Selected"
                    }
                    pickPlacePassImageLauncher.launch("image/*")
                }
                PlaceCardActionType.QR_TEXT -> Unit
            }
        }
        box.addView(modeBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })
        box.addView(targetActionBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })
        box.addView(qrInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })

        val scrollWrapper = ScrollView(this).apply {
            addView(box)
        }

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("New Instant Place Card")
            .setView(scrollWrapper)
            .setPositiveButton("Save") { _, _ ->
                val cleanName = nameInput.text?.toString()?.trim().orEmpty()
                if (cleanName.isEmpty()) {
                    Toast.makeText(this, "Enter a place name", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val keywords = keywordsInput.text?.toString().orEmpty()
                    .split(',')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                val cardId = java.util.UUID.randomUUID().toString()
                val baseCard = InstantPlaceCard(
                    id = cardId,
                    name = cleanName,
                    subtitle = subtitleInput.text?.toString()?.trim().orEmpty(),
                    latitude = capturedLat,
                    longitude = capturedLon,
                    radiusMeters = radiusMeters,
                    calendarKeywords = keywords,
                    actionType = selectedType,
                    targetPackage = if (selectedType == PlaceCardActionType.APP) selectedPackage else "",
                    qrContent = if (selectedType == PlaceCardActionType.QR_TEXT) qrInput.text?.toString()?.trim().orEmpty() else "",
                    matchAnyBranchOnline = matchAnyBranch
                )
                val imgUri = pickedImageUri
                if (selectedType == PlaceCardActionType.PASS_IMAGE && imgUri != null) {
                    lifecycleScope.launch {
                        val savedName = withContext(Dispatchers.IO) {
                            PlacePassStore.savePassImageFromUri(this@SettingsActivity, cardId, imgUri)
                        }
                        graph.store.upsertPlaceCard(baseCard.copy(passImageFileName = savedName))
                        graph.smartspace.refreshPassiveLocation()
                        rebuildUi()
                        Toast.makeText(this@SettingsActivity, "Saved $cleanName", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    graph.store.upsertPlaceCard(baseCard)
                    graph.smartspace.refreshPassiveLocation()
                    rebuildUi()
                    Toast.makeText(this, "Saved $cleanName", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAddBranchDialog(card: InstantPlaceCard) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(4))
        }
        val labelInput = android.widget.EditText(this).apply {
            hint = "Branch label (optional, e.g. Cedar Park)"
            isSingleLine = true
        }
        val lookupInput = android.widget.EditText(this).apply {
            hint = "Paste Google Maps link, address, or city"
            isSingleLine = true
        }
        box.addView(labelInput)
        box.addView(lookupInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })

        var branchLat: Double? = null
        var branchLon: Double? = null

        val statusBtn = TextView(this).apply {
            text = "Find Location from Link / Address"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(palette.onPrimaryContainer)
            background = OrbitUi.rippleCard(palette.primaryContainer, dp(12).toFloat(), palette)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val passiveBtn = TextView(this).apply {
            text = "Use Current Passive Location"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(palette.onSurface)
            background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(12).toFloat(), palette)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        statusBtn.setOnClickListener {
            val q = lookupInput.text?.toString()?.trim().orEmpty()
            if (q.isEmpty()) {
                Toast.makeText(this, "Enter a Google Maps link or address", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            statusBtn.text = "Finding…"
            statusBtn.isEnabled = false
            lifecycleScope.launch {
                val res = InstantPlaceCardEngine.resolveLocationInput(this@SettingsActivity, q)
                statusBtn.text = "Find Location from Link / Address"
                statusBtn.isEnabled = true
                if (res != null) {
                    branchLat = res.latitude
                    branchLon = res.longitude
                    statusBtn.text = "Found (${String.format(java.util.Locale.US, "%.4f, %.4f", res.latitude, res.longitude)})"
                    if (labelInput.text?.toString()?.trim().isNullOrEmpty() && !res.label.isNullOrBlank()) {
                        labelInput.setText(res.label)
                    }
                } else {
                    Toast.makeText(this@SettingsActivity, "Location not found", Toast.LENGTH_SHORT).show()
                }
            }
        }
        passiveBtn.setOnClickListener {
            if (!InstantPlaceCardEngine.hasFineLocationPermission(this) &&
                !InstantPlaceCardEngine.hasCoarseLocationPermission(this)
            ) {
                permissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
                return@setOnClickListener
            }
            val fix = InstantPlaceCardEngine.readPassiveLocation(this)
            if (fix != null) {
                branchLat = fix.latitude
                branchLon = fix.longitude
                passiveBtn.text = "Saved (${String.format(java.util.Locale.US, "%.4f, %.4f", fix.latitude, fix.longitude)})"
            } else {
                Toast.makeText(this, "No passive fix yet", Toast.LENGTH_SHORT).show()
            }
        }
        box.addView(statusBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })
        box.addView(passiveBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Add Branch to ${card.name}")
            .setView(box)
            .setPositiveButton("Add") { _, _ ->
                val lat = branchLat
                val lon = branchLon
                if (lat == null || lon == null) {
                    Toast.makeText(this, "Select or find a location first", Toast.LENGTH_SHORT).show()
                    showPlaceCardsManagerSheet()
                    return@setPositiveButton
                }
                val newPin = PlaceBranchPin(
                    latitude = lat,
                    longitude = lon,
                    label = labelInput.text?.toString()?.trim().orEmpty()
                )
                graph.store.upsertPlaceCard(card.copy(extraPins = card.extraPins + newPin))
                graph.smartspace.refreshPassiveLocation()
                Toast.makeText(this, "Branch added to ${card.name}", Toast.LENGTH_SHORT).show()
                rebuildUi()
                showPlaceCardsManagerSheet()
            }
            .setNegativeButton("Cancel") { _, _ ->
                showPlaceCardsManagerSheet()
            }
            .show()
    }

    private fun showManualCitySheet(prefs: OrbitPrefs) {
        val sheet = OrbitUi.createBottomSheet(
            context = this,
            palette = palette,
            title = "Manual Weather City",
            subtitle = "Resolved once via Open-Meteo — works with zero location permissions"
        ) { dialog, col ->
            val input = android.widget.EditText(this).apply {
                hint = "City name (e.g. Seattle, London, Tokyo)"
                setText(prefs.manualWeatherCity)
                textSize = 15f
                isSingleLine = true
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(palette.surfaceContainerHighest)
                    setStroke(dp(1), (0x33 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
                }
            }
            val saveBtn = TextView(this).apply {
                text = "Save & Refresh Weather"
                textSize = 14f
                gravity = Gravity.CENTER
                minHeight = dp(48)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
                background = OrbitUi.rippleCard(palette.primaryContainer, dp(16).toFloat(), palette)
                setPadding(dp(16), dp(12), dp(16), dp(12))
                setOnClickListener {
                    val city = input.text?.toString()?.trim().orEmpty()
                    if (city.isEmpty()) {
                        graph.store.updatePrefs {
                            it.copy(manualWeatherCity = "", manualWeatherLat = null, manualWeatherLon = null)
                        }
                        dialog.dismiss()
                        rebuildUi()
                        return@setOnClickListener
                    }
                    if (!graph.store.prefs.value.onlineFeaturesEnabled) {
                        Toast.makeText(this@SettingsActivity, "Enable Online Features above first", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    text = "Looking up $city…"
                    isEnabled = false
                    lifecycleScope.launch {
                        val geo = graph.onlineFeaturesEngine.geocodeCity(city)
                        if (geo != null) {
                            graph.store.updatePrefs {
                                it.copy(
                                    manualWeatherCity = geo.displayName,
                                    manualWeatherLat = geo.latitude,
                                    manualWeatherLon = geo.longitude
                                )
                            }
                            graph.onlineFeaturesEngine.refreshWeatherIfNeeded(force = true)
                            Toast.makeText(this@SettingsActivity, "Saved ${geo.displayName}", Toast.LENGTH_SHORT).show()
                            dialog.dismiss()
                            rebuildUi()
                        } else {
                            text = "Save & Refresh Weather"
                            isEnabled = true
                            Toast.makeText(this@SettingsActivity, "City not found or offline", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            col.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            })
            col.addView(saveBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        sheet.show()
    }

    private fun formatHour24(hour: Int): String {
        val h = hour.coerceIn(0, 23)
        return when {
            h == 0 -> "12:00 AM"
            h < 12 -> "$h:00 AM"
            h == 12 -> "12:00 PM"
            else -> "${h - 12}:00 PM"
        }
    }

    private fun syncIconPipelineStyle() {
        graph.iconPipeline.updateStyle(IconRenderStyle.from(graph.store.prefs.value, palette))
    }

    private fun requestDefaultHome() {
        val roleIntent = SettingsSystemHelper.createDefaultHomeRoleIntent(this)
        if (roleIntent != null) {
            roleLauncher.launch(roleIntent)
        } else {
            runCatching { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    private data class HubCategory(
        val page: SettingsPage,
        val iconRes: Int,
        val title: String,
        val subtitle: String
    )

    companion object {
        const val EXTRA_INITIAL_PAGE = "orbit_initial_page"
    }
}
