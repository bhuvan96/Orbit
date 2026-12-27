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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.orbit.launcher.AppGraph
import com.orbit.launcher.OrbitApp
import com.orbit.launcher.R
import com.orbit.launcher.SettingsSystemHelper
import com.orbit.launcher.core.DockSearchAction
import com.orbit.launcher.core.DockSearchProvider
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.settings.SettingsPresetsEngine
import com.orbit.launcher.settings.StarterPresetId
import com.orbit.launcher.ui.OrbitRadii
import com.orbit.launcher.ui.OrbitSpacing
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp

/**
 * Upgrade-safe 3-step first-run onboarding wizard (Starter Preset -> Search & Assistant ->
 * Default Home & Optional Permissions). Can also be re-opened anytime from Settings Hub.
 */
class OnboardingActivity : AppCompatActivity() {

    private lateinit var graph: AppGraph
    private lateinit var palette: OrbitPalette
    private lateinit var rootContainer: LinearLayout
    private lateinit var stepIndicator: TextView
    private lateinit var contentContainer: LinearLayout
    private lateinit var backBtn: TextView
    private lateinit var nextBtn: TextView

    private var stepIndex: Int = 0
    private var selectedPreset: StarterPresetId = StarterPresetId.CLEAN_ORBIT
    private var selectedProvider: DockSearchProvider = DockSearchProvider.ORBIT_PALETTE
    private var selectedAction: DockSearchAction = DockSearchAction.LENS

    private val roleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { renderStep() }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        graph.smartspace.refreshPermissions()
        renderStep()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        graph = (application as OrbitApp).graph

        val currentPrefs = graph.store.prefs.value
        selectedProvider = currentPrefs.dockSearchProvider
        selectedAction = currentPrefs.dockSearchAction
        palette = OrbitTheme.resolve(this)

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
        renderStep()
    }

    override fun onResume() {
        super.onResume()
        if (stepIndex == TOTAL_STEPS - 1) renderStep()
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
                onSelect = {
                    selectedPreset = it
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
                    renderStep()
                },
                onSelectAction = {
                    selectedAction = it
                    renderStep()
                }
            )
            else -> OnboardingStepViews.buildHomeAndPermissionsStep(
                ctx = this,
                palette = palette,
                onRequestDefaultHome = {
                    val intent = SettingsSystemHelper.createDefaultHomeRoleIntent(this)
                    if (intent != null) roleLauncher.launch(intent)
                    else runCatching { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
                },
                onOpenNotificationAccess = {
                    runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                },
                onRequestCalendar = {
                    permissionLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR))
                }
            )
        }
        contentContainer.addView(view)
    }

    private fun skipOnboarding() {
        graph.store.updatePrefs { it.copy(onboardingCompleted = true) }
        finish()
    }

    private fun finishOnboarding() {
        val hasOverlay = Settings.canDrawOverlays(this)
        val hasLocation = SettingsSystemHelper.hasPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ||
            SettingsSystemHelper.hasPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
        graph.store.updatePrefs { current ->
            SettingsPresetsEngine.apply(
                presetId = selectedPreset,
                current = current,
                hasOverlayPermission = hasOverlay,
                hasLocationPermission = hasLocation
            ).copy(
                dockSearchProvider = selectedProvider,
                dockSearchAction = selectedAction,
                onboardingCompleted = true
            )
        }
        graph.edgeFlickController.syncState(previewPulse = false)
        finish()
    }

    companion object {
        private const val TOTAL_STEPS = 3
    }
}
