package com.orbit.launcher

import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.PopupWidgetBinding
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.core.WidgetStackConfig
import com.orbit.launcher.search.ShortcutCandidate
import com.orbit.launcher.search.ShortcutCandidateCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditImprovementsTest {

    @Test
    fun collectBoundAppWidgetIds_collectsAllWidgetSourcesAndIgnoresNonPositive() {
        val layout = OrbitLayout(
            pages = listOf(
                HomePage(
                    id = "p0",
                    widgets = listOf(
                        HomeWidgetItem(id = "w1", widgetIds = listOf(10, 11, 0, -2)),
                        HomeWidgetItem(id = "w2", widgetIds = listOf(12))
                    ),
                    widgetStack = WidgetStackConfig(widgetIds = listOf(20, 21))
                )
            ),
            widgetStack = WidgetStackConfig(widgetIds = listOf(30)),
            popupWidgets = mapOf(
                "pkg/act@0" to PopupWidgetBinding(
                    appStorageKey = "pkg/act@0",
                    appWidgetId = 40,
                    providerComponent = "pkg/.Widget"
                ),
                "pkg/bad@0" to PopupWidgetBinding(
                    appStorageKey = "pkg/bad@0",
                    appWidgetId = -1,
                    providerComponent = "pkg/.BadWidget"
                )
            ),
            feedWidgetId = 50
        )

        val ids = OrbitBackupManager.collectBoundAppWidgetIds(layout)
        assertEquals(setOf(10, 11, 12, 20, 21, 30, 40, 50), ids)
    }

    @Test
    fun decodeBackup_sanitizesNotesAttachmentsAndBoundsPrefs() {
        val prefs = OrbitPrefs(
            gridColumns = 99,
            gridRows = 1,
            hiddenApps = setOf("  ", "com.a/x@0"),
            appAliases = mapOf("com.a/x@0" to "A".repeat(200), " " to "ignored")
        )
        val layout = OrbitLayout(
            pages = listOf(
                HomePage(
                    id = "p0",
                    widgets = listOf(HomeWidgetItem(id = "w1", widgetIds = listOf(77)))
                )
            ),
            feedWidgetId = 88
        )
        val notes = listOf(
            QuickNote(
                id = "dup",
                text = "Valid note",
                isTask = false,
                done = true, // non-tasks should normalize done = false
                createdAtMs = 100L,
                attachmentPaths = listOf(
                    "good.jpg",
                    "../traversal.jpg",
                    "nested/file.png",
                    "missing_on_disk.jpg",
                    "good.jpg"
                )
            ),
            QuickNote(
                id = "dup",
                text = "Second note with duplicate id",
                isTask = true,
                done = true,
                createdAtMs = 200L
            ),
            QuickNote(
                id = "empty_after_prune",
                text = "   ",
                isTask = false,
                createdAtMs = 300L,
                attachmentPaths = listOf("missing_on_disk.jpg", "../bad.png")
            )
        )

        // Default plaintext backup must strip hiddenApps
        val defaultEncoded = OrbitBackupManager.encodeBackup(prefs, layout, notes, nowMs = 1_000L)
        val defaultRestored = OrbitBackupManager.decodeBackup(
            rawJson = defaultEncoded,
            existingAttachmentNames = setOf("good.jpg")
        )
        assertNotNull(defaultRestored)
        assertTrue(defaultRestored!!.prefs.hiddenApps.isEmpty())

        // Explicit opt-in includePrivateVault preserves sanitized hiddenApps
        val encoded = OrbitBackupManager.encodeBackup(
            prefs,
            layout,
            notes,
            nowMs = 1_000L,
            includePrivateVault = true
        )
        val restored = OrbitBackupManager.decodeBackup(
            rawJson = encoded,
            existingAttachmentNames = setOf("good.jpg")
        )

        assertNotNull(restored)
        restored!!
        assertEquals(6, restored.prefs.gridColumns)
        assertEquals(2, restored.prefs.gridRows)
        assertEquals(setOf("com.a/x@0"), restored.prefs.hiddenApps)
        assertEquals(120, restored.prefs.appAliases["com.a/x@0"]?.length)
        assertTrue(OrbitBackupManager.collectBoundAppWidgetIds(restored.layout).isEmpty())

        assertEquals(2, restored.notes.size)
        assertEquals(listOf("good.jpg"), restored.notes[0].attachmentPaths)
        assertFalse(restored.notes[0].done)
        assertTrue(restored.notes[0].id != restored.notes[1].id)
        assertTrue(restored.notes[1].done)
    }

    @Test
    fun isSafeAttachmentFileName_rejectsTraversalAndControlChars() {
        assertTrue(OrbitBackupManager.isSafeAttachmentFileName("note_1234.jpg"))
        assertFalse(OrbitBackupManager.isSafeAttachmentFileName(""))
        assertFalse(OrbitBackupManager.isSafeAttachmentFileName("../evil.jpg"))
        assertFalse(OrbitBackupManager.isSafeAttachmentFileName("sub/evil.jpg"))
        assertFalse(OrbitBackupManager.isSafeAttachmentFileName("sub\\evil.jpg"))
        assertFalse(OrbitBackupManager.isSafeAttachmentFileName("bad\u0000name.jpg"))
    }

    @Test
    fun shortcutCandidateCache_hitsWithinTtlReloadsAfterExpiryAndInvalidate() {
        var now = 1_000L
        var loads = 0
        val cache = ShortcutCandidateCache<String>(ttlMs = 20_000L, clockMs = { now })

        fun makeCandidate(tag: String) = listOf(
            ShortcutCandidate(
                id = tag,
                packageName = "com.example",
                userSerial = 0L,
                shortcutLabel = "Label $tag",
                appLabel = "App",
                payload = tag
            )
        )

        val first = cache.getOrLoad { loads++; makeCandidate("v1") }
        assertEquals(1, loads)
        assertEquals("v1", first.single().id)

        // Within TTL: cached result returned without invoking loader
        now = 15_000L
        val second = cache.getOrLoad { loads++; makeCandidate("v2") }
        assertEquals(1, loads)
        assertEquals("v1", second.single().id)

        // Past TTL: reloads
        now = 21_500L
        val third = cache.getOrLoad { loads++; makeCandidate("v3") }
        assertEquals(2, loads)
        assertEquals("v3", third.single().id)

        // Explicit invalidate forces immediate reload even at same timestamp
        cache.invalidate()
        val fourth = cache.getOrLoad { loads++; makeCandidate("v4") }
        assertEquals(3, loads)
        assertEquals("v4", fourth.single().id)
    }
}
