package com.orbit.launcher

import com.orbit.launcher.apps.AutoMonochromeEngine
import com.orbit.launcher.apps.ExpressiveIconShapes
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.apps.IconRenderStyle
import com.orbit.launcher.core.DockSearchAction
import com.orbit.launcher.core.IconShape
import com.orbit.launcher.core.LiveUpdatesParser
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.WallpaperParallaxMath
import com.orbit.launcher.smartspace.OrbitNotificationListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ExpressiveThemeAndBackupTest {

    // -------------------------------------------------------------------------
    // 1. Material 3 Expressive Icon Shapes
    // -------------------------------------------------------------------------

    @Test
    fun expressiveShapesProduceBoundedNonDegenerateClosedPolygons() {
        val size = 128f
        val areas = HashMap<IconShape, Double>()

        for (shape in IconShape.values()) {
            val pts = ExpressiveIconShapes.sampleOutline(shape, size, samples = 96)
            assertTrue("$shape should emit at least 24 points", pts.size >= 24)
            for ((x, y) in pts) {
                assertFalse("$shape x must be finite", x.isNaN() || x.isInfinite())
                assertFalse("$shape y must be finite", y.isNaN() || y.isInfinite())
                assertTrue("$shape x=$x out of bounds [0,$size]", x in 0f..size)
                assertTrue("$shape y=$y out of bounds [0,$size]", y in 0f..size)
            }
            val area = polygonArea(pts)
            assertTrue("$shape area should be substantial (>45% of bounding box)", area > size * size * 0.45)
            assertTrue("$shape area should fit inside bounding box", area <= size * size + 1.0)
            areas[shape] = area
        }

        // Verify distinct geometry characteristics (e.g., Squircle > Circle > Clover)
        assertTrue("Squircle should have larger area than Circle", areas[IconShape.SQUIRCLE]!! > areas[IconShape.CIRCLE]!!)
        assertTrue("Circle should have larger area than Clover", areas[IconShape.CIRCLE]!! > areas[IconShape.CLOVER]!!)
        assertNotEquals("Arch and Cookie-7 should not collapse to identical area", areas[IconShape.ARCH]!!, areas[IconShape.COOKIE_7]!!, 1.0)
    }

    private fun polygonArea(pts: List<Pair<Float, Float>>): Double {
        var sum = 0.0
        for (i in pts.indices) {
            val (x1, y1) = pts[i]
            val (x2, y2) = pts[(i + 1) % pts.size]
            sum += (x1.toDouble() * y2.toDouble()) - (x2.toDouble() * y1.toDouble())
        }
        return abs(sum) * 0.5
    }

    // -------------------------------------------------------------------------
    // 2. Universal Auto-Monochrome Silhouette Engine
    // -------------------------------------------------------------------------

    @Test
    fun autoMonochromePreservesTransparentAdaptiveForeground() {
        val w = 32
        val h = 32
        val pixels = IntArray(w * h) { 0x00000000 }
        // Draw opaque center square emblem (10..21)
        for (y in 10..21) {
            for (x in 10..21) {
                pixels[y * w + x] = 0xFFE53935.toInt()
            }
        }

        val mask = AutoMonochromeEngine.extractSilhouetteAlpha(pixels, w, h)
        assertEquals(w * h, mask.size)
        assertEquals("Corner should stay transparent", 0, mask[0])
        assertEquals("Center glyph should preserve full opacity", 255, mask[16 * w + 16])

        val tinted = AutoMonochromeEngine.tintMask(mask, 0xFF1A2B3C.toInt())
        assertEquals("Transparent pixel remains transparent", 0, (tinted[0] ushr 24) and 0xFF)
        assertEquals("Center pixel receives exact glyph RGB", 0xFF1A2B3C.toInt(), tinted[16 * w + 16])
    }

    @Test
    fun autoMonochromeSeparatesSolidBackgroundFromEmblem() {
        val w = 32
        val h = 32
        val bgBlue = 0xFF1565C0.toInt()
        val fgWhite = 0xFFFFFFFF.toInt()
        val pixels = IntArray(w * h) { bgBlue }
        for (y in 10..21) {
            for (x in 10..21) {
                pixels[y * w + x] = fgWhite
            }
        }

        val mask = AutoMonochromeEngine.extractSilhouetteAlpha(pixels, w, h)
        assertEquals(w * h, mask.size)
        assertTrue("Solid background corner should be removed (<16)", mask[0] < 16)
        assertTrue("Contrasting center emblem should be opaque (>240)", mask[16 * w + 16] > 240)
    }

    @Test
    fun autoMonochromeHandlesGradientFallbackCleanly() {
        val w = 32
        val h = 32
        val pixels = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            // Smooth dark gradient across corners + bright centered symbol
            val base = (40 + (x + y)).coerceIn(0, 120)
            val isSymbol = x in 12..19 && y in 12..19
            val v = if (isSymbol) 240 else base
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }

        val mask = AutoMonochromeEngine.extractSilhouetteAlpha(pixels, w, h)
        val fgPixels = mask.count { it >= 128 }
        assertTrue("Should extract a crisp foreground silhouette", fgPixels in 32..(w * h / 2))
        assertTrue("Bright center symbol should be strongly selected", mask[16 * w + 16] >= 200)
    }

    // -------------------------------------------------------------------------
    // 3. IconPipeline Cache Key Isolation
    // -------------------------------------------------------------------------

    @Test
    fun iconCacheKeyIsolatesShapeThemingAutoMonoAndPalette() {
        val baseStyle = IconRenderStyle(
            shape = IconShape.SQUIRCLE,
            themedIcons = false,
            autoMonochrome = false,
            paletteHash = 1001
        )
        val baseKey = IconPipeline.buildCacheKey("pkg/cls@0", "pkg", 96, paused = false, style = baseStyle)

        // Palette hash should not fragment cache when themedIcons = false
        val sameUnthemed = IconPipeline.buildCacheKey(
            "pkg/cls@0", "pkg", 96, paused = false,
            style = baseStyle.copy(paletteHash = 9999)
        )
        assertEquals(baseKey, sameUnthemed)
        assertEquals(0, baseKey.paletteHash)

        // Changing shape creates a distinct cache key
        val cookieKey = IconPipeline.buildCacheKey(
            "pkg/cls@0", "pkg", 96, paused = false,
            style = baseStyle.copy(shape = IconShape.COOKIE_7)
        )
        assertNotEquals(baseKey, cookieKey)

        // Enabling themedIcons activates paletteHash isolation
        val themedA = IconPipeline.buildCacheKey(
            "pkg/cls@0", "pkg", 96, paused = false,
            style = baseStyle.copy(themedIcons = true, paletteHash = 1001)
        )
        val themedB = IconPipeline.buildCacheKey(
            "pkg/cls@0", "pkg", 96, paused = false,
            style = baseStyle.copy(themedIcons = true, paletteHash = 2002)
        )
        val themedAuto = IconPipeline.buildCacheKey(
            "pkg/cls@0", "pkg", 96, paused = false,
            style = baseStyle.copy(themedIcons = true, autoMonochrome = true, paletteHash = 1001)
        )
        assertNotEquals(baseKey, themedA)
        assertNotEquals(themedA, themedB)
        assertNotEquals(themedA, themedAuto)
    }

    // -------------------------------------------------------------------------
    // 4. Android 16–18 Live Updates ProgressStyle Parser
    // -------------------------------------------------------------------------

    @Test
    fun liveUpdatesParserHandlesMultiSegmentAndMilestones() {
        val info = LiveUpdatesParser.parseRaw(
            progress = 60,
            maxProgress = 100,
            indeterminate = false,
            rawSegments = listOf(40 to 0xFF4285F4.toInt(), 60 to 0xFF34A853.toInt()),
            rawPointPositions = listOf(40, 100, 40, -5, 140)
        )
        assertNotNull(info)
        assertEquals(0.6f, info!!.fraction, 0.001f)
        assertTrue(info.isVisible)
        assertEquals(2, info.segments.size)
        // Out-of-range (-5, 140) filtered and duplicate 40 deduped
        assertEquals(listOf(0.4f, 1.0f), info.milestonePositions)
    }

    @Test
    fun liveUpdatesParserHandlesStandardProgressIndeterminateAndMalformed() {
        val standard = LiveUpdatesParser.parseRaw(progress = 3, maxProgress = 10, indeterminate = false)
        assertNotNull(standard)
        assertEquals(0.3f, standard!!.fraction, 0.001f)

        val indet = LiveUpdatesParser.parseRaw(progress = -1, maxProgress = 0, indeterminate = true)
        assertNotNull(indet)
        assertTrue(indet!!.indeterminate)
        assertTrue(indet.isVisible)

        val empty = LiveUpdatesParser.parseRaw(progress = -1, maxProgress = 0, indeterminate = false)
        assertNull(empty)

        val negativeMax = LiveUpdatesParser.parseRaw(progress = 5, maxProgress = -10, indeterminate = false)
        assertNull(negativeMax)
    }

    @Test
    fun notificationListenerRecognizesAndroid16ProgressStyleTemplate() {
        val detected = OrbitNotificationListener.isLiveActivityNotification(
            packageName = "com.ubercab",
            category = "status",
            channelId = "trip_updates",
            template = "android.app.Notification\$ProgressStyle",
            title = "Driver arriving in 3 min",
            text = "Silver Prius • 0.4 mi away",
            flags = 0,
            shortCriticalText = null
        )
        assertTrue(detected)
    }

    // -------------------------------------------------------------------------
    // 5. Wallpaper Parallax & Overlay Zoom-Out Math
    // -------------------------------------------------------------------------

    @Test
    fun wallpaperParallaxAndZoomMathAreContinuousAndBounded() {
        // Single page stays centered
        assertEquals(0.5f, WallpaperParallaxMath.computeHorizontalOffset(0, 0f, 1), 0.0001f)
        assertEquals(0.5f, WallpaperParallaxMath.computeHorizontalOffset(0, 0.4f, 1), 0.0001f)

        // 3 pages (0, 1, 2) sweep continuously across 0f..1f
        assertEquals(0.0f, WallpaperParallaxMath.computeHorizontalOffset(0, 0f, 3), 0.0001f)
        assertEquals(0.25f, WallpaperParallaxMath.computeHorizontalOffset(0, 0.5f, 3), 0.0001f)
        assertEquals(0.5f, WallpaperParallaxMath.computeHorizontalOffset(1, 0f, 3), 0.0001f)
        assertEquals(1.0f, WallpaperParallaxMath.computeHorizontalOffset(2, 0f, 3), 0.0001f)

        // Zoom-out disabled returns 0f
        assertEquals(0f, WallpaperParallaxMath.computeZoomOut(0.9f, enabled = false), 0.0001f)
        // Below deadzone returns 0f
        assertEquals(0f, WallpaperParallaxMath.computeZoomOut(0.005f, enabled = true), 0.0001f)
        // Full progress reaches maxZoom
        assertEquals(0.65f, WallpaperParallaxMath.computeZoomOut(1.0f, enabled = true), 0.0001f)

        // Epsilon & endpoint dispatch rules
        assertTrue(WallpaperParallaxMath.shouldDispatch(Float.NaN, 0.5f))
        assertFalse(WallpaperParallaxMath.shouldDispatch(0.500f, 0.501f, epsilon = 0.005f))
        assertTrue(WallpaperParallaxMath.shouldDispatch(0.501f, 0.5f, epsilon = 0.005f)) // exact endpoint
        assertTrue(WallpaperParallaxMath.shouldDispatch(0.002f, 0.0f, epsilon = 0.005f)) // exact edge
    }

    // -------------------------------------------------------------------------
    // 6. Phase 1 -> Phase 2 Backup Backward Compatibility
    // -------------------------------------------------------------------------

    @Test
    fun legacyPhase1BackupDecodesWithPhase2DefaultsAndRoundTrips() {
        val phase1Json = """
            {
              "version": 1,
              "exportedAtMs": 1730000000000,
              "prefs": {
                "gridColumns": 4,
                "gridRows": 4,
                "themedIcons": true,
                "autoMonochrome": false,
                "blurEnabled": true
              },
              "layout": {
                "dock": [],
                "homeItems": []
              },
              "notes": []
            }
        """.trimIndent()

        val decoded = OrbitBackupManager.decodeBackup(phase1Json)
        assertNotNull("Legacy Phase 1 backup must decode cleanly", decoded)
        val prefs = decoded!!.prefs
        assertEquals(IconShape.SQUIRCLE, prefs.iconShape)
        assertTrue(prefs.showHomeLabels)
        assertEquals(DockSearchAction.LENS, prefs.dockSearchAction)
        assertTrue(prefs.wallpaperParallaxEnabled)
        assertTrue(prefs.themedIcons)

        // Round-trip Phase 2 customized prefs
        val phase2Prefs = OrbitPrefs(
            iconShape = IconShape.COOKIE_7,
            themedIcons = true,
            autoMonochrome = true,
            showHomeLabels = false,
            dockSearchAction = DockSearchAction.SONG_SEARCH,
            wallpaperParallaxEnabled = false
        )
        val encoded = OrbitBackupManager.encodeBackup(phase2Prefs, OrbitLayout(), emptyList(), nowMs = 1740000000000L)
        val restored = OrbitBackupManager.decodeBackup(encoded)
        assertNotNull(restored)
        assertEquals(IconShape.COOKIE_7, restored!!.prefs.iconShape)
        assertTrue(restored.prefs.themedIcons)
        assertTrue(restored.prefs.autoMonochrome)
        assertFalse(restored.prefs.showHomeLabels)
        assertEquals(DockSearchAction.SONG_SEARCH, restored.prefs.dockSearchAction)
        assertFalse(restored.prefs.wallpaperParallaxEnabled)
    }
}
