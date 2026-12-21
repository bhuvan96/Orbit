package com.orbit.launcher

import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.OrbitCapabilities
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.SmartspacePosition
import com.orbit.launcher.settings.SettingCapability
import com.orbit.launcher.settings.SettingsCategory
import com.orbit.launcher.settings.SettingsPresetsEngine
import com.orbit.launcher.settings.SettingsRegistry
import com.orbit.launcher.settings.SettingsSearchEngine
import com.orbit.launcher.settings.StarterPresetId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsHubAndPresetsTest {

    @After
    fun tearDown() {
        OrbitCapabilities.resetForTests()
    }

    @Test
    fun registry_hasUniqueIdsAndNonEmptyKeywords() {
        val items = SettingsRegistry.allItems
        val ids = items.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(items.all { it.keywords.isNotEmpty() && it.title.isNotBlank() && it.subtitle.isNotBlank() })
    }

    @Test
    fun searchEngine_matchesSynonymsAndRespectsEditionCapabilities() {
        OrbitCapabilities.overrideForTests(sideloadEnabled = false)

        assertTrue(SettingsSearchEngine.search("blur").any { it.id == "appearance_blur" })
        assertTrue(SettingsSearchEngine.search("otp").any { it.id == "smartspace_notifications" })
        assertTrue(SettingsSearchEngine.search("car").any { it.id == "smartspace_parked_car" })
        assertTrue(SettingsSearchEngine.search("grid").any { it.id == "layout_grid_size" })
        assertTrue(SettingsSearchEngine.search("costco").any { it.id == "smartspace_place_cards" })
        assertTrue(SettingsSearchEngine.search("backup").any { it.id == "backup_export" })
        assertTrue(SettingsSearchEngine.search("edge").any { it.id == "gestures_edge_flick_toggle" })

        val visiblePlay = SettingsSearchEngine.visibleItems()
        assertFalse(visiblePlay.any { it.category == SettingsCategory.POWER_TOOLS })
        assertFalse(visiblePlay.any { it.capability != SettingCapability.NONE })
        assertFalse(SettingsSearchEngine.search("keep active").any { it.category == SettingsCategory.POWER_TOOLS })
        assertFalse(SettingsSearchEngine.search("accessibility").any { it.category == SettingsCategory.POWER_TOOLS })
        assertFalse(SettingsSearchEngine.search("split screen").any { it.category == SettingsCategory.POWER_TOOLS })

        OrbitCapabilities.overrideForTests(sideloadEnabled = true)
        assertTrue(SettingsSearchEngine.search("keep active").any { it.id == "power_keep_active_launch" })
        assertTrue(SettingsSearchEngine.search("screenshot").any { it.id == "power_screenshot_actions" })
        assertTrue(SettingsSearchEngine.search("accessibility").any { it.id == "power_accessibility_perm" })
        assertTrue(SettingsSearchEngine.search("split").any { it.id == "power_split_nudge" })
    }

    @Test
    fun presetsEngine_transformsPrefsWhilePreservingUserCollections() {
        val base = OrbitPrefs(
            gridColumns = 5,
            gridRows = 5,
            themedIcons = true,
            autoMonochrome = true,
            showHomeLabels = false,
            blurEnabled = false,
            smartspacePosition = SmartspacePosition.BOTTOM,
            focusMode = FocusMode.WORK,
            hiddenApps = setOf("com.secret.app"),
            mindfulPackages = setOf("com.social.app"),
            appAliases = mapOf("com.bank.app" to "cash"),
            digestOnlyPackages = setOf("com.promo.app")
        )

        val cleanPixel = SettingsPresetsEngine.apply(StarterPresetId.CLEAN_PIXEL, base)
        assertEquals(4, cleanPixel.gridColumns)
        assertEquals(4, cleanPixel.gridRows)
        assertFalse(cleanPixel.themedIcons)
        assertFalse(cleanPixel.autoMonochrome)
        assertTrue(cleanPixel.showHomeLabels)
        assertTrue(cleanPixel.blurEnabled)
        assertEquals(SmartspacePosition.TOP, cleanPixel.smartspacePosition)
        assertEquals(base.hiddenApps, cleanPixel.hiddenApps)
        assertEquals(base.mindfulPackages, cleanPixel.mindfulPackages)
        assertEquals(base.appAliases, cleanPixel.appAliases)
        assertEquals(base.digestOnlyPackages, cleanPixel.digestOnlyPackages)
        assertTrue(SettingsPresetsEngine.describeChanges(StarterPresetId.CLEAN_PIXEL, cleanPixel).isEmpty())

        val focusCalm = SettingsPresetsEngine.apply(StarterPresetId.FOCUS_CALM, cleanPixel)
        assertTrue(focusCalm.themedIcons)
        assertTrue(focusCalm.autoMonochrome)
        assertFalse(focusCalm.showHomeLabels)
        assertTrue(focusCalm.contextWindDownEnabled)
        assertEquals(FocusMode.WORK, focusCalm.focusMode)
        assertTrue(SettingsPresetsEngine.describeChanges(StarterPresetId.FOCUS_CALM, cleanPixel).isNotEmpty())

        val powerCockpit = SettingsPresetsEngine.apply(StarterPresetId.POWER_COCKPIT, cleanPixel)
        assertEquals(5, powerCockpit.gridColumns)
        assertEquals(5, powerCockpit.gridRows)
        assertTrue(powerCockpit.edgeFlickEnabled)
        assertTrue(powerCockpit.instantPlaceCardsEnabled)
        assertTrue(powerCockpit.departureCardEnabled)
        assertEquals(base.hiddenApps, powerCockpit.hiddenApps)

        val gatedPowerCockpit = SettingsPresetsEngine.apply(
            presetId = StarterPresetId.POWER_COCKPIT,
            current = cleanPixel.copy(edgeFlickEnabled = false, instantPlaceCardsEnabled = false),
            hasOverlayPermission = false,
            hasLocationPermission = false
        )
        assertFalse(gatedPowerCockpit.edgeFlickEnabled)
        assertFalse(gatedPowerCockpit.instantPlaceCardsEnabled)
        assertTrue(gatedPowerCockpit.departureCardEnabled)
    }
}
