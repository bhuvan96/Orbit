package com.orbit.launcher

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.smartspace.OrbitNotificationListener
import kotlin.math.roundToInt

/**
 * Self-contained bottom sheet explaining Android Picture-in-Picture compatibility on third-party
 * launchers and offering direct shortcuts to system PiP, navigation, and Smartspace settings.
 */
internal object SettingsPipGuideSheet {

    fun show(
        context: Context,
        palette: OrbitPalette,
        onReviewSmartspace: () -> Unit
    ) {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val notifGranted = OrbitNotificationListener.isEnabled(context)
        val sheet = OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = context.getString(R.string.pip_guide_title),
            subtitle = context.getString(R.string.pip_guide_subtitle),
            scrollable = true
        ) { dialog, col ->
            val infoCard = TextView(context).apply {
                text = context.getString(R.string.pip_guide_body)
                textSize = 13f
                setLineSpacing(dp(2).toFloat(), 1f)
                setTextColor(palette.onSurfaceVariant)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = GradientDrawable().apply {
                    setColor(palette.surfaceContainerHighest)
                    cornerRadius = dp(18).toFloat()
                }
            }
            col.addView(
                infoCard,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(12)
                }
            )

            fun addHelperAction(
                iconRes: Int,
                title: String,
                subtitle: String,
                chipText: String,
                pos: OrbitUi.SegmentPos,
                onClick: () -> Unit
            ) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    isClickable = true
                    isFocusable = true
                    minimumHeight = dp(56)
                    contentDescription = "$title. $subtitle"
                    setPadding(dp(14), dp(11), dp(14), dp(11))
                    background = OrbitUi.segmentedCard(
                        fillColor = palette.surfaceContainerHighest,
                        pos = pos,
                        largePx = dp(20).toFloat(),
                        smallPx = dp(6).toFloat(),
                        palette = palette
                    )
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticPreset.TAP)
                        dialog.dismiss()
                        onClick()
                    }
                }
                val icon = ImageView(context).apply {
                    setImageDrawable(ContextCompat.getDrawable(context, iconRes))
                    setColorFilter(palette.primary)
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    importantForAccessibility = ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO
                    background = GradientDrawable().apply {
                        setColor(palette.primaryContainer)
                        cornerRadius = dp(12).toFloat()
                    }
                }
                val textCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                }
                val titleTv = TextView(context).apply {
                    text = title
                    textSize = 14.5f
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setTextColor(palette.onSurface)
                }
                val subTv = TextView(context).apply {
                    text = subtitle
                    textSize = 12f
                    setTextColor(palette.onSurfaceVariant)
                }
                textCol.addView(titleTv)
                textCol.addView(subTv)
                val chip = TextView(context).apply {
                    text = chipText
                    textSize = 12f
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setTextColor(palette.onPrimaryContainer)
                    setPadding(dp(11), dp(5), dp(11), dp(5))
                    background = GradientDrawable().apply {
                        setColor(palette.primaryContainer)
                        cornerRadius = dp(12).toFloat()
                    }
                }
                row.addView(icon, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(12) })
                row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(8)
                })
                col.addView(
                    row,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = if (pos == OrbitUi.SegmentPos.BOTTOM) 0 else dp(3)
                    }
                )
            }

            addHelperAction(
                iconRes = R.drawable.ic_video_call,
                title = context.getString(R.string.pip_action_permissions_title),
                subtitle = context.getString(R.string.pip_action_permissions_subtitle),
                chipText = context.getString(R.string.action_open),
                pos = OrbitUi.SegmentPos.TOP
            ) {
                openSystemSettingsWithFallback(
                    context,
                    Intent("android.settings.PICTURE_IN_PICTURE_SETTINGS"),
                    Intent(Settings.ACTION_APPLICATION_SETTINGS),
                    Intent(Settings.ACTION_SETTINGS)
                )
            }

            addHelperAction(
                iconRes = R.drawable.ic_tune,
                title = context.getString(R.string.pip_action_navigation_title),
                subtitle = context.getString(R.string.pip_action_navigation_subtitle),
                chipText = context.getString(R.string.action_open),
                pos = OrbitUi.SegmentPos.MIDDLE
            ) {
                openSystemSettingsWithFallback(
                    context,
                    Intent("com.android.settings.SYSTEM_NAVIGATION_SETTINGS"),
                    Intent("android.settings.GESTURE_NAVIGATION_SETTINGS"),
                    Intent(Settings.ACTION_SETTINGS)
                )
            }

            addHelperAction(
                iconRes = R.drawable.ic_sparkle,
                title = context.getString(
                    if (notifGranted) R.string.pip_action_smartspace_title else R.string.pip_action_notif_title
                ),
                subtitle = context.getString(
                    if (notifGranted) R.string.pip_action_smartspace_subtitle else R.string.pip_action_notif_subtitle
                ),
                chipText = context.getString(if (notifGranted) R.string.action_review else R.string.action_enable),
                pos = OrbitUi.SegmentPos.BOTTOM
            ) {
                if (notifGranted) {
                    onReviewSmartspace()
                } else {
                    openSystemSettingsWithFallback(
                        context,
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
                        Intent(Settings.ACTION_SETTINGS)
                    )
                }
            }
        }
        sheet.show()
    }

    private fun openSystemSettingsWithFallback(context: Context, vararg intents: Intent) {
        for (candidate in intents) {
            val started = runCatching {
                candidate.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(candidate)
                true
            }.getOrDefault(false)
            if (started) return
        }
        Toast.makeText(context, R.string.pip_settings_open_error, Toast.LENGTH_SHORT).show()
    }
}
