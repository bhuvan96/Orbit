package com.orbit.launcher

import com.orbit.launcher.core.BlurCurveMath
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.workspace.OverlayBlurPolicy
import com.orbit.launcher.workspace.OverlayPresence
import com.orbit.launcher.workspace.OverlaySlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayAndBlurArchitectureTest {

    private fun testPalette(isNightMode: Boolean): OrbitPalette = OrbitPalette(
        primary = 0xFF4285F4.toInt(),
        onPrimary = 0xFFFFFFFF.toInt(),
        primaryContainer = 0xFFD2E3FC.toInt(),
        onPrimaryContainer = 0xFF174EA6.toInt(),
        surface = if (isNightMode) 0xFF121316.toInt() else 0xFFF7F8FA.toInt(),
        surfaceContainerHigh = if (isNightMode) 0xFF202226.toInt() else 0xFFEAECEF.toInt(),
        surfaceContainerHighest = if (isNightMode) 0xFF2B2E33.toInt() else 0xFFDFE2E7.toInt(),
        onSurface = if (isNightMode) 0xFFE8EAED.toInt() else 0xFF1F1F1F.toInt(),
        onSurfaceVariant = if (isNightMode) 0xFFC4C7C5.toInt() else 0xFF444746.toInt(),
        outlineVariant = if (isNightMode) 0xFF444746.toInt() else 0xFFC4C7C5.toInt(),
        isDarkWallpaperText = !isNightMode,
        isNightMode = isNightMode
    )

    @Test
    fun blurCurveMath_scalesVisuallyMatchedRadiiAcrossDensities() {
        val densities = listOf(1f, 2f, 2.625f, 3f, 3.5f, 4f)
        for (density in densities) {
            val maxWs = BlurCurveMath.maxWorkspaceRadiusPx(density)
            val maxWin = BlurCurveMath.maxWindowBlurPx(density)

            assertTrue("workspace max radius out of bounds for d=$density: $maxWs", maxWs in 28f..40f)
            assertTrue("window blur max out of bounds for d=$density: $maxWin", maxWin in 88..112)
            // SurfaceFlinger Kawase radius should stay ~2.5x–3.2x Gaussian sigma so wallpaper & icons match.
            val ratio = maxWin.toFloat() / maxWs
            assertTrue("wallpaper/workspace blur ratio mismatch ($ratio) at d=$density", ratio in 2.4f..3.3f)
        }
    }

    @Test
    fun blurCurveMath_handlesZeroThresholdFullSnapAndQuantization() {
        val density = 2.625f
        val maxWs = BlurCurveMath.maxWorkspaceRadiusPx(density)
        val maxWin = BlurCurveMath.maxWindowBlurPx(density)

        assertEquals(0f, BlurCurveMath.computeWorkspaceRadiusPx(0.009f, density), 0.0001f)
        assertEquals(0, BlurCurveMath.computeWindowBlurPx(0.009f, density))

        assertEquals(maxWs, BlurCurveMath.computeWorkspaceRadiusPx(0.995f, density), 0.0001f)
        assertEquals(maxWin, BlurCurveMath.computeWindowBlurPx(0.995f, density))

        // Workspace quantization skips tiny deltas (< 1.5px) but always snaps 0 -> active, active -> 0, and max.
        assertTrue(BlurCurveMath.shouldUpdateWorkspaceRadius(0f, 0.5f, maxWs))
        assertFalse(BlurCurveMath.shouldUpdateWorkspaceRadius(10f, 11f, maxWs))
        assertTrue(BlurCurveMath.shouldUpdateWorkspaceRadius(10f, 11.6f, maxWs))
        assertTrue(BlurCurveMath.shouldUpdateWorkspaceRadius(1f, 0f, maxWs))
        assertFalse(BlurCurveMath.shouldUpdateWorkspaceRadius(0f, 0f, maxWs))
        assertTrue(BlurCurveMath.shouldUpdateWorkspaceRadius(maxWs - 0.5f, maxWs, maxWs))

        // Window blur quantization skips < 6px steps to limit WMS binder IPCs, while snapping 0 -> active, 0, and max.
        assertTrue(BlurCurveMath.shouldUpdateWindowBlur(0, 2, maxWin))
        assertFalse(BlurCurveMath.shouldUpdateWindowBlur(40, 44, maxWin))
        assertTrue(BlurCurveMath.shouldUpdateWindowBlur(40, 46, maxWin))
        assertTrue(BlurCurveMath.shouldUpdateWindowBlur(4, 0, maxWin))
        assertFalse(BlurCurveMath.shouldUpdateWindowBlur(0, 0, maxWin))
        assertTrue(BlurCurveMath.shouldUpdateWindowBlur(maxWin - 2, maxWin, maxWin))

        // Window dim amount stays strictly non-zero while active so Dimmer/SurfaceFlinger composites wallpaper blur.
        assertEquals(0f, BlurCurveMath.computeWindowDimAmount(0.009f), 0.0001f)
        assertTrue(BlurCurveMath.computeWindowDimAmount(0.05f) >= 0.02f)
        assertTrue(BlurCurveMath.computeWindowDimAmount(1f) in 0.06f..0.10f)
    }

    @Test
    fun overlayBlurPolicy_excludesTapToMoveAndPreservesBlurAcrossStackedOverlays() {
        val tapOnly = OverlayPresence(tapToMoveActive = true)
        assertTrue(OverlayBlurPolicy.anyOpen(tapOnly))
        assertFalse(OverlayBlurPolicy.anyBlurringOpen(tapOnly))
        assertEquals(0f, OverlayBlurPolicy.resolveSettledBlurProgress(tapOnly), 0.0001f)

        // Closing Page Manager while App Drawer stays open must keep blur pinned at 1f.
        val stacked = OverlayPresence(drawerOpen = true, pageManagerOpen = true)
        assertEquals(
            1f,
            OverlayBlurPolicy.resolveBlurProgress(
                requestedProgress = 0.2f,
                presence = stacked,
                source = OverlaySlot.PAGE_MANAGER
            ),
            0.0001f
        )

        // Closing App Drawer when only Tap-to-Move is active should smoothly track requested progress.
        val drawerAndTap = OverlayPresence(drawerOpen = true, tapToMoveActive = true)
        assertEquals(
            0.35f,
            OverlayBlurPolicy.resolveBlurProgress(
                requestedProgress = 0.35f,
                presence = drawerAndTap,
                source = OverlaySlot.DRAWER
            ),
            0.0001f
        )

        // Smartspace notification expansion settles at 0.65f (never snapping up to 1f), while full overlays settle at 1f.
        assertEquals(
            OverlayBlurPolicy.SMARTSPACE_NOTIF_BLUR,
            OverlayBlurPolicy.resolveSettledBlurProgress(OverlayPresence(smartspaceNotifOpen = true)),
            0.0001f
        )
        assertEquals(
            1f,
            OverlayBlurPolicy.resolveSettledBlurProgress(OverlayPresence(pageManagerOpen = true)),
            0.0001f
        )
        assertEquals(
            0f,
            OverlayBlurPolicy.resolveSettledBlurProgress(OverlayPresence(anchoredPopupOpen = true)),
            0.0001f
        )
        assertTrue(OverlayBlurPolicy.anyOpen(OverlayPresence(anchoredPopupOpen = true)))
        assertEquals(
            0f,
            OverlayBlurPolicy.resolveSettledBlurProgress(OverlayPresence()),
            0.0001f
        )

        // Stacked dismissal envelope takes max across live animating slots so a faster overlay finishing
        // never drops blur to 0f while a slower overlay is still fading out.
        val slotProgress = FloatArray(OverlaySlot.entries.size)
        slotProgress[OverlaySlot.PALETTE.ordinal] = 0f
        slotProgress[OverlaySlot.DRAWER.ordinal] = 0.45f
        assertEquals(
            0.45f,
            OverlayBlurPolicy.computeEnvelopeBlur(slotProgress, OverlayPresence(), activeSource = OverlaySlot.PALETTE),
            0.0001f
        )
    }

    @Test
    fun backTargetResolver_prioritizesPageManagerAnchoredPopupAndTapToMoveCorrectly() {
        val pageManagerOverDrawerAndPalette = BackNavigationState(
            mindfulOpen = true,
            paletteOpen = true,
            popupWidgetOpen = false,
            folderOpen = false,
            drawerOpen = true,
            feedPageEnabled = false,
            currentPagerItem = 0,
            pageManagerOpen = true
        )
        assertEquals(
            PredictiveBackTarget.PAGE_MANAGER,
            BackTargetResolver.resolve(pageManagerOverDrawerAndPalette)
        )

        val widgetPickerOverPageManager = pageManagerOverDrawerAndPalette.copy(widgetPickerOpen = true)
        assertEquals(
            PredictiveBackTarget.WIDGET_PICKER,
            BackTargetResolver.resolve(widgetPickerOverPageManager)
        )

        val smartspaceNotifOverAll = widgetPickerOverPageManager.copy(smartspaceNotifOpen = true)
        assertEquals(
            PredictiveBackTarget.SMARTSPACE_NOTIF,
            BackTargetResolver.resolve(smartspaceNotifOverAll)
        )

        // Anchored popup / Tap-to-Move on a non-primary page must NOT fall through to PAGER_RETURN.
        val popupOnSecondaryPage = BackNavigationState(
            mindfulOpen = false,
            paletteOpen = false,
            popupWidgetOpen = false,
            folderOpen = false,
            drawerOpen = false,
            feedPageEnabled = false,
            currentPagerItem = 2,
            anchoredPopupOpen = true
        )
        assertEquals(
            PredictiveBackTarget.ANCHORED_POPUP,
            BackTargetResolver.resolve(popupOnSecondaryPage)
        )
        assertEquals(
            PredictiveBackTarget.TAP_TO_MOVE,
            BackTargetResolver.resolve(popupOnSecondaryPage.copy(anchoredPopupOpen = false, tapToMoveActive = true))
        )
    }

    @Test
    fun overlayScrimColor_boostsOpacityWhenBlurIsInactiveAndPreservesSurfaceRgb() {
        for (night in listOf(true, false)) {
            val palette = testPalette(isNightMode = night)
            val expectedRgb = palette.surface and 0x00FFFFFF
            for (style in OrbitUi.OverlayScrimStyle.entries) {
                val withBlur = OrbitUi.overlayScrimColor(palette, style, blurActive = true)
                val withoutBlur = OrbitUi.overlayScrimColor(palette, style, blurActive = false)

                assertEquals(expectedRgb, withBlur and 0x00FFFFFF)
                assertEquals(expectedRgb, withoutBlur and 0x00FFFFFF)

                val alphaWithBlur = (withBlur ushr 24) and 0xFF
                val alphaWithoutBlur = (withoutBlur ushr 24) and 0xFF
                assertTrue(
                    "Expected blur-off alpha ($alphaWithoutBlur) > blur-on alpha ($alphaWithBlur) for $style night=$night",
                    alphaWithoutBlur > alphaWithBlur
                )
            }
        }
    }
}
