package com.orbit.launcher

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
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
import com.google.android.material.snackbar.Snackbar
import com.orbit.launcher.apps.IconRenderStyle
import com.orbit.launcher.billing.OrbitProFeature
import com.orbit.launcher.billing.OrbitProSheet
import com.orbit.launcher.billing.ProTier
import com.orbit.launcher.core.AccentPaletteMode
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.BlurStyle
import com.orbit.launcher.edge.EdgeFlickPolicy
import com.orbit.launcher.edge.EdgeSide
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HapticIntensity
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.HomeGestureAction
import com.orbit.launcher.core.HomeGestureResolver
import com.orbit.launcher.core.HomeGestureSlot
import com.orbit.launcher.core.InstantPlaceCard
import com.orbit.launcher.core.OemCompatProfile
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitCapabilities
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
import com.orbit.launcher.search.UniversalAppRouter
import com.orbit.launcher.settings.SettingsCategory
import com.orbit.launcher.settings.SettingsDeviceHealthSheet
import com.orbit.launcher.settings.SettingsPlaceAndLocationSheets
import com.orbit.launcher.settings.SettingsPresetsEngine
import com.orbit.launcher.settings.SettingsSearchEngine
import com.orbit.launcher.settings.SettingsSearchItem
import com.orbit.launcher.settings.SettingsUniversalPickersSheet
import com.orbit.launcher.settings.StarterPresetId
import com.orbit.launcher.settings.StarterPresetSpec
import com.orbit.launcher.smartspace.InstantPlaceCardEngine
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.smartspace.PlacePassStore
import com.orbit.launcher.ui.OrbitRadii
import com.orbit.launcher.ui.OrbitSpacing
import com.orbit.launcher.ui.OrbitUiKit
import com.orbit.launcher.ui.PermissionDisclosureSheet
import com.orbit.launcher.ui.PermissionDisclosureSpec
import com.orbit.launcher.ui.SettingsSearchBarView
import com.orbit.launcher.ui.dp
import com.orbit.launcher.workspace.AppPickerSheet
import com.orbit.launcher.workspace.PrivateVaultController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
        GESTURES("Gestures & Edge Flick"),
        SMARTSPACE("Smartspace & Feed"),
        FOCUS_MINDFUL("Focus & Mindful Pause"),
        PERMISSIONS("Permissions & Privacy"),
        BACKUP("Vault, Snippets & Backup"),
        POWER_TOOLS("Power Tools")
    }

    private lateinit var graph: AppGraph
    private lateinit var rootContainer: LinearLayout
    private lateinit var headerContainer: LinearLayout
    private lateinit var topBarBackBtn: ImageView
    private lateinit var topBarTitle: TextView
    private lateinit var searchBarView: SettingsSearchBarView
    private lateinit var rootScroll: ScrollView
    private lateinit var contentCol: LinearLayout
    private lateinit var ui: SettingsComponents
    private lateinit var palette: OrbitPalette
    private lateinit var privateVaultController: PrivateVaultController
    private var currentPage: SettingsPage = SettingsPage.HUB
    private var searchQuery: String = ""
    private var pendingPlacePassImageCallback: ((Uri) -> Unit)? = null
    private var pendingProHighlight: OrbitProFeature? = null

    private val placeAndLocationSheets: SettingsPlaceAndLocationSheets by lazy {
        SettingsPlaceAndLocationSheets(object : SettingsPlaceAndLocationSheets.Host {
            override val activity get() = this@SettingsActivity
            override val graph get() = this@SettingsActivity.graph
            override val palette get() = this@SettingsActivity.palette
            override val scope get() = lifecycleScope
            override fun requestLocationPermissions() {
                permissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }
            override fun pickPlacePassImage(onPicked: (Uri) -> Unit) {
                pendingPlacePassImageCallback = onPicked
                pickPlacePassImageLauncher.launch(
                    androidx.activity.result.PickVisualMediaRequest(
                        ActivityResultContracts.PickVisualMedia.ImageOnly
                    )
                )
            }
            override fun resolveAppLabel(key: AppKey): String? = this@SettingsActivity.resolveAppLabel(key)
            override fun rebuildUi() = this@SettingsActivity.rebuildUi()
            override fun openProUpgrade(feature: OrbitProFeature, onUnlocked: () -> Unit) {
                openProSheet(highlight = feature, onUnlocked = onUnlocked)
            }
        })
    }

    private val pickPlacePassImageLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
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

        rootContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        headerContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(8))
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(10))
        }
        topBarBackBtn = ImageView(this).apply {
            setImageDrawable(ContextCompat.getDrawable(this@SettingsActivity, R.drawable.ic_arrow_back))
            contentDescription = "Back"
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener {
                when {
                    currentPage != SettingsPage.HUB -> navigateTo(SettingsPage.HUB)
                    searchQuery.isNotBlank() -> searchBarView.setQuery("", notify = true)
                    else -> finish()
                }
            }
        }
        topBarTitle = TextView(this).apply {
            textSize = 23f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        topBar.addView(topBarBackBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(10) })
        topBar.addView(topBarTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        headerContainer.addView(topBar)

        searchBarView = SettingsSearchBarView(this).apply {
            onQueryChanged = { query ->
                if (searchQuery != query) {
                    searchQuery = query
                    if (currentPage == SettingsPage.HUB) {
                        rebuildUi()
                    }
                }
            }
        }
        headerContainer.addView(
            searchBarView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        rootScroll = ScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        contentCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(4), dp(18), dp(28))
        }
        ui = SettingsComponents(this, contentCol) { palette }
        privateVaultController = PrivateVaultController(
            activity = this,
            store = graph.store,
            iconPipeline = graph.iconPipeline,
            paletteProvider = { palette },
            appsProvider = { graph.catalog.snapshot.value.apps },
            onLaunchApp = { entry, anchor -> graph.appLauncher.launch(entry, anchor) },
            canAddItemsProvider = { graph.proEntitlement.hasAccess(OrbitProFeature.PRIVATE_VAULT) },
            onProUpgradeRequired = { openProSheet(OrbitProFeature.PRIVATE_VAULT) }
        )
        rootScroll.addView(
            contentCol,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        rootContainer.addView(
            headerContainer,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        rootContainer.addView(
            rootScroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        setContentView(rootContainer)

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
                when {
                    currentPage != SettingsPage.HUB -> navigateTo(SettingsPage.HUB)
                    searchQuery.isNotBlank() -> searchBarView.setQuery("", notify = true)
                    else -> finish()
                }
            }
        })

        applyInitialPageIntent(intent)

        lifecycleScope.launch {
            var initialized = false
            graph.proEntitlement.entitlement.collect {
                if (initialized) {
                    graph.smartspace.refreshEntitlement()
                    rebuildUi()
                }
                initialized = true
            }
        }

        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val widthPx = resources.displayMetrics.widthPixels
            val sidePad = ((widthPx - dp(OrbitSpacing.MAX_CONTENT_WIDTH_DP)) / 2).coerceAtLeast(dp(18))
            headerContainer.setPadding(sidePad, bars.top + dp(10), sidePad, dp(8))
            contentCol.setPadding(sidePad, dp(4), sidePad, bars.bottom + dp(24))
            insets
        }
        ViewCompat.requestApplyInsets(rootContainer)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyInitialPageIntent(intent)
        rebuildUi()
        consumePendingProHighlightIfAny()
    }

    private fun applyInitialPageIntent(intent: Intent?) {
        pendingProHighlight = OrbitProFeature.fromId(intent?.getStringExtra(EXTRA_PRO_HIGHLIGHT))
        intent?.removeExtra(EXTRA_PRO_HIGHLIGHT)
        val raw = intent?.getStringExtra(EXTRA_INITIAL_PAGE)?.lowercase() ?: return
        currentPage = when (raw) {
            "backup" -> SettingsPage.BACKUP
            "gestures" -> SettingsPage.GESTURES
            "appearance" -> SettingsPage.APPEARANCE
            "layout" -> SettingsPage.HOME_LAYOUT
            "focus" -> SettingsPage.FOCUS_MINDFUL
            "permissions" -> SettingsPage.PERMISSIONS
            "smartspace" -> SettingsPage.SMARTSPACE
            "power_tools" -> if (OrbitCapabilities.isSideloadEdition) SettingsPage.POWER_TOOLS else SettingsPage.HUB
            else -> SettingsPage.HUB
        }
    }

    override fun onResume() {
        super.onResume()
        graph.billingManager.onActivityResumed()
        graph.smartspace.refreshPermissions()
        graph.edgeFlickController.syncState()
        graph.parkedCarController.syncRegistration()
        rebuildUi()
        consumePendingProHighlightIfAny()
    }

    override fun onPause() {
        graph.billingManager.onActivityPaused()
        super.onPause()
    }

    override fun onStop() {
        if (::privateVaultController.isInitialized) privateVaultController.lock()
        super.onStop()
    }

    private fun consumePendingProHighlightIfAny() {
        val highlight = pendingProHighlight ?: return
        pendingProHighlight = null
        intent?.removeExtra(EXTRA_PRO_HIGHLIGHT)
        rootContainer.post {
            if (!isFinishing && !isDestroyed) {
                openProSheet(highlight = highlight)
            }
        }
    }

    private fun openProSheet(
        highlight: OrbitProFeature? = null,
        onUnlocked: (() -> Unit)? = null
    ) {
        OrbitProSheet.show(
            activity = this,
            palette = palette,
            entitlementManager = graph.proEntitlement,
            billingManager = graph.billingManager,
            highlightFeature = highlight
        ) {
            graph.smartspace.refreshEntitlement()
            onUnlocked?.invoke()
            graph.edgeFlickController.syncState(previewPulse = false)
            graph.parkedCarController.syncRegistration()
            rebuildUi()
        }
    }

    private fun addProSwitch(
        feature: OrbitProFeature,
        iconRes: Int,
        title: String,
        subtitle: String,
        rawPrefEnabled: Boolean,
        pos: OrbitUi.SegmentPos,
        itemId: String? = null,
        onUnlockedEnable: () -> Unit,
        onToggleWhenEntitled: (Boolean) -> Unit
    ): MaterialSwitch {
        val hasAccess = graph.proEntitlement.hasAccess(feature)
        val displayChecked = graph.proEntitlement.effectiveSwitchChecked(feature, rawPrefEnabled)
        var switchRef: MaterialSwitch? = null
        var reverting = false
        switchRef = ui.addSwitch(
            iconRes = iconRes,
            title = title,
            subtitle = subtitle,
            checked = displayChecked,
            pos = pos,
            itemId = itemId,
            showProBadge = !hasAccess
        ) { on ->
            if (reverting) return@addSwitch
            if (!graph.proEntitlement.hasAccess(feature)) {
                reverting = true
                switchRef?.isChecked = false
                reverting = false
                openProSheet(highlight = feature) {
                    onUnlockedEnable()
                }
                return@addSwitch
            }
            onToggleWhenEntitled(on)
        }
        return switchRef
    }

    private fun navigateTo(page: SettingsPage, highlightItemId: String? = null) {
        if (currentPage == page && highlightItemId == null) return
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
        if (!highlightItemId.isNullOrBlank()) {
            rootScroll.post {
                val target = contentCol.findViewWithTag<View>(highlightItemId)
                if (target != null) {
                    val targetY = (target.top - dp(16)).coerceAtLeast(0)
                    rootScroll.smoothScrollTo(0, targetY)
                    OrbitUiKit.highlightRowPulse(target, palette)
                }
            }
        }
    }

    private fun rebuildUi() {
        val prefs = graph.store.prefs.value
        val hasThemePro = graph.proEntitlement.hasAccess(OrbitProFeature.CUSTOM_THEMES_AND_BLUR)
        val effectiveAccent = if (hasThemePro) prefs.accentPaletteMode else AccentPaletteMode.SYSTEM_DYNAMIC
        val effectiveBlurStyle = if (hasThemePro) prefs.blurStyle else BlurStyle.AUTO
        OrbitTheme.configure(effectiveAccent, prefs.wallpaperLabelContrast)
        OrbitUi.applyFeedbackPrefs(
            hapticsEnabled = prefs.hapticsEnabled,
            hapticIntensity = prefs.hapticIntensity
        )
        OrbitUi.blurEnabled = prefs.blurEnabled
        OrbitUi.blurStyle = effectiveBlurStyle
        palette = OrbitTheme.resolve(this)
        rootContainer.setBackgroundColor(palette.surface)
        rootScroll.setBackgroundColor(palette.surface)

        topBarBackBtn.setColorFilter(palette.onSurface)
        topBarBackBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHigh, dp(24).toFloat(), palette)
        topBarTitle.text = currentPage.title
        topBarTitle.setTextColor(palette.onSurface)

        searchBarView.visibility = if (currentPage == SettingsPage.HUB) View.VISIBLE else View.GONE
        if (currentPage == SettingsPage.HUB) {
            searchBarView.applyPalette(palette)
        }

        val pageCount = graph.store.layout.value.effectivePages().size
        contentCol.removeAllViews()

        when (currentPage) {
            SettingsPage.HUB -> renderHub(prefs, pageCount)
            SettingsPage.APPEARANCE -> renderAppearancePage(prefs)
            SettingsPage.HOME_LAYOUT -> renderHomeLayoutPage(prefs, pageCount)
            SettingsPage.GESTURES -> renderGesturesPage(prefs)
            SettingsPage.SMARTSPACE -> renderSmartspacePage(prefs)
            SettingsPage.FOCUS_MINDFUL -> renderFocusPage(prefs)
            SettingsPage.PERMISSIONS -> renderPermissionsPage(prefs)
            SettingsPage.BACKUP -> renderBackupPage(prefs)
            SettingsPage.POWER_TOOLS -> {
                if (OrbitCapabilities.isSideloadEdition) {
                    renderPowerToolsPage(prefs)
                } else {
                    renderHub(prefs, pageCount)
                }
            }
        }
    }

    private fun renderHub(prefs: OrbitPrefs, pageCount: Int) {
        if (searchQuery.isNotBlank()) {
            renderSearchResults()
            return
        }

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

        val entitlementState = graph.proEntitlement.entitlement.value
        ui.addProHubCard(entitlement = entitlementState) {
            if (entitlementState.tier == ProTier.PRO_ANNUAL && OrbitCapabilities.isPlayEdition) {
                OrbitProSheet.openManageSubscriptions(this)
            } else {
                openProSheet()
            }
        }

        renderStarterPresetsStrip(prefs)

        ui.addSectionHeader("Categories")
        val grantedCount = SettingsSystemHelper.countGrantedPermissions(this)
        val totalPermissionsCount = SettingsSystemHelper.totalPermissionCount()
        val themeSummary = when {
            prefs.themedIcons && prefs.autoMonochrome -> "Universal themed"
            prefs.themedIcons -> "Themed icons"
            else -> "Full color"
        }
        val categories = buildList {
            add(
                HubCategory(
                    page = SettingsPage.APPEARANCE,
                    iconRes = R.drawable.ic_wallpaper,
                    title = "Icons & Appearance",
                    subtitle = "${SettingsSystemHelper.iconShapeLabel(prefs.iconShape)} • $themeSummary • ${if (prefs.blurEnabled) "Frosted blur" else "Solid"}"
                )
            )
            add(
                HubCategory(
                    page = SettingsPage.HOME_LAYOUT,
                    iconRes = R.drawable.ic_apps,
                    title = "Home & Layout",
                    subtitle = "${prefs.gridColumns}×${prefs.gridRows} grid • $pageCount screens • ${if (prefs.showHomeLabels) "Labels on" else "Icon-only"}"
                )
            )
            add(
                HubCategory(
                    page = SettingsPage.GESTURES,
                    iconRes = R.drawable.ic_tune,
                    title = "Gestures & Edge Flick",
                    subtitle = "Home gestures • ${if (prefs.edgeFlickEnabled) "Edge Flick ON" else "Edge Flick OFF"} • Clipboard chips"
                )
            )
            add(
                HubCategory(
                    page = SettingsPage.SMARTSPACE,
                    iconRes = R.drawable.ic_sparkle,
                    title = "Smartspace & Feed",
                    subtitle = "Calendar, Media, OTP, Place Cards, Parked Car & Feed"
                )
            )
            add(
                HubCategory(
                    page = SettingsPage.FOCUS_MINDFUL,
                    iconRes = R.drawable.ic_shield,
                    title = "Focus & Mindful Pause",
                    subtitle = "Mode: ${FocusModeFilter.label(prefs.focusMode)} • ${prefs.mindfulPackages.size} Mindful apps"
                )
            )
            add(
                HubCategory(
                    page = SettingsPage.PERMISSIONS,
                    iconRes = R.drawable.ic_lock,
                    title = "Permissions, Online & Privacy",
                    subtitle = "$grantedCount/$totalPermissionsCount active • ${if (prefs.onlineFeaturesEnabled) "Online opt-in ON" else "100% offline"}"
                )
            )
            add(
                HubCategory(
                    page = SettingsPage.BACKUP,
                    iconRes = R.drawable.ic_share,
                    title = "Vault, Snippets & Backup",
                    subtitle = "${prefs.hiddenApps.size} hidden • ${graph.store.snippets.value.size} snippets • .orbit.json"
                )
            )
            if (OrbitCapabilities.isSideloadEdition) {
                add(
                    HubCategory(
                        page = SettingsPage.POWER_TOOLS,
                        iconRes = R.drawable.ic_sparkle,
                        title = "Power Tools",
                        subtitle = "Keep-Active, Screenshot Radar, Split-Screen & Accessibility",
                        accentPrimary = true
                    )
                )
            }
        }

        categories.forEachIndexed { idx, cat ->
            ui.addHubRow(
                iconRes = cat.iconRes,
                title = cat.title,
                subtitle = cat.subtitle,
                pos = OrbitUi.SegmentPos.forIndex(idx, categories.size),
                accentPrimary = cat.accentPrimary
            ) {
                navigateTo(cat.page)
            }
        }

        if (graph.proEntitlement.isDebugPreviewAvailable) {
            ui.addSectionHeader("Developer Preview")
            ui.addDebugEntitlementPreviewCard(
                active = graph.proEntitlement.debugOverride.value
            ) { next ->
                graph.proEntitlement.setDebugOverride(next)
                graph.smartspace.refreshEntitlement()
                graph.edgeFlickController.syncState(previewPulse = false)
                graph.parkedCarController.syncRegistration()
                rebuildUi()
            }
        }
    }

    private fun renderSearchResults() {
        val results = SettingsSearchEngine.search(searchQuery)
        if (results.isEmpty()) {
            ui.addSectionHeader("No Matching Settings")
            val emptyCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(16), dp(16), dp(16))
                background = OrbitUi.segmentedCard(
                    fillColor = palette.surfaceContainerHigh,
                    pos = OrbitUi.SegmentPos.SINGLE,
                    largePx = dp(OrbitRadii.CARD_OUTER).toFloat(),
                    smallPx = dp(OrbitRadii.CARD_INNER).toFloat(),
                    palette = palette
                )
            }
            emptyCard.addView(TextView(this).apply {
                text = "Nothing matched \"${searchQuery.trim()}\""
                textSize = 15f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(palette.onSurface)
            })
            emptyCard.addView(TextView(this).apply {
                text = "Try one of these popular topics:"
                textSize = 12.5f
                setTextColor(palette.onSurfaceVariant)
                setPadding(0, dp(4), 0, dp(10))
            })
            val chipScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
            val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            SettingsSearchEngine.SUGGESTED_QUERIES.forEachIndexed { idx, suggestion ->
                val chip = TextView(this).apply {
                    text = suggestion
                    textSize = 13f
                    minHeight = dp(OrbitSpacing.MIN_TOUCH_DP)
                    gravity = Gravity.CENTER
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setPadding(dp(14), dp(8), dp(14), dp(8))
                    setTextColor(palette.onPrimaryContainer)
                    background = OrbitUi.rippleCard(
                        fillColor = palette.primaryContainer,
                        radiusPx = dp(OrbitRadii.CHIP).toFloat(),
                        palette = palette
                    )
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticPreset.TAP)
                        searchBarView.setQuery(suggestion, notify = true)
                    }
                }
                chipRow.addView(
                    chip,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        if (idx < SettingsSearchEngine.SUGGESTED_QUERIES.lastIndex) marginEnd = dp(8)
                    }
                )
            }
            chipScroll.addView(chipRow)
            emptyCard.addView(chipScroll)
            contentCol.addView(emptyCard)
            return
        }

        ui.addSectionHeader("Matching Settings (${results.size})")
        results.forEachIndexed { idx, item ->
            ui.addActionRow(
                iconRes = categoryIconRes(item.category),
                title = item.title,
                subtitle = "${item.category.title} • ${item.subtitle}",
                chipText = "Open",
                chipAccent = false,
                pos = OrbitUi.SegmentPos.forIndex(idx, results.size)
            ) {
                searchQuery = ""
                searchBarView.setQuery("", notify = false)
                if (item.id == "pro_membership") {
                    openProSheet()
                } else {
                    val targetPage = pageForCategory(item.category)
                    navigateTo(targetPage, highlightItemId = item.id)
                }
            }
        }
    }

    private fun renderStarterPresetsStrip(prefs: OrbitPrefs) {
        ui.addSectionHeader("Starter Presets")
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
        }
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(4))
        }
        val hasPresetsPro = graph.proEntitlement.hasAccess(OrbitProFeature.PRO_STARTER_PRESETS)
        val presets = SettingsPresetsEngine.allPresets()
        presets.forEachIndexed { idx, spec ->
            val lockedByPro = SettingsPresetsEngine.isProPreset(spec.id) && !hasPresetsPro
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(60)
                setPadding(dp(12), dp(10), dp(14), dp(10))
                background = OrbitUi.frostedCard(
                    palette = palette,
                    radiusPx = dp(OrbitRadii.CARD_OUTER).toFloat(),
                    strokePx = dp(1),
                    elevated = false
                )
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    showStarterPresetSheet(spec, prefs)
                }
            }
            val badge = android.widget.FrameLayout(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(palette.primaryContainer)
                }
                addView(
                    ImageView(this@SettingsActivity).apply {
                        setImageDrawable(ContextCompat.getDrawable(this@SettingsActivity, spec.iconRes))
                        setColorFilter(palette.onPrimaryContainer)
                    },
                    android.widget.FrameLayout.LayoutParams(dp(17), dp(17), Gravity.CENTER)
                )
            }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val titleRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(TextView(this).apply {
                text = spec.title
                textSize = 14f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(palette.onSurface)
            })
            if (lockedByPro) {
                titleRow.addView(TextView(this).apply {
                    text = "PRO"
                    textSize = 9.5f
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
                    setTextColor(palette.onPrimaryContainer)
                    setPadding(dp(6), dp(2), dp(6), dp(2))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(8).toFloat()
                        setColor(palette.primaryContainer)
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(6)
                })
            }
            col.addView(titleRow)
            col.addView(TextView(this).apply {
                text = spec.tagline
                textSize = 11.5f
                setTextColor(palette.onSurfaceVariant)
            })
            card.addView(badge, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(10) })
            card.addView(col, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            strip.addView(
                card,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (idx < presets.lastIndex) marginEnd = dp(8)
                }
            )
        }
        scroll.addView(strip)
        contentCol.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(4)
            }
        )
    }

    private fun showStarterPresetSheet(spec: StarterPresetSpec, currentPrefs: OrbitPrefs) {
        val hasOverlay = Settings.canDrawOverlays(this)
        val hasLocation = SettingsSystemHelper.hasPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ||
            SettingsSystemHelper.hasPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
        val isProPreset = SettingsPresetsEngine.isProPreset(spec.id)
        val hasProAccess = graph.proEntitlement.hasAccess(OrbitProFeature.PRO_STARTER_PRESETS)
        val changes = SettingsPresetsEngine.describeChanges(
            presetId = spec.id,
            current = currentPrefs,
            hasOverlayPermission = hasOverlay,
            hasLocationPermission = hasLocation,
            hasProAccess = true
        )
        OrbitUi.createBottomSheet(
            context = this,
            palette = palette,
            title = spec.title,
            subtitle = spec.subtitle
        ) { sheet, col ->
            if (changes.isEmpty()) {
                col.addView(TextView(this).apply {
                    text = "Your current setup already matches ${spec.title}."
                    textSize = 14f
                    setTextColor(palette.onSurfaceVariant)
                    setPadding(dp(4), dp(4), dp(4), dp(14))
                })
            } else {
                changes.forEachIndexed { idx, diff ->
                    val pos = OrbitUi.SegmentPos.forIndex(idx, changes.size)
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(14), dp(10), dp(14), dp(10))
                        background = OrbitUi.segmentedCard(
                            fillColor = palette.surfaceContainerHighest,
                            pos = pos,
                            largePx = dp(OrbitRadii.CARD_OUTER).toFloat(),
                            smallPx = dp(OrbitRadii.CARD_INNER).toFloat(),
                            palette = palette
                        )
                    }
                    row.addView(TextView(this).apply {
                        text = diff.label
                        textSize = 14f
                        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                        setTextColor(palette.onSurface)
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    row.addView(TextView(this).apply {
                        text = "${diff.before} → ${diff.after}"
                        textSize = 12.5f
                        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                        setTextColor(palette.primary)
                    })
                    col.addView(
                        row,
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = if (idx == changes.lastIndex) dp(14) else dp(2)
                        }
                    )
                }
            }

            if (spec.id == StarterPresetId.POWER_COCKPIT && (!hasOverlay || !hasLocation)) {
                val skipped = buildList {
                    if (!hasOverlay) add("Edge Flick (needs Display over other apps)")
                    if (!hasLocation) add("Instant Place Cards (needs Location permission)")
                }.joinToString(" and ")
                col.addView(TextView(this).apply {
                    text = "Optional features left off until permission is granted in Settings: $skipped."
                    textSize = 12.5f
                    setTextColor(palette.onSurfaceVariant)
                    setPadding(dp(4), 0, dp(4), dp(12))
                })
            }

            fun applyPresetNow() {
                val previousPrefs = graph.store.prefs.value
                val proAllowed = graph.proEntitlement.hasAccess(OrbitProFeature.PRO_STARTER_PRESETS)
                graph.store.updatePrefs {
                    SettingsPresetsEngine.apply(
                        presetId = spec.id,
                        current = it,
                        hasOverlayPermission = hasOverlay,
                        hasLocationPermission = hasLocation,
                        hasProAccess = proAllowed
                    )
                }
                rebuildUi()
                syncIconPipelineStyle()
                graph.edgeFlickController.syncState(previewPulse = false)
                Snackbar.make(rootContainer, "Applied ${spec.title}", Snackbar.LENGTH_LONG)
                    .setAction("Undo") {
                        graph.store.updatePrefs { previousPrefs }
                        rebuildUi()
                        syncIconPipelineStyle()
                        graph.edgeFlickController.syncState(previewPulse = false)
                    }
                    .show()
            }

            val lockedByPro = isProPreset && !hasProAccess
            val applyBtn = TextView(this).apply {
                text = when {
                    lockedByPro -> "Unlock ${spec.title} with Orbit Pro"
                    changes.isEmpty() -> "Done"
                    else -> "Apply ${spec.title}"
                }
                textSize = 14.5f
                gravity = Gravity.CENTER
                minHeight = dp(OrbitSpacing.MIN_TOUCH_DP)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
                background = OrbitUi.rippleCard(
                    fillColor = palette.primaryContainer,
                    radiusPx = dp(OrbitRadii.PILL).toFloat(),
                    palette = palette
                )
                setPadding(dp(16), dp(12), dp(16), dp(12))
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    sheet.dismiss()
                    if (lockedByPro) {
                        openProSheet(highlight = OrbitProFeature.PRO_STARTER_PRESETS) {
                            applyPresetNow()
                        }
                    } else if (changes.isNotEmpty()) {
                        applyPresetNow()
                    }
                }
            }
            col.addView(applyBtn)
        }.show()
    }

    private fun pageForCategory(category: SettingsCategory): SettingsPage = when (category) {
        SettingsCategory.APPEARANCE -> SettingsPage.APPEARANCE
        SettingsCategory.HOME_LAYOUT -> SettingsPage.HOME_LAYOUT
        SettingsCategory.GESTURES -> SettingsPage.GESTURES
        SettingsCategory.SMARTSPACE -> SettingsPage.SMARTSPACE
        SettingsCategory.FOCUS_MINDFUL -> SettingsPage.FOCUS_MINDFUL
        SettingsCategory.PERMISSIONS -> SettingsPage.PERMISSIONS
        SettingsCategory.BACKUP -> SettingsPage.BACKUP
        SettingsCategory.POWER_TOOLS -> {
            if (OrbitCapabilities.isSideloadEdition) SettingsPage.POWER_TOOLS else SettingsPage.HUB
        }
    }

    private fun categoryIconRes(category: SettingsCategory): Int = when (category) {
        SettingsCategory.APPEARANCE -> R.drawable.ic_wallpaper
        SettingsCategory.HOME_LAYOUT -> R.drawable.ic_apps
        SettingsCategory.GESTURES -> R.drawable.ic_tune
        SettingsCategory.SMARTSPACE -> R.drawable.ic_sparkle
        SettingsCategory.FOCUS_MINDFUL -> R.drawable.ic_shield
        SettingsCategory.PERMISSIONS -> R.drawable.ic_lock
        SettingsCategory.BACKUP -> R.drawable.ic_share
        SettingsCategory.POWER_TOOLS -> R.drawable.ic_sparkle
    }

    private fun openWithDisclosureIfNeeded(
        alreadyGranted: Boolean,
        spec: PermissionDisclosureSpec,
        onProceed: () -> Unit
    ) {
        if (alreadyGranted) {
            onProceed()
        } else {
            PermissionDisclosureSheet.show(this, palette, spec, onProceed)
        }
    }

    private fun renderAppearancePage(prefs: OrbitPrefs) {
        ui.addIconShapePicker(
            active = prefs.iconShape,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "appearance_icon_shape"
        ) { shape ->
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
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "appearance_themed_icons"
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
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "appearance_auto_monochrome"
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
            subtitle = "Turn off for a clean minimalist icon-only Home grid",
            checked = prefs.showHomeLabels,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "appearance_home_labels"
        ) { on ->
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            graph.store.updatePrefs { it.copy(showHomeLabels = on) }
        }

        val hasThemePro = graph.proEntitlement.hasAccess(OrbitProFeature.CUSTOM_THEMES_AND_BLUR)
        val shownAccent = if (hasThemePro) prefs.accentPaletteMode else AccentPaletteMode.SYSTEM_DYNAMIC
        ui.addActionRow(
            iconRes = R.drawable.ic_sparkle,
            title = "Accent Palette",
            subtitle = shownAccent.subtitle,
            chipText = shownAccent.displayName,
            chipAccent = true,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "appearance_accent_palette",
            showProBadge = !hasThemePro
        ) {
            fun openAccentPicker() {
                SettingsUniversalPickersSheet.showAccentPaletteSheet(this, palette, prefs.accentPaletteMode) { chosen ->
                    graph.store.updatePrefs { it.copy(accentPaletteMode = chosen) }
                    OrbitTheme.configure(chosen, graph.store.prefs.value.wallpaperLabelContrast)
                    syncIconPipelineStyle()
                    rebuildUi()
                }
            }
            if (!graph.proEntitlement.hasAccess(OrbitProFeature.CUSTOM_THEMES_AND_BLUR)) {
                openProSheet(highlight = OrbitProFeature.CUSTOM_THEMES_AND_BLUR) { openAccentPicker() }
            } else {
                openAccentPicker()
            }
        }

        ui.addActionRow(
            iconRes = R.drawable.ic_wallpaper,
            title = "Home Label Contrast",
            subtitle = prefs.wallpaperLabelContrast.subtitle,
            chipText = prefs.wallpaperLabelContrast.displayName,
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "appearance_label_contrast"
        ) {
            SettingsUniversalPickersSheet.showLabelContrastSheet(this, palette, prefs.wallpaperLabelContrast) { chosen ->
                graph.store.updatePrefs { it.copy(wallpaperLabelContrast = chosen) }
                val effectiveAccent = if (graph.proEntitlement.hasAccess(OrbitProFeature.CUSTOM_THEMES_AND_BLUR)) {
                    graph.store.prefs.value.accentPaletteMode
                } else {
                    AccentPaletteMode.SYSTEM_DYNAMIC
                }
                OrbitTheme.configure(effectiveAccent, chosen)
                rebuildUi()
            }
        }

        ui.addDockSearchActionPicker(
            active = prefs.dockSearchAction,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "appearance_dock_chip"
        ) { action ->
            graph.store.updatePrefs { it.copy(dockSearchAction = action) }
        }

        ui.addSwitch(
            iconRes = R.drawable.ic_wallpaper,
            title = "Wallpaper Parallax & Depth",
            subtitle = "Continuous wallpaper glide across screens & zoom-out depth behind overlays",
            checked = prefs.wallpaperParallaxEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "appearance_parallax"
        ) { on ->
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            graph.store.updatePrefs { it.copy(wallpaperParallaxEnabled = on) }
        }

        ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = "Frosted Glass & Blur Effects",
            subtitle = "Translucent surfaces & hardware blur behind Search, Drawer & Sheets",
            checked = prefs.blurEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "appearance_blur"
        ) { on ->
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            graph.store.updatePrefs { it.copy(blurEnabled = on) }
            rebuildUi()
        }

        val shownBlurStyle = if (hasThemePro) prefs.blurStyle else BlurStyle.AUTO
        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = "Surface Blur Style",
            subtitle = shownBlurStyle.subtitle,
            chipText = shownBlurStyle.displayName.substringBefore(" ("),
            chipAccent = prefs.blurEnabled,
            pos = OrbitUi.SegmentPos.BOTTOM,
            itemId = "appearance_blur_style",
            showProBadge = !hasThemePro
        ) {
            fun openBlurPicker() {
                val oemTier = OemCompatProfile.current(this).blurTier
                SettingsUniversalPickersSheet.showBlurStyleSheet(this, palette, prefs.blurStyle, oemTier) { chosen ->
                    graph.store.updatePrefs { it.copy(blurStyle = chosen) }
                    rebuildUi()
                }
            }
            if (!graph.proEntitlement.hasAccess(OrbitProFeature.CUSTOM_THEMES_AND_BLUR)) {
                openProSheet(highlight = OrbitProFeature.CUSTOM_THEMES_AND_BLUR) { openBlurPicker() }
            } else {
                openBlurPicker()
            }
        }
    }

    private fun renderHomeLayoutPage(prefs: OrbitPrefs, pageCount: Int) {
        ui.addGridSizeSelector(
            cols = prefs.gridColumns,
            rows = prefs.gridRows,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "layout_grid_size"
        ) { c, r ->
            graph.store.updatePrefs { it.copy(gridColumns = c, gridRows = r) }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_widgets,
            title = "Home Screens ($pageCount)",
            subtitle = "Long-press Home background to add or manage pages",
            chipText = if (pageCount > 1) "$pageCount pages" else "1 page",
            chipAccent = pageCount > 1,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "layout_home_screens"
        ) {
            Toast.makeText(this, "Long-press empty Home screen › Add Screen or swipe icons to edge", Toast.LENGTH_SHORT).show()
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_search,
            title = "Bottom Search Pill",
            subtitle = "Show universal Search bar inside the Dock",
            checked = prefs.showDockSearchPill,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "layout_dock_search_pill"
        ) { on ->
            graph.store.updatePrefs { it.copy(showDockSearchPill = on) }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_search,
            title = "Dock Search Provider",
            subtitle = prefs.dockSearchProvider.subtitle,
            chipText = prefs.dockSearchProvider.displayName,
            chipAccent = prefs.showDockSearchPill,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "layout_dock_search_provider"
        ) {
            SettingsUniversalPickersSheet.showDockSearchProviderSheet(this, palette, prefs.dockSearchProvider) { chosen ->
                graph.store.updatePrefs { it.copy(dockSearchProvider = chosen) }
                rebuildUi()
            }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_apps,
            title = "Recent App in Dock",
            subtitle = "Auto-suggest most recently used app in bottom-right slot",
            checked = prefs.showRecentDockApp,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "layout_recent_dock"
        ) { on ->
            graph.store.updatePrefs { it.copy(showRecentDockApp = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_headphones,
            title = "Context-Aware Audio Dock",
            subtitle = "Surface your music app in Dock when Bluetooth audio connects",
            checked = prefs.smartAudioDockEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "layout_audio_dock"
        ) { on ->
            graph.store.updatePrefs { it.copy(smartAudioDockEnabled = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_tune,
            title = "Haptic Feedback",
            subtitle = "Crisp tactile vibration feedback on gestures and actions",
            checked = prefs.hapticsEnabled && prefs.hapticIntensity != HapticIntensity.OFF,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "layout_haptics"
        ) { on ->
            graph.store.updatePrefs {
                it.copy(
                    hapticsEnabled = on,
                    hapticIntensity = if (on && it.hapticIntensity == HapticIntensity.OFF) {
                        HapticIntensity.STANDARD
                    } else if (!on) {
                        HapticIntensity.OFF
                    } else {
                        it.hapticIntensity
                    }
                )
            }
            rebuildUi()
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = "Haptic Intensity",
            subtitle = prefs.hapticIntensity.subtitle,
            chipText = if (prefs.hapticsEnabled) prefs.hapticIntensity.displayName else "Off",
            chipAccent = prefs.hapticsEnabled && prefs.hapticIntensity != HapticIntensity.OFF,
            pos = OrbitUi.SegmentPos.BOTTOM,
            itemId = "layout_haptic_intensity"
        ) {
            SettingsUniversalPickersSheet.showHapticIntensitySheet(this, palette, prefs.hapticIntensity) { chosen ->
                graph.store.updatePrefs {
                    it.copy(
                        hapticIntensity = chosen,
                        hapticsEnabled = chosen != HapticIntensity.OFF
                    )
                }
                rebuildUi()
            }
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
                pos = OrbitUi.SegmentPos.forIndex(idx, slots.size),
                itemId = if (idx == 0) "gestures_home_bindings" else null
            ) {
                showGestureActionPicker(slot, prefs)
            }
        }

        ui.addActionRow(
            iconRes = R.drawable.ic_video_call,
            title = "Picture-in-Picture & Mini-Players",
            subtitle = "Android gesture PiP guide, app PiP permissions & Smartspace quick-resume",
            chipText = "Guide",
            chipAccent = true,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "gestures_pip_guide"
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
        val hasEdgePro = graph.proEntitlement.hasAccess(OrbitProFeature.EDGE_FLICK)
        val overlayGranted = Settings.canDrawOverlays(this)
        addProSwitch(
            feature = OrbitProFeature.EDGE_FLICK,
            iconRes = R.drawable.ic_chevron_right,
            title = "Edge Flick Overlay",
            subtitle = if (overlayGranted) {
                "Flick inward or tap the slim edge pill in any app for instant Search, OTPs & Clipboard"
            } else {
                "Requires Display Over Other Apps permission to float over any app"
            },
            rawPrefEnabled = prefs.edgeFlickEnabled,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "gestures_edge_flick_toggle",
            onUnlockedEnable = {
                graph.store.updatePrefs { it.copy(edgeFlickEnabled = true) }
                if (!Settings.canDrawOverlays(this)) {
                    openOverlayWithDisclosure()
                } else {
                    graph.edgeFlickController.syncState(previewPulse = true)
                }
            }
        ) { on ->
            graph.store.updatePrefs { it.copy(edgeFlickEnabled = on) }
            if (on && !Settings.canDrawOverlays(this)) {
                openOverlayWithDisclosure()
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
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "gestures_edge_side",
            showProBadge = !hasEdgePro
        ) {
            fun toggleSide() {
                OrbitUi.haptic(contentCol, HapticPreset.TAP)
                val curSide = graph.store.prefs.value.edgeFlickSide
                val next = if (curSide == EdgeSide.RIGHT) EdgeSide.LEFT else EdgeSide.RIGHT
                graph.store.updatePrefs { it.copy(edgeFlickSide = next) }
                graph.edgeFlickController.syncState(previewPulse = true)
                rebuildUi()
            }
            if (!graph.proEntitlement.hasAccess(OrbitProFeature.EDGE_FLICK)) {
                openProSheet(highlight = OrbitProFeature.EDGE_FLICK) { toggleSide() }
                return@addActionRow
            }
            toggleSide()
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
            subtitle = "Keep clear of Android's Back-gesture edge or move closer to thumb",
            chipText = posLabel,
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE,
            showProBadge = !hasEdgePro
        ) {
            fun cyclePosition() {
                OrbitUi.haptic(contentCol, HapticPreset.TAP)
                val curPos = graph.store.prefs.value.edgeFlickVerticalPercent
                val nextPos = when (curPos) {
                    in 0..25 -> 32
                    in 26..38 -> 48
                    in 39..54 -> 64
                    else -> 22
                }
                graph.store.updatePrefs { it.copy(edgeFlickVerticalPercent = nextPos) }
                graph.edgeFlickController.syncState(previewPulse = true)
                rebuildUi()
            }
            if (!graph.proEntitlement.hasAccess(OrbitProFeature.EDGE_FLICK)) {
                openProSheet(highlight = OrbitProFeature.EDGE_FLICK) { cyclePosition() }
                return@addActionRow
            }
            cyclePosition()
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
            pos = OrbitUi.SegmentPos.MIDDLE,
            showProBadge = !hasEdgePro
        ) {
            fun cycleSize() {
                OrbitUi.haptic(contentCol, HapticPreset.TAP)
                val curSize = graph.store.prefs.value.edgeFlickHeightDp
                val nextSize = when (curSize) {
                    in 0..64 -> 78
                    in 65..90 -> 104
                    else -> 60
                }
                graph.store.updatePrefs { it.copy(edgeFlickHeightDp = nextSize) }
                graph.edgeFlickController.syncState(previewPulse = true)
                rebuildUi()
            }
            if (!graph.proEntitlement.hasAccess(OrbitProFeature.EDGE_FLICK)) {
                openProSheet(highlight = OrbitProFeature.EDGE_FLICK) { cycleSize() }
                return@addActionRow
            }
            cycleSize()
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
            pos = OrbitUi.SegmentPos.MIDDLE,
            showProBadge = !hasEdgePro
        ) {
            fun cycleOpacity() {
                OrbitUi.haptic(contentCol, HapticPreset.TAP)
                val curOpacity = graph.store.prefs.value.edgeFlickOpacityPercent
                val nextOpacity = when (curOpacity) {
                    in 0..38 -> 52
                    in 39..62 -> 76
                    else -> 32
                }
                graph.store.updatePrefs { it.copy(edgeFlickOpacityPercent = nextOpacity) }
                graph.edgeFlickController.syncState(previewPulse = true)
                rebuildUi()
            }
            if (!graph.proEntitlement.hasAccess(OrbitProFeature.EDGE_FLICK)) {
                openProSheet(highlight = OrbitProFeature.EDGE_FLICK) { cycleOpacity() }
                return@addActionRow
            }
            cycleOpacity()
        }

        ui.addActionRow(
            iconRes = R.drawable.ic_apps,
            title = "Pinned Quick Apps (${prefs.edgeFlickPinnedApps.size}/${EdgeFlickPolicy.MAX_PINNED_APPS})",
            subtitle = "Pin up to 5 favorite apps; remaining slots fill with Smart Predictions",
            chipText = "Choose",
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "gestures_edge_pinned_apps",
            showProBadge = !hasEdgePro
        ) {
            fun openPinnedPicker() {
                val allApps = graph.catalog.snapshot.value.apps
                val pinned = graph.store.prefs.value.edgeFlickPinnedApps
                val preselected = allApps
                    .filter { it.key.storageKey in pinned }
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
            if (!graph.proEntitlement.hasAccess(OrbitProFeature.EDGE_FLICK)) {
                openProSheet(highlight = OrbitProFeature.EDGE_FLICK) { openPinnedPicker() }
                return@addActionRow
            }
            openPinnedPicker()
        }

        addProSwitch(
            feature = OrbitProFeature.EDGE_FLICK,
            iconRes = R.drawable.ic_visibility_off,
            title = "Auto-Hide in Landscape",
            subtitle = "Hide edge pill during fullscreen videos & games",
            rawPrefEnabled = prefs.edgeFlickHideInLandscape,
            pos = OrbitUi.SegmentPos.MIDDLE,
            onUnlockedEnable = {
                graph.store.updatePrefs { it.copy(edgeFlickHideInLandscape = true) }
                graph.edgeFlickController.syncState()
            }
        ) { on ->
            graph.store.updatePrefs { it.copy(edgeFlickHideInLandscape = on) }
            graph.edgeFlickController.syncState()
        }

        addProSwitch(
            feature = OrbitProFeature.EDGE_FLICK,
            iconRes = R.drawable.ic_next,
            title = "Flick-Up Cmd+Tab",
            subtitle = "Flick up or diagonally inward-up on the Edge pill to jump straight to your previous app",
            rawPrefEnabled = prefs.edgeFlickCmdTabEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "gestures_edge_cmd_tab",
            onUnlockedEnable = {
                graph.store.updatePrefs { it.copy(edgeFlickCmdTabEnabled = true) }
                graph.edgeFlickController.syncState()
            }
        ) { on ->
            graph.store.updatePrefs { it.copy(edgeFlickCmdTabEnabled = on) }
            graph.edgeFlickController.syncState()
        }

        ui.addSwitch(
            iconRes = R.drawable.ic_copy,
            title = "Intent-Aware Clipboard Actions",
            subtitle = "Surface 1-tap Clean & Share, Calc/Temp, Maps, Pin Card & QR chips on Edge Flick and Home",
            checked = prefs.clipboardIntentChipEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "gestures_clipboard_actions"
        ) { on ->
            graph.store.updatePrefs { it.copy(clipboardIntentChipEnabled = on) }
        }

        ui.addActionRow(
            iconRes = R.drawable.ic_open_in_new,
            title = "Preview Edge Panel",
            subtitle = "Open the floating Edge Panel right now to test Search, OTP & Clipboard",
            chipText = "Try Now",
            chipAccent = true,
            pos = OrbitUi.SegmentPos.BOTTOM,
            showProBadge = !hasEdgePro
        ) {
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            if (!graph.proEntitlement.hasAccess(OrbitProFeature.EDGE_FLICK)) {
                openProSheet(highlight = OrbitProFeature.EDGE_FLICK) {
                    if (Settings.canDrawOverlays(this)) {
                        graph.edgeFlickController.openPanel(fromPreview = true)
                    } else {
                        openOverlayWithDisclosure()
                    }
                }
                return@addActionRow
            }
            if (Settings.canDrawOverlays(this)) {
                graph.edgeFlickController.openPanel(fromPreview = true)
            } else {
                openOverlayWithDisclosure()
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
        val actions = HomeGestureAction.values().filter { action ->
            OrbitCapabilities.canUseAccessibility || action !in HomeGestureResolver.accessibilityActions
        }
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
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "smartspace_position"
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
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_feed_page"
        ) { on ->
            graph.store.updatePrefs { it.copy(showFeedPage = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_calendar,
            title = "Calendar Smartspace",
            subtitle = "Live meeting countdowns with instant Meet / Teams / Zoom Join",
            checked = prefs.smartspaceShowCalendar,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_calendar"
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowCalendar = on) }
        }
        val oemCompat = OemCompatProfile.current(this)
        ui.addSwitch(
            iconRes = R.drawable.ic_headphones,
            title = "Media & Now Playing",
            subtitle = if (oemCompat.hasAmbientSongDetection) {
                "Active playback controls + ambient song detection"
            } else {
                "Active playback controls for Spotify, YouTube Music & media apps"
            },
            checked = prefs.smartspaceShowMedia,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_media"
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowMedia = on) }
        }
        val weatherLabel = if (prefs.preferredWeatherPackage.isBlank()) {
            "Auto-detect"
        } else {
            UniversalAppRouter.discoverWeatherApps(this)
                .firstOrNull { it.packageName == prefs.preferredWeatherPackage }
                ?.label ?: prefs.preferredWeatherPackage
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_weather,
            title = "Preferred Weather App",
            subtitle = "Choose which installed weather app opens when tapping Smartspace weather",
            chipText = weatherLabel,
            chipAccent = prefs.preferredWeatherPackage.isNotBlank(),
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_weather_app"
        ) {
            SettingsUniversalPickersSheet.showWeatherAppPickerSheet(this, palette, prefs.preferredWeatherPackage) { pkg ->
                graph.store.updatePrefs { it.copy(preferredWeatherPackage = pkg) }
                rebuildUi()
            }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = "Live Activities & Priority Alerts",
            subtitle = "Rides, sports, timers, calls & top 2 dismissable alerts",
            checked = prefs.smartspaceShowNotifications,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_notifications"
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowNotifications = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_alarm,
            title = "Next Alarm",
            subtitle = "Show upcoming alarm within the next 12 hours",
            checked = prefs.smartspaceShowAlarm,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_alarm"
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowAlarm = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_battery,
            title = "Charging ETA & Low Battery",
            subtitle = "Surface charge time remaining or low-battery warning (≤15%)",
            checked = prefs.smartspaceShowBattery,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_battery"
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowBattery = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_bluetooth,
            title = "Bluetooth Accessory Battery",
            subtitle = "Earbuds & watch battery level when connected",
            checked = prefs.smartspaceShowBluetooth,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowBluetooth = on) }
        }

        ui.addSectionHeader("Contextual Intelligence (Zero Battery)")
        ui.addSwitch(
            iconRes = R.drawable.ic_qr_code,
            title = "Instant Place Cards",
            subtitle = "Surface Costco/gym apps or offline full-brightness passes near saved spots or before Calendar events",
            checked = prefs.instantPlaceCardsEnabled,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "smartspace_place_cards"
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
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_manage_places"
        ) {
            placeAndLocationSheets.showPlaceCardsManagerSheet()
        }
        addProSwitch(
            feature = OrbitProFeature.PICKUP_RADAR,
            iconRes = R.drawable.ic_delivery,
            title = "Pickup & Locker Code Radar",
            subtitle = "Extract locker PINs, order pickup #s & flight gates into a 1-tap bright display card (2h TTL)",
            rawPrefEnabled = prefs.pickupRadarEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_pickup_radar",
            onUnlockedEnable = {
                graph.store.updatePrefs { it.copy(pickupRadarEnabled = true) }
            }
        ) { on ->
            graph.store.updatePrefs { it.copy(pickupRadarEnabled = on) }
        }
        addProSwitch(
            feature = OrbitProFeature.GHOST_ACTIONS,
            iconRes = R.drawable.ic_flight,
            title = "Contextual Ghost Actions",
            subtitle = "Temporary 1-tap cards for travel events, connected headphones & Work Focus",
            rawPrefEnabled = prefs.ghostActionsEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_ghost_actions",
            onUnlockedEnable = {
                graph.store.updatePrefs { it.copy(ghostActionsEnabled = true) }
            }
        ) { on ->
            graph.store.updatePrefs { it.copy(ghostActionsEnabled = on) }
        }
        addProSwitch(
            feature = OrbitProFeature.SMART_CHECK_IN,
            iconRes = R.drawable.ic_sparkle,
            title = "Smart Check-In",
            subtitle = "Quiet Yes/No strip below Smartspace only when high-confidence loose ends linger",
            rawPrefEnabled = prefs.smartCheckInEnabled,
            pos = OrbitUi.SegmentPos.BOTTOM,
            itemId = "smartspace_smart_check_in",
            onUnlockedEnable = {
                graph.store.updatePrefs { it.copy(smartCheckInEnabled = true) }
            }
        ) { on ->
            graph.store.updatePrefs { it.copy(smartCheckInEnabled = on) }
        }

        ui.addSectionHeader("Smart Parked Car (Zero GPS)")
        val hasParkedPro = graph.proEntitlement.hasAccess(OrbitProFeature.SMART_PARKED_CAR)
        addProSwitch(
            feature = OrbitProFeature.SMART_PARKED_CAR,
            iconRes = R.drawable.ic_ride,
            title = "Auto-Detect Parked Car",
            subtitle = "Drops a Parked Card when your Car Bluetooth disconnects and clears on reconnect",
            rawPrefEnabled = prefs.parkedCarEnabled,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "smartspace_parked_car",
            onUnlockedEnable = {
                graph.store.updatePrefs { it.copy(parkedCarEnabled = true) }
                if (!graph.parkedCarController.hasBluetoothPermission()) {
                    openBluetoothWithDisclosure(alsoScan = false)
                }
                graph.parkedCarController.syncRegistration()
            }
        ) { on ->
            graph.store.updatePrefs { it.copy(parkedCarEnabled = on) }
            if (on && !graph.parkedCarController.hasBluetoothPermission()) {
                openBluetoothWithDisclosure(alsoScan = false)
            }
            graph.parkedCarController.syncRegistration()
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_bluetooth,
            title = "Car Bluetooth Device",
            subtitle = "Filter which paired Bluetooth device triggers Parked Car alerts",
            chipText = prefs.parkedCarDeviceName.ifBlank { "Auto-detect" },
            chipAccent = prefs.parkedCarDeviceName.isNotBlank(),
            pos = OrbitUi.SegmentPos.MIDDLE,
            showProBadge = !hasParkedPro
        ) {
            fun openCarBluetoothPicker() {
                if (!graph.parkedCarController.hasBluetoothPermission()) {
                    openBluetoothWithDisclosure(alsoScan = false)
                    return
                }
                val bonded = graph.parkedCarController.listBondedBluetoothDeviceNames()
                val curDevice = graph.store.prefs.value.parkedCarDeviceName
                val currentPalette = OrbitTheme.resolve(this)
                OrbitUi.createBottomSheet(
                    context = this,
                    palette = currentPalette,
                    title = "Car Bluetooth Device",
                    subtitle = "Choose your car Bluetooth or keep Auto-detect"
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
                                palette = currentPalette,
                                iconRes = R.drawable.ic_bluetooth,
                                title = label,
                                pos = pos,
                                tintPrimary = curDevice == storedVal,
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
            if (!graph.proEntitlement.hasAccess(OrbitProFeature.SMART_PARKED_CAR)) {
                openProSheet(highlight = OrbitProFeature.SMART_PARKED_CAR) { openCarBluetoothPicker() }
                return@addActionRow
            }
            openCarBluetoothPicker()
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_add,
            title = "Drop Test Parked Card",
            subtitle = "Test level/pillar notes, photo snap, and meter alerts right now",
            chipText = "Drop",
            chipAccent = true,
            pos = OrbitUi.SegmentPos.BOTTOM,
            showProBadge = !hasParkedPro
        ) {
            fun dropCardNow() {
                val deviceLabel = graph.store.prefs.value.parkedCarDeviceName.ifBlank { "My Car" }
                if (!graph.store.prefs.value.parkedCarEnabled) {
                    graph.store.updatePrefs { it.copy(parkedCarEnabled = true) }
                }
                graph.parkedCarController.recordCarParked(deviceLabel)
                Toast.makeText(this, "Parked card added to Smartspace & Feed", Toast.LENGTH_SHORT).show()
                rebuildUi()
            }
            if (!graph.proEntitlement.hasAccess(OrbitProFeature.SMART_PARKED_CAR)) {
                openProSheet(highlight = OrbitProFeature.SMART_PARKED_CAR) { dropCardNow() }
            } else {
                dropCardNow()
            }
        }
    }

    private fun renderFocusPage(prefs: OrbitPrefs) {
        ui.addFocusModeCard(
            active = prefs.focusMode,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "focus_mode_selector"
        ) { mode ->
            graph.store.updatePrefs { it.copy(focusMode = mode) }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_shield,
            title = "Mindful Pause Apps (${prefs.mindfulPackages.size})",
            subtitle = "Show a 2-second breathing check-in & timed unlock (5m / 15m) before opening",
            chipText = "Choose",
            chipAccent = true,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "focus_mindful_apps"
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
        val usageGranted = UsageAccessSource.hasPermission(this)
        val effectiveLimit = prefs.autoMindfulDailyLimitMinutes.coerceIn(
            com.orbit.launcher.mindful.CompulsiveCheckDetector.MIN_DAILY_LIMIT_MINUTES,
            com.orbit.launcher.mindful.CompulsiveCheckDetector.MAX_DAILY_LIMIT_MINUTES
        )
        val limitLabel = com.orbit.launcher.mindful.CompulsiveCheckDetector.formatMinutes(effectiveLimit)
        val hasAutoMindfulPro = graph.proEntitlement.hasAccess(OrbitProFeature.SMART_AUTO_MINDFUL)
        addProSwitch(
            feature = OrbitProFeature.SMART_AUTO_MINDFUL,
            iconRes = R.drawable.ic_shield,
            title = "Smart Auto-Mindful",
            subtitle = if (usageGranted) {
                "Auto-pause any app once you spend $limitLabel+ in it today (excludes utilities & Maps)"
            } else {
                "Auto-pause apps after $limitLabel+ spent in one app today — needs Usage Access"
            },
            rawPrefEnabled = prefs.compulsiveCheckGuardEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "focus_auto_mindful",
            onUnlockedEnable = {
                graph.store.updatePrefs { cur ->
                    cur.copy(
                        compulsiveCheckGuardEnabled = true,
                        usageAccessEnabled = true
                    )
                }
                if (!UsageAccessSource.hasPermission(this)) {
                    UsageAccessSource.openSettings(this)
                }
            }
        ) { on ->
            graph.store.updatePrefs { cur ->
                cur.copy(
                    compulsiveCheckGuardEnabled = on,
                    usageAccessEnabled = if (on) true else cur.usageAccessEnabled
                )
            }
            if (on && !UsageAccessSource.hasPermission(this)) {
                UsageAccessSource.openSettings(this)
            }
            rebuildUi()
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = "Daily Single-App Limit",
            subtitle = "Trigger Mindful Pause once you spend this long in one app today (1h snooze if opened anyway)",
            chipText = limitLabel,
            chipAccent = hasAutoMindfulPro && prefs.compulsiveCheckGuardEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "focus_auto_mindful_limit",
            showProBadge = !hasAutoMindfulPro
        ) {
            fun cycleDailyLimit() {
                val cur = graph.store.prefs.value.autoMindfulDailyLimitMinutes.let {
                    if (it in setOf(15, 30, 45, 60)) it else 30
                }
                val next = when (cur) {
                    15 -> 30
                    30 -> 45
                    45 -> 60
                    else -> 15
                }
                graph.store.updatePrefs { it.copy(autoMindfulDailyLimitMinutes = next) }
                rebuildUi()
            }
            if (!graph.proEntitlement.hasAccess(OrbitProFeature.SMART_AUTO_MINDFUL)) {
                openProSheet(highlight = OrbitProFeature.SMART_AUTO_MINDFUL) { cycleDailyLimit() }
                return@addActionRow
            }
            cycleDailyLimit()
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
            pos = OrbitUi.SegmentPos.BOTTOM,
            itemId = "focus_blurred_overlay"
        ) {
            openOverlayWithDisclosure()
        }

        ui.addSectionHeader("Context Modes (Zero Polling)")
        ui.addSwitch(
            iconRes = R.drawable.ic_headphones,
            title = "Audio / Commute Mode",
            subtitle = "Surface audio & media apps in Smart Dock when headphones or car connect",
            checked = prefs.contextAudioModeEnabled,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "focus_context_audio"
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
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "focus_wind_down"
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
            showWindDownScheduleSheet(prefs)
        }
        addProSwitch(
            feature = OrbitProFeature.DEPARTURE_CARD,
            iconRes = R.drawable.ic_ride,
            title = "Before You Leave Card",
            subtitle = "Morning unplug & 15m pre-event departure brief fusing battery, Watch/Buds, weather & Maps",
            rawPrefEnabled = prefs.departureCardEnabled,
            pos = OrbitUi.SegmentPos.BOTTOM,
            itemId = "focus_departure_card",
            onUnlockedEnable = {
                graph.store.updatePrefs { it.copy(departureCardEnabled = true) }
            }
        ) { on ->
            graph.store.updatePrefs { it.copy(departureCardEnabled = on) }
        }
    }

    private fun renderPowerToolsPage(prefs: OrbitPrefs) {
        if (OrbitCapabilities.canUseScreenshotStorage) {
            ui.addSectionHeader("Screenshot Automation")
            ui.addSwitch(
                iconRes = R.drawable.ic_wallpaper,
                title = "Screenshot Quick Actions",
                subtitle = "Show Copy and Copy & Delete notification actions on fresh screenshots",
                checked = prefs.screenshotActionsEnabled,
                pos = OrbitUi.SegmentPos.TOP,
                itemId = "power_screenshot_actions"
            ) { on ->
                graph.store.updatePrefs { it.copy(screenshotActionsEnabled = on) }
                graph.screenshotWatcher.syncRegistration()
            }
            ui.addSwitch(
                iconRes = R.drawable.ic_image,
                title = "Smart Screenshot Radar",
                subtitle = "Show a quick-action pill on Home return for screenshots taken in the last 90 seconds",
                checked = prefs.screenshotRadarEnabled,
                pos = OrbitUi.SegmentPos.BOTTOM
            ) { on ->
                graph.store.updatePrefs { it.copy(screenshotRadarEnabled = on) }
                if (on && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
                    !ScreenshotHelper.hasMediaReadPermission(this)
                ) {
                    openMediaReadWithDisclosure()
                }
            }
        }

        if (OrbitCapabilities.canUseAccessibility) {
            ui.addSectionHeader("Accessibility Power Actions")
            ui.addSwitch(
                iconRes = R.drawable.ic_split_screen,
                title = "Smart Split-Screen Nudge",
                subtitle = "Offer 1-tap Split-Screen inside Edge Panel when bouncing rapidly between two apps",
                checked = prefs.edgeFlickSplitNudgeEnabled,
                pos = OrbitUi.SegmentPos.TOP,
                itemId = "power_split_nudge"
            ) { on ->
                graph.store.updatePrefs { it.copy(edgeFlickSplitNudgeEnabled = on) }
                graph.edgeFlickController.syncState()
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
                pos = OrbitUi.SegmentPos.BOTTOM,
                itemId = "power_mindful_auto_home"
            ) { on ->
                graph.store.updatePrefs { it.copy(mindfulAutoReturnHome = on) }
                graph.mindfulTimer.syncAutoReturnHomePreference(on)
                if (on && !OrbitAccessibilityService.isEnabled(this)) {
                    openAccessibilityWithDisclosure()
                }
            }
        }

        if (OrbitCapabilities.canUseKeepActive) {
            ui.addSectionHeader("Keep-Active Mode (Pocket-Safe)")
            ui.addActionRow(
                iconRes = R.drawable.ic_timer,
                title = "Start Keep-Active for an App",
                subtitle = "Pick Webex, Teams, or any app to keep active on a timer",
                chipText = "Launch",
                chipAccent = true,
                pos = OrbitUi.SegmentPos.TOP,
                itemId = "power_keep_active_launch"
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
                    openOverlayWithDisclosure()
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
        }

        ui.addSectionHeader("Power Permissions")
        if (OrbitCapabilities.canUseAccessibility) {
            val accOn = OrbitAccessibilityService.isEnabled(this)
            ui.addActionRow(
                iconRes = R.drawable.ic_lock,
                title = "Orbit Accessibility Service",
                subtitle = if (accOn) {
                    "Active — enables global lock, split-screen, app-switch & Save Place screen capture"
                } else {
                    "Optional system actions without reading private screen content"
                },
                chipText = if (accOn) "Active" else "Enable",
                chipAccent = !accOn,
                pos = if (OrbitCapabilities.canUseScreenshotStorage) OrbitUi.SegmentPos.TOP else OrbitUi.SegmentPos.SINGLE,
                itemId = "power_accessibility_perm"
            ) {
                openAccessibilityWithDisclosure(alreadyGranted = accOn)
            }
        }
        if (OrbitCapabilities.canUseScreenshotStorage) {
            val screenshotGranted = ScreenshotHelper.hasScreenshotPermissions(this)
            ui.addActionRow(
                iconRes = R.drawable.ic_wallpaper,
                title = "Screenshot Storage Access",
                subtitle = if (screenshotGranted) {
                    "Granted — detects fresh screenshots for Copy & Copy & Delete"
                } else {
                    "Allow media photo & notification access to watch new screenshots"
                },
                chipText = if (screenshotGranted) "Granted" else "Allow",
                chipAccent = !screenshotGranted,
                pos = if (OrbitCapabilities.canUseAccessibility) OrbitUi.SegmentPos.MIDDLE else OrbitUi.SegmentPos.TOP,
                itemId = "power_screenshot_perm"
            ) {
                openWithDisclosureIfNeeded(
                    alreadyGranted = screenshotGranted,
                    spec = PermissionDisclosureSpec(
                        iconRes = R.drawable.ic_wallpaper,
                        title = "Screenshot Storage Access",
                        whatItEnables = "Detects new screenshots so Orbit can offer instant Copy and Copy & Delete actions.",
                        privacyGuarantee = "Screenshot inspection runs strictly locally; Orbit never uploads images.",
                        ifDeclined = "Automatic Screenshot Actions stay off. You can still paste screenshots manually."
                    )
                ) {
                    permissionLauncher.launch(
                        arrayOf(
                            Manifest.permission.READ_MEDIA_IMAGES,
                            Manifest.permission.POST_NOTIFICATIONS
                        )
                    )
                }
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
                openWithDisclosureIfNeeded(
                    alreadyGranted = silentDeleteOn,
                    spec = PermissionDisclosureSpec(
                        iconRes = R.drawable.ic_delete,
                        title = "Silent Screenshot Delete",
                        whatItEnables = "Lets the Copy & Delete button trash temporary screenshots in a single tap.",
                        privacyGuarantee = "Orbit only deletes the specific screenshot you explicitly tap Copy & Delete on.",
                        ifDeclined = "Android shows a quick system confirmation dialog before deleting each screenshot."
                    )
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
        }
    }

    private fun renderPermissionsPage(prefs: OrbitPrefs) {
        val deviceSnapshot = OemCompatProfile.current(this)
        ui.addSectionHeader("Device Compatibility & Health")
        ui.addActionRow(
            iconRes = R.drawable.ic_battery,
            title = "Device Compatibility & Battery Health",
            subtitle = "${deviceSnapshot.family.displayName} • ${if (deviceSnapshot.isBatteryUnrestricted) "Battery Unrestricted" else "View 2-step background guide"}",
            chipText = if (deviceSnapshot.isBatteryUnrestricted) "Healthy" else "Guide",
            chipAccent = !deviceSnapshot.isBatteryUnrestricted,
            pos = OrbitUi.SegmentPos.SINGLE,
            itemId = "perm_device_health"
        ) {
            SettingsDeviceHealthSheet.show(
                context = this,
                palette = palette,
                onRequestDefaultHome = { requestDefaultHome() },
                onOpenPipGuide = { showPipHelperSheet() }
            )
        }

        // ---- Opt-In Online Features & Passive Coarse Location (Default OFF) ----
        ui.addSectionHeader("Online Features & Passive Location (Opt-In)")
        ui.addSwitch(
            iconRes = R.drawable.ic_weather,
            title = "Enable Online Features",
            subtitle = "Default OFF. Keyless HTTPS only for Weather, FX & ? Answers — zero tracking or background polling",
            checked = prefs.onlineFeaturesEnabled,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "perm_online_master"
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
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "perm_online_weather"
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
                openWithDisclosureIfNeeded(
                    alreadyGranted = false,
                    spec = PermissionDisclosureSpec(
                        iconRes = R.drawable.ic_weather,
                        title = "Passive Location for Weather",
                        whatItEnables = "Reads OS cached coarse location when Home opens to fetch local Weather.",
                        privacyGuarantee = "Rounded coordinates are used only on-demand; zero background location tracking.",
                        ifDeclined = "Weather continues working if you set a Manual Weather City below."
                    )
                ) {
                    permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION))
                }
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
            placeAndLocationSheets.showManualCitySheet(prefs)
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
                openUsageWithDisclosure(alreadyGranted = false)
            }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_shield,
            title = "Usage Access Permission",
            subtitle = if (usageGranted) "Granted — queried only on Mindful Pause & Home resume" else "Tap Allow to enable Android Usage Access for Orbit",
            chipText = if (usageGranted) "Granted" else "Allow",
            chipAccent = !usageGranted,
            pos = OrbitUi.SegmentPos.BOTTOM,
            itemId = "perm_usage_access"
        ) {
            openUsageWithDisclosure(alreadyGranted = usageGranted)
        }

        ui.addSectionHeader("System Permissions")
        val isHome = SettingsSystemHelper.isDefaultHome(this)
        ui.addActionRow(
            iconRes = R.drawable.ic_apps,
            title = "Default Home Launcher",
            subtitle = if (isHome) "Orbit is your active Home app" else "Required for Home button & app shortcuts",
            chipText = if (isHome) "Active" else "Set Default",
            chipAccent = !isHome,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "perm_default_home"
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
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "perm_notifications"
        ) {
            openWithDisclosureIfNeeded(
                alreadyGranted = notifOn,
                spec = PermissionDisclosureSpec(
                    iconRes = R.drawable.ic_sparkle,
                    title = "Notification Access",
                    whatItEnables = "Displays unread icon badges, Smartspace OTP/pickup chips, media controls, and Focus Quiet Digest.",
                    privacyGuarantee = "Notification text is processed 100% locally in memory on your phone and is never transmitted or stored remotely.",
                    ifDeclined = "Orbit still works normally as a Home launcher without Smartspace alerts or unread notification dots."
                )
            ) {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }

        val overlayOn = Settings.canDrawOverlays(this)
        ui.addActionRow(
            iconRes = R.drawable.ic_shield,
            title = "Display Over Other Apps",
            subtitle = if (OrbitCapabilities.canUseKeepActive) {
                "Enables Edge Flick, Floating Pins, Mindful & Keep-Active overlays"
            } else {
                "Enables Edge Flick Drawer, Floating Pin Cards & Mindful overlay"
            },
            chipText = if (overlayOn) "Granted" else "Allow",
            chipAccent = !overlayOn,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "perm_overlay"
        ) {
            openOverlayWithDisclosure()
        }

        val calGranted = SettingsSystemHelper.hasPermission(this, Manifest.permission.READ_CALENDAR)
        ui.addActionRow(
            iconRes = R.drawable.ic_calendar,
            title = "Calendar Access",
            subtitle = "Reads local calendar instances for upcoming meetings",
            chipText = if (calGranted) "Granted" else "Allow",
            chipAccent = !calGranted,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "perm_calendar_contacts_bt"
        ) {
            openWithDisclosureIfNeeded(
                alreadyGranted = calGranted,
                spec = PermissionDisclosureSpec(
                    iconRes = R.drawable.ic_calendar,
                    title = "Calendar Access",
                    whatItEnables = "Shows upcoming meeting countdowns, 1-tap Meet/Teams/Zoom join buttons, and Place Cards before appointments.",
                    privacyGuarantee = "Orbit queries local Android calendar instances strictly on-device and never uploads schedule data.",
                    ifDeclined = "Calendar cards stay hidden; all other Home and Smartspace features keep working."
                )
            ) {
                permissionLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR))
            }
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
            openWithDisclosureIfNeeded(
                alreadyGranted = contactsGranted,
                spec = PermissionDisclosureSpec(
                    iconRes = R.drawable.ic_phone,
                    title = "Contacts Access",
                    whatItEnables = "Lets you search saved people in Command Palette to call, text, or email in 1 tap.",
                    privacyGuarantee = "Contacts are queried locally only when you type in search and never leave your phone.",
                    ifDeclined = "People results won't appear in Command Palette search."
                )
            ) {
                permissionLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS))
            }
        }

        val btGranted = SettingsSystemHelper.hasPermission(this, Manifest.permission.BLUETOOTH_CONNECT) &&
            SettingsSystemHelper.hasPermission(this, Manifest.permission.BLUETOOTH_SCAN)
        ui.addActionRow(
            iconRes = R.drawable.ic_bluetooth,
            title = "Bluetooth Devices",
            subtitle = "Enables 1-tap audio output switching, Parked Car & watch battery",
            chipText = if (btGranted) "Granted" else "Allow",
            chipAccent = !btGranted,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) {
            if (btGranted) {
                permissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.BLUETOOTH_CONNECT,
                        Manifest.permission.BLUETOOTH_SCAN
                    )
                )
            } else {
                openBluetoothWithDisclosure(alsoScan = true)
            }
        }
    }

    private fun openOverlayWithDisclosure() {
        openWithDisclosureIfNeeded(
            alreadyGranted = Settings.canDrawOverlays(this),
            spec = PermissionDisclosureSpec(
                iconRes = R.drawable.ic_shield,
                title = "Display Over Other Apps",
                whatItEnables = "Powers the Edge Flick handle & drawer, Floating Pin Cards, and blurred Mindful check-in overlays.",
                privacyGuarantee = "Orbit does not read screen contents from other apps through this overlay.",
                ifDeclined = "Home features still work; only system-wide Edge Flick and floating pin cards stay disabled."
            )
        ) {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            }
        }
    }

    private fun openUsageWithDisclosure(alreadyGranted: Boolean) {
        openWithDisclosureIfNeeded(
            alreadyGranted = alreadyGranted,
            spec = PermissionDisclosureSpec(
                iconRes = R.drawable.ic_timer,
                title = "Usage Access",
                whatItEnables = "Powers today's screen-time summary in Mindful Pause and accurate Edge Cmd+Tab app switching.",
                privacyGuarantee = "Usage stats are read strictly on-device when you open Mindful Pause or Edge Flick — zero cloud sync.",
                ifDeclined = "Orbit still tracks your launches made from Orbit Home without system Usage Access."
            )
        ) {
            UsageAccessSource.openSettings(this)
        }
    }

    private fun openBluetoothWithDisclosure(alsoScan: Boolean) {
        openWithDisclosureIfNeeded(
            alreadyGranted = false,
            spec = PermissionDisclosureSpec(
                iconRes = R.drawable.ic_bluetooth,
                title = "Bluetooth Devices",
                whatItEnables = "Reads connected headphones, watches, and Car Bluetooth disconnects for Battery cards and Smart Parked Car.",
                privacyGuarantee = "Orbit uses Bluetooth strictly locally without location scanning (`neverForLocation`).",
                ifDeclined = "Battery accessories and auto Parked Car detection remain disabled."
            )
        ) {
            val perms = if (alsoScan) {
                arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            } else {
                arrayOf(Manifest.permission.BLUETOOTH_CONNECT)
            }
            permissionLauncher.launch(perms)
        }
    }

    private fun openAccessibilityWithDisclosure(alreadyGranted: Boolean = OrbitAccessibilityService.isEnabled(this)) {
        openWithDisclosureIfNeeded(
            alreadyGranted = alreadyGranted,
            spec = PermissionDisclosureSpec(
                iconRes = R.drawable.ic_lock,
                title = "Orbit Accessibility Service",
                whatItEnables = "Unlocks Lock Screen gestures, Split-Screen Nudge, Save Place QR capture, and Compulsive-Check Guard.",
                privacyGuarantee = "Orbit configures Accessibility with `canRetrieveWindowContent=false` — it never reads typed text or passwords.",
                ifDeclined = "Orbit remains a complete launcher without Accessibility global actions."
            )
        ) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
    }

    private fun openMediaReadWithDisclosure() {
        openWithDisclosureIfNeeded(
            alreadyGranted = false,
            spec = PermissionDisclosureSpec(
                iconRes = R.drawable.ic_wallpaper,
                title = "Screenshot Storage Access",
                whatItEnables = "Surfaces newly taken screenshots in Smart Screenshot Radar and Copy/Delete notification actions.",
                privacyGuarantee = "Checked strictly locally on-device with zero uploads.",
                ifDeclined = "Automatic screenshot detection remains off."
            )
        ) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                permissionLauncher.launch(arrayOf(Manifest.permission.READ_MEDIA_IMAGES))
            }
        }
    }

    private fun renderBackupPage(prefs: OrbitPrefs) {
        val entitlement = graph.proEntitlement.entitlement.value
        val privateNotesCount = graph.store.notes.value.count { it.isPrivate }
        val hasExistingVaultItems = prefs.hiddenApps.isNotEmpty() || privateNotesCount > 0
        val canOpenVault = graph.proEntitlement.canOpenPrivateVault(hasExistingVaultItems)

        ui.addSectionHeader("Private Vault, Snippets & Quiet Digest")
        ui.addActionRow(
            iconRes = R.drawable.ic_lock,
            title = "Open Private Vault",
            subtitle = "Biometric-locked hidden apps (${prefs.hiddenApps.size}) & private notes ($privateNotesCount)",
            chipText = "Unlock",
            chipAccent = true,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "backup_private_vault",
            showProBadge = !canOpenVault
        ) {
            if (canOpenVault) {
                privateVaultController.requestUnlock()
            } else {
                openProSheet(highlight = OrbitProFeature.PRIVATE_VAULT) {
                    privateVaultController.requestUnlock()
                }
            }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_note,
            title = "Text Snippets (${graph.store.snippets.value.size})",
            subtitle = "Manage reusable ;trigger snippets for Command Palette",
            chipText = "Manage",
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "backup_snippets"
        ) {
            SnippetManagerSheet.show(this, palette, graph.store)
        }
        addProSwitch(
            feature = OrbitProFeature.CATCH_UP_CAPSULE,
            iconRes = R.drawable.ic_sparkle,
            title = "Catch-Up Capsule (Focus Digest)",
            subtitle = "Group non-urgent alerts in Feed during Work/Evening Focus while VIPs & OTPs punch through",
            rawPrefEnabled = prefs.catchUpCapsuleEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "backup_catch_up_capsule",
            onUnlockedEnable = {
                graph.store.updatePrefs { it.copy(catchUpCapsuleEnabled = true) }
            }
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

        val hasExportPro = graph.proEntitlement.hasAccess(OrbitProFeature.BACKUP_EXPORT)
        ui.addSectionHeader("Backup & Restore")
        ui.addActionRow(
            iconRes = R.drawable.ic_share,
            title = "Export Orbit Backup",
            subtitle = "Save layout, snippets & public notes to .orbit.json (Private Vault stays local)",
            chipText = "Export",
            chipAccent = true,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "backup_export",
            showProBadge = !hasExportPro
        ) {
            if (!graph.proEntitlement.hasAccess(OrbitProFeature.BACKUP_EXPORT)) {
                openProSheet(highlight = OrbitProFeature.BACKUP_EXPORT) {
                    exportBackupLauncher.launch("orbit-backup.orbit.json")
                }
            } else {
                exportBackupLauncher.launch("orbit-backup.orbit.json")
            }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = "Restore Orbit Backup",
            subtitle = "Load saved layout, preferences, snippets & public notes from a backup file",
            chipText = "Import",
            chipAccent = false,
            pos = OrbitUi.SegmentPos.BOTTOM,
            itemId = "backup_restore"
        ) {
            importBackupLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
        }

        ui.addSectionHeader("Orbit Pro Membership")
        ui.addProHubCard(
            entitlement = entitlement,
            itemId = "pro_membership"
        ) {
            if (entitlement.tier == ProTier.PRO_ANNUAL && OrbitCapabilities.isPlayEdition) {
                OrbitProSheet.openManageSubscriptions(this)
            } else {
                openProSheet()
            }
        }
    }

    private fun showWindDownScheduleSheet(prefs: OrbitPrefs) {
        var selectedStart = prefs.windDownStartHour
        var selectedEnd = prefs.windDownEndHour
        val startOptions = listOf(20, 21, 22, 23, 0)
        val endOptions = listOf(5, 6, 7, 8)
        val startButtons = ArrayList<TextView>(startOptions.size)
        val endButtons = ArrayList<TextView>(endOptions.size)

        fun styleChips() {
            startOptions.forEachIndexed { idx, hour ->
                val active = hour == selectedStart
                startButtons[idx].apply {
                    background = OrbitUi.rippleCard(
                        fillColor = if (active) palette.primaryContainer else palette.surfaceContainerHighest,
                        radiusPx = dp(OrbitRadii.CHIP).toFloat(),
                        palette = palette
                    )
                    setTextColor(if (active) palette.onPrimaryContainer else palette.onSurfaceVariant)
                }
            }
            endOptions.forEachIndexed { idx, hour ->
                val active = hour == selectedEnd
                endButtons[idx].apply {
                    background = OrbitUi.rippleCard(
                        fillColor = if (active) palette.primaryContainer else palette.surfaceContainerHighest,
                        radiusPx = dp(OrbitRadii.CHIP).toFloat(),
                        palette = palette
                    )
                    setTextColor(if (active) palette.onPrimaryContainer else palette.onSurfaceVariant)
                }
            }
        }

        OrbitUi.createBottomSheet(
            context = this,
            palette = palette,
            title = "Wind-Down Schedule",
            subtitle = "Choose start and end hours independently"
        ) { sheet, col ->
            fun addHourSection(label: String, hours: List<Int>, isStart: Boolean, buttons: MutableList<TextView>) {
                col.addView(TextView(this).apply {
                    text = label
                    textSize = 11.5f
                    letterSpacing = 0.08f
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setTextColor(palette.primary)
                    setPadding(dp(4), dp(4), dp(4), dp(8))
                })
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                hours.forEachIndexed { idx, hour ->
                    val btn = TextView(this).apply {
                        text = formatHour24(hour).replace(":00 ", "\n")
                        textSize = 12f
                        gravity = Gravity.CENTER
                        minHeight = dp(OrbitSpacing.MIN_TOUCH_DP)
                        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                        setPadding(dp(6), dp(8), dp(6), dp(8))
                        setOnClickListener {
                            OrbitUi.haptic(this, HapticPreset.TAP)
                            if (isStart) selectedStart = hour else selectedEnd = hour
                            styleChips()
                        }
                    }
                    buttons += btn
                    row.addView(btn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx < hours.lastIndex) marginEnd = dp(6)
                    })
                }
                col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(14)
                })
            }

            addHourSection("START HOUR", startOptions, isStart = true, buttons = startButtons)
            addHourSection("END HOUR", endOptions, isStart = false, buttons = endButtons)
            styleChips()

            val saveBtn = TextView(this).apply {
                text = "Save Schedule"
                textSize = 14.5f
                gravity = Gravity.CENTER
                minHeight = dp(OrbitSpacing.MIN_TOUCH_DP)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
                background = OrbitUi.rippleCard(
                    fillColor = palette.primaryContainer,
                    radiusPx = dp(OrbitRadii.PILL).toFloat(),
                    palette = palette
                )
                setPadding(dp(16), dp(12), dp(16), dp(12))
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    sheet.dismiss()
                    graph.store.updatePrefs {
                        it.copy(windDownStartHour = selectedStart, windDownEndHour = selectedEnd)
                    }
                    rebuildUi()
                }
            }
            col.addView(saveBtn)
        }.show()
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

    private data class HubCategory(
        val page: SettingsPage,
        val iconRes: Int,
        val title: String,
        val subtitle: String,
        val accentPrimary: Boolean = false
    )

    companion object {
        const val EXTRA_INITIAL_PAGE = "orbit_initial_page"
        const val EXTRA_PRO_HIGHLIGHT = "orbit_pro_highlight"
    }
}
