package com.orbit.launcher.smartspace

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.Typeface
import android.media.AudioManager
import android.net.Uri
import android.provider.CalendarContract
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.orbit.launcher.AppGraph
import com.orbit.launcher.R
import com.orbit.launcher.core.InstantPlaceCard
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.PlaceCardActionType
import com.orbit.launcher.core.ShareHelper
import com.orbit.launcher.edge.ClipboardIntentAction
import com.orbit.launcher.edge.ClipboardIntentResolver
import com.orbit.launcher.edge.QrCodeEncoder
import com.orbit.launcher.screenshot.FreshScreenshotItem
import com.orbit.launcher.screenshot.ScreenshotActionReceiver
import com.orbit.launcher.screenshot.ScreenshotDeleteActivity
import com.orbit.launcher.screenshot.ScreenshotHelper
import com.orbit.launcher.ui.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Coordinates Smartspace tap targets and contextual action sheets outside [com.orbit.launcher.LauncherActivity]
 * (Parked Car, Clipboard Intents, Place Passes, Pickup Codes, Screenshot Radar, Ghost Context, Calendar, Weather).
 */
internal class SmartspaceActionSheetCoordinator(
    private val host: Host
) {
    interface Host {
        val activity: AppCompatActivity
        val graph: AppGraph
        val scope: CoroutineScope
        val pixelWeatherPackage: String
        fun launchParkedCarCamera(fileName: String, targetUri: Uri)
        fun openFeedPageIfEnabled()
    }

    private fun dp(v: Int): Int = host.activity.dp(v)

    fun showParkedCarSheet() {
        val activity = host.activity
        val graph = host.graph
        val session = graph.store.parkedCar.value ?: return
        val palette = OrbitTheme.resolve(activity)
        val nowMs = System.currentTimeMillis()
        val elapsed = ParkedCarPolicy.formatParkedElapsed(session.parkedAtMs, nowMs)
        val meterText = ParkedCarPolicy.formatMeterRemaining(session.meterEndsAtMs, nowMs)
        var previewBitmap: Bitmap? = null
        var previewImageRef: ImageView? = null

        val sheet = OrbitUi.createBottomSheet(
            context = activity,
            palette = palette,
            title = "Smart Parked Car",
            subtitle = listOfNotNull(session.deviceName, elapsed, meterText).joinToString(" • ")
        ) { dialog, col ->
            val photoFile = session.photoFileName
            if (!photoFile.isNullOrBlank()) {
                val imgWrap = FrameLayout(activity)
                val photoView = ImageView(activity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, dp(16).toFloat())
                        }
                    }
                    clipToOutline = true
                }
                previewImageRef = photoView
                imgWrap.addView(photoView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(180)))
                col.addView(imgWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = activity.dp(10)
                })
                host.scope.launch {
                    val bmp = withContext(Dispatchers.IO) {
                        graph.parkedCarController.loadPhotoBitmap(photoFile, maxPx = 720)
                    }
                    if (bmp != null && dialog.isShowing) {
                        previewBitmap = bmp
                        photoView.setImageBitmap(bmp)
                    } else if (bmp != null && !bmp.isRecycled) {
                        bmp.recycle()
                    }
                }
            }

            val noteInput = EditText(activity).apply {
                hint = "Level, row, or pillar (e.g. P4 Green)"
                setText(session.note)
                setSelection(session.note.length)
                textSize = 14.5f
                isSingleLine = true
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(palette.surfaceContainerHighest)
                }
            }
            col.addView(noteInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = activity.dp(8)
            })

            val quickTagRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val quickTags = listOf("P1", "P2", "P3", "P4", "G1", "Roof")
            quickTags.forEachIndexed { idx, tag ->
                quickTagRow.addView(TextView(activity).apply {
                    text = tag
                    textSize = 12f
                    gravity = Gravity.CENTER
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.onSurface)
                    setPadding(dp(6), dp(7), dp(6), dp(7))
                    background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(12).toFloat(), palette)
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                        graph.parkedCarController.updateNote(tag)
                        dialog.dismiss()
                        Toast.makeText(activity, "Saved level $tag", Toast.LENGTH_SHORT).show()
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < quickTags.lastIndex) marginEnd = activity.dp(6)
                })
            }
            col.addView(quickTagRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = activity.dp(10)
            })

            val topBtnRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val saveNoteBtn = TextView(activity).apply {
                text = "Save Note"
                textSize = 13f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
                setPadding(dp(12), dp(11), dp(12), dp(11))
                background = OrbitUi.rippleCard(palette.primaryContainer, dp(14).toFloat(), palette)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    graph.parkedCarController.updateNote(noteInput.text?.toString().orEmpty())
                    dialog.dismiss()
                    Toast.makeText(activity, "Parking note saved", Toast.LENGTH_SHORT).show()
                }
            }
            val snapPhotoBtn = TextView(activity).apply {
                text = if (photoFile.isNullOrBlank()) "Snap Pillar Photo" else "Retake Photo"
                textSize = 13f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurface)
                setPadding(dp(12), dp(11), dp(12), dp(11))
                background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(14).toFloat(), palette)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    val target = graph.parkedCarController.createPendingPhotoTarget()
                    if (target == null) {
                        Toast.makeText(activity, "Unable to prepare camera file", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    dialog.dismiss()
                    try {
                        host.launchParkedCarCamera(target.first, target.second)
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(activity, "No camera app available", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            topBtnRow.addView(saveNoteBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = activity.dp(8)
            })
            topBtnRow.addView(snapPhotoBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            col.addView(topBtnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = activity.dp(10)
            })

            col.addView(TextView(activity).apply {
                text = "Parking Meter Timer"
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurfaceVariant)
                setPadding(dp(2), 0, 0, dp(6))
            })

            val meterRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val meterOptions = listOf(30 to "30m", 60 to "1h", 120 to "2h")
            meterOptions.forEachIndexed { idx, (mins, label) ->
                meterRow.addView(TextView(activity).apply {
                    text = label
                    textSize = 12.5f
                    gravity = Gravity.CENTER
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.onSurface)
                    setPadding(dp(10), dp(9), dp(10), dp(9))
                    background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(14).toFloat(), palette)
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                        graph.parkedCarController.startMeterTimer(mins)
                        dialog.dismiss()
                        Toast.makeText(activity, "Meter timer set for $label", Toast.LENGTH_SHORT).show()
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < meterOptions.lastIndex || session.meterEndsAtMs > 0L) marginEnd = activity.dp(6)
                })
            }
            if (session.meterEndsAtMs > 0L) {
                meterRow.addView(TextView(activity).apply {
                    text = "Cancel"
                    textSize = 12.5f
                    gravity = Gravity.CENTER
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.onErrorContainer)
                    setPadding(dp(10), dp(9), dp(10), dp(9))
                    background = OrbitUi.rippleCard(palette.errorContainer, dp(14).toFloat(), palette)
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                        graph.parkedCarController.cancelMeterTimer()
                        dialog.dismiss()
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            col.addView(meterRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = activity.dp(12)
            })

            col.addView(
                OrbitUi.sheetActionRow(
                    context = activity,
                    palette = palette,
                    iconRes = R.drawable.ic_check,
                    title = "I'm Back in My Car (Clear)",
                    subtitle = "Clears parked card, meter timer & temporary photo",
                    pos = OrbitUi.SegmentPos.SINGLE,
                    tintPrimary = true,
                    bottomMarginDp = 0
                ) {
                    dialog.dismiss()
                    graph.parkedCarController.clearParkedSession()
                }
            )
        }
        sheet.setOnDismissListener {
            previewImageRef?.setImageDrawable(null)
            previewBitmap?.takeIf { !it.isRecycled }?.recycle()
            previewBitmap = null
        }
        sheet.show()
    }

    fun openPixelWeather() {
        val activity = host.activity
        val pm = activity.packageManager
        val candidates = listOfNotNull(
            pm.getLaunchIntentForPackage(host.pixelWeatherPackage),
            Intent(Intent.ACTION_VIEW, Uri.parse("dynact://velour/weather/ProxyActivity")).apply {
                setPackage("com.google.android.googlequicksearchbox")
            },
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_WEATHER),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=weather"))
        )
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val canResolve = intent.`package` == host.pixelWeatherPackage ||
                intent.resolveActivity(pm) != null
            if (canResolve && runCatching { activity.startActivity(intent) }.isSuccess) {
                host.scope.launch {
                    host.graph.onlineFeaturesEngine.refreshWeatherIfNeeded(force = false)
                }
                return
            }
        }
        Toast.makeText(activity, "Weather app unavailable", Toast.LENGTH_SHORT).show()
    }

    fun handleClipboardIntentFromHome(card: SmartspaceCard.ClipboardActionCard) {
        val activity = host.activity
        val graph = host.graph
        val clipboardVault = graph.clipboardVault
        when (val act = card.action) {
            is ClipboardIntentAction.CleanAndShare -> {
                clipboardVault.items().firstOrNull { it.text == act.originalUrl }?.let { item ->
                    clipboardVault.replaceItemText(item.id, act.cleanedUrl)
                }
                activity.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Cleaned URL", act.cleanedUrl))
                ShareHelper.shareText(activity, act.cleanedUrl, "Share Clean Link")
                graph.smartspace.dismissClipboardAction(card.clipText)
            }
            is ClipboardIntentAction.InstantAnswer -> {
                activity.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Answer", act.answer))
                Toast.makeText(activity, "Copied ${act.answer}", Toast.LENGTH_SHORT).show()
            }
            is ClipboardIntentAction.NavigateAddress -> {
                if (!ClipboardIntentResolver.launchAddressNavigation(activity, act.address)) {
                    Toast.makeText(activity, "No maps app available", Toast.LENGTH_SHORT).show()
                }
            }
            is ClipboardIntentAction.PinCode -> {
                if (Settings.canDrawOverlays(activity)) {
                    graph.edgeFlickController.pinTextCard(act.label, act.code)
                    Toast.makeText(activity, "Pinned floating card", Toast.LENGTH_SHORT).show()
                } else {
                    activity.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText(act.label, act.code))
                    Toast.makeText(
                        activity,
                        "Copied ${act.code} (enable Display Over Other Apps to pin)",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            is ClipboardIntentAction.ShowQr -> {
                showHomeQrDialog(
                    title = if (act.isWifi) "Wi-Fi QR Code" else "Clipboard QR Code",
                    content = act.content
                )
            }
        }
    }

    private fun showHomeQrDialog(title: String, content: String) {
        val activity = host.activity
        val matrix = QrCodeEncoder.encode(content)
        if (matrix == null) {
            Toast.makeText(activity, "Text too long for QR code", Toast.LENGTH_SHORT).show()
            return
        }
        val qrSize = activity.dp(220)
        val bmp = QrCodeEncoder.renderBitmap(matrix, qrSize)
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(activity.dp(20), activity.dp(16), activity.dp(20), activity.dp(8))
        }
        val img = ImageView(activity).apply {
            setImageBitmap(bmp)
            setBackgroundColor(android.graphics.Color.WHITE)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val preview = TextView(activity).apply {
            text = content
            textSize = 12f
            maxLines = 2
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        }
        container.addView(img, LinearLayout.LayoutParams(qrSize, qrSize))
        container.addView(preview)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(container)
            .setPositiveButton("Done", null)
            .setNeutralButton("Copy") { _, _ ->
                activity.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(title, content))
                Toast.makeText(activity, "Copied", Toast.LENGTH_SHORT).show()
            }
            .create()
        dialog.setOnDismissListener {
            img.setImageDrawable(null)
            if (!bmp.isRecycled) bmp.recycle()
        }
        dialog.show()
    }

    fun handlePlacePassClick(card: SmartspaceCard.PlacePassCard) {
        openPlaceCard(card.match.card)
    }

    fun openPlaceCard(place: InstantPlaceCard) {
        val activity = host.activity
        val graph = host.graph
        when (place.actionType) {
            PlaceCardActionType.APP -> {
                val pkg = place.targetPackage.trim()
                if (pkg.isNotEmpty() && place.targetShortcutId.isNotBlank()) {
                    if (graph.appLauncher.launchPackageShortcut(pkg, place.targetShortcutId)) {
                        return
                    }
                }
                val entry = graph.catalog.snapshot.value.apps.firstOrNull { it.key.packageName == pkg }
                if (entry != null) {
                    graph.appLauncher.launch(entry)
                } else if (pkg.isNotEmpty()) {
                    val launched = runCatching {
                        val intent = activity.packageManager.getLaunchIntentForPackage(pkg)
                            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return@runCatching false
                        activity.startActivity(intent)
                        true
                    }.getOrDefault(false)
                    if (!launched) {
                        Toast.makeText(activity, "App not installed: $pkg", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(activity, "No app configured for ${place.name}", Toast.LENGTH_SHORT).show()
                }
            }
            PlaceCardActionType.QR_TEXT -> {
                if (place.qrContent.isBlank()) {
                    Toast.makeText(activity, "No QR text saved for ${place.name}", Toast.LENGTH_SHORT).show()
                    return
                }
                showFullBrightnessPassDialog(
                    title = place.name,
                    subtitle = place.subtitle.ifBlank { "Offline Full-Brightness Pass" },
                    qrContent = place.qrContent
                )
            }
            PlaceCardActionType.PASS_IMAGE -> {
                if (place.passImageFileName.isNullOrBlank()) {
                    Toast.makeText(activity, "No pass image saved for ${place.name}", Toast.LENGTH_SHORT).show()
                    return
                }
                showFullBrightnessPassDialog(
                    title = place.name,
                    subtitle = place.subtitle.ifBlank { "Offline Full-Brightness Pass" },
                    imageFileName = place.passImageFileName
                )
            }
        }
    }

    fun handlePickupCodeClick(card: SmartspaceCard.PickupCodeCard) {
        val item: PickupCodeItem = card.item
        showFullBrightnessPassDialog(
            title = "${item.appLabel} • ${item.kindLabel}",
            subtitle = item.summary,
            qrContent = item.code,
            giantCode = item.code
        )
    }

    private fun showFullBrightnessPassDialog(
        title: String,
        subtitle: String = "",
        qrContent: String? = null,
        imageFileName: String? = null,
        imageUri: Uri? = null,
        giantCode: String? = null
    ) {
        val activity = host.activity
        val palette = OrbitTheme.resolve(activity)
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(activity.dp(20), activity.dp(16), activity.dp(20), activity.dp(10))
        }
        if (subtitle.isNotBlank()) {
            container.addView(TextView(activity).apply {
                text = subtitle
                textSize = 13f
                setTextColor(palette.onSurfaceVariant)
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(10))
            })
        }
        if (!giantCode.isNullOrBlank()) {
            container.addView(TextView(activity).apply {
                text = giantCode
                textSize = 34f
                typeface = Typeface.create("monospace", Typeface.BOLD)
                letterSpacing = 0.08f
                setTextColor(palette.onSurface)
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(8), dp(12), dp(12))
            })
        }

        val qrSize = activity.dp(220)
        var qrBitmap: Bitmap? = null
        if (!qrContent.isNullOrBlank()) {
            val matrix = QrCodeEncoder.encode(qrContent)
            if (matrix != null) {
                qrBitmap = QrCodeEncoder.renderBitmap(matrix, qrSize)
            }
        }
        val qrImage = if (qrBitmap != null) {
            ImageView(activity).apply {
                setImageBitmap(qrBitmap)
                setBackgroundColor(android.graphics.Color.WHITE)
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }.also { iv ->
                container.addView(iv, LinearLayout.LayoutParams(qrSize, qrSize))
            }
        } else {
            null
        }

        var passBitmap: Bitmap? = null
        val passImageView = if (!imageFileName.isNullOrBlank() || imageUri != null) {
            ImageView(activity).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
            }.also { iv ->
                container.addView(
                    iv,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(320)).apply {
                        topMargin = if (qrImage != null) activity.dp(10) else 0
                    }
                )
            }
        } else {
            null
        }

        val copyValue = giantCode ?: qrContent
        val builder = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(container)
            .setPositiveButton("Done", null)
        if (!copyValue.isNullOrBlank()) {
            builder.setNeutralButton("Copy") { _, _ ->
                activity.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(title, copyValue))
                Toast.makeText(activity, "Copied $copyValue", Toast.LENGTH_SHORT).show()
            }
        }
        val dialog = builder.create()
        dialog.window?.let { win ->
            val attrs = win.attributes
            attrs.screenBrightness = 1.0f
            win.attributes = attrs
        }
        if (passImageView != null) {
            host.scope.launch {
                val bmp = withContext(Dispatchers.IO) {
                    when {
                        !imageFileName.isNullOrBlank() -> PlacePassStore.loadPassBitmap(activity, imageFileName, maxPx = 1200)
                        imageUri != null -> ScreenshotHelper.loadThumbnail(activity, imageUri, maxPx = 1200)
                        else -> null
                    }
                }
                if (bmp != null && dialog.isShowing) {
                    passBitmap = bmp
                    passImageView.setImageBitmap(bmp)
                } else if (bmp != null && !bmp.isRecycled) {
                    bmp.recycle()
                }
            }
        }
        dialog.setOnDismissListener {
            qrImage?.setImageDrawable(null)
            passImageView?.setImageDrawable(null)
            qrBitmap?.takeIf { !it.isRecycled }?.recycle()
            passBitmap?.takeIf { !it.isRecycled }?.recycle()
            qrBitmap = null
            passBitmap = null
        }
        dialog.show()
    }

    fun showScreenshotRadarSheet(item: FreshScreenshotItem) {
        val activity = host.activity
        val graph = host.graph
        val palette = OrbitTheme.resolve(activity)
        val uri = runCatching { Uri.parse(item.uriString) }.getOrNull() ?: return
        var previewBmp: Bitmap? = null
        var previewView: ImageView? = null

        val sheet = OrbitUi.createBottomSheet(
            context = activity,
            palette = palette,
            title = "Recent Screenshot",
            subtitle = item.displayName
        ) { dialog, col ->
            val img = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, dp(16).toFloat())
                    }
                }
                clipToOutline = true
            }
            previewView = img
            col.addView(img, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(180)).apply {
                bottomMargin = activity.dp(10)
            })
            host.scope.launch {
                val bmp = withContext(Dispatchers.IO) {
                    ScreenshotHelper.loadThumbnail(activity, uri, maxPx = 640)
                }
                if (bmp != null && dialog.isShowing) {
                    previewBmp = bmp
                    img.setImageBitmap(bmp)
                } else if (bmp != null && !bmp.isRecycled) {
                    bmp.recycle()
                }
            }

            col.addView(
                OrbitUi.sheetActionRow(
                    context = activity,
                    palette = palette,
                    iconRes = R.drawable.ic_qr_code,
                    title = "Show Full Brightness",
                    subtitle = "Instant max-brightness view for scanners & doors",
                    pos = OrbitUi.SegmentPos.TOP,
                    tintPrimary = true
                ) {
                    dialog.dismiss()
                    showFullBrightnessPassDialog(
                        title = item.displayName,
                        imageUri = uri
                    )
                }
            )
            col.addView(
                OrbitUi.sheetActionRow(
                    context = activity,
                    palette = palette,
                    iconRes = R.drawable.ic_pin,
                    title = "Save as Instant Place Pass",
                    subtitle = "Auto-show when nearby or before Calendar events",
                    pos = OrbitUi.SegmentPos.MIDDLE
                ) {
                    dialog.dismiss()
                    showSaveScreenshotAsPlacePassDialog(uri, item.displayName)
                }
            )
            col.addView(
                OrbitUi.sheetActionRow(
                    context = activity,
                    palette = palette,
                    iconRes = R.drawable.ic_copy,
                    title = "Copy Screenshot",
                    pos = OrbitUi.SegmentPos.MIDDLE
                ) {
                    host.scope.launch {
                        val copied = withContext(Dispatchers.IO) {
                            ScreenshotHelper.copyScreenshotToClipboard(activity, uri)
                        }
                        Toast.makeText(
                            activity,
                            if (copied) "Screenshot copied" else "Copy failed",
                            Toast.LENGTH_SHORT
                        ).show()
                        dialog.dismiss()
                    }
                }
            )
            col.addView(
                OrbitUi.sheetActionRow(
                    context = activity,
                    palette = palette,
                    iconRes = R.drawable.ic_share,
                    title = "Share Screenshot",
                    pos = OrbitUi.SegmentPos.MIDDLE
                ) {
                    host.scope.launch {
                        val shareUri = withContext(Dispatchers.IO) {
                            ScreenshotHelper.prepareShareableUri(activity, uri)
                        }
                        dialog.dismiss()
                        if (shareUri != null) {
                            ShareHelper.shareImageUri(activity, shareUri)
                        } else {
                            Toast.makeText(activity, "Unable to prepare share", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            )
            col.addView(
                OrbitUi.sheetActionRow(
                    context = activity,
                    palette = palette,
                    iconRes = R.drawable.ic_delete,
                    title = "Delete Screenshot",
                    subtitle = "Clear screenshot from gallery",
                    pos = OrbitUi.SegmentPos.BOTTOM,
                    bottomMarginDp = 0
                ) {
                    dialog.dismiss()
                    host.scope.launch {
                        val silentDeleted = withContext(Dispatchers.IO) {
                            ScreenshotHelper.trySilentDelete(activity, uri)
                        }
                        graph.screenshotRadarSource.onScreenshotDeleted(item.mediaId)
                        if (silentDeleted) {
                            Toast.makeText(activity, "Screenshot deleted", Toast.LENGTH_SHORT).show()
                        } else {
                            activity.startActivity(
                                Intent(activity, ScreenshotDeleteActivity::class.java).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    putExtra(ScreenshotActionReceiver.EXTRA_URI, uri.toString())
                                }
                            )
                        }
                    }
                }
            )
        }
        sheet.setOnDismissListener {
            previewView?.setImageDrawable(null)
            previewBmp?.takeIf { !it.isRecycled }?.recycle()
            previewBmp = null
        }
        sheet.show()
    }

    private fun showSaveScreenshotAsPlacePassDialog(uri: Uri, defaultTitle: String) {
        val activity = host.activity
        val graph = host.graph
        val nameInput = EditText(activity).apply {
            hint = "Place name (e.g. Ace Pickleball, Concert)"
            setText(defaultTitle.removeSuffix(".png").removeSuffix(".jpg"))
            isSingleLine = true
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(20), activity.dp(10), activity.dp(20), activity.dp(4))
            addView(nameInput)
        }
        AlertDialog.Builder(activity)
            .setTitle("Save as Instant Place Pass")
            .setMessage("Saves this image offline and attaches your current passive location if available.")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val cleanName = nameInput.text?.toString()?.trim().orEmpty().ifBlank { "My Place Pass" }
                val cardId = UUID.randomUUID().toString()
                val loc = InstantPlaceCardEngine.readPassiveLocation(activity)
                host.scope.launch {
                    val savedFile = withContext(Dispatchers.IO) {
                        PlacePassStore.savePassImageFromUri(activity, cardId, uri)
                    }
                    if (savedFile != null) {
                        graph.store.upsertPlaceCard(
                            InstantPlaceCard(
                                id = cardId,
                                name = cleanName,
                                subtitle = if (loc != null) "Location linked" else "Calendar / Manual pass",
                                latitude = loc?.latitude,
                                longitude = loc?.longitude,
                                actionType = PlaceCardActionType.PASS_IMAGE,
                                passImageFileName = savedFile
                            )
                        )
                        graph.smartspace.refreshPassiveLocation()
                        Toast.makeText(activity, "Saved Place Pass: $cleanName", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(activity, "Failed to save pass image", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun handleGhostActionClick(card: SmartspaceCard.GhostActionCard) {
        val activity = host.activity
        val graph = host.graph
        val brief = card.brief
        when (brief.kind) {
            GhostContextKind.TRAVEL_EVENT -> {
                val linked = brief.linkedPlaceCardId?.let { targetId ->
                    graph.store.placeCards.value.firstOrNull { it.id == targetId }
                }
                if (linked != null) {
                    openPlaceCard(linked)
                } else if (brief.eventId != null) {
                    openCalendarEventById(brief.eventId)
                }
            }
            GhostContextKind.AUDIO_CONNECTED -> {
                val apps = graph.catalog.snapshot.value.apps
                val recentAudio = graph.store.recentLaunches.value.firstNotNullOfOrNull { keyStr ->
                    apps.firstOrNull { it.key.storageKey == keyStr && it.isAudioApp }
                } ?: apps.firstOrNull { it.isAudioApp }
                if (recentAudio != null) {
                    graph.appLauncher.launch(recentAudio)
                } else {
                    val am = activity.getSystemService(AudioManager::class.java)
                    am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
                    am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
                }
            }
            GhostContextKind.WORK_FOCUS -> host.openFeedPageIfEnabled()
        }
    }

    fun openCalendarEventById(eventId: Long) {
        val activity = host.activity
        runCatching {
            val uri = CalendarContract.Events.CONTENT_URI.buildUpon().appendPath(eventId.toString()).build()
            activity.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            runCatching {
                val uri = CalendarContract.CONTENT_URI.buildUpon().appendPath("time").build()
                activity.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
}
