package com.orbit.launcher.core

import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import androidx.annotation.AttrRes
import androidx.core.content.ContextCompat
import com.google.android.material.color.MaterialColors
import com.orbit.launcher.R
import java.util.concurrent.CopyOnWriteArrayList

data class OrbitPalette(
    val primary: Int,
    val onPrimary: Int,
    val primaryContainer: Int,
    val onPrimaryContainer: Int,
    val surface: Int,
    val surfaceContainerHigh: Int,
    val surfaceContainerHighest: Int,
    val onSurface: Int,
    val onSurfaceVariant: Int,
    val outlineVariant: Int,
    val isDarkWallpaperText: Boolean,
    val isNightMode: Boolean,
    val accentMode: AccentPaletteMode = AccentPaletteMode.SYSTEM_DYNAMIC,
    val error: Int = if (isNightMode) 0xFFF2B8B5.toInt() else 0xFFB3261E.toInt(),
    val errorContainer: Int = if (isNightMode) 0xFF8C1D18.toInt() else 0xFFF9DEDC.toInt(),
    val onErrorContainer: Int = if (isNightMode) 0xFFF9DEDC.toInt() else 0xFF410E0B.toInt()
) {
    /**
     * Used by IconPipeline as an icon cache key. Includes [accentMode] and tonal container roles
     * so changing Accent Seed updates themed icons, while deliberately EXCLUDING [isDarkWallpaperText]
     * so wallpaper brightness / label contrast changes redraw Home labels without evicting cached icons.
     */
    val paletteHash: Int
        get() = 31 * (31 * primaryContainer + onPrimaryContainer) + accentMode.ordinal
}

/**
 * Pure-Kotlin wallpaper contrast estimator used as a fallback on non-Pixel OEMs where
 * WallpaperColors.HINT_SUPPORTS_DARK_TEXT is missing or unreliable on custom/live wallpapers.
 */
object WallpaperContrastEstimator {

    fun relativeLuminance(argb: Int): Double {
        val r = srgbToLinear(((argb shr 16) and 0xFF) / 255.0)
        val g = srgbToLinear(((argb shr 8) and 0xFF) / 255.0)
        val b = srgbToLinear((argb and 0xFF) / 255.0)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun srgbToLinear(c: Double): Double =
        if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)

    /**
     * Resolves whether Home labels should use dark ink based on user override, system hint,
     * and weighted relative luminance fallback across primary/secondary/tertiary wallpaper swatches.
     */
    fun resolveDarkText(
        contrastOverride: WallpaperLabelContrast,
        systemSupportsDarkText: Boolean,
        primaryColor: Int?,
        secondaryColor: Int? = null,
        tertiaryColor: Int? = null
    ): Boolean = when (contrastOverride) {
        WallpaperLabelContrast.LIGHT_TEXT -> false
        WallpaperLabelContrast.DARK_TEXT -> true
        WallpaperLabelContrast.AUTO -> {
            if (systemSupportsDarkText) {
                true
            } else if (primaryColor == null) {
                false
            } else {
                var weightedSum = relativeLuminance(primaryColor) * 0.60
                var weightTotal = 0.60
                if (secondaryColor != null) {
                    weightedSum += relativeLuminance(secondaryColor) * 0.25
                    weightTotal += 0.25
                }
                if (tertiaryColor != null) {
                    weightedSum += relativeLuminance(tertiaryColor) * 0.15
                    weightTotal += 0.15
                }
                (weightedSum / weightTotal) >= 0.56
            }
        }
    }
}

/**
 * Curated Material 3 Expressive accent seeds so Orbit looks vivid and cohesive on phones
 * without full Material You dynamic color (or whenever the user prefers a signature Orbit theme).
 */
internal object OrbitAccentSeeds {

    data class AccentTokens(
        val primary: Int,
        val onPrimary: Int,
        val primaryContainer: Int,
        val onPrimaryContainer: Int
    )

    fun tokensFor(mode: AccentPaletteMode, isNight: Boolean): AccentTokens? = when (mode) {
        AccentPaletteMode.SYSTEM_DYNAMIC -> null
        AccentPaletteMode.COBALT -> if (isNight) {
            AccentTokens(0xFFA8C7FA.toInt(), 0xFF062E6F.toInt(), 0xFF1B3A6B.toInt(), 0xFFD3E3FD.toInt())
        } else {
            AccentTokens(0xFF1A56DB.toInt(), 0xFFFFFFFF.toInt(), 0xFFD8E4FF.toInt(), 0xFF001B47.toInt())
        }
        AccentPaletteMode.SAGE -> if (isNight) {
            AccentTokens(0xFF9DD4B0.toInt(), 0xFF06381F.toInt(), 0xFF1F4E35.toInt(), 0xFFB9F0CB.toInt())
        } else {
            AccentTokens(0xFF286B47.toInt(), 0xFFFFFFFF.toInt(), 0xFFC5F0D2.toInt(), 0xFF002110.toInt())
        }
        AccentPaletteMode.TERRACOTTA -> if (isNight) {
            AccentTokens(0xFFFFB599.toInt(), 0xFF561F09.toInt(), 0xFF73341A.toInt(), 0xFFFFDBCD.toInt())
        } else {
            AccentTokens(0xFF9C4221.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFDBCD.toInt(), 0xFF3A0E00.toInt())
        }
        AccentPaletteMode.SLATE -> if (isNight) {
            AccentTokens(0xFFBFC8D6.toInt(), 0xFF26303D.toInt(), 0xFF3C4654.toInt(), 0xFFDCE4F2.toInt())
        } else {
            AccentTokens(0xFF475569.toInt(), 0xFFFFFFFF.toInt(), 0xFFDCE4F2.toInt(), 0xFF182230.toInt())
        }
        AccentPaletteMode.AMETHYST -> if (isNight) {
            AccentTokens(0xFFD0BCFF.toInt(), 0xFF381E72.toInt(), 0xFF4F378B.toInt(), 0xFFEADDFF.toInt())
        } else {
            AccentTokens(0xFF6750A4.toInt(), 0xFFFFFFFF.toInt(), 0xFFEADDFF.toInt(), 0xFF21005D.toInt())
        }
    }
}

object OrbitTheme {

    private data class CacheKey(
        val uiMode: Int,
        val primary: Int,
        val surface: Int,
        val darkWallpaperText: Boolean,
        val accentMode: AccentPaletteMode,
        val labelContrast: WallpaperLabelContrast
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val wallpaperListeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    private var activeAccentMode: AccentPaletteMode = AccentPaletteMode.SYSTEM_DYNAMIC

    @Volatile
    private var activeLabelContrast: WallpaperLabelContrast = WallpaperLabelContrast.AUTO

    @Volatile
    private var cachedDarkTextOnWallpaper: Boolean? = null

    @Volatile
    private var cachedKey: CacheKey? = null

    @Volatile
    private var cachedPalette: OrbitPalette? = null

    @Volatile
    private var wallpaperCallbackRegistered = false

    private val wallpaperColorsListener = WallpaperManager.OnColorsChangedListener { colors, which ->
        if ((which and WallpaperManager.FLAG_SYSTEM) != 0) {
            updateDarkWallpaperHint(colors)
            invalidateCache(clearWallpaperHint = false)
            mainHandler.post {
                for (listener in wallpaperListeners) {
                    listener.invoke()
                }
            }
        }
    }

    /**
     * Applies user accent seed and wallpaper label contrast preferences.
     * Returns true if either setting changed and cache was invalidated.
     */
    fun configure(
        accentMode: AccentPaletteMode,
        labelContrast: WallpaperLabelContrast
    ): Boolean {
        val changed = activeAccentMode != accentMode || activeLabelContrast != labelContrast
        activeAccentMode = accentMode
        activeLabelContrast = labelContrast
        if (changed) {
            invalidateCache(clearWallpaperHint = false)
        }
        return changed
    }

    /**
     * Subscribes to live system wallpaper color updates without polling.
     * Returns an unregister handle suitable for Activity.onDestroy().
     */
    fun addWallpaperColorsListener(context: Context, onChanged: () -> Unit): () -> Unit {
        ensureWallpaperListenerRegistered(context)
        wallpaperListeners.add(onChanged)
        return { wallpaperListeners.remove(onChanged) }
    }

    fun invalidateCache(clearWallpaperHint: Boolean = true) {
        cachedKey = null
        cachedPalette = null
        if (clearWallpaperHint) {
            cachedDarkTextOnWallpaper = null
        }
    }

    fun resolve(context: Context): OrbitPalette {
        ensureWallpaperListenerRegistered(context)
        val accentMode = activeAccentMode
        val labelContrast = activeLabelContrast
        val systemPrimary = attrColor(context, com.google.android.material.R.attr.colorPrimary, R.color.orbit_seed_primary)
        val surface = attrColor(context, com.google.android.material.R.attr.colorSurface, R.color.orbit_seed_surface)
        val uiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val night = uiMode == Configuration.UI_MODE_NIGHT_YES
        val darkTextOnWallpaper = when (labelContrast) {
            WallpaperLabelContrast.LIGHT_TEXT -> false
            WallpaperLabelContrast.DARK_TEXT -> true
            WallpaperLabelContrast.AUTO -> resolveDarkWallpaperHint(context)
        }

        val key = CacheKey(uiMode, systemPrimary, surface, darkTextOnWallpaper, accentMode, labelContrast)
        val existing = cachedPalette
        if (existing != null && cachedKey == key) {
            return existing
        }

        val seedTokens = OrbitAccentSeeds.tokensFor(accentMode, night)
        val primary = seedTokens?.primary ?: systemPrimary
        val onPrimary = seedTokens?.onPrimary
            ?: attrColor(context, com.google.android.material.R.attr.colorOnPrimary, android.R.color.white)
        val primaryContainer = seedTokens?.primaryContainer
            ?: attrColor(context, com.google.android.material.R.attr.colorPrimaryContainer, R.color.orbit_icon_bg)
        val onPrimaryContainer = seedTokens?.onPrimaryContainer
            ?: attrColor(context, com.google.android.material.R.attr.colorOnPrimaryContainer, R.color.orbit_icon_fg)
        val surfaceHigh = attrColor(context, com.google.android.material.R.attr.colorSurfaceContainerHigh, R.color.orbit_seed_surface)
        val surfaceHighest = attrColor(context, com.google.android.material.R.attr.colorSurfaceContainerHighest, R.color.orbit_seed_surface)
        val onSurface = attrColor(context, com.google.android.material.R.attr.colorOnSurface, android.R.color.white)
        val onSurfaceVariant = attrColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, android.R.color.darker_gray)
        val outlineVariant = attrColor(context, com.google.android.material.R.attr.colorOutlineVariant, android.R.color.darker_gray)

        val fallbackErrBg = if (night) 0xFF8C1D18.toInt() else 0xFFF9DEDC.toInt()
        val fallbackErrFg = if (night) 0xFFF9DEDC.toInt() else 0xFF410E0B.toInt()
        val errorContainer = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorErrorContainer,
            fallbackErrBg
        )
        val onErrorContainer = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorOnErrorContainer,
            fallbackErrFg
        )

        val palette = OrbitPalette(
            primary = primary,
            onPrimary = onPrimary,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            surface = surface,
            surfaceContainerHigh = surfaceHigh,
            surfaceContainerHighest = surfaceHighest,
            onSurface = onSurface,
            onSurfaceVariant = onSurfaceVariant,
            outlineVariant = outlineVariant,
            isDarkWallpaperText = darkTextOnWallpaper,
            isNightMode = night,
            accentMode = accentMode,
            errorContainer = errorContainer,
            onErrorContainer = onErrorContainer
        )
        cachedKey = key
        cachedPalette = palette
        return palette
    }

    private fun ensureWallpaperListenerRegistered(context: Context) {
        if (wallpaperCallbackRegistered) return
        synchronized(this) {
            if (wallpaperCallbackRegistered) return
            val wm = context.applicationContext.getSystemService(WallpaperManager::class.java) ?: return
            runCatching {
                wm.addOnColorsChangedListener(wallpaperColorsListener, mainHandler)
                wallpaperCallbackRegistered = true
            }
        }
    }

    private fun resolveDarkWallpaperHint(context: Context): Boolean {
        cachedDarkTextOnWallpaper?.let { return it }
        val colors = runCatching {
            val wm = context.applicationContext.getSystemService(WallpaperManager::class.java)
            wm?.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
        }.getOrNull()
        val dark = extractDarkHint(colors)
        cachedDarkTextOnWallpaper = dark
        return dark
    }

    private fun updateDarkWallpaperHint(colors: WallpaperColors?) {
        cachedDarkTextOnWallpaper = extractDarkHint(colors)
    }

    private fun extractDarkHint(colors: WallpaperColors?): Boolean {
        if (colors == null) return false
        val systemHint = (colors.colorHints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT) != 0
        return WallpaperContrastEstimator.resolveDarkText(
            contrastOverride = WallpaperLabelContrast.AUTO,
            systemSupportsDarkText = systemHint,
            primaryColor = colors.primaryColor?.toArgb(),
            secondaryColor = colors.secondaryColor?.toArgb(),
            tertiaryColor = colors.tertiaryColor?.toArgb()
        )
    }

    private fun attrColor(context: Context, @AttrRes attr: Int, fallbackRes: Int): Int {
        val fallback = ContextCompat.getColor(context, fallbackRes)
        return MaterialColors.getColor(context, attr, fallback)
    }

    fun homeLabelColor(palette: OrbitPalette): Int =
        if (palette.isDarkWallpaperText) 0xFF101318.toInt() else Color.WHITE

    fun homeLabelShadowColor(palette: OrbitPalette): Int =
        if (palette.isDarkWallpaperText) 0x55FFFFFF else 0xAA000000.toInt()
}
