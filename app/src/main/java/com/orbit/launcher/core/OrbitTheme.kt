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
    val error: Int = if (isNightMode) 0xFFF2B8B5.toInt() else 0xFFB3261E.toInt(),
    val errorContainer: Int = if (isNightMode) 0xFF8C1D18.toInt() else 0xFFF9DEDC.toInt(),
    val onErrorContainer: Int = if (isNightMode) 0xFFF9DEDC.toInt() else 0xFF410E0B.toInt()
) {
    val paletteHash: Int
        get() = 31 * primaryContainer + onPrimaryContainer
}

object OrbitTheme {

    private data class CacheKey(
        val uiMode: Int,
        val primary: Int,
        val surface: Int,
        val darkWallpaperText: Boolean
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val wallpaperListeners = CopyOnWriteArrayList<() -> Unit>()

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
        val primary = attrColor(context, com.google.android.material.R.attr.colorPrimary, R.color.orbit_seed_primary)
        val surface = attrColor(context, com.google.android.material.R.attr.colorSurface, R.color.orbit_seed_surface)
        val uiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val darkTextOnWallpaper = resolveDarkWallpaperHint(context)

        val key = CacheKey(uiMode, primary, surface, darkTextOnWallpaper)
        val existing = cachedPalette
        if (existing != null && cachedKey == key) {
            return existing
        }

        val onPrimary = attrColor(context, com.google.android.material.R.attr.colorOnPrimary, android.R.color.white)
        val primaryContainer = attrColor(context, com.google.android.material.R.attr.colorPrimaryContainer, R.color.orbit_icon_bg)
        val onPrimaryContainer = attrColor(context, com.google.android.material.R.attr.colorOnPrimaryContainer, R.color.orbit_icon_fg)
        val surfaceHigh = attrColor(context, com.google.android.material.R.attr.colorSurfaceContainerHigh, R.color.orbit_seed_surface)
        val surfaceHighest = attrColor(context, com.google.android.material.R.attr.colorSurfaceContainerHighest, R.color.orbit_seed_surface)
        val onSurface = attrColor(context, com.google.android.material.R.attr.colorOnSurface, android.R.color.white)
        val onSurfaceVariant = attrColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, android.R.color.darker_gray)
        val outlineVariant = attrColor(context, com.google.android.material.R.attr.colorOutlineVariant, android.R.color.darker_gray)

        val night = uiMode == Configuration.UI_MODE_NIGHT_YES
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
        return (colors.colorHints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT) != 0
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
