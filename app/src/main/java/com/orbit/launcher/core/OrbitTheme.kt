package com.orbit.launcher.core

import android.app.WallpaperManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import androidx.annotation.AttrRes
import androidx.core.content.ContextCompat
import com.google.android.material.color.MaterialColors
import com.orbit.launcher.R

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
    val isNightMode: Boolean
) {
    val paletteHash: Int
        get() = 31 * primaryContainer + onPrimaryContainer
}

object OrbitTheme {
    fun resolve(context: Context): OrbitPalette {
        val primary = attrColor(context, com.google.android.material.R.attr.colorPrimary, R.color.orbit_seed_primary)
        val onPrimary = attrColor(context, com.google.android.material.R.attr.colorOnPrimary, android.R.color.white)
        val primaryContainer = attrColor(context, com.google.android.material.R.attr.colorPrimaryContainer, R.color.orbit_icon_bg)
        val onPrimaryContainer = attrColor(context, com.google.android.material.R.attr.colorOnPrimaryContainer, R.color.orbit_icon_fg)
        val surface = attrColor(context, com.google.android.material.R.attr.colorSurface, R.color.orbit_seed_surface)
        val surfaceHigh = attrColor(context, com.google.android.material.R.attr.colorSurfaceContainerHigh, R.color.orbit_seed_surface)
        val surfaceHighest = attrColor(context, com.google.android.material.R.attr.colorSurfaceContainerHighest, R.color.orbit_seed_surface)
        val onSurface = attrColor(context, com.google.android.material.R.attr.colorOnSurface, android.R.color.white)
        val onSurfaceVariant = attrColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, android.R.color.darker_gray)
        val outlineVariant = attrColor(context, com.google.android.material.R.attr.colorOutlineVariant, android.R.color.darker_gray)

        val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        val darkTextOnWallpaper = runCatching {
            val wm = context.getSystemService(WallpaperManager::class.java)
            val colors = wm?.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
            if (colors != null) {
                (colors.colorHints and android.app.WallpaperColors.HINT_SUPPORTS_DARK_TEXT) != 0
            } else false
        }.getOrDefault(false)

        return OrbitPalette(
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
            isNightMode = night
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
