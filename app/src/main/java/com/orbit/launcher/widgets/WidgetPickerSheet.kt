package com.orbit.launcher.widgets

import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.RemoteViews
import kotlin.math.roundToInt

/**
 * Shared AppWidget preview rendering & cell-span utilities used by [WidgetPickerOverlay]
 * and [LauncherWidgetCoordinator].
 */
object WidgetPickerSheet {

    fun computeGridSpan(info: AppWidgetProviderInfo): Pair<Int, Int> {
        val cols = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.targetCellWidth > 0) {
            info.targetCellWidth.coerceIn(1, 5)
        } else {
            ((info.minWidth + 30) / 70f).roundToInt().coerceIn(1, 5)
        }
        val rows = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.targetCellHeight > 0) {
            info.targetCellHeight.coerceIn(1, 5)
        } else {
            ((info.minHeight + 30) / 70f).roundToInt().coerceIn(1, 5)
        }
        return cols to rows
    }

    fun renderPreviewBitmap(
        context: Context,
        info: AppWidgetProviderInfo,
        widthPx: Int = dp(context, 220),
        heightPx: Int = dp(context, 140)
    ): Bitmap? {
        return runCatching {
            val stage = FrameLayout(context)
            populateVisualPreview(context, stage, info)
            val wSpec = View.MeasureSpec.makeMeasureSpec(widthPx.coerceAtLeast(64), View.MeasureSpec.EXACTLY)
            val hSpec = View.MeasureSpec.makeMeasureSpec(heightPx.coerceAtLeast(64), View.MeasureSpec.EXACTLY)
            stage.measure(wSpec, hSpec)
            stage.layout(0, 0, stage.measuredWidth, stage.measuredHeight)
            val bmp = Bitmap.createBitmap(stage.measuredWidth, stage.measuredHeight, Bitmap.Config.ARGB_8888)
            stage.draw(Canvas(bmp))
            bmp
        }.getOrNull()
    }

    fun populateVisualPreview(
        context: Context,
        stage: FrameLayout,
        info: AppWidgetProviderInfo
    ) {
        stage.removeAllViews()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.previewLayout != 0) {
            val inflated = runCatching {
                RemoteViews(info.provider.packageName, info.previewLayout)
                    .apply(context.applicationContext, stage)
            }.getOrNull()
            if (inflated != null) {
                disableInteractionRecursively(inflated)
                stage.addView(
                    inflated,
                    FrameLayout.LayoutParams(LayoutParamsMatch, LayoutParamsMatch, Gravity.CENTER)
                )
                return
            }
        }

        val density = context.resources.displayMetrics.densityDpi
        val previewDrawable = runCatching {
            info.loadPreviewImage(context, density) ?: info.loadIcon(context, density)
        }.getOrNull()
        val img = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(previewDrawable)
        }
        stage.addView(img, FrameLayout.LayoutParams(LayoutParamsMatch, LayoutParamsMatch, Gravity.CENTER))
    }

    private fun disableInteractionRecursively(view: View) {
        view.isClickable = false
        view.isFocusable = false
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                disableInteractionRecursively(view.getChildAt(i))
            }
        }
    }

    private const val LayoutParamsMatch = ViewGroup.LayoutParams.MATCH_PARENT
    private fun dp(context: Context, v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()
}
