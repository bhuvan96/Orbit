package com.orbit.launcher

import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.SmartspacePosition
import com.orbit.launcher.settings.SettingsPresetsEngine
import com.orbit.launcher.settings.SettingsRegistry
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
    fun legacyBackupWithRemovedEntitlementFieldDecodesSafely() {
        val legacyJson = """
            {
              "version": 1,
              "exportedAtMs": 1760000000000,
              "orbit_pro_entitlement_v1": { "tier": "PRO_LIFETIME" },
              "prefs": { "gridColumns": 4, "gridRows": 4 },
              "layout": { "dock": [], "homeItems": [] },
              "notes": []
            }
        """.trimIndent()
        val decoded = OrbitBackupManager.decodeBackup(legacyJson)
        assertNotNull("Legacy unknown fields should decode safely without crashing", decoded)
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

        val valuesDir = listOf(
            java.io.File("src/main/res/values"),
            java.io.File("app/src/main/res/values")
        ).firstOrNull { it.isDirectory }
        assertNotNull("Expected res/values directory to exist", valuesDir)
        val stringFiles = valuesDir!!.listFiles { f -> f.name.startsWith("strings") && f.name.endsWith(".xml") }
            .orEmpty()
        assertTrue("Expected at least one strings*.xml file", stringFiles.isNotEmpty())
        for (stringsXml in stringFiles) {
            assertFalse(
                "Found Pixel-exclusive user copy in ${stringsXml.name}",
                pixelWord.containsMatchIn(stringsXml.readText())
            )
        }
    }

    @Test
    fun manifestsNeverDeclareBatteryExemptionOrBackgroundLocationOrBilling() {
        val mainManifest = listOf(
            java.io.File("src/main/AndroidManifest.xml"),
            java.io.File("app/src/main/AndroidManifest.xml")
        ).firstOrNull { it.exists() }
        assertNotNull("Expected main AndroidManifest.xml to exist", mainManifest)
        val content = mainManifest!!.readText()
        assertFalse(
            "Main manifest must NEVER declare REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
            content.contains("REQUEST_IGNORE_BATTERY_OPTIMIZATIONS")
        )
        assertFalse(
            "Main manifest must NEVER declare ACCESS_BACKGROUND_LOCATION",
            content.contains("ACCESS_BACKGROUND_LOCATION")
        )
        assertFalse(
            "Main manifest must NEVER declare com.android.vending.BILLING",
            content.contains("com.android.vending.BILLING")
        )
    }
}
