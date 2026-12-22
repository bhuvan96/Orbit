package com.orbit.launcher.core

import kotlin.math.roundToInt

/**
 * Adaptive phone viewport classes covering compact 360dp phones up to 440dp+ Ultra phones.
 */
enum class PhoneSizeClass {
    COMPACT,
    STANDARD,
    ULTRA
}

/**
 * Computed layout metrics in density-independent pixels (dp) and scaled pixels (sp)
 * for a specific phone viewport, grid configuration, cutout, and navigation bar mode.
 */
data class PhoneMetrics(
    val sizeClass: PhoneSizeClass,
    val widthDp: Float,
    val heightDp: Float,
    val gridColumns: Int,
    val gridRows: Int,
    val isThreeButtonNav: Boolean,
    val iconSizeDp: Float,
    val dockIconSizeDp: Float,
    val cellWidthDp: Float,
    val cellHeightDp: Float,
    val labelTextSp: Float,
    val horizontalPadDp: Float,
    val smartspaceTopPadDp: Float,
    val smartspaceBottomPadDp: Float,
    val bottomReservedDp: Float,
    val widgetTopInsetDp: Float,
    val widgetMinHorizInsetDp: Float,
    val edgeHandleHorizontalInsetDp: Float,
    val edgeHandleMaxExclusionHeightDp: Float = MAX_SYSTEM_GESTURE_EXCLUSION_DP
) {
    companion object {
        /** Android caps system gesture exclusion rects per edge at 200dp. */
        const val MAX_SYSTEM_GESTURE_EXCLUSION_DP = 200f
    }
}

/**
 * Pure-Kotlin phone viewport and grid density engine.
 * Replaces hardcoded 59dp icon sizes, fixed 144dp bottom reservations, and Pixel-tuned spacing
 * with fluid calculations that stay crisp across 360dp compact phones, tall 21:9 devices,
 * 440dp+ Ultra displays, deep camera cutouts, and 3-button vs gesture navigation.
 */
object PhoneMetricsEngine {

    /**
     * Classifies phone width into Compact (< 380dp), Standard (380..424dp), or Ultra (>= 425dp).
     */
    fun classifyWidth(widthDp: Float): PhoneSizeClass = when {
        widthDp < 380f -> PhoneSizeClass.COMPACT
        widthDp >= 425f -> PhoneSizeClass.ULTRA
        else -> PhoneSizeClass.STANDARD
    }

    /**
     * Computes balanced phone layout metrics for the current viewport and grid settings.
     *
     * @param widthDp Available viewport width in dp.
     * @param heightDp Available viewport height in dp.
     * @param gridColumns Configured home grid columns (clamped to 4..6).
     * @param gridRows Configured home grid rows (clamped to 4..6).
     * @param navBarInsetDp Bottom system navigation bar inset in dp (typically ~20-28dp for gesture nav, 44-56dp for 3-button nav).
     * @param topCutoutDp Top status bar / camera cutout inset in dp.
     * @param showDockSearchPill Whether the bottom dock search pill is visible.
     * @param isThreeButtonNav Explicit 3-button nav signal (or inferred if navBarInsetDp >= 40dp).
     * @param isCurvedEdgeSuspected True on OEMs commonly shipping curved-edge phones to keep edge handles comfortably tappable.
     */
    fun compute(
        widthDp: Float,
        heightDp: Float,
        gridColumns: Int = 4,
        gridRows: Int = 5,
        navBarInsetDp: Float = 24f,
        topCutoutDp: Float = 28f,
        showDockSearchPill: Boolean = true,
        isThreeButtonNav: Boolean = navBarInsetDp >= 40f,
        isCurvedEdgeSuspected: Boolean = false
    ): PhoneMetrics {
        val safeW = widthDp.coerceIn(320f, 520f)
        val safeH = heightDp.coerceIn(560f, 1100f)
        val cols = gridColumns.coerceIn(4, 6)
        val rows = gridRows.coerceIn(4, 6)
        val sizeClass = classifyWidth(safeW)
        val effectiveThreeButton = isThreeButtonNav || navBarInsetDp >= 40f

        // Horizontal grid padding scales subtly from compact to ultra displays
        val horizontalPadDp = when (sizeClass) {
            PhoneSizeClass.COMPACT -> if (cols >= 5) 8f else 12f
            PhoneSizeClass.STANDARD -> if (cols >= 5) 10f else 14f
            PhoneSizeClass.ULTRA -> if (cols >= 5) 14f else 18f
        }

        val usableWidthDp = (safeW - horizontalPadDp * 2f).coerceAtLeast(280f)
        val cellWidthDp = usableWidthDp / cols.toFloat()

        // Reserve space for top Smartspace header + bottom dock/search pill + system bars.
        val smartspaceTopPadDp = (topCutoutDp.coerceAtLeast(12f) + when (sizeClass) {
            PhoneSizeClass.COMPACT -> 4f
            PhoneSizeClass.STANDARD -> 8f
            PhoneSizeClass.ULTRA -> 10f
        })
        val smartspaceBottomPadDp = when {
            safeH < 700f -> 6f
            sizeClass == PhoneSizeClass.COMPACT -> 8f
            else -> 12f
        }
        val estimatedSmartspaceHeightDp = if (safeH < 700f) 74f else 86f

        val dockBaseHeightDp = if (showDockSearchPill) {
            if (safeH < 700f) 118f else 132f
        } else {
            if (safeH < 700f) 76f else 84f
        }
        // Give 3-button nav phones slightly tighter internal dock spacing so the grid doesn't crush
        val navCompensationDp = if (effectiveThreeButton) {
            navBarInsetDp.coerceAtLeast(44f) + 6f
        } else {
            navBarInsetDp.coerceAtLeast(16f) + 8f
        }
        val bottomReservedDp = (dockBaseHeightDp + navCompensationDp).coerceIn(104f, 208f)

        val usableGridHeightDp = (safeH - smartspaceTopPadDp - estimatedSmartspaceHeightDp - smartspaceBottomPadDp - bottomReservedDp)
            .coerceAtLeast(rows * 68f)
        val cellHeightDp = (usableGridHeightDp / rows.toFloat()).coerceIn(68f, 128f)

        // Fluid icon size constrained by both cell width and cell height so 5x6 on 360dp never clips labels
        val maxIconByWidth = (cellWidthDp * 0.72f)
        val maxIconByHeight = (cellHeightDp - 24f).coerceAtLeast(42f)
        val targetIconDp = when (sizeClass) {
            PhoneSizeClass.COMPACT -> if (cols >= 5) 48f else 52f
            PhoneSizeClass.STANDARD -> if (cols >= 5) 52f else 58f
            PhoneSizeClass.ULTRA -> if (cols >= 5) 56f else 62f
        }
        val iconSizeDp = minOf(targetIconDp, maxIconByWidth, maxIconByHeight)
            .coerceIn(44f, 64f)
            .roundToInt()
            .toFloat()

        // Dock icon stays balanced relative to home grid icons
        val dockIconSizeDp = when (sizeClass) {
            PhoneSizeClass.COMPACT -> (iconSizeDp - 2f).coerceIn(44f, 54f)
            PhoneSizeClass.STANDARD -> iconSizeDp.coerceIn(48f, 58f)
            PhoneSizeClass.ULTRA -> iconSizeDp.coerceIn(52f, 62f)
        }

        val labelTextSp = when {
            sizeClass == PhoneSizeClass.COMPACT || cols >= 5 || cellHeightDp < 78f -> 11f
            sizeClass == PhoneSizeClass.ULTRA && cols <= 4 -> 12.5f
            else -> 11.5f
        }

        val widgetTopInsetDp = when {
            cellHeightDp < 80f -> 4f
            sizeClass == PhoneSizeClass.ULTRA -> 8f
            else -> 6f
        }
        val widgetMinHorizInsetDp = when (sizeClass) {
            PhoneSizeClass.COMPACT -> 4f
            PhoneSizeClass.STANDARD -> 6f
            PhoneSizeClass.ULTRA -> 8f
        }

        // Curved-edge displays benefit from a small extra inward tap tolerance / margin
        val edgeHandleHorizontalInsetDp = if (isCurvedEdgeSuspected) 3f else 0f

        return PhoneMetrics(
            sizeClass = sizeClass,
            widthDp = safeW,
            heightDp = safeH,
            gridColumns = cols,
            gridRows = rows,
            isThreeButtonNav = effectiveThreeButton,
            iconSizeDp = iconSizeDp,
            dockIconSizeDp = dockIconSizeDp,
            cellWidthDp = cellWidthDp,
            cellHeightDp = cellHeightDp,
            labelTextSp = labelTextSp,
            horizontalPadDp = horizontalPadDp,
            smartspaceTopPadDp = smartspaceTopPadDp,
            smartspaceBottomPadDp = smartspaceBottomPadDp,
            bottomReservedDp = bottomReservedDp,
            widgetTopInsetDp = widgetTopInsetDp,
            widgetMinHorizInsetDp = widgetMinHorizInsetDp,
            edgeHandleHorizontalInsetDp = edgeHandleHorizontalInsetDp
        )
    }

    /**
     * Clamps any Edge Handle gesture exclusion height in pixels to Android's strict 200dp per-edge cap.
     */
    fun clampGestureExclusionHeightPx(rawHeightPx: Int, density: Float): Int {
        val maxPx = (PhoneMetrics.MAX_SYSTEM_GESTURE_EXCLUSION_DP * density.coerceAtLeast(1f)).roundToInt()
        return rawHeightPx.coerceIn(0, maxPx)
    }
}
