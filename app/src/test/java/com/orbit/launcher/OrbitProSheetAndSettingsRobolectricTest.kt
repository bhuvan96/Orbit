package com.orbit.launcher

import android.content.Intent
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.materialswitch.MaterialSwitch
import com.orbit.launcher.billing.DebugEntitlementOverride
import com.orbit.launcher.billing.OrbitProFeature
import com.orbit.launcher.billing.OrbitProSheet
import com.orbit.launcher.core.AccentPaletteMode
import com.orbit.launcher.core.OrbitCapabilities
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.WallpaperLabelContrast
import com.orbit.launcher.settings.SettingsCategory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import kotlin.math.roundToInt

/**
 * Multi-device Robolectric UI tests for [OrbitProSheet] and Play-edition Free vs Pro
 * [SettingsActivity] row behavior across Compact (320dp), 1.5× font scale, RTL Arabic,
 * and Light/Dark palettes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OrbitProSheetAndSettingsRobolectricTest {

    @Before
    fun setUp() {
        OrbitCapabilities.resetForTests()
        OrbitTheme.configure(AccentPaletteMode.SYSTEM_DYNAMIC, WallpaperLabelContrast.AUTO)
        val app = RuntimeEnvironment.getApplication() as OrbitApp
        app.graph.proEntitlement.setDebugOverride(DebugEntitlementOverride.PLAY_LIVE)
    }

    @After
    fun tearDown() {
        val app = RuntimeEnvironment.getApplication() as OrbitApp
        app.graph.proEntitlement.setDebugOverride(DebugEntitlementOverride.PLAY_LIVE)
        OrbitCapabilities.resetForTests()
        OrbitTheme.configure(AccentPaletteMode.SYSTEM_DYNAMIC, WallpaperLabelContrast.AUTO)
    }

    @Test
    fun orbitProSheet_rendersAcrossCompactHighFontRtlLightDarkWithTouchTargetsAndPlanSwitching() {
        val configs = listOf(
            Triple("Compact Light 320dp", "w320dp-h640dp-notnight-xhdpi", 1.0f),
            Triple("Standard Dark 412dp", "w412dp-h915dp-night-xxhdpi", 1.0f),
            Triple("High Font Scale 1.5x", "w412dp-h915dp-notnight-xxhdpi", 1.5f),
            Triple("RTL Arabic Dark", "ar-rSA-ldrtl-w412dp-h915dp-night-xxhdpi", 1.0f)
        )

        OrbitCapabilities.overrideForTests(sideloadEnabled = false)

        for ((label, qualifiers, fontScale) in configs) {
            RuntimeEnvironment.setQualifiers(qualifiers)
            val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
            val activity = controller.get()
            @Suppress("DEPRECATION")
            val scaledConfig = Configuration(activity.resources.configuration).apply {
                this.fontScale = fontScale
            }
            @Suppress("DEPRECATION")
            activity.resources.updateConfiguration(scaledConfig, activity.resources.displayMetrics)

            val graph = (activity.application as OrbitApp).graph
            graph.proEntitlement.setDebugOverride(DebugEntitlementOverride.FORCE_FREE)
            val palette = OrbitTheme.resolve(activity)

            val dialog = OrbitProSheet.show(
                activity = activity,
                palette = palette,
                entitlementManager = graph.proEntitlement,
                billingManager = graph.billingManager,
                highlightFeature = OrbitProFeature.SMART_CHECK_IN
            )
            ShadowLooper.idleMainLooper()

            assertTrue("$label: OrbitProSheet must be showing", dialog.isShowing)
            val decor = dialog.window!!.decorView
            val highlightCard = decor.findViewWithTag<View>(OrbitProSheet.TAG_HIGHLIGHT_CARD)
            val plansContainer = decor.findViewWithTag<LinearLayout>(OrbitProSheet.TAG_PLANS_CONTAINER)
            val annualCard = decor.findViewWithTag<View>(OrbitProSheet.TAG_PLAN_ANNUAL)
            val lifetimeCard = decor.findViewWithTag<View>(OrbitProSheet.TAG_PLAN_LIFETIME)
            val primaryCta = decor.findViewWithTag<TextView>(OrbitProSheet.TAG_PRIMARY_CTA)
            val restoreBtn = decor.findViewWithTag<View>(OrbitProSheet.TAG_RESTORE_BTN)
            val manageBtn = decor.findViewWithTag<View>(OrbitProSheet.TAG_MANAGE_BTN)

            assertNotNull("$label: Highlight card missing", highlightCard)
            assertNotNull("$label: Plans container missing", plansContainer)
            assertNotNull("$label: Annual card missing", annualCard)
            assertNotNull("$label: Lifetime card missing", lifetimeCard)
            assertNotNull("$label: Primary CTA missing", primaryCta)
            assertNotNull("$label: Restore button missing", restoreBtn)
            assertNotNull("$label: Manage button missing", manageBtn)

            // Responsive stacking check: compact (<360dp) or high fontScale (>=1.3f) stacks vertically
            val expectVertical = activity.resources.configuration.screenWidthDp < 360 || fontScale >= 1.3f
            assertEquals(
                "$label: Plans orientation mismatch (expectVertical=$expectVertical)",
                if (expectVertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL,
                plansContainer!!.orientation
            )

            // >= 48dp minimum touch targets on all interactive controls
            val minTouchPx = (48f * activity.resources.displayMetrics.density).roundToInt()
            for ((name, view) in listOf(
                "Annual card" to annualCard!!,
                "Lifetime card" to lifetimeCard!!,
                "Primary CTA" to primaryCta!!,
                "Restore" to restoreBtn!!,
                "Manage" to manageBtn!!
            )) {
                assertTrue(
                    "$label: $name minHeight=${view.minimumHeight}px must be >= ${minTouchPx}px",
                    view.minimumHeight >= minTouchPx
                )
            }

            // Switching plan cards updates Primary CTA dynamically
            assertTrue(
                "$label: Default Annual CTA should mention Annual",
                primaryCta.text.toString().contains("Annual", ignoreCase = true)
            )
            lifetimeCard.performClick()
            ShadowLooper.idleMainLooper()
            assertTrue(
                "$label: Lifetime CTA should mention Lifetime",
                primaryCta.text.toString().contains("Lifetime", ignoreCase = true)
            )

            // Restore button is clickable without crashing
            restoreBtn.performClick()
            ShadowLooper.idleMainLooper()

            dialog.dismiss()
            if (fontScale != 1.0f) {
                @Suppress("DEPRECATION")
                val resetConfig = Configuration(activity.resources.configuration).apply {
                    this.fontScale = 1.0f
                }
                @Suppress("DEPRECATION")
                activity.resources.updateConfiguration(resetConfig, activity.resources.displayMetrics)
            }
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun settingsActivity_playModeFreeVsPro_badgesAndDefaultTrueSwitchGating() {
        RuntimeEnvironment.setQualifiers("w412dp-h915dp-night-xxhdpi")
        OrbitCapabilities.overrideForTests(sideloadEnabled = false)

        val app = RuntimeEnvironment.getApplication() as OrbitApp
        // Simulate Free user in Play mode
        app.graph.proEntitlement.setDebugOverride(DebugEntitlementOverride.FORCE_FREE)

        val intent = Intent(app, SettingsActivity::class.java).apply {
            putExtra(SettingsActivity.EXTRA_INITIAL_PAGE, SettingsCategory.SMARTSPACE.routeKey)
        }
        val controller = Robolectric.buildActivity(SettingsActivity::class.java, intent).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()

        val root = activity.findViewById<ViewGroup>(android.R.id.content)

        // Default-true Pro switches MUST render unchecked when Free, with a PRO badge visible
        val checkInSwitch = root.findViewWithTag<MaterialSwitch>("switch_smartspace_smart_check_in")
        val checkInBadge = root.findViewWithTag<View>("pro_badge_smartspace_smart_check_in")
        assertNotNull("Smart Check-In switch missing", checkInSwitch)
        assertNotNull("Smart Check-In PRO badge must be visible when Free", checkInBadge)
        assertFalse(
            "Default-true Smart Check-In switch must render UNCHECKED when Free",
            checkInSwitch!!.isChecked
        )

        // Tapping a gated Pro switch while Free must NOT leave it checked and must open OrbitProSheet
        checkInSwitch.performClick()
        ShadowLooper.idleMainLooper()
        assertFalse(
            "Gated Pro switch must bounce back to unchecked when tapped while Free",
            checkInSwitch.isChecked
        )
        val paywallDialog = ShadowDialog.getLatestDialog()
        assertNotNull("Tapping gated Pro switch must open OrbitProSheet", paywallDialog)
        assertTrue("OrbitProSheet must be showing", paywallDialog.isShowing)
        assertNotNull(
            "OrbitProSheet should highlight the tapped Pro feature",
            paywallDialog.window?.decorView?.findViewWithTag<View>(OrbitProSheet.TAG_HIGHLIGHT_CARD)
        )
        paywallDialog.dismiss()

        // Unlock Pro -> PRO badges vanish and default-true switch reflects actual pref (true)
        app.graph.proEntitlement.setDebugOverride(DebugEntitlementOverride.FORCE_LIFETIME)
        ShadowLooper.idleMainLooper()

        val unlockedSwitch = root.findViewWithTag<MaterialSwitch>("switch_smartspace_smart_check_in")
        val unlockedBadge = root.findViewWithTag<View>("pro_badge_smartspace_smart_check_in")
        assertNotNull("Smart Check-In switch missing after unlock", unlockedSwitch)
        assertNull("PRO badge must disappear once Orbit Pro is active", unlockedBadge)
        assertTrue(
            "Default-true Smart Check-In switch must render CHECKED once Pro is active",
            unlockedSwitch!!.isChecked
        )

        controller.pause().stop().destroy()
    }
}
