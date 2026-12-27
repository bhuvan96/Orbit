package com.orbit.launcher.ui

import android.content.Context
import android.view.View
import kotlin.math.roundToInt

/**
 * Shared spacing, corner radius, and layout tokens for Material 3 Expressive screens.
 */
object OrbitSpacing {
    const val XS = 4
    const val SM = 8
    const val MD = 12
    const val LG = 16
    const val XL = 24
    const val MIN_TOUCH_DP = 48
    const val MAX_CONTENT_WIDTH_DP = 600
}

object OrbitRadii {
    const val CARD_OUTER = 22
    const val CARD_INNER = 6
    const val PILL = 24
    const val CHIP = 16
    const val SHEET = 28
}

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

fun Context.dpF(value: Float): Float = value * resources.displayMetrics.density

fun View.dp(value: Int): Int = context.dp(value)

fun View.dpF(value: Float): Float = context.dpF(value)
