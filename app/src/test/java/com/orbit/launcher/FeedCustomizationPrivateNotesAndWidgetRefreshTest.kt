package com.orbit.launcher

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.orbit.launcher.core.FeedSectionId
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.InMemoryVaultCipher
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitStorageBackend
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.smartspace.AudioOutputSnapshot
import com.orbit.launcher.workspace.FeedPaneView
import com.orbit.launcher.workspace.FeedSectionSlotView
import com.orbit.launcher.workspace.FeedWidgetRefresher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FeedCustomizationPrivateNotesAndWidgetRefreshTest {

    private class FakeBackend(
        initial: Map<String, String> = emptyMap()
    ) : OrbitStorageBackend {
        val data = LinkedHashMap<String, String>(initial)
        override suspend fun readAll(): Map<String, String> = LinkedHashMap(data)
        override suspend fun write(entries: Map<String, String>) {
            synchronized(data) { data.putAll(entries) }
        }
    }

    @Test
    fun feedSectionId_normalizeMoveAndPrefsBackwardCompat() {
        val partial = listOf(FeedSectionId.WIDGET, FeedSectionId.NOTES, FeedSectionId.WIDGET)
        val normalized = FeedSectionId.normalize(partial)
        assertEquals(FeedSectionId.entries.size, normalized.size)
        assertEquals(FeedSectionId.WIDGET, normalized[0])
        assertEquals(FeedSectionId.NOTES, normalized[1])
        assertEquals(normalized.size, normalized.toSet().size)

        val movedUp = FeedSectionId.move(FeedSectionId.DEFAULT_ORDER, FeedSectionId.NOTES, -1)
        assertEquals(FeedSectionId.NOTES, movedUp[FeedSectionId.DEFAULT_ORDER.indexOf(FeedSectionId.NOTES) - 1])
        val clampedTop = FeedSectionId.move(FeedSectionId.DEFAULT_ORDER, FeedSectionId.MEDIA, -5)
        assertEquals(FeedSectionId.DEFAULT_ORDER, clampedTop)

        val movedIdx = FeedSectionId.moveIndex(FeedSectionId.DEFAULT_ORDER, 0, 2)
        assertEquals(FeedSectionId.MEDIA, movedIdx[2])

        // Legacy OrbitPrefs JSON missing feedSectionOrder must default cleanly
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val legacy = json.decodeFromString<OrbitPrefs>("""{"gridColumns":5}""")
        assertEquals(FeedSectionId.DEFAULT_ORDER, legacy.feedSectionOrder)

        val custom = OrbitPrefs(feedSectionOrder = normalized)
        val roundTrip = json.decodeFromString<OrbitPrefs>(json.encodeToString(custom))
        assertEquals(normalized, roundTrip.feedSectionOrder)
    }

    @Test
    fun orbitStore_batchSetNotesPrivateAndUpdateQuickNoteEncryptAndUnpin() = runBlocking {
        val backend = FakeBackend()
        val cipher = InMemoryVaultCipher()
        val store = OrbitStore(
            backend = backend,
            defaultLayoutProvider = { OrbitLayout() },
            vaultCipher = cipher
        )
        store.awaitLoaded()

        store.addQuickNote(text = "Public alpha", isTask = false, isPrivate = false)
        store.addQuickNote(text = "Secret beta", isTask = true, isPrivate = false)
        store.addQuickNote(text = "Edit gamma", isTask = false, isPrivate = false)

        val alpha = store.notes.value.first { it.text.contains("Public alpha") }
        val beta = store.notes.value.first { it.text.contains("Secret beta") }
        val gamma = store.notes.value.first { it.text.contains("Edit gamma") }
        store.toggleNotePinned(alpha.id)
        assertTrue(store.notes.value.first { it.id == alpha.id }.pinned)

        // Batch move alpha & beta to Private Vault -> clears pinned, encrypts payload
        store.setNotesPrivate(listOf(alpha.id, beta.id), isPrivate = true)
        val deadline = System.currentTimeMillis() + 3_000L
        while (backend.data[OrbitStore.KEY_PRIVATE_NOTES_ENC].isNullOrEmpty() && System.currentTimeMillis() < deadline) {
            delay(15L)
        }
        val afterBatch = store.notes.value
        assertTrue(afterBatch.first { it.id == alpha.id }.isPrivate)
        assertFalse(afterBatch.first { it.id == alpha.id }.pinned)
        assertTrue(afterBatch.first { it.id == beta.id }.isPrivate)
        assertFalse(afterBatch.first { it.id == gamma.id }.isPrivate)
        val publicJson = backend.data[OrbitStore.KEY_NOTES].orEmpty()
        assertFalse("Public store must not contain alpha", publicJson.contains("Public alpha"))
        assertFalse("Public store must not contain beta", publicJson.contains("Secret beta"))
        assertTrue("Public store must retain gamma", publicJson.contains("Edit gamma"))
        assertTrue(backend.data[OrbitStore.KEY_PRIVATE_NOTES_ENC].orEmpty().startsWith("v1:"))

        // Moving gamma private via updateQuickNote also encrypts & hides from public JSON
        store.updateQuickNote(gamma.id, "Edit gamma updated", isTask = true, isPrivate = true)
        val deadline2 = System.currentTimeMillis() + 3_000L
        while (backend.data[OrbitStore.KEY_NOTES].orEmpty().contains("Edit gamma") && System.currentTimeMillis() < deadline2) {
            delay(15L)
        }
        assertTrue(store.notes.value.first { it.id == gamma.id }.isPrivate)
        assertFalse(backend.data[OrbitStore.KEY_NOTES].orEmpty().contains("Edit gamma"))
    }

    @Test
    fun feedPaneView_editModeReordersPersistsResetsAndAutoExitsOnHidden() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val feed = FeedPaneView(ctx)
        val recordedOrders = ArrayList<List<FeedSectionId>>()
        feed.onSectionOrderChanged = { recordedOrders += it }

        assertFalse(feed.isEditMode())
        assertEquals(FeedSectionId.DEFAULT_ORDER, feed.currentOrder())

        // Toggle edit mode via header edit button
        feed.headerSection.headerEditBtn.performClick()
        assertTrue(feed.isEditMode())

        // Move NOTES up via slot arrow button
        val notesIdxBefore = feed.currentOrder().indexOf(FeedSectionId.NOTES)
        val notesSlot = findSlot(feed, FeedSectionId.NOTES)
        assertNotNull(notesSlot)
        notesSlot!!.moveUpBtn.performClick()
        assertEquals(notesIdxBefore - 1, feed.currentOrder().indexOf(FeedSectionId.NOTES))
        assertEquals(feed.currentOrder(), recordedOrders.last())

        // Confirm child order in sectionsContainer matches currentOrder
        val childIds = (0 until feed.sectionsContainer.childCount).map { i ->
            (feed.sectionsContainer.getChildAt(i) as FeedSectionSlotView).sectionId
        }
        assertEquals(feed.currentOrder(), childIds)

        // Reset restores default order
        feed.editResetBtn.performClick()
        assertEquals(FeedSectionId.DEFAULT_ORDER, feed.currentOrder())
        assertEquals(FeedSectionId.DEFAULT_ORDER, recordedOrders.last())

        // Hiding feed auto-exits edit mode
        feed.onFeedHidden()
        assertFalse(feed.isEditMode())
    }

    @Test
    fun feedNotesSection_filtersPrivateAndSupportsRowLockMultiSelectAndVaultButton() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val feed = FeedPaneView(ctx)
        val madePrivate = ArrayList<List<String>>()
        var vaultOpens = 0
        feed.onMakeNotesPrivate = { madePrivate += it }
        feed.onOpenPrivateVault = { vaultOpens++ }

        val n1 = QuickNote("n1", "Visible note", isTask = false, createdAtMs = 1L, isPrivate = false)
        val n2 = QuickNote("n2", "Visible task", isTask = true, createdAtMs = 2L, isPrivate = false)
        val secret = QuickNote("s1", "Top secret", isTask = false, createdAtMs = 3L, isPrivate = true)
        feed.updateNotes(listOf(n1, n2, secret))

        // Secret note must never be rendered in Feed
        val labels = collectTexts(feed.notesSection)
        assertTrue(labels.any { it.contains("Visible note") })
        assertTrue(labels.any { it.contains("Visible task") })
        assertFalse(labels.any { it.contains("Top secret") })

        // Header vault button opens Private Vault
        feed.notesSection.vaultBtn.performClick()
        assertEquals(1, vaultOpens)

        // Row lock button moves a single note to Private Vault
        val lockButtons = collectViewsByContentDesc<ImageView>(
            feed.notesSection,
            ctx.getString(R.string.ws_make_private)
        )
        assertEquals(2, lockButtons.size)
        lockButtons[0].performClick()
        assertEquals(listOf("n1"), madePrivate.last())

        // Multi-select batch Private button
        val firstRow = findTextViewContaining(feed.notesSection, "Visible note")!!
        (firstRow.parent.parent as View).performLongClick()
        assertEquals(View.VISIBLE, feed.notesSection.privateSelBtn.visibility)
        feed.notesSection.privateSelBtn.performClick()
        assertEquals(listOf("n1"), madePrivate.last())
    }

    @Test
    fun feedWidgetRefresher_buildsOptionsAndExplicitBroadcastAndHidesRefreshWhenUnpinned() {
        val existing = Bundle().apply { putInt("custom_opt", 7) }
        val refreshed = FeedWidgetRefresher.buildRefreshOptions(existing, nowMs = 99_999L)
        assertEquals(7, refreshed.getInt("custom_opt"))
        assertEquals(99_999L, refreshed.getLong(FeedWidgetRefresher.EXTRA_REFRESH_TS))

        val provider = ComponentName("com.example.widget", "com.example.widget.Provider")
        val intent = FeedWidgetRefresher.buildUpdateIntent(provider, widgetId = 42)
        assertEquals(AppWidgetManager.ACTION_APPWIDGET_UPDATE, intent.action)
        assertEquals(provider, intent.component)
        assertEquals(listOf(42), intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS)?.toList())

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val feed = FeedPaneView(ctx)
        feed.updateFeedWidget(0)
        assertEquals(View.GONE, (feed.widgetRefreshBtn.parent as View).visibility)
        assertFalse(feed.refreshFeedWidget(showFeedback = false))
    }

    @Test
    fun feedControlsSection_focusAndTimerChipsStaySingleLineWithoutTruncationAndAudioShowsFullDevice() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val feed = FeedPaneView(ctx)
        val selectedModes = ArrayList<FocusMode>()
        val startedTimers = ArrayList<Pair<Long, Boolean>>()
        feed.onSelectFocusMode = { selectedModes += it }
        feed.onStartQuickTimer = { durationMs, isPomo -> startedTimers += durationMs to isPomo }

        val density = ctx.resources.displayMetrics.density
        val controls = feed.controlsSection
        for (widthDp in listOf(300, 360, 412)) {
            val widthPx = (widthDp * density).toInt()
            feed.measure(
                View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(3000, View.MeasureSpec.AT_MOST)
            )
            feed.layout(0, 0, widthPx, feed.measuredHeight)

            assertEquals("width=${widthDp}dp focus chip count", 4, controls.focusChipRow.childCount)
            for (i in 0 until controls.focusChipRow.childCount) {
                val wrap = controls.focusChipRow.getChildAt(i) as FrameLayout
                val chip = wrap.getChildAt(0) as TextView
                assertEquals("width=${widthDp}dp focus chip[$i] maxLines", 1, chip.maxLines)
                assertNotNull("width=${widthDp}dp focus chip[$i] layout", chip.layout)
                assertEquals("width=${widthDp}dp focus chip[$i] lineCount", 1, chip.layout.lineCount)
                assertEquals("width=${widthDp}dp focus chip[$i] ellipsis", 0, chip.layout.getEllipsisCount(0))
            }

            assertEquals("width=${widthDp}dp timer chip count", 4, controls.timerChipRow.childCount)
            for (i in 0 until controls.timerChipRow.childCount) {
                val wrap = controls.timerChipRow.getChildAt(i) as FrameLayout
                val chip = wrap.getChildAt(0) as TextView
                assertEquals("width=${widthDp}dp timer chip[$i] maxLines", 1, chip.maxLines)
                assertNotNull("width=${widthDp}dp timer chip[$i] layout", chip.layout)
                assertEquals("width=${widthDp}dp timer chip[$i] lineCount", 1, chip.layout.lineCount)
                assertEquals("width=${widthDp}dp timer chip[$i] ellipsis", 0, chip.layout.getEllipsisCount(0))
            }

            val fiveMinWrap = controls.timerChipRow.getChildAt(0)
            val pomoWrap = controls.timerChipRow.getChildAt(3)
            assertTrue(
                "width=${widthDp}dp 25m Pomo wrapper (${pomoWrap.width}px) must be wider than 5m (${fiveMinWrap.width}px)",
                pomoWrap.width > fiveMinWrap.width
            )

            assertEquals("Audio Output", controls.audioOutputLabel.text.toString())
            assertEquals("Phone", controls.audioOutputTitle.text.toString())
            assertNotNull(controls.audioOutputTitle.layout)
            assertEquals(
                "width=${widthDp}dp audioOutputTitle ellipsis",
                0,
                controls.audioOutputTitle.layout.getEllipsisCount(0)
            )
        }

        // Click Personal wrapper (index 2) and 25m Pomo wrapper (index 3)
        val personalWrap = (0 until controls.focusChipRow.childCount)
            .map { controls.focusChipRow.getChildAt(it) as ViewGroup }
            .first { (it.getChildAt(0) as TextView).text.toString() == "Personal" }
        personalWrap.performClick()
        assertEquals(listOf(FocusMode.PERSONAL), selectedModes)

        val pomoWrap = (0 until controls.timerChipRow.childCount)
            .map { controls.timerChipRow.getChildAt(it) as ViewGroup }
            .first { (it.getChildAt(0) as TextView).text.toString() == "25m Pomo" }
        pomoWrap.performClick()
        assertEquals(listOf(25L * 60_000L to true), startedTimers)

        feed.updateAudioOutput(AudioOutputSnapshot(activeDeviceName = "Pixel Buds Pro"))
        assertEquals("Pixel Buds Pro", controls.audioOutputTitle.text.toString())
        assertEquals("Audio Output • Pixel Buds Pro", controls.audioOutputCard.contentDescription.toString())
    }

    private fun findSlot(feed: FeedPaneView, id: FeedSectionId): FeedSectionSlotView? {
        for (i in 0 until feed.sectionsContainer.childCount) {
            val child = feed.sectionsContainer.getChildAt(i) as? FeedSectionSlotView
            if (child?.sectionId == id) return child
        }
        return null
    }

    private fun collectTexts(view: View, out: MutableList<String> = mutableListOf()): List<String> {
        if (view is TextView && view.text != null) out += view.text.toString()
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) collectTexts(view.getChildAt(i), out)
        }
        return out
    }

    private fun findTextViewContaining(view: View, needle: String): TextView? {
        if (view is TextView && view.text?.toString()?.contains(needle) == true) return view
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                findTextViewContaining(view.getChildAt(i), needle)?.let { return it }
            }
        }
        return null
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : View> collectViewsByContentDesc(
        view: View,
        desc: String,
        out: MutableList<T> = mutableListOf()
    ): List<T> {
        if (view.contentDescription?.toString() == desc) out += view as T
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) collectViewsByContentDesc(view.getChildAt(i), desc, out)
        }
        return out
    }
}
