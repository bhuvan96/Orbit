package com.orbit.launcher.keepactive

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.orbit.launcher.OrbitAccessibilityService
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp

/**
 * Compact Orbit bottom sheet to configure and launch a Pocket-Safe Keep-Active session
 * for any app (e.g., Webex, Teams, Slack).
 */
object KeepActiveLaunchSheet {

    fun show(
        context: Context,
        entry: AppEntry,
        store: OrbitStore
    ) {
        val palette = OrbitTheme.resolve(context)
        val initialPrefs: OrbitPrefs = store.prefs.value

        var selectedMinutes = initialPrefs.keepActiveDefaultMinutes.takeIf { it in listOf(10, 15, 30, 60) } ?: 15
        var pocketShield = initialPrefs.keepActivePocketShield
        var microScroll = initialPrefs.keepActiveMicroScroll
        var lockOnFinish = initialPrefs.keepActiveLockOnFinish
        val pulseInterval = initialPrefs.keepActivePulseIntervalMinutes.coerceIn(1, 4)

        val hasOverlayPerm = Settings.canDrawOverlays(context)
        val hasAccPerm = OrbitAccessibilityService.isEnabled(context)

        val sheetDialog = OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = "Keep ${entry.label} Active",
            subtitle = context.getString(R.string.ws_stays_active_on_schedule_then_returns_home_a)
        ) { sheet, col ->
            // Duration chips row
            val durLabel = TextView(context).apply {
                text = context.getString(R.string.ws_duration)
                textSize = 11f
                letterSpacing = 0.08f
                setTextColor(palette.primary)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(context.dp(4), 0, context.dp(4), context.dp(8))
            }
            col.addView(durLabel)

            val chipRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            val durations = listOf(10, 15, 30, 60)
            val chipViews = ArrayList<TextView>(durations.size)

            fun styleChips() {
                durations.forEachIndexed { idx, mins ->
                    val tv = chipViews[idx]
                    val active = mins == selectedMinutes
                    tv.background = OrbitUi.rippleCard(
                        fillColor = if (active) palette.primaryContainer else palette.surfaceContainerHighest,
                        radiusPx = context.dp(16).toFloat(),
                        palette = palette
                    )
                    tv.setTextColor(if (active) palette.onPrimaryContainer else palette.onSurfaceVariant)
                }
            }

            durations.forEachIndexed { idx, mins ->
                val chip = TextView(context).apply {
                    text = "${mins}m"
                    textSize = 13.5f
                    gravity = Gravity.CENTER
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setPadding(context.dp(8), context.dp(11), context.dp(8), context.dp(11))
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticPreset.TICK)
                        selectedMinutes = mins
                        styleChips()
                    }
                }
                chipViews += chip
                chipRow.addView(chip, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < durations.lastIndex) marginEnd = context.dp(8)
                })
            }
            styleChips()
            col.addView(chipRow, LinearLayout.LayoutParams(LayoutParamsMatch, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(14)
            })

            // Toggle helper rows
            lateinit var shieldRow: LinearLayout
            lateinit var pulseRow: LinearLayout
            lateinit var lockRow: LinearLayout

            fun buildToggleRow(
                title: String,
                subtitle: String,
                checked: Boolean,
                pos: OrbitUi.SegmentPos,
                onTap: () -> Unit
            ): LinearLayout {
                val pillText = if (checked) "ON" else "OFF"
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
                    background = OrbitUi.segmentedCard(
                        fillColor = palette.surfaceContainerHigh,
                        pos = pos,
                        largePx = context.dp(20).toFloat(),
                        smallPx = context.dp(6).toFloat(),
                        palette = palette
                    )
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticPreset.TICK)
                        onTap()
                    }
                }
                val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                textCol.addView(TextView(context).apply {
                    text = title
                    textSize = 14f
                    setTextColor(palette.onSurface)
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                })
                textCol.addView(TextView(context).apply {
                    text = subtitle
                    textSize = 12f
                    setTextColor(palette.onSurfaceVariant)
                })
                val badge = TextView(context).apply {
                    text = pillText
                    textSize = 11.5f
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setPadding(context.dp(10), context.dp(5), context.dp(10), context.dp(5))
                    background = OrbitUi.rippleCard(
                        fillColor = if (checked) palette.primaryContainer else palette.surfaceContainerHighest,
                        radiusPx = context.dp(12).toFloat(),
                        palette = palette
                    )
                    setTextColor(if (checked) palette.onPrimaryContainer else palette.onSurfaceVariant)
                }
                row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = context.dp(10)
                })
                row.addView(badge)
                return row
            }

            val togglesHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

            fun renderToggles() {
                togglesHost.removeAllViews()
                val overlayNow = Settings.canDrawOverlays(context)
                val accNow = OrbitAccessibilityService.isEnabled(context)

                val shieldSub = when {
                    !pocketShield -> "Off — screen stays dimmed without touch shield"
                    overlayNow -> "OLED black touch-blocker • safe in pocket"
                    else -> "Tap to grant Display Over Other Apps permission"
                }
                shieldRow = buildToggleRow(
                    title = context.getString(R.string.settings_pocket_touch_lock_shield),
                    subtitle = shieldSub,
                    checked = pocketShield && overlayNow,
                    pos = OrbitUi.SegmentPos.TOP
                ) {
                    if (!Settings.canDrawOverlays(context)) {
                        runCatching {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}")
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                        Toast.makeText(context, R.string.ws_allow_orbit_overlay_then_tap_start, Toast.LENGTH_LONG).show()
                        pocketShield = true
                    } else {
                        pocketShield = !pocketShield
                    }
                    renderToggles()
                }
                togglesHost.addView(shieldRow, LinearLayout.LayoutParams(LayoutParamsMatch, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = context.dp(2)
                })

                val pulseSub = when {
                    !microScroll -> "Off — screen awake only"
                    accNow -> "Tiny scroll every ${pulseInterval}m • keeps chat list active"
                    else -> "Enable Orbit Accessibility for gentle scroll pulses"
                }
                pulseRow = buildToggleRow(
                    title = context.getString(R.string.ws_gentle_activity_pulse),
                    subtitle = pulseSub,
                    checked = microScroll && accNow,
                    pos = OrbitUi.SegmentPos.MIDDLE
                ) {
                    if (!OrbitAccessibilityService.isEnabled(context)) {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                        Toast.makeText(context, R.string.ws_enable_orbit_accessibility_for_micro_scroll, Toast.LENGTH_LONG).show()
                        microScroll = true
                    } else {
                        microScroll = !microScroll
                    }
                    renderToggles()
                }
                togglesHost.addView(pulseRow, LinearLayout.LayoutParams(LayoutParamsMatch, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = context.dp(2)
                })

                val lockSub = if (lockOnFinish) {
                    if (accNow) "Returns Home & locks screen safely at 0:00"
                    else "Returns Home at 0:00 (Accessibility needed to lock)"
                } else {
                    "Returns Home at 0:00 without locking"
                }
                lockRow = buildToggleRow(
                    title = context.getString(R.string.ws_lock_screen_when_done),
                    subtitle = lockSub,
                    checked = lockOnFinish,
                    pos = OrbitUi.SegmentPos.BOTTOM
                ) {
                    lockOnFinish = !lockOnFinish
                    renderToggles()
                }
                togglesHost.addView(lockRow)
            }

            renderToggles()
            col.addView(togglesHost, LinearLayout.LayoutParams(LayoutParamsMatch, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(10)
            })

            val tipText = TextView(context).apply {
                text = "Tip: Leave ${entry.label} on its main chat list for safe micro-scrolling. Auto-pauses for incoming calls or app switches."
                textSize = 11.5f
                setTextColor(palette.onSurfaceVariant)
                setPadding(context.dp(4), 0, context.dp(4), context.dp(14))
            }
            col.addView(tipText)

            val startBtn = TextView(context).apply {
                text = "Start ${selectedMinutes}m Keep-Active"
                textSize = 15f
                gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
                background = OrbitUi.rippleCard(palette.primaryContainer, context.dp(18).toFloat(), palette)
                setTextColor(palette.onPrimaryContainer)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.CONFIRM)
                    val effectiveShield = pocketShield && Settings.canDrawOverlays(context)
                    val effectivePulse = microScroll && OrbitAccessibilityService.isEnabled(context)
                    store.updatePrefs {
                        it.copy(
                            keepActiveDefaultMinutes = selectedMinutes,
                            keepActivePocketShield = pocketShield,
                            keepActiveMicroScroll = microScroll,
                            keepActiveLockOnFinish = lockOnFinish
                        )
                    }
                    sheet.dismiss()
                    val started = KeepActiveService.start(
                        context = context,
                        packageName = entry.key.packageName,
                        appLabel = entry.label,
                        userSerial = entry.key.userSerial,
                        durationMinutes = selectedMinutes,
                        pulseIntervalMinutes = pulseInterval,
                        pocketShield = effectiveShield,
                        microScroll = effectivePulse,
                        lockOnFinish = lockOnFinish
                    )
                    if (!started) {
                        Toast.makeText(
                            context,
                            "Couldn't start Keep-Active right now — try again from Home",
                            Toast.LENGTH_LONG
                        ).show()
                        return@setOnClickListener
                    }
                    val modeMsg = when {
                        effectiveShield && effectivePulse -> "Pocket Shield & pulse active"
                        effectiveShield -> "Pocket Shield active"
                        effectivePulse -> "Dim awake & pulse active"
                        else -> "Dim screen-awake active"
                    }
                    Toast.makeText(
                        context,
                        "${entry.label} Keep-Active (${selectedMinutes}m) • $modeMsg",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            // Keep button label synced with selected chip
            durations.forEachIndexed { idx, mins ->
                val chip = chipViews[idx]
                chip.setOnClickListener {
                    OrbitUi.haptic(chip, HapticPreset.TICK)
                    selectedMinutes = mins
                    styleChips()
                    startBtn.text = "Start ${selectedMinutes}m Keep-Active"
                }
            }
            col.addView(startBtn, LinearLayout.LayoutParams(LayoutParamsMatch, LinearLayout.LayoutParams.WRAP_CONTENT))

            togglesHost.viewTreeObserver.addOnWindowFocusChangeListener { hasFocus ->
                if (hasFocus) renderToggles()
            }

            // Suppress unused warning on initial permission snapshots if needed
            if (!hasOverlayPerm && !hasAccPerm) {
                tipText.append("\nGrant Overlay & Accessibility above for full Pocket Shield + micro-scroll.")
            }
        }
        sheetDialog.show()
    }

    private const val LayoutParamsMatch = LinearLayout.LayoutParams.MATCH_PARENT
}
