package com.orbit.launcher.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.orbit.launcher.R
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.PlatformCapabilities

/**
 * Shared rounded Material 3 Expressive BottomSheetDialog builders, rows, quick tiles,
 * and plain-English permission disclosures.
 */
object OrbitSheets {

    fun createBottomSheet(
        context: Context,
        palette: OrbitPalette,
        title: String,
        subtitle: String? = null,
        scrollable: Boolean = true,
        build: (BottomSheetDialog, LinearLayout) -> Unit
    ): BottomSheetDialog {
        val dialog = BottomSheetDialog(context)
        val sheetRadius = context.dp(OrbitRadii.SHEET).toFloat()
        val sheetBlurSupported =
            OrbitFeedback.blurEnabled && PlatformCapabilities.isCrossWindowBlurSupported(context)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(10), context.dp(16), context.dp(18))
            background = GradientDrawable().apply {
                cornerRadius = sheetRadius
                setColor(OrbitSurfaces.frostedSurfaceFill(palette, elevated = false, blurActive = sheetBlurSupported))
                setStroke(context.dp(1), OrbitSurfaces.frostedStrokeColor(palette))
            }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }

        val handle = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = context.dp(2).toFloat()
                setColor((0x66 shl 24) or (palette.onSurfaceVariant and 0x00FFFFFF))
            }
        }
        root.addView(
            handle,
            LinearLayout.LayoutParams(context.dp(36), context.dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = context.dp(14)
            }
        )

        val titleView = TextView(context).apply {
            text = title
            textSize = 20f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
            setPadding(context.dp(4), 0, context.dp(4), if (subtitle.isNullOrBlank()) context.dp(12) else context.dp(2))
        }
        root.addView(titleView)

        if (!subtitle.isNullOrBlank()) {
            val subView = TextView(context).apply {
                text = subtitle
                textSize = 13f
                setTextColor(palette.onSurfaceVariant)
                setPadding(context.dp(4), 0, context.dp(4), context.dp(12))
            }
            root.addView(subView)
        }

        val contentCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        build(dialog, contentCol)

        if (scrollable) {
            val scroll = NestedScrollView(context).apply {
                overScrollMode = View.OVER_SCROLL_NEVER
                isVerticalScrollBarEnabled = false
                addView(
                    contentCol,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }
            root.addView(
                scroll,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        } else {
            root.addView(
                contentCol,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        val sheetHost = FrameLayout(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(context.dp(4), 0, context.dp(4), context.dp(6))
            clipChildren = false
            clipToPadding = false
            addView(
                root,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        dialog.setOnShowListener {
            dialog.window?.let { win ->
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    @Suppress("DEPRECATION")
                    win.navigationBarColor = Color.TRANSPARENT
                }
                win.isNavigationBarContrastEnforced = false
            }
            dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.let { sheet ->
                sheet.background = null
                if (sheet is ViewGroup) {
                    sheet.clipChildren = false
                    sheet.clipToPadding = false
                }
                val maxWidthPx = context.dp(OrbitSpacing.MAX_CONTENT_WIDTH_DP)
                if (sheet.width > maxWidthPx) {
                    val lp = sheet.layoutParams
                    lp.width = maxWidthPx
                    if (lp is CoordinatorLayout.LayoutParams) {
                        lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    }
                    sheet.layoutParams = lp
                }
            }
            PlatformCapabilities.applyWindowBlurBehind(
                context = context,
                window = dialog.window,
                blurRadiusPx = 76,
                dimAmount = 0.24f,
                enabled = OrbitFeedback.blurEnabled
            )
            dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
            dialog.behavior.skipCollapsed = true
        }
        dialog.setContentView(sheetHost)
        return dialog
    }

    fun sheetActionRow(
        context: Context,
        palette: OrbitPalette,
        iconRes: Int,
        title: String,
        subtitle: String? = null,
        pos: OrbitUi.SegmentPos = OrbitUi.SegmentPos.SINGLE,
        tintPrimary: Boolean = false,
        showChevron: Boolean = false,
        bottomMarginDp: Int = 2,
        onClick: () -> Unit
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
            background = OrbitSurfaces.segmentedCard(
                fillColor = palette.surfaceContainerHighest,
                pos = pos,
                largePx = context.dp(20).toFloat(),
                smallPx = context.dp(OrbitRadii.CARD_INNER).toFloat(),
                palette = palette
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = context.dp(bottomMarginDp)
            }
            setOnClickListener { onClick() }
        }

        val badgeBg = if (tintPrimary) palette.primaryContainer else palette.surface
        val badgeFg = if (tintPrimary) palette.onPrimaryContainer else palette.primary

        val badge = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(badgeBg)
            }
        }
        val icon = ImageView(context).apply {
            setImageDrawable(ContextCompat.getDrawable(context, iconRes))
            setColorFilter(badgeFg)
        }
        badge.addView(icon, FrameLayout.LayoutParams(context.dp(20), context.dp(20), Gravity.CENTER))
        row.addView(
            badge,
            LinearLayout.LayoutParams(context.dp(38), context.dp(38)).apply { marginEnd = context.dp(12) }
        )

        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val titleTv = TextView(context).apply {
            text = title
            textSize = 15f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        }
        col.addView(titleTv)

        if (!subtitle.isNullOrBlank()) {
            val subTv = TextView(context).apply {
                text = subtitle
                textSize = 12.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(palette.onSurfaceVariant)
            }
            col.addView(subTv)
        }
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        if (showChevron) {
            val chevron = ImageView(context).apply {
                setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_chevron_right))
                setColorFilter(palette.onSurfaceVariant)
            }
            row.addView(chevron, LinearLayout.LayoutParams(context.dp(18), context.dp(18)).apply { marginStart = context.dp(8) })
        }

        return row
    }

    fun sheetQuickTile(
        context: Context,
        palette: OrbitPalette,
        iconRes: Int,
        title: String,
        subtitle: String,
        accent: Boolean = false,
        onClick: () -> Unit
    ): LinearLayout {
        val tileBg = if (accent) palette.primaryContainer else palette.surfaceContainerHighest
        val titleColor = if (accent) palette.onPrimaryContainer else palette.onSurface
        val subColor = if (accent) palette.onPrimaryContainer else palette.onSurfaceVariant
        val iconCircleBg = if (accent) palette.primary else palette.surface
        val iconColor = if (accent) palette.onPrimary else palette.primary

        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = OrbitSurfaces.rippleCard(tileBg, dp(20).toFloat(), palette)
            setOnClickListener { onClick() }

            val badge = FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(iconCircleBg)
                }
            }
            val icon = ImageView(context).apply {
                setImageDrawable(ContextCompat.getDrawable(context, iconRes))
                setColorFilter(iconColor)
            }
            badge.addView(icon, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
            addView(badge, LinearLayout.LayoutParams(dp(36), dp(36)).apply { bottomMargin = dp(10) })

            val titleTv = TextView(context).apply {
                text = title
                textSize = 14.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(titleColor)
            }
            val subTv = TextView(context).apply {
                text = subtitle
                textSize = 12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                alpha = if (accent) 0.85f else 1f
                setTextColor(subColor)
            }
            addView(titleTv)
            addView(subTv)
        }
    }
}

/**
 * Plain-English specification for a Prominent Permission Disclosure sheet.
 */
data class PermissionDisclosureSpec(
    val iconRes: Int,
    val title: String,
    val whatItEnables: String,
    val privacyGuarantee: String,
    val ifDeclined: String,
    val continueLabel: String = "Continue"
)

/**
 * Shared bottom sheet that clearly explains what an optional system permission does,
 * confirms on-device privacy, and notes fallback behavior before opening Android prompts.
 */
object PermissionDisclosureSheet {

    fun show(
        context: Context,
        palette: OrbitPalette,
        spec: PermissionDisclosureSpec,
        onContinue: () -> Unit
    ) {
        val dialog = OrbitSheets.createBottomSheet(
            context = context,
            palette = palette,
            title = spec.title,
            subtitle = context.getString(R.string.common_optional_system_permission_you_stay_in_full),
            scrollable = true
        ) { sheet, col ->
            val sections = listOf(
                Triple(spec.iconRes, "What it enables", spec.whatItEnables),
                Triple(R.drawable.ic_shield, "Privacy & On-Device", spec.privacyGuarantee),
                Triple(R.drawable.ic_info, "If you decline", spec.ifDeclined)
            )

            sections.forEachIndexed { idx, (iconRes, heading, body) ->
                val pos = OrbitUi.SegmentPos.forIndex(idx, sections.size)
                val card = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.TOP
                    setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
                    background = OrbitSurfaces.segmentedCard(
                        fillColor = palette.surfaceContainerHighest,
                        pos = pos,
                        largePx = context.dp(OrbitRadii.CARD_OUTER).toFloat(),
                        smallPx = context.dp(OrbitRadii.CARD_INNER).toFloat(),
                        palette = palette
                    )
                }
                val icon = ImageView(context).apply {
                    setImageDrawable(ContextCompat.getDrawable(context, iconRes))
                    setColorFilter(palette.primary)
                }
                val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                textCol.addView(TextView(context).apply {
                    text = heading
                    textSize = 13.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.onSurface)
                })
                textCol.addView(TextView(context).apply {
                    text = body
                    textSize = 12.5f
                    setTextColor(palette.onSurfaceVariant)
                    setPadding(0, context.dp(2), 0, 0)
                })
                card.addView(icon, LinearLayout.LayoutParams(context.dp(20), context.dp(20)).apply {
                    marginEnd = context.dp(12)
                    topMargin = context.dp(2)
                })
                card.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                col.addView(
                    card,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = if (idx == sections.lastIndex) context.dp(14) else context.dp(2)
                    }
                )
            }

            val buttonRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val cancelBtn = TextView(context).apply {
                text = context.getString(R.string.common_not_now)
                textSize = 14f
                gravity = Gravity.CENTER
                minHeight = dp(OrbitSpacing.MIN_TOUCH_DP)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurfaceVariant)
                background = OrbitSurfaces.rippleCard(
                    fillColor = palette.surfaceContainerHighest,
                    radiusPx = dp(OrbitRadii.PILL).toFloat(),
                    palette = palette
                )
                setPadding(dp(14), dp(12), dp(14), dp(12))
                setOnClickListener {
                    OrbitFeedback.haptic(this, HapticPreset.TAP)
                    sheet.dismiss()
                }
            }

            val continueBtn = TextView(context).apply {
                text = spec.continueLabel
                textSize = 14f
                gravity = Gravity.CENTER
                minHeight = dp(OrbitSpacing.MIN_TOUCH_DP)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
                background = OrbitSurfaces.rippleCard(
                    fillColor = palette.primaryContainer,
                    radiusPx = dp(OrbitRadii.PILL).toFloat(),
                    palette = palette
                )
                setPadding(dp(14), dp(12), dp(14), dp(12))
                setOnClickListener {
                    OrbitFeedback.haptic(this, HapticPreset.TAP)
                    sheet.dismiss()
                    onContinue()
                }
            }

            buttonRow.addView(
                cancelBtn,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = context.dp(8)
                }
            )
            buttonRow.addView(
                continueBtn,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f)
            )
            col.addView(buttonRow)
        }
        dialog.show()
    }
}
