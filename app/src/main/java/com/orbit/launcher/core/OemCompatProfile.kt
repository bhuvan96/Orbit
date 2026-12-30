package com.orbit.launcher.core

import android.app.ActivityManager
import android.app.WallpaperManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.UserHandle
import android.view.WindowManager

/**
 * Device-neutral OEM classification and runtime compatibility snapshot.
 *
 * All classification logic lives in pure Kotlin helpers so it can be unit-tested
 * across Samsung One UI, Xiaomi HyperOS/MIUI, OnePlus OxygenOS, Oppo ColorOS,
 * Vivo FuntouchOS/OriginOS, Motorola, Nothing, Sony, Pixel, and Generic Android.
 */
enum class OemFamily(val displayName: String) {
    PIXEL("Google Pixel"),
    SAMSUNG("Samsung One UI"),
    XIAOMI("Xiaomi HyperOS / MIUI"),
    ONEPLUS_OPPO("OnePlus / Oppo"),
    VIVO("Vivo / iQOO"),
    MOTOROLA("Motorola"),
    NOTHING("Nothing OS"),
    SONY("Sony Xperia"),
    GENERIC("Android")
}

enum class BlurCapabilityTier {
    FULL_HARDWARE_BLUR,
    FROSTED_SCRIM_ONLY,
    PERFORMANCE_LIGHT
}

data class OemBatteryGuide(
    val title: String,
    val steps: List<String>,
    val note: String
)

data class OemCompatSnapshot(
    val family: OemFamily,
    val manufacturerLabel: String,
    val blurTier: BlurCapabilityTier,
    val allowWallpaperZoomOut: Boolean,
    val hasLiveWallpaper: Boolean,
    val dynamicColorAvailable: Boolean,
    val isLowRamDevice: Boolean,
    val isCrossWindowBlurEnabled: Boolean,
    val isBatteryUnrestricted: Boolean,
    val hasAmbientSongDetection: Boolean,
    val isThreeButtonNav: Boolean,
    val isCurvedEdgeSuspected: Boolean,
    val batteryGuide: OemBatteryGuide,
    val gestureAdvisory: String?,
    val oemHardwareBlurEligible: Boolean = true
)

/**
 * Pure-Kotlin heuristics for detecting OEM cloned / dual-messenger app user profiles
 * (Samsung Dual Messenger, Xiaomi Dual Apps, OnePlus Parallel Apps, Oppo/Realme App Cloner)
 * without privileged permissions, while strictly excluding managed work profiles and
 * Samsung Secure Folder / Knox containers.
 */
object CloneProfileHeuristics {

    /** Known OEM dual-app user IDs on Android 13–14 before API 35 userType APIs. */
    private val KNOWN_CLONE_USER_IDS = setOf(95, 999)

    /**
     * Samsung Secure Folder / Knox containers typically live in 150..199 or carry Knox/Secure labels.
     */
    private val EXCLUDED_MANAGED_USER_ID_RANGE = 150..199

    private val CLONE_LABEL_KEYWORDS = listOf(
        "dual",
        "clone",
        "cloned",
        "parallel",
        "second",
        "twin",
        "2nd"
    )

    private val MANAGED_WORK_OR_SECURE_KEYWORDS = listOf(
        "work",
        "managed",
        "knox",
        "secure folder",
        "secure",
        "enterprise",
        "corporate",
        "private space"
    )

    /**
     * Extracts the integer Android userId from [UserHandle.toString] (e.g. "UserHandle{999}")
     * or returns null if the format is unrecognized.
     */
    fun parseUserId(userHandleText: String?): Int? {
        if (userHandleText.isNullOrBlank()) return null
        val start = userHandleText.indexOf('{')
        val end = userHandleText.indexOf('}', startIndex = start + 1)
        if (start < 0 || end <= start + 1) return null
        return userHandleText.substring(start + 1, end).trim().toIntOrNull()
    }

    /**
     * Pure-Kotlin classification for secondary profiles (never called for primary user 0).
     *
     * Priority:
     * 1. API 35+ exact `userType` string when available.
     * 2. Explicit Knox / Secure Folder / Managed Work exclusions.
     * 3. Known OEM clone user IDs (95 = Samsung Dual Messenger, 999 = Xiaomi/OnePlus/Oppo/Vivo Dual Apps).
     * 4. Badged label delta / clone keyword hints.
     * 5. Fallback to MANAGED_WORK when a secondary profile is non-clone (e.g., standard Work profile).
     */
    fun classifySecondaryProfile(
        api35UserType: String? = null,
        userId: Int? = null,
        baseLabel: String? = null,
        badgedLabel: String? = null,
        isManagedProfileFlag: Boolean = false
    ): SecondaryProfileMatch {
        if (!api35UserType.isNullOrBlank()) {
            val normalizedType = api35UserType.lowercase()
            return when {
                normalizedType.contains("clone") -> SecondaryProfileMatch.CLONE
                normalizedType.contains("private") -> SecondaryProfileMatch.PRIVATE_SPACE
                normalizedType.contains("managed") || normalizedType.contains("work") ->
                    SecondaryProfileMatch.WORK
                else -> SecondaryProfileMatch.WORK
            }
        }

        if (isManagedProfileFlag) return SecondaryProfileMatch.WORK

        if (userId != null && userId in EXCLUDED_MANAGED_USER_ID_RANGE) {
            return SecondaryProfileMatch.WORK
        }

        val badgeDelta = computeBadgeDelta(baseLabel, badgedLabel).lowercase()
        if (badgeDelta.isNotEmpty() && MANAGED_WORK_OR_SECURE_KEYWORDS.any { badgeDelta.contains(it) }) {
            return if (badgeDelta.contains("private space")) {
                SecondaryProfileMatch.PRIVATE_SPACE
            } else {
                SecondaryProfileMatch.WORK
            }
        }

        if (userId != null && userId in KNOWN_CLONE_USER_IDS) {
            return SecondaryProfileMatch.CLONE
        }

        if (badgeDelta.isNotEmpty() && CLONE_LABEL_KEYWORDS.any { badgeDelta.contains(it) }) {
            return SecondaryProfileMatch.CLONE
        }

        return SecondaryProfileMatch.WORK
    }

    private fun computeBadgeDelta(baseLabel: String?, badgedLabel: String?): String {
        if (badgedLabel.isNullOrBlank()) return ""
        if (baseLabel.isNullOrBlank()) return badgedLabel.trim()
        return badgedLabel.replace(baseLabel, "", ignoreCase = true).trim()
    }
}

enum class SecondaryProfileMatch {
    WORK,
    PRIVATE_SPACE,
    CLONE
}

object OemCompatProfile {

    private const val PIXEL_AMBIENT_PACKAGE = "com.google.android.as"

    /** Pure-Kotlin OEM family classifier for JVM unit testing and runtime snapshots. */
    fun classifyFamily(manufacturer: String?, brand: String? = null): OemFamily {
        val m = (manufacturer ?: "").trim().lowercase()
        val b = (brand ?: "").trim().lowercase()
        val combined = "$m $b"
        return when {
            m == "google" || b == "google" -> OemFamily.PIXEL
            combined.contains("samsung") -> OemFamily.SAMSUNG
            combined.contains("xiaomi") || combined.contains("redmi") || combined.contains("poco") ->
                OemFamily.XIAOMI
            combined.contains("oneplus") || combined.contains("oppo") || combined.contains("realme") ->
                OemFamily.ONEPLUS_OPPO
            combined.contains("vivo") || combined.contains("iqoo") -> OemFamily.VIVO
            combined.contains("motorola") || combined.contains("moto") -> OemFamily.MOTOROLA
            combined.contains("nothing") || combined.contains("cmf") -> OemFamily.NOTHING
            combined.contains("sony") -> OemFamily.SONY
            else -> OemFamily.GENERIC
        }
    }

    /**
     * Pure-Kotlin capability resolver used both at runtime and in unit tests.
     */
    fun resolve(
        manufacturer: String?,
        brand: String? = null,
        isCrossWindowBlurEnabled: Boolean = true,
        isLowRamDevice: Boolean = false,
        dynamicColorAvailable: Boolean = true,
        hasLiveWallpaper: Boolean = false,
        isBatteryUnrestricted: Boolean = false,
        hasAmbientSongDetection: Boolean = false,
        isThreeButtonNav: Boolean = false,
        isCurvedEdgeSuspected: Boolean = false
    ): OemCompatSnapshot {
        val family = classifyFamily(manufacturer, brand)
        val blurTier = when {
            isLowRamDevice -> BlurCapabilityTier.PERFORMANCE_LIGHT
            !isCrossWindowBlurEnabled -> BlurCapabilityTier.FROSTED_SCRIM_ONLY
            // Xiaomi HyperOS / MIUI and Vivo often report blur enabled while throttling
            // SurfaceControl / RenderEffect passes on third-party launchers; prefer smooth frosted scrim
            // by default in Auto mode (user can still pick Hardware Blur in Settings).
            family == OemFamily.XIAOMI || family == OemFamily.VIVO ->
                BlurCapabilityTier.FROSTED_SCRIM_ONLY
            else -> BlurCapabilityTier.FULL_HARDWARE_BLUR
        }

        // Live/video/multipack wallpapers and Samsung One UI wallpaper zoom-out often jitter
        // or snap back when driven by third-party launchers.
        val allowWallpaperZoomOut = !hasLiveWallpaper && family != OemFamily.SAMSUNG

        val oemHardwareBlurEligible =
            !isLowRamDevice && family != OemFamily.XIAOMI && family != OemFamily.VIVO

        val cleanManufacturer = (manufacturer?.trim()?.takeIf { it.isNotEmpty() } ?: family.displayName)
            .replaceFirstChar { it.uppercaseChar() }

        return OemCompatSnapshot(
            family = family,
            manufacturerLabel = cleanManufacturer,
            blurTier = blurTier,
            allowWallpaperZoomOut = allowWallpaperZoomOut,
            hasLiveWallpaper = hasLiveWallpaper,
            dynamicColorAvailable = dynamicColorAvailable,
            isLowRamDevice = isLowRamDevice,
            isCrossWindowBlurEnabled = isCrossWindowBlurEnabled,
            isBatteryUnrestricted = isBatteryUnrestricted,
            hasAmbientSongDetection = hasAmbientSongDetection,
            isThreeButtonNav = isThreeButtonNav,
            isCurvedEdgeSuspected = isCurvedEdgeSuspected,
            batteryGuide = batteryGuideFor(family),
            gestureAdvisory = gestureAdvisoryFor(family, isThreeButtonNav),
            oemHardwareBlurEligible = oemHardwareBlurEligible
        )
    }

    fun batteryGuideFor(family: OemFamily): OemBatteryGuide = when (family) {
        OemFamily.SAMSUNG -> OemBatteryGuide(
            title = "Samsung One UI Battery Setup",
            steps = listOf(
                "Open Orbit App Info below → Battery → select Unrestricted.",
                "In Device Care → Battery → Background usage limits, make sure Orbit is not in Sleeping or Deep sleeping apps."
            ),
            note = "Keeps Smartspace live cards, notification counts, and Edge Panel responsive."
        )
        OemFamily.XIAOMI -> OemBatteryGuide(
            title = "Xiaomi HyperOS / MIUI Background Setup",
            steps = listOf(
                "Open Orbit App Info below → Battery saver → choose No restrictions.",
                "Enable Autostart for Orbit so widgets, Edge Panel, and notifications reconnect after reboot."
            ),
            note = "If third-party gesture navigation resets on HyperOS, you can enable 3-button navigation or lock Orbit in Recents."
        )
        OemFamily.ONEPLUS_OPPO -> OemBatteryGuide(
            title = "OnePlus / Oppo Background Setup",
            steps = listOf(
                "Open Orbit App Info below → Battery usage → enable Allow background activity.",
                "Optional: enable Allow auto-launch so Smartspace updates stay instant."
            ),
            note = "Prevents OxygenOS / ColorOS from pausing Orbit's notification listener overnight."
        )
        OemFamily.VIVO -> OemBatteryGuide(
            title = "Vivo / iQOO Background Setup",
            steps = listOf(
                "Open Orbit App Info below → Battery → select Unrestricted (High background power consumption).",
                "Allow Autostart in iManager if Edge Panel or widgets stop refreshing."
            ),
            note = "Keeps home widgets and Smartspace updates active when switching apps."
        )
        OemFamily.MOTOROLA -> OemBatteryGuide(
            title = "Motorola Battery Setup",
            steps = listOf(
                "Open Orbit App Info below → App battery usage → select Unrestricted.",
                "Verify Orbit is set as your Default Home app so Home gestures stay consistent."
            ),
            note = "Motorola uses near-stock Android behavior with minimal background throttling."
        )
        OemFamily.NOTHING -> OemBatteryGuide(
            title = "Nothing OS Battery Setup",
            steps = listOf(
                "Open Orbit App Info below → App battery usage → select Unrestricted.",
                "Keep Notification Access enabled for Live Media and Smartspace updates."
            ),
            note = "Nothing OS closely follows AOSP launcher and gesture conventions."
        )
        OemFamily.PIXEL -> OemBatteryGuide(
            title = "Pixel Battery Setup",
            steps = listOf(
                "Open Orbit App Info below → App battery usage → select Unrestricted.",
                "Keep Notification Access enabled so Smartspace stays synced with live media and alerts."
            ),
            note = "Prevents background throttling of notification badges and Smartspace updates."
        )
        OemFamily.SONY, OemFamily.GENERIC -> OemBatteryGuide(
            title = "Android Battery Setup",
            steps = listOf(
                "Open Orbit App Info below → Battery → select Unrestricted.",
                "Set Orbit as your Default Home app in System Settings for reliable Home gestures."
            ),
            note = "Helps widgets, notification counts, and Smartspace stay responsive across reboots."
        )
    }

    fun gestureAdvisoryFor(family: OemFamily, isThreeButtonNav: Boolean): String? = when {
        family == OemFamily.XIAOMI && !isThreeButtonNav ->
            "Xiaomi HyperOS / MIUI may restrict full-screen system gestures on third-party launchers on some builds. Orbit works seamlessly with both gesture navigation and 3-button navigation."
        family == OemFamily.SAMSUNG && !isThreeButtonNav ->
            "One UI Edge Panels can overlap Orbit's Edge Handle. If they conflict, adjust Orbit's handle side, vertical position, or curved-edge inset in Edge Panel settings."
        family == OemFamily.ONEPLUS_OPPO && !isThreeButtonNav ->
            "If the Smart Sidebar overlaps Orbit's Edge Handle, shift Orbit's handle vertical position or switch sides in Edge Panel settings."
        else -> null
    }

    private const val SNAPSHOT_CACHE_TTL_MS = 5_000L

    @Volatile
    private var cachedHasAmbientSong: Boolean? = null

    @Volatile
    private var cachedDynamicColorAvailable: Boolean? = null

    @Volatile
    private var cachedSnapshot: OemCompatSnapshot? = null

    @Volatile
    private var cachedSnapshotAtMs: Long = 0L

    @Volatile
    private var cachedSnapshotBuildKey: String? = null

    /** Zero-IPC static heuristic for curved-display OEM devices. */
    fun isCurvedEdgeSuspected(): Boolean {
        val family = classifyFamily(Build.MANUFACTURER, Build.BRAND)
        return family == OemFamily.SAMSUNG ||
            family == OemFamily.ONEPLUS_OPPO ||
            family == OemFamily.XIAOMI ||
            family == OemFamily.VIVO
    }

    fun invalidateCache() {
        cachedHasAmbientSong = null
        cachedDynamicColorAvailable = null
        cachedSnapshot = null
        cachedSnapshotAtMs = 0L
        cachedSnapshotBuildKey = null
    }

    /** Runtime snapshot inspecting the live Android device. Zero dangerous permissions required. */
    fun current(context: Context): OemCompatSnapshot {
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(ActivityManager::class.java)
        val isLowRam = runCatching { am?.isLowRamDevice == true }.getOrDefault(false)
        val now = android.os.SystemClock.elapsedRealtime()
        val buildKey = "${Build.MANUFACTURER}|${Build.BRAND}|${Build.MODEL}|$isLowRam"
        val existing = cachedSnapshot
        if (now > 0L &&
            existing != null &&
            cachedSnapshotBuildKey == buildKey &&
            now - cachedSnapshotAtMs in 0L until SNAPSHOT_CACHE_TTL_MS
        ) {
            return existing
        }

        val wm = appCtx.getSystemService(WindowManager::class.java)
        val crossWindowBlur = runCatching {
            wm?.isCrossWindowBlurEnabled == true
        }.getOrDefault(true)

        val wallpaperMgr = runCatching { WallpaperManager.getInstance(appCtx) }.getOrNull()
        val hasLiveWallpaper = runCatching { wallpaperMgr?.wallpaperInfo != null }.getOrDefault(false)

        val powerMgr = appCtx.getSystemService(PowerManager::class.java)
        val isBatteryUnrestricted = runCatching {
            powerMgr?.isIgnoringBatteryOptimizations(appCtx.packageName) == true
        }.getOrDefault(false)

        val hasAmbientSongDetection = cachedHasAmbientSong ?: run {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appCtx.packageManager.getPackageInfo(
                        PIXEL_AMBIENT_PACKAGE,
                        PackageManager.PackageInfoFlags.of(0)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    appCtx.packageManager.getPackageInfo(PIXEL_AMBIENT_PACKAGE, 0)
                }
                true
            }.getOrDefault(false).also { cachedHasAmbientSong = it }
        }

        val navModeResId = appCtx.resources.getIdentifier("config_navBarInteractionMode", "integer", "android")
        val navMode = if (navModeResId != 0) {
            runCatching { appCtx.resources.getInteger(navModeResId) }.getOrDefault(2)
        } else {
            2
        }
        val isThreeButtonNav = navMode == 0

        val dynamicColorAvailable = cachedDynamicColorAvailable ?: run {
            runCatching {
                appCtx.getColor(android.R.color.system_accent1_500) != 0
            }.getOrDefault(false).also { cachedDynamicColorAvailable = it }
        }

        return resolve(
            manufacturer = Build.MANUFACTURER,
            brand = Build.BRAND,
            isCrossWindowBlurEnabled = crossWindowBlur,
            isLowRamDevice = isLowRam,
            dynamicColorAvailable = dynamicColorAvailable,
            hasLiveWallpaper = hasLiveWallpaper,
            isBatteryUnrestricted = isBatteryUnrestricted,
            hasAmbientSongDetection = hasAmbientSongDetection,
            isThreeButtonNav = isThreeButtonNav,
            isCurvedEdgeSuspected = isCurvedEdgeSuspected()
        ).also {
            cachedSnapshot = it
            cachedSnapshotAtMs = now
            cachedSnapshotBuildKey = buildKey
        }
    }

    fun isCloneProfile(userHandle: UserHandle, baseLabel: String?, badgedLabel: String?, isManaged: Boolean, api35UserType: String? = null): Boolean {
        val uid = CloneProfileHeuristics.parseUserId(userHandle.toString())
        return CloneProfileHeuristics.classifySecondaryProfile(
            api35UserType = api35UserType,
            userId = uid,
            baseLabel = baseLabel,
            badgedLabel = badgedLabel,
            isManagedProfileFlag = isManaged
        ) == SecondaryProfileMatch.CLONE
    }
}
