package com.orbit.launcher.workspace

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.orbit.launcher.R
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.smartspace.AudioOutputController
import com.orbit.launcher.smartspace.AudioOutputDevice
import com.orbit.launcher.smartspace.AudioOutputSnapshot
import com.orbit.launcher.smartspace.AudioRouteKind
import com.orbit.launcher.smartspace.MediaInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * In-Orbit Material 3 Expressive audio output BottomSheet showing Phone, Watch, Cast,
 * and bonded Bluetooth speakers/earbuds with crisp vector icons, live discovery updates,
 * and 1-tap switching.
 */
object AudioOutputSheet {

    fun show(
        context: Context,
        snapshotFlow: StateFlow<AudioOutputSnapshot>,
        scope: CoroutineScope,
        activeMedia: MediaInfo?,
        palette: OrbitPalette,
        onSelectDevice: (AudioOutputDevice) -> Unit,
        onDismiss: () -> Unit = {}
    ) {
        fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()

        val initialSnapshot = snapshotFlow.value
        val devicesContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val activeStatusTv = TextView(context).apply {
            text = "Active: ${initialSnapshot.activeDeviceName}"
            textSize = 12.5f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(palette.onSurfaceVariant)
            setPadding(dp(4), 0, dp(4), dp(8))
        }

        var collectJob: Job? = null
        var dismissed = false
        var renderLatest: ((AudioOutputSnapshot) -> Unit)? = null

        fun finishDismiss() {
            if (dismissed) return
            dismissed = true
            collectJob?.cancel()
            collectJob = null
            onDismiss()
        }

        val sheet = OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = context.getString(R.string.ws_play_media_to),
            subtitle = null
        ) { dialog, root ->
            root.addView(
                activeStatusTv,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )

            val am = context.getSystemService(AudioManager::class.java)
            if (am != null) {
                val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
                val volCard = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), dp(12), dp(14), dp(10))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(20).toFloat()
                        setColor(palette.surfaceContainerHighest)
                    }
                }
                val volHeader = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val volIcon = ImageView(context).apply {
                    setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_volume))
                    setColorFilter(palette.primary)
                }
                val volLabel = TextView(context).apply {
                    val pct = (curVol * 100f / maxVol).roundToInt()
                    text = "Media Volume • $pct%"
                    textSize = 13.5f
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setTextColor(palette.onSurface)
                }
                volHeader.addView(volIcon, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(8) })
                volHeader.addView(volLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val seek = SeekBar(context).apply {
                    max = maxVol
                    progress = curVol
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                            if (fromUser) {
                                runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, p, 0) }
                            }
                            val pct = (p * 100f / maxVol).roundToInt()
                            volLabel.text = "Media Volume • $pct%"
                        }
                        override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                        override fun onStopTrackingTouch(sb: SeekBar?) = Unit
                    })
                }
                volCard.addView(volHeader, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(4) })
                volCard.addView(seek, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ))
                root.addView(volCard, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) })
            }

            fun renderDevices(snapshot: AudioOutputSnapshot) {
                activeStatusTv.text = "Active: ${snapshot.activeDeviceName}"
                devicesContainer.removeAllViews()
                val devices = snapshot.devices.ifEmpty {
                    listOf(
                        AudioOutputDevice(
                            id = "phone",
                            name = "Phone",
                            kind = AudioRouteKind.PHONE,
                            isActive = true,
                            isConnected = true,
                            supportsMediaAudio = true
                        )
                    )
                }
                devices.forEachIndexed { idx, device ->
                    val pos = OrbitUi.SegmentPos.forIndex(idx, devices.size)
                    val fill = when {
                        device.isActive -> palette.primaryContainer
                        device.isConnected -> palette.surfaceContainerHighest
                        else -> (0x20 shl 24) or (palette.surfaceContainerHighest and 0x00FFFFFF)
                    }
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        isClickable = true
                        isFocusable = true
                        setPadding(dp(14), dp(12), dp(14), dp(12))
                        background = OrbitUi.segmentedCard(
                            fillColor = fill,
                            pos = pos,
                            largePx = dp(20).toFloat(),
                            smallPx = dp(6).toFloat(),
                            palette = palette,
                            strokeColor = if (!device.isConnected) (0x28 shl 24) or (palette.outlineVariant and 0x00FFFFFF) else 0,
                            strokePx = if (!device.isConnected) dp(1) else 0
                        )
                        setOnClickListener {
                            dialog.dismiss()
                            when {
                                device.isActive -> Unit
                                device.isConnected && device.supportsMediaAudio -> onSelectDevice(device)
                                else -> AudioOutputController.openBluetoothDevices(context)
                            }
                        }
                    }

                    val iconCircle = FrameLayout(context).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(if (device.isActive) palette.primary else palette.surface)
                        }
                    }
                    val iconView = ImageView(context).apply {
                        setImageDrawable(
                            ContextCompat.getDrawable(
                                context,
                                OrbitUi.audioKindIconRes(device.kind, device.name)
                            )
                        )
                        setColorFilter(if (device.isActive) palette.onPrimary else palette.primary)
                    }
                    iconCircle.addView(iconView, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
                    row.addView(iconCircle, LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(12) })

                    val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                    val nameTv = TextView(context).apply {
                        text = device.name
                        textSize = 15f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                        setTextColor(if (device.isActive) palette.onPrimaryContainer else palette.onSurface)
                    }
                    val statusTv = TextView(context).apply {
                        text = when {
                            device.isActive -> "Playing here"
                            device.isConnected && device.supportsMediaAudio -> "Connected • Tap to play here"
                            device.isConnected && !device.supportsMediaAudio -> "Connected • Watch calls & controls"
                            else -> "Paired Bluetooth • Tap to connect"
                        }
                        textSize = 12.5f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(if (device.isActive) palette.onPrimaryContainer else palette.onSurfaceVariant)
                        alpha = if (device.isActive) 0.9f else 1f
                    }
                    col.addView(nameTv)
                    col.addView(statusTv)
                    row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                    devicesContainer.addView(
                        row,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply {
                            if (idx < devices.lastIndex) bottomMargin = dp(2)
                        }
                    )
                }
            }

            renderLatest = ::renderDevices
            renderDevices(initialSnapshot)
            root.addView(
                devicesContainer,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )

            val actionsRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(0, dp(14), 0, 0)
            }
            fun addActionChip(label: String, onClick: () -> Unit) {
                val chip = TextView(context).apply {
                    text = label
                    textSize = 12.5f
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setPadding(dp(14), dp(8), dp(14), dp(8))
                    background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(18).toFloat(), palette)
                    setTextColor(palette.onSurface)
                    setOnClickListener {
                        dialog.dismiss()
                        onClick()
                    }
                }
                actionsRow.addView(
                    chip,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dp(8) }
                )
            }

            addActionChip("System Switcher") {
                AudioOutputController.openSystemOutputSwitcher(context)
            }
            addActionChip("Bluetooth") {
                AudioOutputController.openBluetoothDevices(context)
            }
            if (activeMedia != null) {
                addActionChip("Cast App") {
                    val launch = context.packageManager.getLaunchIntentForPackage(activeMedia.packageName)
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { context.startActivity(launch) }
                    } else {
                        AudioOutputController.openSystemOutputSwitcher(context)
                    }
                }
            }
            root.addView(actionsRow)
        }
        sheet.setOnDismissListener {
            finishDismiss()
        }
        val shown = runCatching { sheet.show() }.isSuccess
        if (!shown) {
            finishDismiss()
            return
        }
        collectJob = scope.launch(Dispatchers.Main.immediate) {
            var lastRendered = initialSnapshot
            try {
                snapshotFlow.collect { latest ->
                    if (latest != lastRendered) {
                        lastRendered = latest
                        renderLatest?.invoke(latest)
                    }
                }
            } finally {
                if (!dismissed) {
                    runCatching { if (sheet.isShowing) sheet.dismiss() }
                    finishDismiss()
                }
            }
        }
    }
}
