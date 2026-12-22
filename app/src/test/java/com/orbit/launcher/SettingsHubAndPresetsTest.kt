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
        assertTrue(SettingsSearchEngine.search("accent").any { it.id == "appearance_accent_palette" })
        assertTrue(SettingsSearchEngine.search("contrast").any { it.id == "appearance_label_contrast" })
        assertTrue(SettingsSearchEngine.search("duckduckgo").any { it.id == "layout_dock_search_provider" })
        assertTrue(SettingsSearchEngine.search("samsung").any { it.id == "perm_device_health" })
        assertTrue(SettingsSearchEngine.search("weather app").any { it.id == "smartspace_weather_app" })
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

        val cleanOrbit = SettingsPresetsEngine.apply(StarterPresetId.CLEAN_ORBIT, base)
        assertEquals(4, cleanOrbit.gridColumns)
        assertEquals(4, cleanOrbit.gridRows)
        assertFalse(cleanOrbit.themedIcons)
        assertFalse(cleanOrbit.autoMonochrome)
        assertTrue(cleanOrbit.showHomeLabels)
        assertTrue(cleanOrbit.blurEnabled)
        assertEquals(SmartspacePosition.TOP, cleanOrbit.smartspacePosition)
        assertEquals(base.hiddenApps, cleanOrbit.hiddenApps)
        assertEquals(base.mindfulPackages, cleanOrbit.mindfulPackages)
        assertEquals(base.appAliases, cleanOrbit.appAliases)
        assertEquals(base.digestOnlyPackages, cleanOrbit.digestOnlyPackages)
        assertTrue(SettingsPresetsEngine.describeChanges(StarterPresetId.CLEAN_ORBIT, cleanOrbit).isEmpty())

        val compactOneHand = SettingsPresetsEngine.apply(StarterPresetId.COMPACT_ONE_HAND, cleanOrbit)
        assertEquals(4, compactOneHand.gridColumns)
        assertEquals(5, compactOneHand.gridRows)
        assertEquals(SmartspacePosition.BOTTOM, compactOneHand.smartspacePosition)
        assertEquals(base.hiddenApps, compactOneHand.hiddenApps)
        assertTrue(SettingsPresetsEngine.describeChanges(StarterPresetId.COMPACT_ONE_HAND, cleanOrbit).isNotEmpty())
        assertTrue(SettingsPresetsEngine.describeChanges(StarterPresetId.COMPACT_ONE_HAND, compactOneHand).isEmpty())

        val focusCalm = SettingsPresetsEngine.apply(StarterPresetId.FOCUS_CALM, cleanOrbit)
        assertTrue(focusCalm.themedIcons)
        assertTrue(focusCalm.autoMonochrome)
        assertFalse(focusCalm.showHomeLabels)
        assertTrue(focusCalm.contextWindDownEnabled)
        assertEquals(FocusMode.WORK, focusCalm.focusMode)
        assertTrue(SettingsPresetsEngine.describeChanges(StarterPresetId.FOCUS_CALM, cleanOrbit).isNotEmpty())

        val powerCockpit = SettingsPresetsEngine.apply(StarterPresetId.POWER_COCKPIT, cleanOrbit)
        assertEquals(5, powerCockpit.gridColumns)
        assertEquals(5, powerCockpit.gridRows)
        assertTrue(powerCockpit.edgeFlickEnabled)
        assertTrue(powerCockpit.instantPlaceCardsEnabled)
        assertTrue(powerCockpit.departureCardEnabled)
        assertEquals(base.hiddenApps, powerCockpit.hiddenApps)

        val gatedPowerCockpit = SettingsPresetsEngine.apply(
            presetId = StarterPresetId.POWER_COCKPIT,
            current = cleanOrbit.copy(edgeFlickEnabled = false, instantPlaceCardsEnabled = false),
            hasOverlayPermission = false,
            hasLocationPermission = false
        )
        assertFalse(gatedPowerCockpit.edgeFlickEnabled)
        assertFalse(gatedPowerCockpit.instantPlaceCardsEnabled)
        assertTrue(gatedPowerCockpit.departureCardEnabled)
    }
}
