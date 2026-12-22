package com.orbit.launcher

import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.HomeGestureAction
import com.orbit.launcher.core.HomeGestureResolver
import com.orbit.launcher.core.HomeGestureSlot
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitCapabilities
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.SmartspacePosition
import com.orbit.launcher.search.SlashCommandRegistry
import com.orbit.launcher.settings.SettingCapability
import com.orbit.launcher.settings.SettingsCategory
import com.orbit.launcher.settings.SettingsPresetsEngine
import com.orbit.launcher.settings.SettingsRegistry
import com.orbit.launcher.settings.SettingsSearchEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchitectureGuardrailTest {

    @Test
    fun settingsRegistryAndPresetsContainZeroChronologicalJargon() {
        val jargon = Regex("(?i)\\b(wave|phase)\\s*[0-9]+\\b")
        for (item in SettingsRegistry.allItems) {
            val fields = listOf(item.title, item.subtitle, item.category.title) + item.keywords
            for (field in fields) {
                assertFalse(
                    "Found chronological label in setting ${item.id}: $field",
                    jargon.containsMatchIn(field)
                )
            }
        }
        for (preset in SettingsPresetsEngine.allPresets()) {
            for (field in listOf(preset.title, preset.tagline, preset.subtitle)) {
                assertFalse(
                    "Found chronological label in preset ${preset.id}: $field",
                    jargon.containsMatchIn(field)
                )
            }
        }
    }

    @Test
    fun playEditionFiltersPowerToolsOutOfSettingsSearchAndVisibleItems() {
        try {
            OrbitCapabilities.overrideForTests(sideloadEnabled = false)

            val visible = SettingsSearchEngine.visibleItems()
            assertTrue("Expected visible Play settings", visible.isNotEmpty())
            assertTrue(
                "Play mode must never expose non-NONE capabilities",
                visible.all { it.capability == SettingCapability.NONE }
            )
            assertTrue(
                "Play mode must never expose Power Tools category",
                visible.none { it.category == SettingsCategory.POWER_TOOLS }
            )

            val queries = listOf("accessibility", "screenshot", "keep active", "split", "edge", "place", "grid")
            for (q in queries) {
                val results = SettingsSearchEngine.search(q, maxResults = 50)
                assertTrue(
                    "Play search for '$q' must exclude sideload-only items",
                    results.all {
                        it.capability == SettingCapability.NONE &&
                            it.category != SettingsCategory.POWER_TOOLS
                    }
                )
            }
        } finally {
            OrbitCapabilities.resetForTests()
        }
    }

    @Test
    fun privateNoteCharacterCeilingMatchesBackupLimit() {
        assertEquals(4_000, OrbitStore.MAX_NOTE_TEXT_CHARS)
    }

    @Test
    fun legacyMinimalBackupDecodesAndCurrentPrefsRoundTrip() {
        val minimalJson = """
            {
              "version": 1,
              "exportedAtMs": 1730000000000,
              "prefs": {
                "gridColumns": 4,
                "gridRows": 4
              },
              "layout": {
                "dock": [],
                "homeItems": []
              },
              "notes": []
            }
        """.trimIndent()

        val decodedMinimal = OrbitBackupManager.decodeBackup(minimalJson)
        assertNotNull("Minimal legacy .orbit.json backup must decode cleanly", decodedMinimal)
        assertEquals(4, decodedMinimal!!.prefs.gridColumns)
        assertEquals(4, decodedMinimal.prefs.gridRows)

        val customized = OrbitPrefs(
            gridColumns = 5,
            gridRows = 5,
            focusMode = FocusMode.WORK,
            smartspacePosition = SmartspacePosition.TOP,
            edgeFlickEnabled = true,
            instantPlaceCardsEnabled = true,
            clipboardIntentChipEnabled = true
        )
        val encoded = OrbitBackupManager.encodeBackup(
            prefs = customized,
            layout = OrbitLayout(),
            notes = emptyList(),
            nowMs = 1760000000000L
        )
        val restored = OrbitBackupManager.decodeBackup(encoded)
        assertNotNull(restored)
        assertEquals(5, restored!!.prefs.gridColumns)
        assertEquals(FocusMode.WORK, restored.prefs.focusMode)
        assertEquals(SmartspacePosition.TOP, restored.prefs.smartspacePosition)
        assertTrue(restored.prefs.edgeFlickEnabled)
        assertTrue(restored.prefs.instantPlaceCardsEnabled)
        assertTrue(restored.prefs.clipboardIntentChipEnabled)
    }

    @Test
    fun playEditionExcludesAccessibilitySlashCommandsAndAccessibilityDefaultGestures() {
        val accessibilitySlashIds = setOf(
            SlashCommandRegistry.CMD_LOCK,
            SlashCommandRegistry.CMD_EXPAND_SHADE,
            SlashCommandRegistry.CMD_QUICK_SETTINGS,
            SlashCommandRegistry.CMD_RECENTS,
            SlashCommandRegistry.CMD_SCREENSHOT
        )
        try {
            OrbitCapabilities.overrideForTests(sideloadEnabled = false)

            val featured = SlashCommandRegistry.match("/", pageCount = 2, limit = 20)
            assertTrue(
                "Play Edition featured slash commands must exclude Accessibility actions",
                featured.none { it.commandId in accessibilitySlashIds }
            )
            for (query in listOf("/lock", "/qs", "/recents", "/screenshot", "/shade")) {
                val results = SlashCommandRegistry.match(query, pageCount = 2, limit = 20)
                assertTrue(
                    "Play Edition query '$query' must not return Accessibility actions",
                    results.none { it.commandId in accessibilitySlashIds }
                )
            }

            val defaultPrefs = OrbitPrefs()
            val resetPrefs = HomeGestureResolver.resetToDefaults(defaultPrefs)
            for (slot in HomeGestureSlot.values()) {
                assertFalse(
                    "Play defaultAction($slot) must not use Accessibility",
                    HomeGestureResolver.defaultAction(slot) in HomeGestureResolver.accessibilityActions
                )
                assertFalse(
                    "Play resolve(OrbitPrefs(), $slot) must not use Accessibility",
                    HomeGestureResolver.resolve(defaultPrefs, slot) in HomeGestureResolver.accessibilityActions
                )
                assertFalse(
                    "Play resolve(resetToDefaults, $slot) must not use Accessibility",
                    HomeGestureResolver.resolve(resetPrefs, slot) in HomeGestureResolver.accessibilityActions
                )
            }
        } finally {
            OrbitCapabilities.resetForTests()
        }
    }

    @Test
    fun universalBrandingGuardrail_zeroPixelCopyInSettingsAndStrings() {
        val pixelWord = Regex("(?i)\\bpixel\\b")
        for (item in SettingsRegistry.allItems) {
            for (field in listOf(item.title, item.subtitle)) {
                assertFalse(
                    "Found Pixel-exclusive user copy in setting ${item.id}: $field",
                    pixelWord.containsMatchIn(field)
                )
            }
        }
        for (preset in SettingsPresetsEngine.allPresets()) {
            for (field in listOf(preset.title, preset.tagline, preset.subtitle)) {
                assertFalse(
                    "Found Pixel-exclusive user copy in preset ${preset.id}: $field",
                    pixelWord.containsMatchIn(field)
                )
            }
        }

        val stringsXml = listOf(
            java.io.File("src/main/res/values/strings.xml"),
            java.io.File("app/src/main/res/values/strings.xml")
        ).firstOrNull { it.exists() }
        assertNotNull("Expected strings.xml to exist for guardrail verification", stringsXml)
        val stringsContent = stringsXml!!.readText()
        assertFalse(
            "Found Pixel-exclusive user copy in strings.xml",
            pixelWord.containsMatchIn(stringsContent)
        )
    }

    @Test
    fun manifestsNeverDeclareRequestIgnoreBatteryOptimizations() {
        val mainManifest = listOf(
            java.io.File("src/main/AndroidManifest.xml"),
            java.io.File("app/src/main/AndroidManifest.xml")
        ).firstOrNull { it.exists() }
        assertNotNull("Expected main AndroidManifest.xml to exist", mainManifest)
        assertFalse(
            "Main manifest must NEVER declare REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
            mainManifest!!.readText().contains("REQUEST_IGNORE_BATTERY_OPTIMIZATIONS")
        )
    }
}
