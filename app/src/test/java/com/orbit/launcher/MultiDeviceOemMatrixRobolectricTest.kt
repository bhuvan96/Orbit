package com.orbit.launcher

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.apps.IconRenderStyle
import com.orbit.launcher.core.AccentPaletteMode
import com.orbit.launcher.core.BlurCapabilityTier
import com.orbit.launcher.core.BlurCurveMath
import com.orbit.launcher.core.BlurStyle
import com.orbit.launcher.core.DockSearchProvider
import com.orbit.launcher.core.HapticIntensity
import com.orbit.launcher.core.IconShape
import com.orbit.launcher.core.OemCompatProfile
import com.orbit.launcher.core.OemFamily
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.PhoneMetrics
import com.orbit.launcher.core.PhoneMetricsEngine
import com.orbit.launcher.core.PhoneSizeClass
import com.orbit.launcher.core.WallpaperLabelContrast
import com.orbit.launcher.edge.EdgeFlickHandleView
import com.orbit.launcher.edge.EdgeSide
import com.orbit.launcher.search.UniversalAppRouter
import com.orbit.launcher.smartspace.OrbitNotificationListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import kotlin.math.roundToInt

/**
 * Extensive Robolectric multi-device matrix testing Orbit Launcher across 12 realistic
 * Android phone profiles (Samsung, Xiaomi, Redmi/POCO low-RAM, OnePlus, Oppo/Realme,
 * Vivo/iQOO, Motorola, Nothing, Sony 21:9, Google Pixel, Fairphone/AOSP) and across
 * Android 13 (API 33), Android 14 (API 34), and Android 15 (API 35).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33, 34, 35])
class MultiDeviceOemMatrixRobolectricTest {

    private data class DeviceProfile(
        val name: String,
        val manufacturer: String,
        val brand: String,
        val qualifiers: String,
        val widthDp: Float,
        val heightDp: Float,
        val expectedFamily: OemFamily,
        val expectedSizeClass: PhoneSizeClass,
        val isThreeButtonNav: Boolean = false,
        val isLowRam: Boolean = false,
        val expectedCurvedEdge: Boolean = false,
        val expectedZoomOutAllowed: Boolean = true
    )

    private val deviceMatrix = listOf(
        DeviceProfile(
            name = "Samsung Galaxy S24 Ultra",
            manufacturer = "samsung",
            brand = "samsung",
            qualifiers = "w440dp-h960dp-night-xxhdpi",
            widthDp = 440f,
            heightDp = 960f,
            expectedFamily = OemFamily.SAMSUNG,
            expectedSizeClass = PhoneSizeClass.ULTRA,
            expectedCurvedEdge = true,
            expectedZoomOutAllowed = false
        ),
        DeviceProfile(
            name = "Samsung Galaxy S23 Compact (3-Button)",
            manufacturer = "samsung",
            brand = "samsung",
            qualifiers = "w360dp-h780dp-notnight-xxhdpi",
            widthDp = 360f,
            heightDp = 780f,
            expectedFamily = OemFamily.SAMSUNG,
            expectedSizeClass = PhoneSizeClass.COMPACT,
            isThreeButtonNav = true,
            expectedCurvedEdge = true,
            expectedZoomOutAllowed = false
        ),
        DeviceProfile(
            name = "Xiaomi 14 HyperOS",
            manufacturer = "Xiaomi",
            brand = "Xiaomi",
            qualifiers = "w393dp-h873dp-night-xxhdpi",
            widthDp = 393f,
            heightDp = 873f,
            expectedFamily = OemFamily.XIAOMI,
            expectedSizeClass = PhoneSizeClass.STANDARD,
            expectedCurvedEdge = true
        ),
        DeviceProfile(
            name = "Redmi Note / POCO Budget Low-RAM",
            manufacturer = "Xiaomi",
            brand = "Redmi",
            qualifiers = "w360dp-h800dp-notnight-xhdpi",
            widthDp = 360f,
            heightDp = 800f,
            expectedFamily = OemFamily.XIAOMI,
            expectedSizeClass = PhoneSizeClass.COMPACT,
            isLowRam = true,
            expectedCurvedEdge = true
        ),
        DeviceProfile(
            name = "OnePlus 12 OxygenOS",
            manufacturer = "OnePlus",
            brand = "OnePlus",
            qualifiers = "w412dp-h919dp-night-xxhdpi",
            widthDp = 412f,
            heightDp = 919f,
            expectedFamily = OemFamily.ONEPLUS_OPPO,
            expectedSizeClass = PhoneSizeClass.STANDARD,
            expectedCurvedEdge = true
        ),
        DeviceProfile(
            name = "Oppo Find X7 / Realme ColorOS",
            manufacturer = "OPPO",
            brand = "realme",
            qualifiers = "w412dp-h915dp-notnight-xxhdpi",
            widthDp = 412f,
            heightDp = 915f,
            expectedFamily = OemFamily.ONEPLUS_OPPO,
            expectedSizeClass = PhoneSizeClass.STANDARD,
            expectedCurvedEdge = true
        ),
        DeviceProfile(
            name = "Vivo X100 / iQOO FuntouchOS",
            manufacturer = "vivo",
            brand = "iQOO",
            qualifiers = "w412dp-h915dp-night-xxhdpi",
            widthDp = 412f,
            heightDp = 915f,
            expectedFamily = OemFamily.VIVO,
            expectedSizeClass = PhoneSizeClass.STANDARD,
            expectedCurvedEdge = true
        ),
        DeviceProfile(
            name = "Motorola Edge (Large Font)",
            manufacturer = "motorola",
            brand = "motorola",
            qualifiers = "w412dp-h915dp-notnight-xxhdpi",
            widthDp = 412f,
            heightDp = 915f,
            expectedFamily = OemFamily.MOTOROLA,
            expectedSizeClass = PhoneSizeClass.STANDARD
        ),
        DeviceProfile(
            name = "Nothing Phone (2)",
            manufacturer = "Nothing",
            brand = "Nothing",
            qualifiers = "w412dp-h915dp-night-xxhdpi",
            widthDp = 412f,
            heightDp = 915f,
            expectedFamily = OemFamily.NOTHING,
            expectedSizeClass = PhoneSizeClass.STANDARD
        ),
        DeviceProfile(
            name = "Sony Xperia 1 V (21:9 Compact Width)",
            manufacturer = "Sony",
            brand = "Sony",
            qualifiers = "w360dp-h840dp-notnight-xxxhdpi",
            widthDp = 360f,
            heightDp = 840f,
            expectedFamily = OemFamily.SONY,
            expectedSizeClass = PhoneSizeClass.COMPACT
        ),
        DeviceProfile(
            name = "Google Pixel 9 Pro",
            manufacturer = "Google",
            brand = "google",
            qualifiers = "w412dp-h915dp-night-xxhdpi",
            widthDp = 412f,
            heightDp = 915f,
            expectedFamily = OemFamily.PIXEL,
            expectedSizeClass = PhoneSizeClass.STANDARD
        ),
        DeviceProfile(
            name = "Fairphone 5 Generic AOSP",
            manufacturer = "Fairphone",
            brand = "Fairphone",
            qualifiers = "w384dp-h854dp-notnight-xxhdpi",
            widthDp = 384f,
            heightDp = 854f,
            expectedFamily = OemFamily.GENERIC,
            expectedSizeClass = PhoneSizeClass.STANDARD
        )
    )

    private var origManufacturer: String = ""
    private var origBrand: String = ""

    @Before
    fun saveBuildFields() {
        origManufacturer = Build.MANUFACTURER
        origBrand = Build.BRAND
        OrbitTheme.configure(AccentPaletteMode.SYSTEM_DYNAMIC, WallpaperLabelContrast.AUTO)
        OrbitUi.applyFeedbackPrefs(true, HapticIntensity.STANDARD)
        OrbitUi.blurEnabled = true
        OrbitUi.blurStyle = BlurStyle.AUTO
    }

    @After
    fun restoreBuildFields() {
        ReflectionHelpers.setStaticField(Build::class.java, "MANUFACTURER", origManufacturer)
        ReflectionHelpers.setStaticField(Build::class.java, "BRAND", origBrand)
        OrbitTheme.configure(AccentPaletteMode.SYSTEM_DYNAMIC, WallpaperLabelContrast.AUTO)
    }

    private fun applyDevice(profile: DeviceProfile): Context {
        ReflectionHelpers.setStaticField(Build::class.java, "MANUFACTURER", profile.manufacturer)
        ReflectionHelpers.setStaticField(Build::class.java, "BRAND", profile.brand)
        RuntimeEnvironment.setQualifiers(profile.qualifiers)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val am = ctx.getSystemService(ActivityManager::class.java)
        shadowOf(am).setIsLowRamDevice(profile.isLowRam)
        return ctx
    }

    @Test
    fun allTwelveDeviceProfiles_resolveOemSnapshotMetricsThemesAndBlurCleanly() {
        val gridConfigs = listOf(4 to 4, 4 to 5, 5 to 4, 5 to 5)

        for (device in deviceMatrix) {
            val ctx = applyDevice(device)
            val snap = OemCompatProfile.current(ctx)

            assertEquals("${device.name}: OEM family mismatch", device.expectedFamily, snap.family)
            assertEquals("${device.name}: curved edge mismatch", device.expectedCurvedEdge, snap.isCurvedEdgeSuspected)
            assertEquals("${device.name}: zoom-out guard mismatch", device.expectedZoomOutAllowed, snap.allowWallpaperZoomOut)
            assertTrue("${device.name}: battery guide must have >= 2 steps", snap.batteryGuide.steps.size >= 2)
            assertTrue("${device.name}: battery guide note must be non-blank", snap.batteryGuide.note.isNotBlank())

            if (device.isLowRam) {
                assertEquals("${device.name}: low-RAM must resolve PERFORMANCE_LIGHT", BlurCapabilityTier.PERFORMANCE_LIGHT, snap.blurTier)
                assertFalse(
                    "${device.name}: Auto blur must disable hardware blur on low-RAM",
                    BlurCurveMath.resolveHardwareBlurAllowed(BlurStyle.AUTO, true, true, snap.blurTier)
                )
            }

            // Verify every grid size on every device has non-overlapping icons, positive cell sizes & valid bounds
            for ((cols, rows) in gridConfigs) {
                for (showPill in listOf(true, false)) {
                    val m = PhoneMetricsEngine.compute(
                        widthDp = device.widthDp,
                        heightDp = device.heightDp,
                        gridColumns = cols,
                        gridRows = rows,
                        navBarInsetDp = if (device.isThreeButtonNav) 48f else 24f,
                        topCutoutDp = 34f,
                        showDockSearchPill = showPill,
                        isThreeButtonNav = device.isThreeButtonNav,
                        isCurvedEdgeSuspected = snap.isCurvedEdgeSuspected
                    )
                    assertEquals("${device.name}: sizeClass", device.expectedSizeClass, m.sizeClass)
                    assertTrue("${device.name} ${cols}x${rows}: iconSizeDp in 44..64", m.iconSizeDp in 44f..64f)
                    assertTrue("${device.name} ${cols}x${rows}: dockIconSizeDp in 44..62", m.dockIconSizeDp in 44f..62f)
                    assertTrue(
                        "${device.name} ${cols}x${rows}: cellWidth (${m.cellWidthDp}) >= icon (${m.iconSizeDp})",
                        m.cellWidthDp >= m.iconSizeDp
                    )
                    assertTrue(
                        "${device.name} ${cols}x${rows}: cellHeight (${m.cellHeightDp}) >= icon + 16dp",
                        m.cellHeightDp >= m.iconSizeDp + 16f
                    )
                    assertTrue("${device.name} ${cols}x${rows}: bottomReservedDp bounded", m.bottomReservedDp in 104f..208f)
                }
            }

            // Verify all 6 Accent Palette Modes & 3 Wallpaper Label Contrast overrides resolve safely
            var lastSeedPrimary = 0
            for (accent in AccentPaletteMode.values()) {
                for (contrast in WallpaperLabelContrast.values()) {
                    OrbitTheme.configure(accent, contrast)
                    val palette = OrbitTheme.resolve(ctx)
                    assertNotEquals("${device.name} $accent: surface non-zero", 0, palette.surface)
                    assertNotEquals("${device.name} $accent: primary non-zero", 0, palette.primary)
                    assertNotEquals("${device.name} $accent: onSurface non-zero", 0, palette.onSurface)
                    if (contrast == WallpaperLabelContrast.LIGHT_TEXT) {
                        assertFalse("${device.name}: LIGHT_TEXT must set isDarkWallpaperText=false", palette.isDarkWallpaperText)
                    } else if (contrast == WallpaperLabelContrast.DARK_TEXT) {
                        assertTrue("${device.name}: DARK_TEXT must set isDarkWallpaperText=true", palette.isDarkWallpaperText)
                    }
                    if (accent != AccentPaletteMode.SYSTEM_DYNAMIC && contrast == WallpaperLabelContrast.AUTO) {
                        assertNotEquals(
                            "${device.name}: each curated accent should have a distinct primary seed",
                            lastSeedPrimary,
                            palette.primary
                        )
                        lastSeedPrimary = palette.primary
                    }
                }
            }
        }
    }

    @Test
    fun edgeHandleView_enforcesStrict200dpSystemGestureExclusionAcrossDensitiesAndSides() {
        val densities = listOf(
            "w360dp-h780dp-xhdpi",
            "w412dp-h915dp-xxhdpi",
            "w440dp-h960dp-xxxhdpi"
        )
        for (qual in densities) {
            RuntimeEnvironment.setQualifiers(qual)
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            val palette = OrbitTheme.resolve(ctx)
            val density = ctx.resources.displayMetrics.density
            val maxAllowedPx = (PhoneMetrics.MAX_SYSTEM_GESTURE_EXCLUSION_DP * density).roundToInt()

            val handle = EdgeFlickHandleView(ctx, onTrigger = {})
            for (side in EdgeSide.values()) {
                handle.applyVisuals(
                    palette = palette,
                    side = side,
                    opacityPercent = 60,
                    cmdTabEnabled = true,
                    curvedEdgeInsetDp = 4
                )
                // Deliberately lay out at an oversized 280dp height to prove 200dp clamping holds
                val wPx = (24f * density).roundToInt()
                val oversizedHPx = (280f * density).roundToInt()
                handle.measure(
                    View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(oversizedHPx, View.MeasureSpec.EXACTLY)
                )
                handle.layout(0, 0, wPx, oversizedHPx)
                handle.updateGestureExclusion()

                val rects = handle.systemGestureExclusionRects
                assertTrue("$qual $side: expected gesture exclusion rect", rects.isNotEmpty())
                for (r in rects) {
                    assertTrue(
                        "$qual $side: exclusion height ${r.height()} must be <= 200dp ($maxAllowedPx px)",
                        r.height() <= maxAllowedPx
                    )
                    assertTrue("$qual $side: exclusion rect must stay inside view bounds", r.top >= 0 && r.bottom <= oversizedHPx)
                }
            }
        }
    }

    @Test
    fun universalAppRouter_routesOemWeatherAppsAndGracefullyHandlesDeGoogledPhones() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = shadowOf(ctx.packageManager)

        // 1. De-Googled / clean phone with zero weather or Google apps installed
        assertTrue(UniversalAppRouter.discoverWeatherApps(ctx).isEmpty())
        var paletteFallbackCalled = false
        UniversalAppRouter.launchDockSearch(
            context = ctx,
            provider = DockSearchProvider.ORBIT_PALETTE,
            onOpenOrbitPalette = { paletteFallbackCalled = true }
        )
        assertTrue("ORBIT_PALETTE must open Orbit Command Palette", paletteFallbackCalled)

        // 2. Register Samsung Weather + Nothing Weather and confirm discovery & preferred routing
        registerLaunchableApp(shadowPm, "com.sec.android.daemonapp", "Samsung Weather")
        registerLaunchableApp(shadowPm, "com.nothing.weather", "Nothing Weather")

        val discovered = UniversalAppRouter.discoverWeatherApps(ctx)
        assertTrue(discovered.any { it.packageName == "com.sec.android.daemonapp" })
        assertTrue(discovered.any { it.packageName == "com.nothing.weather" })

        val openedPreferred = UniversalAppRouter.openWeather(ctx, preferredPackage = "com.nothing.weather")
        assertTrue(openedPreferred)
        val started = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
        assertNotNull("Expected weather activity launch", started)
        assertEquals("com.nothing.weather", started.`package`)

        // 3. DuckDuckGo & Brave web search provider fallback launches ACTION_VIEW HTTPS URI
        UniversalAppRouter.launchDockSearch(
            context = ctx,
            provider = DockSearchProvider.DUCKDUCKGO,
            onOpenOrbitPalette = {}
        )
        val ddgIntent = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
        assertNotNull("Expected DuckDuckGo browser intent", ddgIntent)
        assertEquals(Intent.ACTION_VIEW, ddgIntent.action)
        assertTrue(ddgIntent.dataString?.startsWith("https://duckduckgo.com/") == true)
    }

    @Test
    fun iconPipeline_normalizesNonAdaptiveLegacyOemIconsAndAdaptiveIconsWithoutCrashes() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val palette = OrbitTheme.resolve(ctx)
        val pipeline = IconPipeline(ctx).apply {
            updateStyle(IconRenderStyle.from(com.orbit.launcher.core.OrbitPrefs(), palette))
        }

        // Tiny centered glyph inside big transparent padding (classic legacy OEM icon)
        val rawBmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(rawBmp)
        canvas.drawColor(Color.TRANSPARENT)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(32, 140, 240) }
        canvas.drawCircle(64f, 64f, 22f, paint)
        val legacyDrawable = BitmapDrawable(ctx.resources, rawBmp)

        val adaptiveDrawable = AdaptiveIconDrawable(
            ColorDrawable(Color.rgb(25, 118, 210)),
            ColorDrawable(Color.WHITE)
        )

        val renderMethod = IconPipeline::class.java.getDeclaredMethod(
            "renderFullColorShaped",
            android.graphics.drawable.Drawable::class.java,
            Int::class.javaPrimitiveType,
            IconShape::class.java
        ).apply { isAccessible = true }

        for (shape in IconShape.values()) {
            val outLegacy = renderMethod.invoke(pipeline, legacyDrawable, 96, shape) as Bitmap
            assertEquals(96, outLegacy.width)
            assertEquals(96, outLegacy.height)
            // Verify opaque center pixel exists after normalization + shape mask
            assertTrue("Legacy icon center should be visible for $shape", Color.alpha(outLegacy.getPixel(48, 48)) > 200)
            outLegacy.recycle()

            val outAdaptive = renderMethod.invoke(pipeline, adaptiveDrawable, 96, shape) as Bitmap
            assertEquals(96, outAdaptive.width)
            assertEquals(96, outAdaptive.height)
            assertTrue("Adaptive icon center should be visible for $shape", Color.alpha(outAdaptive.getPixel(48, 48)) > 200)
            outAdaptive.recycle()
        }
        rawBmp.recycle()
    }

    @Test
    fun accessibilityService_filtersAllMajorOemLaunchersRecentsAndOverlays() {
        val oemRecentsAndOverlays = listOf(
            "com.sec.android.app.launcher",
            "com.samsung.android.app.cocktailbarservice",
            "com.miui.home",
            "com.mi.android.globallauncher",
            "com.miui.securitycenter",
            "com.android.launcher",
            "com.oplus.smartsidebar",
            "com.bbk.launcher2",
            "com.nothing.launcher",
            "com.motorola.launcher3",
            "com.google.android.apps.nexuslauncher",
            "com.touchtype.swiftkey"
        )
        for (pkg in oemRecentsAndOverlays) {
            assertTrue(
                "OEM system package $pkg should be ignored as recents/overlay",
                OrbitAccessibilityService.shouldIgnoreWindowStateEvent(pkg, "android.widget.FrameLayout", "com.orbit.launcher")
            )
        }
        assertFalse(
            "Regular user app must NOT be ignored",
            OrbitAccessibilityService.shouldIgnoreWindowStateEvent("com.instagram.android", "com.instagram.mainactivity.MainActivity", "com.orbit.launcher")
        )
    }

    @Test
    fun notificationListener_rebindNeverCrashesWhenDisabledOnAnyApiLevel() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertFalse(OrbitNotificationListener.requestRebindIfDisconnected(ctx, nowMs = 500_000L))
    }

    private fun registerLaunchableApp(
        shadowPm: org.robolectric.shadows.ShadowPackageManager,
        pkg: String,
        label: String
    ) {
        val launchIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setPackage(pkg)
        }
        val actInfo = ActivityInfo().apply {
            packageName = pkg
            name = "$pkg.MainActivity"
            applicationInfo = ApplicationInfo().apply {
                packageName = pkg
                nonLocalizedLabel = label
            }
        }
        val ri = ResolveInfo().apply {
            activityInfo = actInfo
            nonLocalizedLabel = label
        }
        shadowPm.addResolveInfoForIntent(launchIntent, ri)
    }
}
