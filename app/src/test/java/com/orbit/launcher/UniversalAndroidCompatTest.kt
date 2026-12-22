package com.orbit.launcher

import com.orbit.launcher.core.AccentPaletteMode
import com.orbit.launcher.core.BlurCapabilityTier
import com.orbit.launcher.core.BlurCurveMath
import com.orbit.launcher.core.BlurStyle
import com.orbit.launcher.core.CloneProfileHeuristics
import com.orbit.launcher.core.DockSearchProvider
import com.orbit.launcher.core.HapticIntensity
import com.orbit.launcher.core.OemCompatProfile
import com.orbit.launcher.core.OemFamily
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.PhoneMetrics
import com.orbit.launcher.core.PhoneMetricsEngine
import com.orbit.launcher.core.PhoneSizeClass
import com.orbit.launcher.core.SecondaryProfileMatch
import com.orbit.launcher.core.WallpaperContrastEstimator
import com.orbit.launcher.core.WallpaperLabelContrast
import com.orbit.launcher.mindful.CompulsiveCheckDetector
import com.orbit.launcher.search.UniversalRoutePlanner
import com.orbit.launcher.smartspace.AudioDeviceNameFormatter
import com.orbit.launcher.smartspace.OrbitNotificationListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests verifying Orbit Launcher's universal Android 13+ phone support:
 * OEM classification, blur tiering, live wallpaper zoom guard, adaptive compact-to-ultra
 * phone metrics, 200dp gesture exclusion cap, cloned profile heuristics, wallpaper label
 * contrast & paletteHash contract, debounced notification listener rebind, universal
 * routing, OEM compulsive-check exemptions, and .orbit.json backup compatibility.
 */
class UniversalAndroidCompatTest {

    @Test
    fun oemCompatProfile_classifiesAllMajorAndroidPhoneManufacturers() {
        assertEquals(OemFamily.SAMSUNG, OemCompatProfile.classifyFamily("samsung", "samsung"))
        assertEquals(OemFamily.XIAOMI, OemCompatProfile.classifyFamily("Xiaomi", "Redmi"))
        assertEquals(OemFamily.XIAOMI, OemCompatProfile.classifyFamily("Xiaomi", "POCO"))
        assertEquals(OemFamily.ONEPLUS_OPPO, OemCompatProfile.classifyFamily("OnePlus", "OnePlus"))
        assertEquals(OemFamily.ONEPLUS_OPPO, OemCompatProfile.classifyFamily("OPPO", "realme"))
        assertEquals(OemFamily.VIVO, OemCompatProfile.classifyFamily("vivo", "iQOO"))
        assertEquals(OemFamily.MOTOROLA, OemCompatProfile.classifyFamily("motorola", "motorola"))
        assertEquals(OemFamily.NOTHING, OemCompatProfile.classifyFamily("Nothing", "Nothing"))
        assertEquals(OemFamily.SONY, OemCompatProfile.classifyFamily("Sony", "Sony"))
        assertEquals(OemFamily.PIXEL, OemCompatProfile.classifyFamily("Google", "google"))
        assertEquals(OemFamily.GENERIC, OemCompatProfile.classifyFamily("Fairphone", "Fairphone"))
    }

    @Test
    fun oemCompatProfile_enforcesBlurTiersZoomOutGuardsAndBatteryGuides() {
        val samsung = OemCompatProfile.resolve(
            manufacturer = "samsung",
            isCrossWindowBlurEnabled = true,
            hasLiveWallpaper = false,
            isThreeButtonNav = false
        )
        assertEquals(BlurCapabilityTier.FULL_HARDWARE_BLUR, samsung.blurTier)
        assertFalse("Samsung One UI should disable third-party wallpaper zoom-out", samsung.allowWallpaperZoomOut)
        assertTrue(samsung.batteryGuide.steps.isNotEmpty())
        assertNotNull("Samsung gesture mode should provide Edge Panel advisory", samsung.gestureAdvisory)

        val xiaomi = OemCompatProfile.resolve(
            manufacturer = "Xiaomi",
            isCrossWindowBlurEnabled = true,
            hasLiveWallpaper = false,
            isThreeButtonNav = false
        )
        assertEquals(BlurCapabilityTier.FROSTED_SCRIM_ONLY, xiaomi.blurTier)
        assertTrue(xiaomi.allowWallpaperZoomOut)
        assertNotNull(xiaomi.gestureAdvisory)

        val xiaomiThreeBtn = OemCompatProfile.resolve(
            manufacturer = "Xiaomi",
            isThreeButtonNav = true
        )
        assertNull("3-button nav should not show gesture advisory", xiaomiThreeBtn.gestureAdvisory)

        val liveWallpaperPixel = OemCompatProfile.resolve(
            manufacturer = "Google",
            hasLiveWallpaper = true
        )
        assertFalse("Live wallpapers must suppress wallpaper zoom-out on all OEMs", liveWallpaperPixel.allowWallpaperZoomOut)

        val lowRam = OemCompatProfile.resolve(
            manufacturer = "motorola",
            isLowRamDevice = true,
            isCrossWindowBlurEnabled = true
        )
        assertEquals(BlurCapabilityTier.PERFORMANCE_LIGHT, lowRam.blurTier)
    }

    @Test
    fun blurCurveMath_respectsBlurStyleAndOemTier() {
        assertTrue(
            BlurCurveMath.resolveHardwareBlurAllowed(
                style = BlurStyle.AUTO,
                blurEnabled = true,
                crossWindowBlurAvailable = true,
                oemTier = BlurCapabilityTier.FULL_HARDWARE_BLUR
            )
        )
        assertFalse(
            BlurCurveMath.resolveHardwareBlurAllowed(
                style = BlurStyle.AUTO,
                blurEnabled = true,
                crossWindowBlurAvailable = true,
                oemTier = BlurCapabilityTier.FROSTED_SCRIM_ONLY
            )
        )
        assertTrue(
            "Explicit HARDWARE override should allow blur when OS supports cross-window blur",
            BlurCurveMath.resolveHardwareBlurAllowed(
                style = BlurStyle.HARDWARE,
                blurEnabled = true,
                crossWindowBlurAvailable = true,
                oemTier = BlurCapabilityTier.FROSTED_SCRIM_ONLY
            )
        )
        assertFalse(
            BlurCurveMath.resolveHardwareBlurAllowed(
                style = BlurStyle.FROSTED_SCRIM,
                blurEnabled = true,
                crossWindowBlurAvailable = true,
                oemTier = BlurCapabilityTier.FULL_HARDWARE_BLUR
            )
        )
        assertFalse(
            BlurCurveMath.resolveHardwareBlurAllowed(
                style = BlurStyle.SOLID,
                blurEnabled = true,
                crossWindowBlurAvailable = true,
                oemTier = BlurCapabilityTier.FULL_HARDWARE_BLUR
            )
        )
        assertFalse(
            BlurCurveMath.resolveHardwareBlurAllowed(
                style = BlurStyle.HARDWARE,
                blurEnabled = false,
                crossWindowBlurAvailable = true,
                oemTier = BlurCapabilityTier.FULL_HARDWARE_BLUR
            )
        )
    }

    @Test
    fun phoneMetricsEngine_adaptsCleanlyAcrossCompactStandardAndUltraPhones() {
        val compact = PhoneMetricsEngine.compute(
            widthDp = 360f,
            heightDp = 700f,
            gridColumns = 4,
            gridRows = 5,
            navBarInsetDp = 48f,
            topCutoutDp = 32f,
            showDockSearchPill = true,
            isThreeButtonNav = true,
            isCurvedEdgeSuspected = false
        )
        assertEquals(PhoneSizeClass.COMPACT, compact.sizeClass)
        assertTrue(compact.isThreeButtonNav)
        assertTrue(compact.iconSizeDp in 44f..54f)
        assertEquals(0f, compact.edgeHandleHorizontalInsetDp, 0.01f)

        val standard = PhoneMetricsEngine.compute(
            widthDp = 412f,
            heightDp = 915f,
            gridColumns = 4,
            gridRows = 4,
            navBarInsetDp = 24f,
            topCutoutDp = 34f,
            showDockSearchPill = true,
            isThreeButtonNav = false,
            isCurvedEdgeSuspected = false
        )
        assertEquals(PhoneSizeClass.STANDARD, standard.sizeClass)
        assertFalse(standard.isThreeButtonNav)
        assertTrue(standard.iconSizeDp >= compact.iconSizeDp)

        val ultra = PhoneMetricsEngine.compute(
            widthDp = 440f,
            heightDp = 960f,
            gridColumns = 5,
            gridRows = 5,
            navBarInsetDp = 24f,
            topCutoutDp = 38f,
            showDockSearchPill = true,
            isThreeButtonNav = false,
            isCurvedEdgeSuspected = true
        )
        assertEquals(PhoneSizeClass.ULTRA, ultra.sizeClass)
        assertTrue(ultra.edgeHandleHorizontalInsetDp > 0f)
        assertTrue(ultra.widgetMinHorizInsetDp > compact.widgetMinHorizInsetDp)

        // Android 200dp system gesture exclusion cap
        val density = 3.0f
        assertEquals(600, PhoneMetricsEngine.clampGestureExclusionHeightPx(900, density))
        assertEquals(240, PhoneMetricsEngine.clampGestureExclusionHeightPx(240, density))
        assertEquals(0, PhoneMetricsEngine.clampGestureExclusionHeightPx(-50, density))
        assertEquals(200f, PhoneMetrics.MAX_SYSTEM_GESTURE_EXCLUSION_DP, 0.01f)
    }

    @Test
    fun cloneProfileHeuristics_detectsOemClonesWhileExcludingKnoxAndWorkProfiles() {
        // Tier 1: API 35+ exact userType
        assertEquals(
            SecondaryProfileMatch.CLONE,
            CloneProfileHeuristics.classifySecondaryProfile(api35UserType = "android.os.usertype.profile.CLONE")
        )
        assertEquals(
            SecondaryProfileMatch.PRIVATE_SPACE,
            CloneProfileHeuristics.classifySecondaryProfile(api35UserType = "android.os.usertype.profile.PRIVATE")
        )
        assertEquals(
            SecondaryProfileMatch.WORK,
            CloneProfileHeuristics.classifySecondaryProfile(api35UserType = "android.os.usertype.profile.MANAGED")
        )

        // Tier 2: API 33-34 UserHandle parsing + heuristics
        assertEquals(95, CloneProfileHeuristics.parseUserId("UserHandle{95}"))
        assertEquals(999, CloneProfileHeuristics.parseUserId("UserHandle{999}"))
        assertNull(CloneProfileHeuristics.parseUserId("invalid"))

        assertEquals(
            SecondaryProfileMatch.CLONE,
            CloneProfileHeuristics.classifySecondaryProfile(userId = 95, baseLabel = "WhatsApp", badgedLabel = "WhatsApp")
        )
        assertEquals(
            SecondaryProfileMatch.CLONE,
            CloneProfileHeuristics.classifySecondaryProfile(userId = 999, baseLabel = "Telegram", badgedLabel = "Dual Telegram")
        )
        assertEquals(
            SecondaryProfileMatch.CLONE,
            CloneProfileHeuristics.classifySecondaryProfile(userId = 12, baseLabel = "Instagram", badgedLabel = "Instagram (Parallel)")
        )

        // Samsung Secure Folder / Knox (150..199) and managed work labels MUST stay excluded from CLONE
        assertEquals(
            SecondaryProfileMatch.WORK,
            CloneProfileHeuristics.classifySecondaryProfile(userId = 150, baseLabel = "WhatsApp", badgedLabel = "WhatsApp")
        )
        assertEquals(
            SecondaryProfileMatch.WORK,
            CloneProfileHeuristics.classifySecondaryProfile(userId = 999, baseLabel = "Slack", badgedLabel = "Work Slack")
        )
        assertEquals(
            SecondaryProfileMatch.WORK,
            CloneProfileHeuristics.classifySecondaryProfile(userId = 999, isManagedProfileFlag = true)
        )
    }

    @Test
    fun wallpaperContrastAndPaletteHash_preserveIconCacheInvariance() {
        assertFalse(
            WallpaperContrastEstimator.resolveDarkText(
                contrastOverride = WallpaperLabelContrast.LIGHT_TEXT,
                systemSupportsDarkText = true,
                primaryColor = 0xFFFFFFFF.toInt(),
                secondaryColor = null,
                tertiaryColor = null
            )
        )
        assertTrue(
            WallpaperContrastEstimator.resolveDarkText(
                contrastOverride = WallpaperLabelContrast.DARK_TEXT,
                systemSupportsDarkText = false,
                primaryColor = 0xFF000000.toInt(),
                secondaryColor = null,
                tertiaryColor = null
            )
        )
        assertTrue(
            "Bright white wallpaper fallback should pick dark text even when OEM omits HINT_SUPPORTS_DARK_TEXT",
            WallpaperContrastEstimator.resolveDarkText(
                contrastOverride = WallpaperLabelContrast.AUTO,
                systemSupportsDarkText = false,
                primaryColor = 0xFFF4F6F8.toInt(),
                secondaryColor = 0xFFEAECEF.toInt(),
                tertiaryColor = null
            )
        )
        assertFalse(
            "Dark wallpaper fallback should keep light text",
            WallpaperContrastEstimator.resolveDarkText(
                contrastOverride = WallpaperLabelContrast.AUTO,
                systemSupportsDarkText = false,
                primaryColor = 0xFF141820.toInt(),
                secondaryColor = 0xFF1D2430.toInt(),
                tertiaryColor = null
            )
        )

        val basePalette = OrbitPalette(
            primary = 0xFFA8C7FA.toInt(),
            onPrimary = 0xFF062E6F.toInt(),
            primaryContainer = 0xFF1B3A6B.toInt(),
            onPrimaryContainer = 0xFFD3E3FD.toInt(),
            surface = 0xFF111318.toInt(),
            surfaceContainerHigh = 0xFF272A31.toInt(),
            surfaceContainerHighest = 0xFF32353C.toInt(),
            onSurface = 0xFFE2E2E9.toInt(),
            onSurfaceVariant = 0xFFC4C6D0.toInt(),
            outlineVariant = 0xFF44474F.toInt(),
            isDarkWallpaperText = false,
            isNightMode = true,
            accentMode = AccentPaletteMode.SYSTEM_DYNAMIC
        )
        // Changing label contrast (isDarkWallpaperText) must NOT invalidate icon cache paletteHash
        assertEquals(
            basePalette.paletteHash,
            basePalette.copy(isDarkWallpaperText = true).paletteHash
        )
        // Changing accentMode MUST change paletteHash so themed icons refresh
        assertNotEquals(
            basePalette.paletteHash,
            basePalette.copy(accentMode = AccentPaletteMode.TERRACOTTA).paletteHash
        )
    }

    @Test
    fun notificationListenerRebind_debouncesRapidHomeResumes() {
        // Disabled or already connected -> never rebind
        assertFalse(OrbitNotificationListener.shouldRequestRebind(false, false, 0L, 100_000L))
        assertFalse(OrbitNotificationListener.shouldRequestRebind(true, true, 0L, 100_000L))

        // First disconnect -> allow rebind
        assertTrue(OrbitNotificationListener.shouldRequestRebind(true, false, 0L, 100_000L))

        // Within 60s window -> debounced
        assertFalse(OrbitNotificationListener.shouldRequestRebind(true, false, 100_000L, 130_000L))
        assertFalse(OrbitNotificationListener.shouldRequestRebind(true, false, 100_000L, 159_999L))

        // At or after 60s -> allow rebind again
        assertTrue(OrbitNotificationListener.shouldRequestRebind(true, false, 100_000L, 160_000L))
    }

    @Test
    fun universalRoutePlanner_andOemExemptions_workAcrossVendors() {
        val chain = UniversalRoutePlanner.buildWeatherPackageChain("org.breezyweather")
        assertEquals("org.breezyweather", chain.first())
        assertTrue(chain.contains("com.sec.android.daemonapp"))
        assertTrue(chain.contains("com.miui.weather2"))
        assertTrue(chain.contains("com.nothing.weather"))
        assertEquals("Duplicates must be removed", chain.size, chain.toSet().size)

        assertEquals(
            "https://duckduckgo.com/?q=orbit+launcher",
            UniversalRoutePlanner.buildWebSearchUrlPure(DockSearchProvider.DUCKDUCKGO, "orbit+launcher")
        )
        assertEquals(
            "https://search.brave.com/search?q=orbit+launcher",
            UniversalRoutePlanner.buildWebSearchUrlPure(DockSearchProvider.BRAVE, "orbit+launcher")
        )
        assertEquals(
            "https://www.startpage.com/do/dsearch?query=orbit+launcher",
            UniversalRoutePlanner.buildWebSearchUrlPure(DockSearchProvider.STARTPAGE, "orbit+launcher")
        )

        // OEM audio wearable token formatter
        assertEquals("Galaxy Buds2 Pro", AudioDeviceNameFormatter.clean("Galaxy Buds2 Pro 4F9A"))
        assertEquals("OnePlus Buds 3", AudioDeviceNameFormatter.clean("OnePlus Buds 3 8C1K"))
        assertEquals("Nothing Ear (2)", AudioDeviceNameFormatter.clean("Nothing Ear (2) 7K2M"))

        // CompulsiveCheckDetector OEM utility exemptions (static + dynamic)
        val detector = CompulsiveCheckDetector()
        val samsungClock = "com.sec.android.app.clockpackage"
        val customDialer = "com.custom.oem.dialer"
        for (i in 0 until 6) {
            val t = i * 20_000L
            detector.recordForeground(
                newPackage = samsungClock,
                nowMs = t,
                enabled = true,
                orbitPackage = "com.orbit.launcher",
                hiddenApps = emptySet(),
                permanentMindfulPackages = emptySet(),
                thresholdChecks = 3,
                dynamicExemptPackages = setOf(customDialer)
            )
            detector.recordForeground(
                newPackage = "com.orbit.launcher",
                nowMs = t + 5_000L,
                enabled = true,
                orbitPackage = "com.orbit.launcher",
                hiddenApps = emptySet(),
                permanentMindfulPackages = emptySet(),
                thresholdChecks = 3,
                dynamicExemptPackages = setOf(customDialer)
            )
            detector.recordForeground(
                newPackage = customDialer,
                nowMs = t + 10_000L,
                enabled = true,
                orbitPackage = "com.orbit.launcher",
                hiddenApps = emptySet(),
                permanentMindfulPackages = emptySet(),
                thresholdChecks = 3,
                dynamicExemptPackages = setOf(customDialer)
            )
            detector.recordForeground(
                newPackage = "com.orbit.launcher",
                nowMs = t + 15_000L,
                enabled = true,
                orbitPackage = "com.orbit.launcher",
                hiddenApps = emptySet(),
                permanentMindfulPackages = emptySet(),
                thresholdChecks = 3,
                dynamicExemptPackages = setOf(customDialer)
            )
        }
        assertNull(detector.activeReason(samsungClock, 200_000L))
        assertNull(detector.activeReason(customDialer, 200_000L))
    }

    @Test
    fun backupRoundTrip_preservesNewUniversalPrefsAndDecodesLegacyJson() {
        val customized = OrbitPrefs(
            dockSearchProvider = DockSearchProvider.DUCKDUCKGO,
            accentPaletteMode = AccentPaletteMode.TERRACOTTA,
            wallpaperLabelContrast = WallpaperLabelContrast.DARK_TEXT,
            blurStyle = BlurStyle.FROSTED_SCRIM,
            hapticIntensity = HapticIntensity.LIGHT,
            preferredWeatherPackage = "org.breezyweather"
        )
        val encoded = OrbitBackupManager.encodeBackup(
            prefs = customized,
            layout = OrbitLayout(),
            notes = emptyList(),
            nowMs = 1760000000000L
        )
        val restored = OrbitBackupManager.decodeBackup(encoded)
        assertNotNull(restored)
        assertEquals(DockSearchProvider.DUCKDUCKGO, restored!!.prefs.dockSearchProvider)
        assertEquals(AccentPaletteMode.TERRACOTTA, restored.prefs.accentPaletteMode)
        assertEquals(WallpaperLabelContrast.DARK_TEXT, restored.prefs.wallpaperLabelContrast)
        assertEquals(BlurStyle.FROSTED_SCRIM, restored.prefs.blurStyle)
        assertEquals(HapticIntensity.LIGHT, restored.prefs.hapticIntensity)
        assertEquals("org.breezyweather", restored.prefs.preferredWeatherPackage)

        // Legacy backup without any of the new universal fields must decode with safe defaults
        val legacyJson = """
            {
              "version": 1,
              "exportedAtMs": 1730000000000,
              "prefs": { "gridColumns": 4, "gridRows": 4 },
              "layout": { "dock": [], "homeItems": [] },
              "notes": []
            }
        """.trimIndent()
        val decodedLegacy = OrbitBackupManager.decodeBackup(legacyJson)
        assertNotNull(decodedLegacy)
        assertEquals(DockSearchProvider.ORBIT_PALETTE, decodedLegacy!!.prefs.dockSearchProvider)
        assertEquals(AccentPaletteMode.SYSTEM_DYNAMIC, decodedLegacy.prefs.accentPaletteMode)
        assertEquals(WallpaperLabelContrast.AUTO, decodedLegacy.prefs.wallpaperLabelContrast)
        assertEquals(BlurStyle.AUTO, decodedLegacy.prefs.blurStyle)
        assertEquals(HapticIntensity.STANDARD, decodedLegacy.prefs.hapticIntensity)
        assertEquals("", decodedLegacy.prefs.preferredWeatherPackage)
    }
}
