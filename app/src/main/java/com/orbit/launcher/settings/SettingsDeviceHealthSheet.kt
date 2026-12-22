package com.orbit.launcher.settings

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.orbit.launcher.R
import com.orbit.launcher.SettingsSystemHelper
import com.orbit.launcher.core.BlurCapabilityTier
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OemCompatProfile
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.ui.OrbitRadii
import com.orbit.launcher.ui.OrbitSpacing
import com.orbit.launcher.ui.dp

/**
 * Zero-permission Device Compatibility & Battery Health diagnostic sheet.
 *
 * Surfaces live OEM compatibility signals (blur tier, battery unrestricted status,
 * Default Home role, Notification Listener live connection) along with OEM-specific
 * 2-step background guides (Samsung One UI, Xiaomi HyperOS/MIUI, OnePlus OxygenOS,
 * Oppo ColorOS, Vivo FuntouchOS, Motorola, Nothing OS, Pixel, and generic Android).
 *
 * Play-policy compliant: reads PowerManager.isIgnoringBatteryOptimizations() passively
 * and navigates users to standard App Info / System Settings without ever requesting
 * REQUEST_IGNORE_BATTERY_OPTIMIZATIONS.
 */
internal object SettingsDeviceHealthSheet {

    fun show(
        context: Context,
        palette: OrbitPalette,
        onRequestDefaultHome: () -> Unit,
        onOpenPipGuide: () -> Unit
    ) {
        val snapshot = OemCompatProfile.current(context)
        val isHome = SettingsSystemHelper.isDefaultHome(context)
        val notifEnabled = OrbitNotificationListener.isEnabled(context)
        val notifConnected = OrbitNotificationListener.isConnected()

        val blurTierLabel = when (snapshot.blurTier) {
            BlurCapabilityTier.FULL_HARDWARE_BLUR -> "Hardware blur"
            BlurCapabilityTier.FROSTED_SCRIM_ONLY -> "Frosted scrim"
            BlurCapabilityTier.PERFORMANCE_LIGHT -> "Light surface"
        }
        val notifStatusLabel = when {
            !notifEnabled -> "Off"
            notifConnected -> "Connected"
            else -> "Reconnecting"
        }

        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = "Device Compatibility & Health",
            subtitle = "${snapshot.family.displayName} • ${snapshot.manufacturerLabel}",
            scrollable = true
        ) { dialog, col ->
            // 1. Live Device Status Summary Card
            val summaryCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
                background = GradientDrawable().apply {
                    setColor(palette.surfaceContainerHighest)
                    cornerRadius = context.dp(OrbitRadii.CARD_OUTER).toFloat()
                }
            }
            fun addStatusLine(label: String, value: String, highlight: Boolean) {
                val line = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, context.dp(4), 0, context.dp(4))
                }
                line.addView(
                    TextView(context).apply {
                        text = label
                        textSize = 13.5f
                        setTextColor(palette.onSurfaceVariant)
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                )
                line.addView(
                    TextView(context).apply {
                        text = value
                        textSize = 13f
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextColor(if (highlight) palette.primary else palette.onSurface)
                    }
                )
                summaryCard.addView(line)
            }

            addStatusLine("Default Home", if (isHome) "Active" else "Not set", highlight = isHome)
            addStatusLine(
                "Battery mode",
                if (snapshot.isBatteryUnrestricted) "Unrestricted" else "System optimized",
                highlight = snapshot.isBatteryUnrestricted
            )
            addStatusLine("Notification bridge", notifStatusLabel, highlight = notifConnected)
            addStatusLine("Surface blur tier", blurTierLabel, highlight = false)
            addStatusLine(
                "Navigation",
                if (snapshot.isThreeButtonNav) "3-Button" else "Gesture Navigation",
                highlight = false
            )

            col.addView(
                summaryCard,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = context.dp(12)
                }
            )

            // 2. OEM-Tailored 2-Step Battery & Background Guide Card
            val guide = snapshot.batteryGuide
            val guideCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
                background = GradientDrawable().apply {
                    setColor(palette.primaryContainer)
                    cornerRadius = context.dp(OrbitRadii.CARD_OUTER).toFloat()
                }
            }
            guideCard.addView(TextView(context).apply {
                text = guide.title
                textSize = 14.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
            })
            guide.steps.forEachIndexed { idx, step ->
                guideCard.addView(TextView(context).apply {
                    text = "${idx + 1}. $step"
                    textSize = 12.8f
                    setLineSpacing(context.dp(2).toFloat(), 1f)
                    setTextColor(palette.onPrimaryContainer)
                    setPadding(0, context.dp(6), 0, 0)
                })
            }
            guideCard.addView(TextView(context).apply {
                text = guide.note
                textSize = 12f
                alpha = 0.85f
                setTextColor(palette.onPrimaryContainer)
                setPadding(0, context.dp(8), 0, 0)
            })
            col.addView(
                guideCard,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = context.dp(10)
                }
            )

            // 3. Optional OEM Gesture / Edge Advisory Card
            val advisory = snapshot.gestureAdvisory
            if (!advisory.isNullOrBlank()) {
                val advisoryCard = TextView(context).apply {
                    text = advisory
                    textSize = 12.5f
                    setLineSpacing(context.dp(2).toFloat(), 1f)
                    setTextColor(palette.onSurfaceVariant)
                    setPadding(context.dp(14), context.dp(11), context.dp(14), context.dp(11))
                    background = GradientDrawable().apply {
                        setColor(palette.surfaceContainerHighest)
                        cornerRadius = context.dp(OrbitRadii.CARD_OUTER).toFloat()
                    }
                }
                col.addView(
                    advisoryCard,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = context.dp(12)
                    }
                )
            }

            // 4. Direct Safe System Settings Shortcuts (Zero Restricted Permissions)
            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_battery,
                    title = "Open Orbit App Info (Battery)",
                    subtitle = if (snapshot.isBatteryUnrestricted) {
                        "Already Unrestricted — review anytime"
                    } else {
                        "Open App Info › Battery › Unrestricted"
                    },
                    pos = OrbitUi.SegmentPos.TOP,
                    tintPrimary = !snapshot.isBatteryUnrestricted,
                    showChevron = true,
                    bottomMarginDp = 2
                ) {
                    OrbitUi.haptic(col, HapticPreset.TAP)
                    dialog.dismiss()
                    openAppDetailsSettings(context)
                }.apply { minimumHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP) }
            )

            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_apps,
                    title = "Default Home App",
                    subtitle = if (isHome) "Orbit is your active Home launcher" else "Set Orbit as Default Home",
                    pos = OrbitUi.SegmentPos.MIDDLE,
                    tintPrimary = !isHome,
                    showChevron = true,
                    bottomMarginDp = 2
                ) {
                    OrbitUi.haptic(col, HapticPreset.TAP)
                    dialog.dismiss()
                    onRequestDefaultHome()
                }.apply { minimumHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP) }
            )

            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_sparkle,
                    title = "Notification Access",
                    subtitle = when {
                        !notifEnabled -> "Enable for Smartspace media, alerts & unread dots"
                        notifConnected -> "Connected and listening locally"
                        else -> "Enabled — toggle off & back on if OEM paused it"
                    },
                    pos = OrbitUi.SegmentPos.MIDDLE,
                    tintPrimary = !notifEnabled || !notifConnected,
                    showChevron = true,
                    bottomMarginDp = 2
                ) {
                    OrbitUi.haptic(col, HapticPreset.TAP)
                    dialog.dismiss()
                    openWithFallback(
                        context,
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
                        Intent(Settings.ACTION_SETTINGS)
                    )
                }.apply { minimumHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP) }
            )

            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_tune,
                    title = "System Navigation Settings",
                    subtitle = "Switch between Gesture Navigation and 3-Button Navigation",
                    pos = OrbitUi.SegmentPos.MIDDLE,
                    showChevron = true,
                    bottomMarginDp = 2
                ) {
                    OrbitUi.haptic(col, HapticPreset.TAP)
                    dialog.dismiss()
                    openWithFallback(
                        context,
                        Intent("com.android.settings.SYSTEM_NAVIGATION_SETTINGS"),
                        Intent("android.settings.GESTURE_NAVIGATION_SETTINGS"),
                        Intent(Settings.ACTION_SETTINGS)
                    )
                }.apply { minimumHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP) }
            )

            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_video_call,
                    title = "Picture-in-Picture & Mini-Players",
                    subtitle = "Review PiP permissions & Smartspace 1-tap quick-resume",
                    pos = OrbitUi.SegmentPos.BOTTOM,
                    showChevron = true,
                    bottomMarginDp = 0
                ) {
                    OrbitUi.haptic(col, HapticPreset.TAP)
                    dialog.dismiss()
                    onOpenPipGuide()
                }.apply { minimumHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP) }
            )
        }.show()
    }

    private fun openAppDetailsSettings(context: Context) {
        val details = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        )
        openWithFallback(context, details, Intent(Settings.ACTION_SETTINGS))
    }

    private fun openWithFallback(context: Context, vararg intents: Intent) {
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
