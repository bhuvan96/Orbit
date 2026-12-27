package com.orbit.launcher.smartspace

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.provider.CalendarContract
import android.provider.Settings
import android.text.TextUtils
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
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.orbit.launcher.AppGraph
import com.orbit.launcher.R
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.InstantPlaceCard
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.PlaceCardActionType
import com.orbit.launcher.core.ShareHelper
import com.orbit.launcher.edge.ClipboardIntentAction
import com.orbit.launcher.edge.ClipboardIntentResolver
import com.orbit.launcher.edge.QrCodeEncoder
import com.orbit.launcher.screenshot.FreshScreenshotItem
import com.orbit.launcher.screenshot.ScreenshotActionReceiver
import com.orbit.launcher.screenshot.ScreenshotDeleteActivity
import com.orbit.launcher.screenshot.ScreenshotHelper
import com.orbit.launcher.ui.OrbitRadii
import com.orbit.launcher.ui.OrbitSpacing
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
            title = host.activity.getString(R.string.ws_smart_parked_car),
            subtitle = listOfNotNull(session.deviceName, elapsed, meterText).joinToString(" • ")
        ) { dialog, col ->
            val photoFile = session.photoFileName
            if (!photoFile.isNullOrBlank()) {
                val imgWrap = FrameLayout(activity)
                val photoView = ImageView(activity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, host.activity.dp(16).toFloat())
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
                hint = host.activity.getString(R.string.ws_level_row_or_pillar_e_g_p4_green)
                setText(session.note)
                setSelection(session.note.length)
                textSize = 14.5f
                isSingleLine = true
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(host.activity.dp(14), host.activity.dp(12), host.activity.dp(14), host.activity.dp(12))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = host.activity.dp(16).toFloat()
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
                    setPadding(host.activity.dp(6), host.activity.dp(7), host.activity.dp(6), host.activity.dp(7))
                    background = OrbitUi.rippleCard(palette.surfaceContainerHighest, host.activity.dp(12).toFloat(), palette)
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
                text = host.activity.getString(R.string.ws_save_note)
                textSize = 13f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
                setPadding(host.activity.dp(12), host.activity.dp(11), host.activity.dp(12), host.activity.dp(11))
                background = OrbitUi.rippleCard(palette.primaryContainer, host.activity.dp(14).toFloat(), palette)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    graph.parkedCarController.updateNote(noteInput.text?.toString().orEmpty())
                    dialog.dismiss()
                    Toast.makeText(activity, R.string.ws_parking_note_saved, Toast.LENGTH_SHORT).show()
                }
            }
            val snapPhotoBtn = TextView(activity).apply {
                text = if (photoFile.isNullOrBlank()) "Snap Pillar Photo" else "Retake Photo"
                textSize = 13f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurface)
                setPadding(host.activity.dp(12), host.activity.dp(11), host.activity.dp(12), host.activity.dp(11))
                background = OrbitUi.rippleCard(palette.surfaceContainerHighest, host.activity.dp(14).toFloat(), palette)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    val target = graph.parkedCarController.createPendingPhotoTarget()
                    if (target == null) {
                        Toast.makeText(activity, R.string.ws_unable_to_prepare_camera_file, Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    dialog.dismiss()
                    try {
                        host.launchParkedCarCamera(target.first, target.second)
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(activity, R.string.ws_no_camera_app_available, Toast.LENGTH_SHORT).show()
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
                text = host.activity.getString(R.string.ws_parking_meter_timer)
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurfaceVariant)
                setPadding(host.activity.dp(2), 0, 0, host.activity.dp(6))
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
                    setPadding(host.activity.dp(10), host.activity.dp(9), host.activity.dp(10), host.activity.dp(9))
                    background = OrbitUi.rippleCard(palette.surfaceContainerHighest, host.activity.dp(14).toFloat(), palette)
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
                    text = host.activity.getString(R.string.action_cancel)
                    textSize = 12.5f
                    gravity = Gravity.CENTER
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.onErrorContainer)
                    setPadding(host.activity.dp(10), host.activity.dp(9), host.activity.dp(10), host.activity.dp(9))
                    background = OrbitUi.rippleCard(palette.errorContainer, host.activity.dp(14).toFloat(), palette)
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
                    title = host.activity.getString(R.string.ws_i_m_back_in_my_car_clear),
                    subtitle = host.activity.getString(R.string.ws_clears_parked_card_meter_timer_temporary_pho),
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

    fun openWeather() = openPixelWeather()

    fun openPixelWeather() {
        val activity = host.activity
        val preferred = host.graph.store.prefs.value.preferredWeatherPackage
        if (com.orbit.launcher.search.UniversalAppRouter.openWeather(activity, preferred)) {
            host.scope.launch {
                host.graph.onlineFeaturesEngine.refreshWeatherIfNeeded(force = false)
            }
            return
        }
        Toast.makeText(activity, R.string.ws_weather_app_unavailable, Toast.LENGTH_SHORT).show()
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
                    Toast.makeText(activity, R.string.ws_no_maps_app_available, Toast.LENGTH_SHORT).show()
                }
            }
            is ClipboardIntentAction.PinCode -> {
                if (Settings.canDrawOverlays(activity)) {
                    graph.edgeFlickController.pinTextCard(act.label, act.code)
                    Toast.makeText(activity, R.string.ws_pinned_floating_card, Toast.LENGTH_SHORT).show()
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
            Toast.makeText(activity, R.string.ws_text_too_long_for_qr_code, Toast.LENGTH_SHORT).show()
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
            setPadding(host.activity.dp(8), host.activity.dp(8), host.activity.dp(8), host.activity.dp(8))
        }
        val preview = TextView(activity).apply {
            text = content
            textSize = 12f
            maxLines = 2
            gravity = Gravity.CENTER
            setPadding(0, host.activity.dp(10), 0, 0)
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
                Toast.makeText(activity, R.string.ws_copied, Toast.LENGTH_SHORT).show()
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
                launchPlaceApp(
                    pkg = place.targetPackage,
                    shortcutId = place.targetShortcutId,
                    placeName = place.name
                )
            }
            PlaceCardActionType.QR_TEXT -> {
                if (place.qrContent.isBlank()) {
                    Toast.makeText(activity, "No QR text saved for ${place.name}", Toast.LENGTH_SHORT).show()
                    return
                }
                showFullBrightnessPassDialog(
                    title = place.name,
                    subtitle = place.subtitle.ifBlank { "Offline Full-Brightness Pass" },
                    qrContent = place.qrContent,
                    targetPackage = place.targetPackage,
                    targetShortcutId = place.targetShortcutId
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
                    imageFileName = place.passImageFileName,
                    targetPackage = place.targetPackage,
                    targetShortcutId = place.targetShortcutId
                )
            }
        }
    }

    private fun launchPlaceApp(
        pkg: String,
        shortcutId: String = "",
        placeName: String = ""
    ) {
        val activity = host.activity
        val graph = host.graph
        val cleanPkg = pkg.trim()
        if (cleanPkg.isNotEmpty() && shortcutId.isNotBlank()) {
            if (graph.appLauncher.launchPackageShortcut(cleanPkg, shortcutId)) {
                return
            }
        }
        val entry = graph.catalog.snapshot.value.apps.firstOrNull { it.key.packageName == cleanPkg }
        if (entry != null) {
            graph.appLauncher.launch(entry)
        } else if (cleanPkg.isNotEmpty()) {
            val launched = runCatching {
                val intent = activity.packageManager.getLaunchIntentForPackage(cleanPkg)
                    ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return@runCatching false
                activity.startActivity(intent)
                true
            }.getOrDefault(false)
            if (!launched) {
                Toast.makeText(activity, "App not installed: $cleanPkg", Toast.LENGTH_SHORT).show()
            }
        } else {
            val label = placeName.ifBlank { "this pass" }
            Toast.makeText(activity, "No app configured for $label", Toast.LENGTH_SHORT).show()
        }
    }

    fun handlePickupCodeClick(card: SmartspaceCard.PickupCodeCard) {
        val item: PickupCodeItem = card.item
        showFullBrightnessPassDialog(
            title = "${item.appLabel} • ${item.kindLabel}",
            subtitle = item.summary,
            qrContent = item.code,
            giantCode = item.code,
            targetPackage = item.packageName
        )
    }

    private fun showFullBrightnessPassDialog(
        title: String,
        subtitle: String = "",
        qrContent: String? = null,
        imageFileName: String? = null,
        imageUri: Uri? = null,
        giantCode: String? = null,
        targetPackage: String = "",
        targetShortcutId: String = ""
    ) {
        val activity = host.activity
        val palette = OrbitTheme.resolve(activity)
        val hasImagePass = !imageFileName.isNullOrBlank() || imageUri != null

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }

        // 1. Header Bar
        val topBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(host.activity.dp(20), host.activity.dp(14), host.activity.dp(14), host.activity.dp(10))
        }
        val titleCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(activity).apply {
            text = title
            textSize = 22f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        if (subtitle.isNotBlank()) {
            titleCol.addView(TextView(activity).apply {
                text = subtitle
                textSize = 13f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(Color.argb(185, 255, 255, 255))
                setPadding(0, host.activity.dp(2), 0, 0)
            })
        }
        topBar.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = host.activity.dp(12)
        })

        lateinit var dialogRef: Dialog
        val closeBtn = FrameLayout(activity).apply {
            contentDescription = host.activity.getString(R.string.ws_close_pass_viewer)
            isClickable = true
            isFocusable = true
            background = OrbitUi.rippleCard(
                fillColor = Color.argb(46, 255, 255, 255),
                radiusPx = host.activity.dp(24).toFloat(),
                palette = palette
            )
            addView(ImageView(activity).apply {
                setImageDrawable(ContextCompat.getDrawable(activity, R.drawable.ic_close))
                setColorFilter(Color.WHITE)
            }, FrameLayout.LayoutParams(host.activity.dp(22), host.activity.dp(22), Gravity.CENTER))
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TAP)
                dialogRef.dismiss()
            }
        }
        topBar.addView(
            closeBtn,
            LinearLayout.LayoutParams(host.activity.dp(OrbitSpacing.MIN_TOUCH_DP), host.activity.dp(OrbitSpacing.MIN_TOUCH_DP))
        )
        root.addView(topBar)

        // 2. Center Stage (fills remaining height cleanly)
        val stage = FrameLayout(activity).apply {
            setPadding(host.activity.dp(16), host.activity.dp(8), host.activity.dp(16), host.activity.dp(12))
        }
        val stageCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        if (!giantCode.isNullOrBlank()) {
            stageCol.addView(TextView(activity).apply {
                text = giantCode
                textSize = 36f
                typeface = Typeface.create("monospace", Typeface.BOLD)
                letterSpacing = 0.08f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(host.activity.dp(12), host.activity.dp(4), host.activity.dp(12), host.activity.dp(18))
            })
        }

        val qrSize = host.activity.dp(280)
        var qrBitmap: Bitmap? = null
        if (!qrContent.isNullOrBlank()) {
            val matrix = QrCodeEncoder.encode(qrContent)
            if (matrix != null) {
                qrBitmap = QrCodeEncoder.renderBitmap(matrix, qrSize)
            }
        }
        val qrCard = if (qrBitmap != null) {
            FrameLayout(activity).apply {
                setPadding(host.activity.dp(16), host.activity.dp(16), host.activity.dp(16), host.activity.dp(16))
                background = GradientDrawable().apply {
                    cornerRadius = host.activity.dp(24).toFloat()
                    setColor(Color.WHITE)
                }
                addView(ImageView(activity).apply {
                    setImageBitmap(qrBitmap)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }, FrameLayout.LayoutParams(qrSize, qrSize, Gravity.CENTER))
            }.also { card ->
                stageCol.addView(card, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ))
            }
        } else {
            null
        }

        var fullPassBitmap: Bitmap? = null
        var croppedPassBitmap: Bitmap? = null
        var showingCropped = false
        var passCardView: FrameLayout? = null
        var passImageView: ImageView? = null
        var fullImageView: ImageView? = null
        var modeToggleBtn: TextView? = null

        fun updatePassDisplay() {
            val cropped = croppedPassBitmap
            val full = fullPassBitmap
            val useCropped = showingCropped && cropped != null
            if (useCropped) {
                passCardView?.visibility = View.VISIBLE
                fullImageView?.visibility = View.GONE
                passImageView?.setImageBitmap(cropped)
                modeToggleBtn?.text = host.activity.getString(R.string.ws_full_screen)
            } else {
                passCardView?.visibility = View.GONE
                fullImageView?.visibility = if (full != null) View.VISIBLE else View.GONE
                fullImageView?.setImageBitmap(full)
                modeToggleBtn?.text = host.activity.getString(R.string.ws_focus_qr)
            }
            modeToggleBtn?.visibility = if (cropped != null) View.VISIBLE else View.GONE
        }

        if (hasImagePass) {
            val cropView = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
            }
            passImageView = cropView
            val cropCard = FrameLayout(activity).apply {
                setPadding(host.activity.dp(16), host.activity.dp(16), host.activity.dp(16), host.activity.dp(16))
                background = GradientDrawable().apply {
                    cornerRadius = host.activity.dp(24).toFloat()
                    setColor(Color.WHITE)
                }
                visibility = View.GONE
                addView(
                    cropView,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER
                    )
                )
            }
            passCardView = cropCard
            stageCol.addView(
                cropCard,
                LinearLayout.LayoutParams(host.activity.dp(320), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (qrCard != null) topMargin = host.activity.dp(14)
                }
            )

            val edgeToEdgeView = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, host.activity.dp(20).toFloat())
                    }
                }
                clipToOutline = true
                visibility = View.GONE
            }
            fullImageView = edgeToEdgeView
            stageCol.addView(
                edgeToEdgeView,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                ).apply {
                    if (qrCard != null) topMargin = host.activity.dp(14)
                }
            )
        }

        stage.addView(
            stageCol,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        )
        root.addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 3. Bottom Action Pill Bar
        val bottomBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(host.activity.dp(16), host.activity.dp(10), host.activity.dp(16), host.activity.dp(16))
        }

        fun makeBottomPill(label: String, primary: Boolean, onClick: () -> Unit): TextView {
            return TextView(activity).apply {
                text = label
                textSize = 13.5f
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                minHeight = host.activity.dp(OrbitSpacing.MIN_TOUCH_DP)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(if (primary) palette.onPrimaryContainer else Color.WHITE)
                setPadding(host.activity.dp(12), host.activity.dp(10), host.activity.dp(12), host.activity.dp(10))
                background = OrbitUi.rippleCard(
                    fillColor = if (primary) palette.primaryContainer else Color.argb(46, 255, 255, 255),
                    radiusPx = host.activity.dp(OrbitRadii.PILL).toFloat(),
                    palette = palette
                )
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    onClick()
                }
            }
        }

        val barButtons = ArrayList<TextView>(4)
        if (hasImagePass) {
            val toggleBtn = makeBottomPill("Full Screen", primary = false) {
                showingCropped = !showingCropped
                updatePassDisplay()
            }.apply { visibility = View.GONE }
            modeToggleBtn = toggleBtn
            barButtons += toggleBtn
        }

        val copyValue = giantCode ?: qrContent
        if (!copyValue.isNullOrBlank()) {
            barButtons += makeBottomPill("Copy", primary = false) {
                activity.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(title, copyValue))
                Toast.makeText(activity, "Copied $copyValue", Toast.LENGTH_SHORT).show()
            }
        }

        val cleanTargetPkg = targetPackage.trim()
        if (cleanTargetPkg.isNotEmpty()) {
            barButtons += makeBottomPill("Open App", primary = false) {
                dialogRef.dismiss()
                launchPlaceApp(cleanTargetPkg, targetShortcutId, title)
            }
        }

        barButtons += makeBottomPill("Done", primary = true) {
            dialogRef.dismiss()
        }

        barButtons.forEachIndexed { idx, btn ->
            bottomBar.addView(btn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx < barButtons.lastIndex) marginEnd = host.activity.dp(8)
            })
        }
        root.addView(bottomBar)

        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialogRef = dialog
        dialog.setContentView(root)
        dialog.window?.let { win ->
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            WindowCompat.setDecorFitsSystemWindows(win, false)
            val attrs = win.attributes
            attrs.screenBrightness = 1.0f
            win.attributes = attrs
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        if (hasImagePass) {
            host.scope.launch {
                val loadedPair = withContext(Dispatchers.IO) {
                    val full = when {
                        !imageFileName.isNullOrBlank() -> PlacePassStore.loadPassBitmap(activity, imageFileName, maxPx = 1600)
                        imageUri != null -> ScreenshotHelper.loadThumbnail(activity, imageUri, maxPx = 1600)
                        else -> null
                    }
                    val cropped = full?.let { PassImageCropper.cropPassCodeBitmap(it) }
                    full to cropped
                }
                val (full, cropped) = loadedPair
                if (dialog.isShowing) {
                    fullPassBitmap = full
                    croppedPassBitmap = cropped
                    showingCropped = cropped != null
                    updatePassDisplay()
                } else {
                    cropped?.takeIf { !it.isRecycled && it !== full }?.recycle()
                    full?.takeIf { !it.isRecycled }?.recycle()
                }
            }
        }

        dialog.setOnDismissListener {
            qrBitmap?.takeIf { !it.isRecycled }?.recycle()
            croppedPassBitmap?.takeIf { !it.isRecycled && it !== fullPassBitmap }?.recycle()
            fullPassBitmap?.takeIf { !it.isRecycled }?.recycle()
            qrBitmap = null
            croppedPassBitmap = null
            fullPassBitmap = null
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
            title = host.activity.getString(R.string.ws_recent_screenshot),
            subtitle = item.displayName
        ) { dialog, col ->
            val img = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, host.activity.dp(16).toFloat())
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
                    title = host.activity.getString(R.string.ws_show_full_brightness),
                    subtitle = host.activity.getString(R.string.ws_instant_max_brightness_view_for_scanners_doo),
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
                    title = host.activity.getString(R.string.ws_save_as_instant_place_pass),
                    subtitle = host.activity.getString(R.string.ws_auto_show_when_nearby_or_before_calendar_eve),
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
                    title = host.activity.getString(R.string.ws_copy_screenshot),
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
                    title = host.activity.getString(R.string.ws_share_screenshot),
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
                            Toast.makeText(activity, R.string.ws_unable_to_prepare_share, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            )
            col.addView(
                OrbitUi.sheetActionRow(
                    context = activity,
                    palette = palette,
                    iconRes = R.drawable.ic_delete,
                    title = host.activity.getString(R.string.ws_delete_screenshot),
                    subtitle = host.activity.getString(R.string.ws_clear_screenshot_from_gallery),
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
                            Toast.makeText(activity, R.string.ws_screenshot_deleted, Toast.LENGTH_SHORT).show()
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
            hint = host.activity.getString(R.string.ws_place_name_e_g_ace_pickleball_concert)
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
                        Toast.makeText(activity, R.string.ws_failed_to_save_pass_image, Toast.LENGTH_SHORT).show()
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
