package com.orbit.launcher

import android.app.Application
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.core.AccentPaletteMode
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitStorageBackend
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.ParkedCarSession
import com.orbit.launcher.core.SmartspacePosition
import com.orbit.launcher.smartspace.ParkedCarController
import com.orbit.launcher.smartspace.SmartCheckInKind
import com.orbit.launcher.smartspace.SmartCheckInPrompt
import com.orbit.launcher.smartspace.SmartCheckInStripView
import com.orbit.launcher.workspace.HomeCockpitView
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmartCheckInUiAndParkedPhotoRobolectricTest {

    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    private fun samplePrompt(id: String = "parked_1000") = SmartCheckInPrompt(
        id = id,
        kind = SmartCheckInKind.STALE_PARKED_CAR,
        confidence = 96,
        promptText = "Parked 17h ago — clear it?",
        yesContentDesc = "Yes, clear parked car card",
        noContentDesc = "No, keep parked car card",
        parkedAtMs = 1000L
    )

    @Test
    @Config(qualifiers = "w320dp-h640dp-notnight-xhdpi")
    fun stripView_collapsesWhenNullEnforces48dpTargetsAndHandlesUndoOn320dpLargeFont() {
        val scaledConfig = android.content.res.Configuration(app.resources.configuration).apply {
            fontScale = 1.5f
        }
        val scaledCtx = app.createConfigurationContext(scaledConfig)
        val strip = SmartCheckInStripView(scaledCtx)
        assertEquals(View.GONE, strip.visibility)
        assertFalse(strip.hasActiveContent())

        var yesFired = false
        var noFired = false
        strip.onYesClick = { yesFired = true }
        strip.onNoClick = { noFired = true }

        strip.submitPrompt(samplePrompt())
        assertEquals(View.VISIBLE, strip.visibility)
        assertTrue(strip.hasActiveContent())

        val widthPx = (320 * app.resources.displayMetrics.density).toInt()
        strip.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        strip.layout(0, 0, strip.measuredWidth, strip.measuredHeight)
        assertTrue("Strip should measure positive height", strip.measuredHeight > 0)

        val min48Px = (48 * app.resources.displayMetrics.density).toInt()
        val yesBtn = strip.findViewWithTag<View>("smart_check_in_yes")
        val noBtn = strip.findViewWithTag<View>("smart_check_in_no")
        assertNotNull(yesBtn)
        assertNotNull(noBtn)
        assertTrue("Yes button width >= 48dp", yesBtn.width >= min48Px)
        assertTrue("Yes button height >= 48dp", yesBtn.height >= min48Px)
        assertTrue("No button width >= 48dp", noBtn.width >= min48Px)
        assertTrue("No button height >= 48dp", noBtn.height >= min48Px)
        assertEquals("Yes, clear parked car card", yesBtn.contentDescription)
        assertEquals("No, keep parked car card", noBtn.contentDescription)

        yesBtn.performClick()
        noBtn.performClick()
        assertTrue(yesFired)
        assertTrue(noFired)

        // Apply palette cleanly
        val palette = OrbitTheme.resolve(app)
        strip.applyPalette(palette)

        // Undo banner morphs in place and triggers callback
        var undone = false
        var expired = false
        strip.submitPrompt(null)
        strip.showUndoBanner(
            message = "Parked car cleared",
            durationMs = 5_000L,
            onUndo = { undone = true },
            onExpiredWithoutUndo = { expired = true }
        )
        assertEquals(View.VISIBLE, strip.visibility)
        val undoBtn = strip.findViewWithTag<View>("smart_check_in_undo")
        assertNotNull(undoBtn)
        assertEquals(View.VISIBLE, undoBtn.visibility)
        undoBtn.performClick()
        assertTrue(undone)
        assertFalse(expired)
        assertEquals(View.GONE, strip.visibility)

        // Flush on stop triggers expiration cleanly
        var flushed = false
        strip.showUndoBanner(
            message = "Parked car cleared",
            durationMs = 5_000L,
            onUndo = {},
            onExpiredWithoutUndo = { flushed = true }
        )
        strip.flushPendingUndoOnStop()
        assertTrue(flushed)
        assertEquals(View.GONE, strip.visibility)
    }

    @Test
    @Config(qualifiers = "ar-rSA-ldrtl-w412dp-h915dp-night-xxhdpi")
    fun homeCockpit_inlineOnSpaciousGridOverlayOnDenseGridAndTouchInterceptExempt() {
        val density = app.resources.displayMetrics.density
        val page = HomePage(id = "home_1", items = emptyList())
        val layout = OrbitLayout(pages = listOf(page))
        val catalog = AppCatalog(app)
        val pipeline = IconPipeline(app)

        // 1. Spacious 4-row grid on tall phone -> inline mode (no grid shift)
        val spacious = HomeCockpitView(app, isPrimaryPage = true)
        val prefs4 = OrbitPrefs(gridColumns = 4, gridRows = 4, smartspacePosition = SmartspacePosition.TOP)
        spacious.measure(
            View.MeasureSpec.makeMeasureSpec((412 * density).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((915 * density).toInt(), View.MeasureSpec.EXACTLY)
        )
        spacious.layout(0, 0, spacious.measuredWidth, spacious.measuredHeight)
        spacious.renderPage(page, layout, catalog, pipeline, prefs4, emptyMap())
        spacious.submitSmartCheckIn(samplePrompt())
        assertEquals(View.VISIBLE, spacious.smartCheckInStrip.visibility)
        assertFalse("Spacious 4-row grid should place strip inline", spacious.isSmartCheckInUsingOverlay())

        // Re-layout and assert onInterceptTouchEvent never steals touches inside the strip
        spacious.measure(
            View.MeasureSpec.makeMeasureSpec((412 * density).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((915 * density).toInt(), View.MeasureSpec.EXACTLY)
        )
        spacious.layout(0, 0, spacious.measuredWidth, spacious.measuredHeight)
        val stripLoc = IntArray(2)
        val hostLoc = IntArray(2)
        spacious.smartCheckInStrip.getLocationInWindow(stripLoc)
        spacious.getLocationInWindow(hostLoc)
        val tapX = (stripLoc[0] - hostLoc[0] + spacious.smartCheckInStrip.width / 2f)
        val tapY = (stripLoc[1] - hostLoc[1] + spacious.smartCheckInStrip.height / 2f)
        val downEv = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, tapX, tapY, 0)
        assertFalse("HomeCockpitView must not intercept taps inside SmartCheckInStrip", spacious.onInterceptTouchEvent(downEv))
        downEv.recycle()

        // Edit Mode automatically hides the strip
        spacious.setEditMode(true)
        assertEquals(View.GONE, spacious.smartCheckInStrip.visibility)
        spacious.setEditMode(false)
        assertEquals(View.VISIBLE, spacious.smartCheckInStrip.visibility)

        // Non-primary page never shows the strip
        val secondary = HomeCockpitView(app, isPrimaryPage = false)
        secondary.submitSmartCheckIn(samplePrompt())
        assertEquals(View.GONE, secondary.smartCheckInStrip.visibility)

        // 2. Dense 6-row grid on short viewport -> edge-anchored overlay mode (zero grid squeeze)
        val dense = HomeCockpitView(app, isPrimaryPage = true)
        val prefs6 = OrbitPrefs(gridColumns = 5, gridRows = 6, smartspacePosition = SmartspacePosition.TOP)
        dense.measure(
            View.MeasureSpec.makeMeasureSpec((360 * density).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((640 * density).toInt(), View.MeasureSpec.EXACTLY)
        )
        dense.layout(0, 0, dense.measuredWidth, dense.measuredHeight)
        dense.renderPage(page, layout, catalog, pipeline, prefs6, emptyMap())
        dense.submitSmartCheckIn(samplePrompt())
        assertEquals(View.VISIBLE, dense.smartCheckInStrip.visibility)
        assertTrue("Dense 6-row grid should fall back to overlay", dense.isSmartCheckInUsingOverlay())
        assertTrue("Overlay strip should be attached to cardFrame (FrameLayout)", dense.smartCheckInStrip.parent is FrameLayout)
    }

    @Test
    fun parkedCarController_deferredPhotoCleanupPreservesPhotoOnUndoAndDeletesOnExpiry() = runBlocking {
        val mem = LinkedHashMap<String, String>()
        val store = OrbitStore(
            backend = object : OrbitStorageBackend {
                override suspend fun readAll(): Map<String, String> = mem.toMap()
                override suspend fun write(entries: Map<String, String>) { mem.putAll(entries) }
            },
            defaultLayoutProvider = { OrbitLayout() }
        )
        store.loadAsync()
        store.awaitLoaded()

        val controller = ParkedCarController(app, store)
        val photoDir = File(app.filesDir, "parked_car").apply { mkdirs() }
        val photoFile = File(photoDir, "pillar_test.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val session = ParkedCarSession(
            parkedAtMs = 1_000_000L,
            deviceName = "My Car",
            photoFileName = photoFile.name
        )
        store.setParkedCar(session)

        // Clear without deleting photos + schedule 5s deferred cleanup -> photo stays intact during Undo window
        controller.clearParkedSession(deletePhotos = false)
        controller.scheduleDeferredPhotoCleanup(5_000L)
        assertNull(store.parkedCar.value)
        assertTrue("Photo must survive during 5s Undo window", photoFile.exists())

        // Undo restores session and cancels deferred cleanup -> photo still exists even after 6s
        controller.restoreParkedSession(session)
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(6, TimeUnit.SECONDS)
        assertNotNull(store.parkedCar.value)
        assertTrue("Photo must survive after Undo restores session", photoFile.exists())

        // Clear again and let 5s window expire without Undo -> photo is deleted cleanly
        controller.clearParkedSession(deletePhotos = false)
        controller.scheduleDeferredPhotoCleanup(5_000L)
        assertTrue(photoFile.exists())
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(6, TimeUnit.SECONDS)
        assertFalse("Photo must be deleted once 5s Undo window expires", photoFile.exists())
    }
}
