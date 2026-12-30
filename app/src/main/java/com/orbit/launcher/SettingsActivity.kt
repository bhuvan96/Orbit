package com.orbit.launcher

import android.Manifest
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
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
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.orbit.launcher.apps.IconRenderStyle
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.NoteAttachmentStore
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitBackupPayload
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.UsageAccessSource
import com.orbit.launcher.settings.SettingTier
import com.orbit.launcher.settings.SettingsBackupDialogs
import com.orbit.launcher.settings.SettingsCategory
import com.orbit.launcher.settings.SettingsHost
import com.orbit.launcher.settings.SettingsPage
import com.orbit.launcher.settings.SettingsPlaceAndLocationSheets
import com.orbit.launcher.settings.SettingsRegistry
import com.orbit.launcher.settings.sections.AppearanceSettingsSection
import com.orbit.launcher.settings.sections.BackupSettingsSection
import com.orbit.launcher.settings.sections.FocusSettingsSection
import com.orbit.launcher.settings.sections.GesturesSettingsSection
import com.orbit.launcher.settings.sections.HomeLayoutSettingsSection
import com.orbit.launcher.settings.sections.PermissionsSettingsSection
import com.orbit.launcher.settings.sections.PowerToolsSettingsSection
import com.orbit.launcher.settings.sections.SettingsHubSection
import com.orbit.launcher.settings.sections.SmartspaceSettingsSection
import com.orbit.launcher.ui.OrbitFeedback
import com.orbit.launcher.ui.OrbitSettingsWidgets
import com.orbit.launcher.ui.OrbitSpacing
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.PermissionDisclosureSheet
import com.orbit.launcher.ui.PermissionDisclosureSpec
import com.orbit.launcher.ui.SettingsSearchBarView
import com.orbit.launcher.ui.dp
import com.orbit.launcher.workspace.PrivateVaultController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Material 3 Expressive Settings Hub hosting modular section renderers,
 * live fuzzy search with jump-to-row pulse highlights, and portable .orbit.json backup/restore.
 */
class SettingsActivity : AppCompatActivity(), SettingsHost {

    override val activity: AppCompatActivity get() = this
    override lateinit var graph: AppGraph
    override lateinit var ui: OrbitSettingsWidgets
    override lateinit var palette: OrbitPalette
    override lateinit var rootContainer: LinearLayout
    override lateinit var contentCol: LinearLayout
    override lateinit var rootScroll: ScrollView
    override lateinit var privateVaultController: PrivateVaultController

    private lateinit var headerContainer: LinearLayout
    private lateinit var topBarBackBtn: ImageView
    private lateinit var topBarTitle: TextView
    private lateinit var searchBarView: SettingsSearchBarView

    private var currentPage: SettingsPage = SettingsPage.HUB
    private var searchQuery: String = ""
    private var pendingHighlightItemId: String? = null
    private val expandedGroups = HashSet<String>()
    private var pendingPlacePassImageCallback: ((Uri) -> Unit)? = null
    private var pendingExportPassphrase: CharArray? = null
    private var pendingExportIncludeVault: Boolean = false
    private var pendingExportRequiresEncryption: Boolean = false
    private lateinit var pendingWidgetRestoreFlow: com.orbit.launcher.widgets.PendingWidgetRestoreFlow
    private var pendingInstallApkPath: String? = null
    private var pendingOpenUpdatesSheet: Boolean = false
    private var lastRequestedPermissions: Array<String> = emptyArray()
    private var lastRequestedHadRationale: Boolean = false
    private var pendingEnablePassiveLocationOnGrant: Boolean = false

    private val unknownSourcesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val apkPath = pendingInstallApkPath
        pendingInstallApkPath = null
        if (apkPath != null) {
            if (graph.appUpdateEngine.canInstallPackages()) {
                launchVerifiedApkInstall(apkPath)
            } else {
                Toast.makeText(
                    this,
                    getString(R.string.updates_unknown_sources_needed),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private val hubSection = SettingsHubSection(this)
    private val appearanceSection = AppearanceSettingsSection(this)
    private val homeLayoutSection = HomeLayoutSettingsSection(this)
    private val gesturesSection = GesturesSettingsSection(this)
    private val smartspaceSection = SmartspaceSettingsSection(this)
    private val focusSection = FocusSettingsSection(this)
    private val permissionsSection = PermissionsSettingsSection(this)
    private val backupSection = BackupSettingsSection(this)
    private val powerToolsSection = PowerToolsSettingsSection(this)

    override val placeAndLocationSheets: SettingsPlaceAndLocationSheets by lazy {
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
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            }
            override fun resolveAppLabel(key: AppKey): String? = this@SettingsActivity.resolveAppLabel(key)
            override fun rebuildUi() = this@SettingsActivity.rebuildUi()
        })
    }

    private val pickPlacePassImageLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        val cb = pendingPlacePassImageCallback
        pendingPlacePassImageCallback = null
        if (uri != null) cb?.invoke(uri)
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        graph.smartspace.refreshPermissions()
        graph.screenshotWatcher.start()
        val requested = lastRequestedPermissions
        val hadRationaleBefore = lastRequestedHadRationale
        lastRequestedPermissions = emptyArray()
        lastRequestedHadRationale = false

        val locationWasRequested = requested.any {
            it == Manifest.permission.ACCESS_COARSE_LOCATION || it == Manifest.permission.ACCESS_FINE_LOCATION
        }
        val prefs = graph.store.prefs.value
        val hasLocation = SettingsSystemHelper.hasPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ||
            SettingsSystemHelper.hasPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)

        if (hasLocation) {
            val shouldEnablePassive = pendingEnablePassiveLocationOnGrant ||
                (locationWasRequested && prefs.onlineFeaturesEnabled && prefs.onlineWeatherEnabled && prefs.manualWeatherLat == null)
            pendingEnablePassiveLocationOnGrant = false
            if (shouldEnablePassive) {
                graph.store.updatePrefs { current ->
                    current.copy(
                        onlineFeaturesEnabled = true,
                        onlineWeatherEnabled = true,
                        passiveLocationEnabled = true
                    )
                }
            }
            val updated = graph.store.prefs.value
            if (updated.onlineFeaturesEnabled && updated.onlineWeatherEnabled &&
                (updated.passiveLocationEnabled || updated.manualWeatherLat != null)
            ) {
                graph.onlineFeaturesEngine.clearWeatherFailureBackoff()
                graph.onlineFeaturesEngine.requestWeatherRefreshAsync(graph.processScope, force = true)
            }
        } else {
            val denied = grants.filterValues { !it }.keys
            if (denied.isNotEmpty() &&
                !hadRationaleBefore &&
                denied.none { ActivityCompat.shouldShowRequestPermissionRationale(this, it) }
            ) {
                val label = if (locationWasRequested) "Location" else "this permission"
                Toast.makeText(
                    this,
                    "Allow $label in App Settings → Permissions",
                    Toast.LENGTH_LONG
                ).show()
                openAppDetailsSettings()
            } else if (locationWasRequested) {
                pendingEnablePassiveLocationOnGrant = false
            }
        }
        rebuildUi()
    }

    private val roleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        rebuildUi()
    }

    private val widgetBindLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        pendingWidgetRestoreFlow.onBindResult(result.resultCode)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == com.orbit.launcher.widgets.PendingWidgetRestoreFlow.REQUEST_CONFIGURE_PENDING_WIDGET) {
            pendingWidgetRestoreFlow.onConfigureResult(resultCode)
        }
    }

    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val passphrase = pendingExportPassphrase
        val includeVault = pendingExportIncludeVault
        val requiresEncryption = pendingExportRequiresEncryption
        pendingExportPassphrase = null
        pendingExportIncludeVault = false
        pendingExportRequiresEncryption = false
        if (uri == null) {
            passphrase?.fill('\u0000')
            return@registerForActivityResult
        }
        if (requiresEncryption && passphrase == null) {
            Toast.makeText(
                this@SettingsActivity,
                "Encrypted export was interrupted — please try exporting again",
                Toast.LENGTH_LONG
            ).show()
            return@registerForActivityResult
        }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    runCatching {
                        val payload = if (passphrase != null) {
                            graph.store.exportEncryptedBackupJson(
                                passphrase = passphrase,
                                includePrivateVault = includeVault
                            )
                        } else {
                            graph.store.exportBackupJson(includePrivateVault = false)
                        }
                        contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(payload.toByteArray(Charsets.UTF_8))
                        } ?: error("Cannot write output stream")
                    }
                } finally {
                    passphrase?.fill('\u0000')
                }
            }
            val msgRes = if (result.isSuccess) R.string.backup_exported_toast else R.string.backup_export_failed_toast
            Toast.makeText(this@SettingsActivity, msgRes, Toast.LENGTH_SHORT).show()
        }
    }

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        com.orbit.launcher.settings.BackupRestoreCoordinator.importFromUri(
            activity = this,
            scope = lifecycleScope,
            graph = graph,
            palette = palette,
            uri = uri,
            captureSafetySnapshot = true,
            preserveOnboardingInProgress = false
        ) { outcome ->
            Toast.makeText(
                this@SettingsActivity,
                "${getString(R.string.backup_restored_toast)} • ${outcome.summaryText}",
                Toast.LENGTH_LONG
            ).show()
            rebuildUi()
        }
    }

    private suspend fun applyRestoredBackup(parsed: OrbitBackupPayload, captureSnapshot: Boolean = true) {
        val outcome = com.orbit.launcher.settings.BackupRestoreCoordinator.applyParsedBackup(
            context = this@SettingsActivity,
            graph = graph,
            parsed = parsed,
            captureSafetySnapshot = captureSnapshot,
            preserveOnboardingInProgress = false
        )
        Toast.makeText(
            this@SettingsActivity,
            "${getString(R.string.backup_restored_toast)} • ${outcome.summaryText}",
            Toast.LENGTH_LONG
        ).show()
        rebuildUi()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            pendingExportRequiresEncryption = savedInstanceState.getBoolean(STATE_EXPORT_REQUIRES_ENC, false)
            savedInstanceState.getString(STATE_CURRENT_PAGE)?.let { name ->
                runCatching { currentPage = SettingsPage.valueOf(name) }
            }
            searchQuery = savedInstanceState.getString(STATE_SEARCH_QUERY, "")
            savedInstanceState.getStringArrayList(STATE_EXPANDED_GROUPS)?.let {
                expandedGroups.clear()
                expandedGroups.addAll(it)
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        graph = (application as OrbitApp).graph
        pendingWidgetRestoreFlow = com.orbit.launcher.widgets.PendingWidgetRestoreFlow(
            activity = this,
            graph = graph,
            launchBindIntent = { bindIntent -> widgetBindLauncher.launch(bindIntent) },
            onRestored = { total, _ ->
                Toast.makeText(
                    this,
                    "Restored $total ${if (total == 1) "widget" else "widgets"}",
                    Toast.LENGTH_SHORT
                ).show()
                rebuildUi()
            },
            onCanceledOrEmpty = { rebuildUi() }
        )

        rootContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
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
            contentDescription = getString(R.string.settings_back)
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
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        topBar.addView(topBarBackBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(10) })
        topBar.addView(topBarTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        headerContainer.addView(topBar)

        searchBarView = SettingsSearchBarView(this).apply {
            onQueryChanged = { query ->
                if (searchQuery != query) {
                    searchQuery = query
                    if (currentPage == SettingsPage.HUB) rebuildUi()
                }
            }
        }
        headerContainer.addView(
            searchBarView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        rootScroll = ScrollView(this).apply { overScrollMode = View.OVER_SCROLL_NEVER }
        contentCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(4), dp(18), dp(28))
        }
        ui = OrbitSettingsWidgets(this, contentCol) { palette }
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
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    graph.appUpdateEngine.state.collect {
                        if (currentPage == SettingsPage.HUB || currentPage == SettingsPage.BACKUP) {
                            rebuildUi()
                        }
                    }
                }
                launch {
                    graph.store.weatherCache.collect {
                        if (currentPage == SettingsPage.PERMISSIONS) {
                            rebuildUi()
                        }
                    }
                }
                launch {
                    graph.onlineFeaturesEngine.weatherStatus.collect {
                        if (currentPage == SettingsPage.PERMISSIONS) {
                            rebuildUi()
                        }
                    }
                }
            }
        }
        maybeOpenUpdatesSheetIfPending()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyInitialPageIntent(intent)
        rebuildUi()
        scheduleHighlightIfPending()
        maybeOpenUpdatesSheetIfPending()
    }

    private fun applyInitialPageIntent(intent: Intent?) {
        val raw = intent?.getStringExtra(EXTRA_INITIAL_PAGE)
        val highlight = intent?.getStringExtra(EXTRA_HIGHLIGHT_ITEM_ID)?.takeIf { it.isNotBlank() }
        if (raw != null) {
            currentPage = SettingsPage.fromRouteKey(raw)
        } else if (highlight != null) {
            SettingsRegistry.allItems.firstOrNull { it.id == highlight }?.let { item ->
                currentPage = SettingsPage.forCategory(item.category)
            }
        }
        if (highlight != null) {
            expandGroupForItem(highlight)
            pendingHighlightItemId = highlight
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_UPDATES, false) == true) {
            pendingOpenUpdatesSheet = true
            intent.removeExtra(EXTRA_OPEN_UPDATES)
        }
    }

    private fun maybeOpenUpdatesSheetIfPending() {
        if (!pendingOpenUpdatesSheet) return
        pendingOpenUpdatesSheet = false
        rootContainer.post {
            if (!isFinishing && !isDestroyed) {
                openAppUpdatesSheet()
            }
        }
    }

    private fun expandGroupForItem(itemId: String) {
        val item = SettingsRegistry.allItems.firstOrNull { it.id == itemId } ?: return
        if (item.tier == SettingTier.ADVANCED) {
            expandedGroups += "adv_${item.category.routeKey}"
        }
    }

    override fun onResume() {
        super.onResume()
        graph.smartspace.refreshPermissions()
        graph.edgeFlickController.syncState()
        graph.parkedCarController.syncRegistration()
        graph.appUpdateEngine.checkIfStaleAsync(lifecycleScope)
        val hasLocation = SettingsSystemHelper.hasPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ||
            SettingsSystemHelper.hasPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        if (hasLocation && pendingEnablePassiveLocationOnGrant) {
            pendingEnablePassiveLocationOnGrant = false
            graph.store.updatePrefs { current ->
                current.copy(
                    onlineFeaturesEnabled = true,
                    onlineWeatherEnabled = true,
                    passiveLocationEnabled = true
                )
            }
        } else if (!hasLocation) {
            pendingEnablePassiveLocationOnGrant = false
        }
        val prefsNow = graph.store.prefs.value
        if (prefsNow.onlineFeaturesEnabled &&
            prefsNow.onlineWeatherEnabled &&
            graph.store.weatherCache.value == null &&
            ((prefsNow.passiveLocationEnabled && hasLocation) || prefsNow.manualWeatherLat != null)
        ) {
            graph.onlineFeaturesEngine.clearWeatherFailureBackoff()
            graph.onlineFeaturesEngine.requestWeatherRefreshAsync(graph.processScope, force = true)
        }
        rebuildUi()
        scheduleHighlightIfPending()
    }

    override fun onStop() {
        if (::privateVaultController.isInitialized) privateVaultController.lock()
        super.onStop()
    }

    override fun navigateTo(page: SettingsPage, highlightItemId: String?) {
        if (currentPage == page && highlightItemId == null) return
        val forward = page != SettingsPage.HUB
        currentPage = page
        if (!highlightItemId.isNullOrBlank()) {
            expandGroupForItem(highlightItemId)
            pendingHighlightItemId = highlightItemId
        }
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
        scheduleHighlightIfPending()
    }

    private fun scheduleHighlightIfPending() {
        val itemId = pendingHighlightItemId ?: return
        pendingHighlightItemId = null
        rootScroll.post {
            val target = contentCol.findViewWithTag<View>(itemId) ?: return@post
            var parent = target.parent
            while (parent is View && parent !== contentCol) {
                if (parent.visibility != View.VISIBLE) {
                    parent.visibility = View.VISIBLE
                }
                parent = parent.parent
            }
            val targetY = (target.top - dp(16)).coerceAtLeast(0)
            rootScroll.smoothScrollTo(0, targetY)
            OrbitFeedback.highlightRowPulse(target, palette)
        }
    }

    override fun rebuildUi() {
        val prefs = graph.store.prefs.value
        OrbitTheme.configure(prefs.accentPaletteMode, prefs.wallpaperLabelContrast)
        OrbitUi.applyFeedbackPrefs(prefs.hapticsEnabled, prefs.hapticIntensity)
        OrbitUi.blurEnabled = prefs.blurEnabled
        OrbitUi.blurStyle = prefs.blurStyle
        palette = OrbitTheme.resolve(this)
        rootContainer.setBackgroundColor(palette.surface)
        rootScroll.setBackgroundColor(palette.surface)

        topBarBackBtn.setColorFilter(palette.onSurface)
        topBarBackBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHigh, dp(24).toFloat(), palette)
        topBarTitle.text = currentPage.title
        topBarTitle.setTextColor(palette.onSurface)

        searchBarView.visibility = if (currentPage == SettingsPage.HUB) View.VISIBLE else View.GONE
        if (currentPage == SettingsPage.HUB) searchBarView.applyPalette(palette)

        val pageCount = graph.store.layout.value.effectivePages().size
        contentCol.removeAllViews()

        when (currentPage) {
            SettingsPage.HUB -> hubSection.renderHub(prefs, pageCount)
            SettingsPage.APPEARANCE -> appearanceSection.renderAppearancePage(prefs)
            SettingsPage.HOME_LAYOUT -> homeLayoutSection.renderHomeLayoutPage(prefs, pageCount)
            SettingsPage.GESTURES -> gesturesSection.renderGesturesPage(prefs)
            SettingsPage.SMARTSPACE -> smartspaceSection.renderSmartspacePage(prefs)
            SettingsPage.FOCUS_MINDFUL -> focusSection.renderFocusPage(prefs)
            SettingsPage.PERMISSIONS -> permissionsSection.renderPermissionsPage(prefs)
            SettingsPage.BACKUP -> backupSection.renderBackupPage(prefs)
            SettingsPage.POWER_TOOLS -> powerToolsSection.renderPowerToolsPage(prefs)
        }
    }

    override fun syncIconPipelineStyle() {
        graph.iconPipeline.updateStyle(IconRenderStyle.from(graph.store.prefs.value, palette))
    }

    override fun requestDefaultHome() {
        val roleIntent = SettingsSystemHelper.createDefaultHomeRoleIntent(this)
        if (roleIntent != null) roleLauncher.launch(roleIntent)
        else runCatching { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
    }

    override fun requestPermissions(permissions: Array<String>) {
        lastRequestedPermissions = permissions
        lastRequestedHadRationale = permissions.any {
            ActivityCompat.shouldShowRequestPermissionRationale(this, it)
        }
        permissionLauncher.launch(permissions)
    }

    override fun requestLocationPermissionForWeather() {
        pendingEnablePassiveLocationOnGrant = true
        openWithDisclosureIfNeeded(
            alreadyGranted = false,
            spec = PermissionDisclosureSpec(
                iconRes = R.drawable.ic_weather,
                title = getString(R.string.settings_passive_location_for_weather),
                whatItEnables = getString(R.string.settings_reads_os_cached_coarse_location_when_home_op),
                privacyGuarantee = getString(R.string.settings_rounded_coordinates_are_used_only_on_demand),
                ifDeclined = getString(R.string.settings_weather_continues_working_if_you_set_a_manua)
            )
        ) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }

    private fun openAppDetailsSettings() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri())
            )
        }
    }

    override fun onDestroy() {
        if (isFinishing && ::pendingWidgetRestoreFlow.isInitialized) {
            pendingWidgetRestoreFlow.cleanup()
        }
        pendingExportPassphrase?.fill('\u0000')
        pendingExportPassphrase = null
        pendingExportIncludeVault = false
        super.onDestroy()
    }

    override fun launchExportBackup(suggestedName: String) {
        val hasVault = graph.store.prefs.value.hiddenApps.isNotEmpty() ||
            graph.store.notes.value.any { it.isPrivate }
        SettingsBackupDialogs.showExportOptionsSheet(
            activity = this,
            palette = palette,
            hasPrivateVaultData = hasVault,
            onStandardExport = {
                pendingExportPassphrase?.fill('\u0000')
                pendingExportPassphrase = null
                pendingExportIncludeVault = false
                pendingExportRequiresEncryption = false
                exportBackupLauncher.launch(suggestedName)
            },
            onEncryptedExport = { passphrase, includeVault ->
                pendingExportPassphrase?.fill('\u0000')
                pendingExportPassphrase = passphrase
                pendingExportIncludeVault = includeVault
                pendingExportRequiresEncryption = true
                exportBackupLauncher.launch("orbit-backup-encrypted.orbit.json")
            }
        )
    }

    override fun launchImportBackup() {
        importBackupLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
    }

    override fun launchRestorePendingWidgets() {
        val started = pendingWidgetRestoreFlow.startRestoreNext()
        if (!started) {
            Toast.makeText(this, "No installed pending widgets to restore", Toast.LENGTH_SHORT).show()
        }
    }

    override fun openAppUpdatesSheet() {
        com.orbit.launcher.updates.AppUpdateSheet.show(
            activity = this,
            palette = palette,
            store = graph.store,
            engine = graph.appUpdateEngine,
            onInstallApk = { apkPath -> launchVerifiedApkInstall(apkPath) },
            onExportBackupFirst = { launchExportBackup() },
            onConfigChanged = { rebuildUi() }
        )
    }

    private fun launchVerifiedApkInstall(apkPath: String) {
        if (!graph.appUpdateEngine.canInstallPackages()) {
            pendingInstallApkPath = apkPath
            Toast.makeText(
                this,
                getString(R.string.updates_unknown_sources_needed),
                Toast.LENGTH_LONG
            ).show()
            runCatching {
                unknownSourcesLauncher.launch(graph.appUpdateEngine.createUnknownSourcesSettingsIntent())
            }.onFailure {
                pendingInstallApkPath = null
                Toast.makeText(this, "Could not open install permissions screen", Toast.LENGTH_SHORT).show()
            }
            return
        }
        val intent = graph.appUpdateEngine.createInstallApkIntent(apkPath)
        if (intent == null) {
            Toast.makeText(this, "Update APK could not be opened — please re-download", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(this, "Could not launch Android package installer", Toast.LENGTH_SHORT).show()
        }
    }

    override fun captureSafetySnapshot(reason: String) {
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                val json = graph.store.exportBackupJson(includePrivateVault = false)
                graph.safetyBackupStore.capture(reason = reason, backupJson = json)
            }
            if (reason == "Manual Snapshot") {
                val msg = if (saved != null) "Safety snapshot saved" else "Could not save safety snapshot"
                Toast.makeText(this@SettingsActivity, msg, Toast.LENGTH_SHORT).show()
            }
            if (currentPage == SettingsPage.BACKUP) rebuildUi()
        }
    }

    override fun restoreSafetySnapshot(snapshotId: String) {
        lifecycleScope.launch {
            val parsed = withContext(Dispatchers.IO) {
                val raw = graph.safetyBackupStore.readJson(snapshotId) ?: return@withContext null
                val existingFiles = NoteAttachmentStore.listExistingFileNames(this@SettingsActivity)
                OrbitBackupManager.decodeBackup(raw, existingAttachmentNames = existingFiles)
            }
            if (parsed == null) {
                Toast.makeText(this@SettingsActivity, "Safety snapshot could not be read", Toast.LENGTH_SHORT).show()
                return@launch
            }
            applyRestoredBackup(parsed, captureSnapshot = false)
        }
    }

    override fun startSettingsActivity(intent: Intent) {
        startActivity(intent)
    }

    override fun currentSearchQuery(): String = searchQuery

    override fun setSearchQuery(query: String, notify: Boolean) {
        searchBarView.setQuery(query, notify = notify)
    }

    override fun resolveAppLabel(key: AppKey): String? =
        graph.catalog.snapshot.value.apps.firstOrNull { it.key == key }?.label

    override fun categoryIconRes(category: SettingsCategory): Int = when (category) {
        SettingsCategory.APPEARANCE -> R.drawable.ic_wallpaper
        SettingsCategory.HOME_LAYOUT -> R.drawable.ic_apps
        SettingsCategory.GESTURES -> R.drawable.ic_tune
        SettingsCategory.SMARTSPACE -> R.drawable.ic_sparkle
        SettingsCategory.FOCUS_MINDFUL -> R.drawable.ic_shield
        SettingsCategory.PERMISSIONS -> R.drawable.ic_lock
        SettingsCategory.BACKUP -> R.drawable.ic_share
        SettingsCategory.POWER_TOOLS -> R.drawable.ic_sparkle
    }

    override fun showPipHelperSheet() {
        SettingsPipGuideSheet.show(this, palette) { navigateTo(SettingsPage.SMARTSPACE) }
    }

    override fun openWithDisclosureIfNeeded(
        alreadyGranted: Boolean,
        spec: PermissionDisclosureSpec,
        onProceed: () -> Unit
    ) {
        if (alreadyGranted) onProceed()
        else PermissionDisclosureSheet.show(this, palette, spec, onProceed)
    }

    override fun openOverlayWithDisclosure() {
        openWithDisclosureIfNeeded(
            alreadyGranted = Settings.canDrawOverlays(this),
            spec = PermissionDisclosureSpec(
                iconRes = R.drawable.ic_shield,
                title = getString(R.string.settings_display_over_other_apps),
                whatItEnables = getString(R.string.settings_powers_the_edge_flick_handle_drawer_floating),
                privacyGuarantee = getString(R.string.settings_orbit_does_not_read_screen_contents_from_oth),
                ifDeclined = getString(R.string.settings_home_features_still_work_only_system_wide_ed)
            )
        ) {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            }
        }
    }

    override fun openUsageWithDisclosure(alreadyGranted: Boolean) {
        openWithDisclosureIfNeeded(
            alreadyGranted = alreadyGranted,
            spec = PermissionDisclosureSpec(
                iconRes = R.drawable.ic_timer,
                title = getString(R.string.settings_usage_access),
                whatItEnables = getString(R.string.settings_powers_today_s_screen_time_summary_in_mindfu),
                privacyGuarantee = getString(R.string.settings_usage_stats_are_read_strictly_on_device_when),
                ifDeclined = getString(R.string.settings_orbit_still_tracks_your_launches_made_from_o)
            )
        ) {
            UsageAccessSource.openSettings(this)
        }
    }

    override fun openBluetoothWithDisclosure(alsoScan: Boolean) {
        openWithDisclosureIfNeeded(
            alreadyGranted = false,
            spec = PermissionDisclosureSpec(
                iconRes = R.drawable.ic_bluetooth,
                title = getString(R.string.settings_bluetooth_devices),
                whatItEnables = getString(R.string.settings_reads_connected_headphones_watches_and_car_b),
                privacyGuarantee = getString(R.string.settings_orbit_uses_bluetooth_strictly_locally_withou),
                ifDeclined = getString(R.string.settings_battery_accessories_and_auto_parked_car_dete)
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

    override fun openAccessibilityWithDisclosure(alreadyGranted: Boolean) {
        openWithDisclosureIfNeeded(
            alreadyGranted = alreadyGranted,
            spec = PermissionDisclosureSpec(
                iconRes = R.drawable.ic_lock,
                title = getString(R.string.settings_orbit_accessibility_service),
                whatItEnables = getString(R.string.settings_unlocks_lock_screen_gestures_split_screen_nu),
                privacyGuarantee = getString(R.string.settings_orbit_configures_accessibility_with_canretri),
                ifDeclined = getString(R.string.settings_orbit_remains_a_complete_launcher_without_ac)
            )
        ) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
    }

    override fun openMediaReadWithDisclosure() {
        openWithDisclosureIfNeeded(
            alreadyGranted = false,
            spec = PermissionDisclosureSpec(
                iconRes = R.drawable.ic_wallpaper,
                title = getString(R.string.settings_screenshot_storage_access),
                whatItEnables = getString(R.string.settings_surfaces_newly_taken_screenshots_in_smart_sc),
                privacyGuarantee = getString(R.string.settings_checked_strictly_locally_on_device_with_zero),
                ifDeclined = getString(R.string.settings_automatic_screenshot_detection_remains_off)
            )
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permissionLauncher.launch(arrayOf(Manifest.permission.READ_MEDIA_IMAGES))
            }
        }
    }

    override fun isGroupExpanded(groupId: String): Boolean = groupId in expandedGroups

    override fun setGroupExpanded(groupId: String, expanded: Boolean) {
        if (expanded) expandedGroups += groupId else expandedGroups -= groupId
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_EXPORT_REQUIRES_ENC, pendingExportRequiresEncryption)
        outState.putString(STATE_CURRENT_PAGE, currentPage.name)
        outState.putString(STATE_SEARCH_QUERY, searchQuery)
        outState.putStringArrayList(STATE_EXPANDED_GROUPS, ArrayList(expandedGroups))
    }

    companion object {
        const val EXTRA_INITIAL_PAGE = "orbit_initial_page"
        const val EXTRA_HIGHLIGHT_ITEM_ID = "orbit_highlight_item_id"
        const val EXTRA_OPEN_UPDATES = "orbit_open_updates"
        private const val STATE_EXPORT_REQUIRES_ENC = "orbit_state_export_requires_enc"
        private const val STATE_CURRENT_PAGE = "orbit_state_current_page"
        private const val STATE_SEARCH_QUERY = "orbit_state_search_query"
        private const val STATE_EXPANDED_GROUPS = "orbit_state_expanded_groups"
    }
}
