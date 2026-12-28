package com.orbit.launcher.onboarding

import android.Manifest
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.orbit.launcher.AppGraph
import com.orbit.launcher.LauncherActivity
import com.orbit.launcher.OrbitApp
import com.orbit.launcher.R
import com.orbit.launcher.SettingsSystemHelper
import com.orbit.launcher.core.DockSearchAction
import com.orbit.launcher.core.DockSearchProvider
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.settings.BackupRestoreCoordinator
import com.orbit.launcher.settings.SettingsPresetsEngine
import com.orbit.launcher.settings.StarterPresetId
import com.orbit.launcher.ui.OrbitRadii
import com.orbit.launcher.ui.OrbitSpacing
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp
import com.orbit.launcher.widgets.PendingWidgetRestoreFlow
import com.orbit.launcher.widgets.WidgetBackupRestorer

/**
 * Upgrade-safe 3-step first-run onboarding wizard (Starter Preset / Backup Import ->
 * Search & Assistant -> Default Home, Widget Restore & Optional Permissions).
 * Preserves progress across Default Home transitions and configuration changes.
 */
class OnboardingActivity : AppCompatActivity() {

    private lateinit var graph: AppGraph
    private lateinit var palette: OrbitPalette
    private lateinit var rootContainer: LinearLayout
    private lateinit var stepIndicator: TextView
    private lateinit var contentContainer: LinearLayout
    private lateinit var backBtn: TextView
    private lateinit var nextBtn: TextView
    private lateinit var pendingWidgetRestoreFlow: PendingWidgetRestoreFlow

    private var stepIndex: Int = 0
    private var selectedPreset: StarterPresetId = StarterPresetId.CLEAN_ORBIT
    private var selectedProvider: DockSearchProvider = DockSearchProvider.ORBIT_PALETTE
    private var selectedAction: DockSearchAction = DockSearchAction.LENS
    private var useRestoredBackup: Boolean = false
    private var restoredBackupSummary: String? = null
    private var launchedFromSettings: Boolean = false

    private val roleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (SettingsSystemHelper.isDefaultHome(this) || result.resultCode == RESULT_OK) {
            OnboardingSessionState.narrowDefaultHomeReturnWindow()
            maybeAutoSweepWidgetsOnDefaultHome()
        } else {
            OnboardingSessionState.clearAwaitingDefaultHomeReturn()
        }
        renderStep()
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        graph.smartspace.refreshPermissions()
        val hasLocation = SettingsSystemHelper.hasPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ||
            SettingsSystemHelper.hasPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        val currentPrefs = graph.store.prefs.value
        if (hasLocation && currentPrefs.onlineFeaturesEnabled && currentPrefs.onlineWeatherEnabled) {
            if (currentPrefs.manualWeatherLat == null && !currentPrefs.passiveLocationEnabled) {
                graph.store.updatePrefs { it.copy(passiveLocationEnabled = true) }
            }
            graph.onlineFeaturesEngine.clearWeatherFailureBackoff()
            graph.onlineFeaturesEngine.requestWeatherRefreshAsync(graph.processScope, force = true)
        }
        renderStep()
    }

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        BackupRestoreCoordinator.importFromUri(
            activity = this,
            scope = lifecycleScope,
            graph = graph,
            palette = palette,
            uri = uri,
            captureSafetySnapshot = false,
            preserveOnboardingInProgress = true
        ) { outcome ->
            useRestoredBackup = true
            restoredBackupSummary = outcome.summaryText
            selectedProvider = outcome.prefs.dockSearchProvider
            selectedAction = outcome.prefs.dockSearchAction
            stepIndex = TOTAL_STEPS - 1
            syncSessionState()
            Toast.makeText(
                this,
                "${getString(R.string.backup_restored_toast)} • ${outcome.summaryText}",
                Toast.LENGTH_LONG
            ).show()
            renderStep()
        }
    }

    private val widgetBindLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        pendingWidgetRestoreFlow.onBindResult(result.resultCode)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PendingWidgetRestoreFlow.REQUEST_CONFIGURE_PENDING_WIDGET) {
            pendingWidgetRestoreFlow.onConfigureResult(resultCode)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        graph = (application as OrbitApp).graph
        palette = OrbitTheme.resolve(this)
        pendingWidgetRestoreFlow = PendingWidgetRestoreFlow(
            activity = this,
            graph = graph,
            launchBindIntent = { bindIntent -> widgetBindLauncher.launch(bindIntent) },
            onRestored = { total, report ->
                updateRestoredWidgetSummary(total, report)
                renderStep()
            },
            onCanceledOrEmpty = { renderStep() }
        )

        restoreWizardState(savedInstanceState, intent)

        rootContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.surface)
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(10))
        }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(this).apply {
            text = getString(R.string.onboarding_title)
            textSize = 18f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        stepIndicator = TextView(this).apply {
            textSize = 12.5f
            setTextColor(palette.primary)
        }
        titleCol.addView(stepIndicator)
        headerRow.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(TextView(this).apply {
            text = getString(R.string.onboarding_skip)
            textSize = 14f
            gravity = Gravity.CENTER
            minHeight = dp(OrbitSpacing.MIN_TOUCH_DP)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurfaceVariant)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.TAP)
                skipOnboarding()
            }
        })
        rootContainer.addView(headerRow)

        contentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(20))
        }
        val scroll = ScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(
                contentContainer,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        rootContainer.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(16))
        }
        backBtn = TextView(this).apply {
            text = getString(R.string.onboarding_back)
            textSize = 14.5f
            gravity = Gravity.CENTER
            minHeight = dp(OrbitSpacing.MIN_TOUCH_DP)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
            background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(OrbitRadii.PILL).toFloat(), palette)
            setPadding(dp(20), dp(12), dp(20), dp(12))
            setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.TAP)
                if (stepIndex > 0) {
                    stepIndex--
                    syncSessionState()
                    renderStep()
                }
            }
        }
        nextBtn = TextView(this).apply {
            textSize = 14.5f
            gravity = Gravity.CENTER
            minHeight = dp(OrbitSpacing.MIN_TOUCH_DP)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onPrimaryContainer)
            background = OrbitUi.rippleCard(palette.primaryContainer, dp(OrbitRadii.PILL).toFloat(), palette)
            setPadding(dp(20), dp(12), dp(20), dp(12))
            setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.CONFIRM)
                if (stepIndex < TOTAL_STEPS - 1) {
                    stepIndex++
                    syncSessionState()
                    renderStep()
                } else {
                    finishOnboarding()
                }
            }
        }
        footer.addView(backBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(10)
        })
        footer.addView(nextBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f))
        rootContainer.addView(footer)

        setContentView(rootContainer)
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (stepIndex > 0) {
                    stepIndex--
                    syncSessionState()
                    renderStep()
                } else {
                    OnboardingSessionState.reset()
                    finish()
                }
            }
        })

        renderStep()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_FRESH_START, false)) {
            val currentPrefs = graph.store.prefs.value
            val fromSettings = intent.getBooleanExtra(EXTRA_FROM_SETTINGS, false)
            OnboardingSessionState.beginFresh(
                defaultProvider = currentPrefs.dockSearchProvider,
                defaultAction = currentPrefs.dockSearchAction,
                fromSettings = fromSettings
            )
            copyFromSessionState()
        }
        renderStep()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_STEP_INDEX, stepIndex)
        outState.putString(KEY_SELECTED_PRESET, selectedPreset.name)
        outState.putString(KEY_SELECTED_PROVIDER, selectedProvider.name)
        outState.putString(KEY_SELECTED_ACTION, selectedAction.name)
        outState.putBoolean(KEY_USE_RESTORED_BACKUP, useRestoredBackup)
        outState.putString(KEY_RESTORED_SUMMARY, restoredBackupSummary)
        outState.putBoolean(KEY_LAUNCHED_FROM_SETTINGS, launchedFromSettings)
    }

    override fun onResume() {
        super.onResume()
        if (stepIndex == TOTAL_STEPS - 1) {
            if (SettingsSystemHelper.isDefaultHome(this)) {
                maybeAutoSweepWidgetsOnDefaultHome()
            }
            renderStep()
        }
    }

    override fun onDestroy() {
        if (isFinishing && ::pendingWidgetRestoreFlow.isInitialized) {
            pendingWidgetRestoreFlow.cleanup()
        }
        super.onDestroy()
    }

    internal fun currentStepIndexForTests(): Int = stepIndex

    internal fun currentUseRestoredBackupForTests(): Boolean = useRestoredBackup

    private fun restoreWizardState(savedInstanceState: Bundle?, launchIntent: Intent?) {
        val currentPrefs = graph.store.prefs.value
        val freshStart = launchIntent?.getBooleanExtra(EXTRA_FRESH_START, false) == true
        val fromSettings = launchIntent?.getBooleanExtra(EXTRA_FROM_SETTINGS, false) == true

        when {
            savedInstanceState != null -> {
                stepIndex = savedInstanceState.getInt(KEY_STEP_INDEX, 0).coerceIn(0, TOTAL_STEPS - 1)
                selectedPreset = enumOrDefault(
                    savedInstanceState.getString(KEY_SELECTED_PRESET),
                    StarterPresetId.CLEAN_ORBIT
                )
                selectedProvider = enumOrDefault(
                    savedInstanceState.getString(KEY_SELECTED_PROVIDER),
                    currentPrefs.dockSearchProvider
                )
                selectedAction = enumOrDefault(
                    savedInstanceState.getString(KEY_SELECTED_ACTION),
                    currentPrefs.dockSearchAction
                )
                useRestoredBackup = savedInstanceState.getBoolean(KEY_USE_RESTORED_BACKUP, false)
                restoredBackupSummary = savedInstanceState.getString(KEY_RESTORED_SUMMARY)
                launchedFromSettings = savedInstanceState.getBoolean(KEY_LAUNCHED_FROM_SETTINGS, fromSettings)
                OnboardingSessionState.inProgress = true
                syncSessionState()
            }
            !freshStart && OnboardingSessionState.inProgress -> {
                copyFromSessionState()
            }
            else -> {
                OnboardingSessionState.beginFresh(
                    defaultProvider = currentPrefs.dockSearchProvider,
                    defaultAction = currentPrefs.dockSearchAction,
                    fromSettings = fromSettings
                )
                copyFromSessionState()
            }
        }
    }

    private fun copyFromSessionState() {
        stepIndex = OnboardingSessionState.stepIndex.coerceIn(0, TOTAL_STEPS - 1)
        selectedPreset = OnboardingSessionState.selectedPreset
        selectedProvider = OnboardingSessionState.selectedProvider
        selectedAction = OnboardingSessionState.selectedAction
        useRestoredBackup = OnboardingSessionState.useRestoredBackup
        restoredBackupSummary = OnboardingSessionState.restoredBackupSummary
        launchedFromSettings = OnboardingSessionState.launchedFromSettings
    }

    private fun syncSessionState() {
        OnboardingSessionState.inProgress = true
        OnboardingSessionState.stepIndex = stepIndex
        OnboardingSessionState.selectedPreset = selectedPreset
        OnboardingSessionState.selectedProvider = selectedProvider
        OnboardingSessionState.selectedAction = selectedAction
        OnboardingSessionState.useRestoredBackup = useRestoredBackup
        OnboardingSessionState.restoredBackupSummary = restoredBackupSummary
        OnboardingSessionState.launchedFromSettings = launchedFromSettings
    }

    private fun renderStep() {
        stepIndicator.text = getString(R.string.onboarding_step_format, stepIndex + 1, TOTAL_STEPS)
        backBtn.visibility = if (stepIndex == 0) View.INVISIBLE else View.VISIBLE
        nextBtn.text = getString(
            if (stepIndex == TOTAL_STEPS - 1) R.string.onboarding_finish else R.string.onboarding_next
        )

        contentContainer.removeAllViews()
        val view = when (stepIndex) {
            0 -> OnboardingStepViews.buildPresetStep(
                ctx = this,
                palette = palette,
                selectedPreset = selectedPreset,
                useRestoredBackup = useRestoredBackup,
                restoredBackupSummary = restoredBackupSummary,
                onImportBackup = {
                    importBackupLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
                },
                onSelect = {
                    selectedPreset = it
                    useRestoredBackup = false
                    syncSessionState()
                    renderStep()
                }
            )
            1 -> OnboardingStepViews.buildSearchStep(
                ctx = this,
                palette = palette,
                selectedProvider = selectedProvider,
                selectedAction = selectedAction,
                onSelectProvider = {
                    selectedProvider = it
                    syncSessionState()
                    renderStep()
                },
                onSelectAction = {
                    selectedAction = it
                    syncSessionState()
                    renderStep()
                }
            )
            else -> {
                val pendingSummary = WidgetBackupRestorer.summarizePendingWidgets(
                    context = this,
                    widgetManager = graph.widgetManager,
                    layout = graph.store.layout.value
                )
                val currentPrefs = graph.store.prefs.value
                val showWeatherLocationCard = useRestoredBackup &&
                    currentPrefs.onlineFeaturesEnabled &&
                    currentPrefs.onlineWeatherEnabled &&
                    currentPrefs.passiveLocationEnabled &&
                    currentPrefs.manualWeatherLat == null
                OnboardingStepViews.buildHomeAndPermissionsStep(
                    ctx = this,
                    palette = palette,
                    useRestoredBackup = useRestoredBackup,
                    restoredBackupSummary = restoredBackupSummary,
                    pendingRestorableWidgets = pendingSummary.totalRestorable,
                    missingWidgetAppCount = pendingSummary.missingAppCount,
                    onRestorePendingWidgets = { launchRestorePendingWidgets() },
                    onRequestDefaultHome = {
                        OnboardingSessionState.markAwaitingDefaultHomeReturn()
                        val intent = SettingsSystemHelper.createDefaultHomeRoleIntent(this)
                        if (intent != null) {
                            runCatching { roleLauncher.launch(intent) }.onFailure {
                                OnboardingSessionState.clearAwaitingDefaultHomeReturn()
                                runCatching { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
                            }
                        } else {
                            runCatching { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }.onFailure {
                                OnboardingSessionState.clearAwaitingDefaultHomeReturn()
                            }
                        }
                    },
                    onOpenNotificationAccess = {
                        runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                    },
                    onRequestCalendar = {
                        permissionLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR))
                    },
                    showWeatherLocationCard = showWeatherLocationCard,
                    onRequestLocation = {
                        permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION))
                    }
                )
            }
        }
        contentContainer.addView(view)
    }

    private fun launchRestorePendingWidgets() {
        pendingWidgetRestoreFlow.startRestoreNext()
    }

    private fun maybeAutoSweepWidgetsOnDefaultHome() {
        if (!::pendingWidgetRestoreFlow.isInitialized) return
        val report = pendingWidgetRestoreFlow.attemptSilentSweepOnly() ?: return
        updateRestoredWidgetSummary(report.restoredCount, report)
    }

    private fun updateRestoredWidgetSummary(
        total: Int,
        report: WidgetBackupRestorer.WidgetRestoreReport
    ) {
        val pages = report.layout.effectivePages()
        val appCount = pages.sumOf { it.items.size } + report.layout.dock.size
        restoredBackupSummary = BackupRestoreCoordinator.formatSummary(
            pageCount = pages.size,
            appCount = appCount,
            report = report.copy(restoredCount = total)
        )
        syncSessionState()
        Toast.makeText(
            this,
            "Restored $total ${if (total == 1) "widget" else "widgets"}",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun skipOnboarding() {
        val fromSettings = launchedFromSettings
        OnboardingSessionState.reset()
        graph.store.updatePrefs { it.copy(onboardingCompleted = true) }
        if (!fromSettings) {
            startActivity(
                Intent(this, LauncherActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        }
        finish()
    }

    private fun finishOnboarding() {
        val fromSettings = launchedFromSettings
        val preserveRestored = useRestoredBackup
        val preset = selectedPreset
        val provider = selectedProvider
        val action = selectedAction
        val hasOverlay = Settings.canDrawOverlays(this)
        val hasLocation = SettingsSystemHelper.hasPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ||
            SettingsSystemHelper.hasPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
        OnboardingSessionState.reset()
        graph.store.updatePrefs { current ->
            if (preserveRestored) {
                current.copy(
                    dockSearchProvider = provider,
                    dockSearchAction = action,
                    onboardingCompleted = true
                )
            } else {
                SettingsPresetsEngine.apply(
                    presetId = preset,
                    current = current,
                    hasOverlayPermission = hasOverlay,
                    hasLocationPermission = hasLocation
                ).copy(
                    dockSearchProvider = provider,
                    dockSearchAction = action,
                    onboardingCompleted = true
                )
            }
        }
        graph.edgeFlickController.syncState(previewPulse = false)
        if (!fromSettings) {
            startActivity(
                Intent(this, LauncherActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        }
        finish()
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, fallback: T): T {
        if (raw.isNullOrBlank()) return fallback
        return runCatching { enumValueOf<T>(raw) }.getOrDefault(fallback)
    }

    companion object {
        const val EXTRA_FRESH_START = "extra_fresh_start"
        const val EXTRA_FROM_SETTINGS = "extra_from_settings"
        private const val TOTAL_STEPS = 3
        private const val KEY_STEP_INDEX = "step_index"
        private const val KEY_SELECTED_PRESET = "selected_preset"
        private const val KEY_SELECTED_PROVIDER = "selected_provider"
        private const val KEY_SELECTED_ACTION = "selected_action"
        private const val KEY_USE_RESTORED_BACKUP = "use_restored_backup"
        private const val KEY_RESTORED_SUMMARY = "restored_summary"
        private const val KEY_LAUNCHED_FROM_SETTINGS = "launched_from_settings"
    }
}
