package com.orbit.launcher.edge

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Process
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.orbit.launcher.AppGraph
import com.orbit.launcher.R
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.smartspace.InstantPlaceCardEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Manages the inline QR code viewer and Instant Place Card quick-save panel
 * inside [EdgePanelOverlay].
 */
internal class EdgePlaceAndQrController(
    private val host: Host
) {
    interface Host {
        val appContext: Context
        val graph: AppGraph
        val qrContainer: LinearLayout?
        val savePlaceContainer: LinearLayout?
        fun prepareInlineSubView()
        fun restoreMainView(refreshClipboard: Boolean)
        fun dismissOverlay(immediate: Boolean)
        fun pinText(title: String, text: String)
        fun savePlaceCaptureScreen(placeName: String, targetPackage: String, matchAnyBranch: Boolean)
        fun savePlaceAppOrShortcut(
            placeName: String,
            targetPackage: String,
            shortcutId: String,
            shortcutLabel: String,
            matchAnyBranch: Boolean
        )
        fun addPlaceBranchHere(existingCardId: String)
    }

    private val qrScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var qrJob: Job? = null
    private var activeQrBitmap: Bitmap? = null

    fun showQrView(
        rawText: String,
        title: String,
        clipboardItemId: String?,
        ctx: Context,
        palette: OrbitPalette,
        dp: (Int) -> Int
    ) {
        val qrBox = host.qrContainer ?: return
        qrJob?.cancel()
        host.prepareInlineSubView()
        qrBox.removeAllViews()
        qrBox.visibility = View.VISIBLE

        var currentText = rawText.trim()

        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(8))
        }
        headerRow.addView(TextView(ctx).apply {
            text = "$title • 100% Offline"
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        qrBox.addView(headerRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        val qrImageWrap = FrameLayout(ctx).apply {
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.WHITE)
            }
        }
        val qrImageView = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        qrImageWrap.addView(qrImageView, FrameLayout.LayoutParams(dp(196), dp(196), Gravity.CENTER))
        qrBox.addView(qrImageWrap, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(8)
        })

        val previewText = TextView(ctx).apply {
            textSize = 12f
            maxLines = 2
            gravity = Gravity.CENTER
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(palette.onSurfaceVariant)
        }
        qrBox.addView(previewText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = dp(8)
        })

        val cleanBannerBtn = TextView(ctx).apply {
            textSize = 11.5f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onPrimaryContainer)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = OrbitUi.rippleCard(palette.primaryContainer, dp(12).toFloat(), palette)
            visibility = View.GONE
        }
        qrBox.addView(cleanBannerBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(8)
        })

        fun renderQrState() {
            val textToEncode = currentText
            val targetPx = dp(196)
            previewText.text = textToEncode
            qrJob?.cancel()
            qrJob = qrScope.launch {
                val bmp = withContext(Dispatchers.Default) {
                    val matrix = QrCodeEncoder.encode(textToEncode) ?: return@withContext null
                    QrCodeEncoder.renderBitmap(matrix, targetPx)
                }
                if (host.qrContainer !== qrBox || qrBox.visibility != View.VISIBLE) {
                    if (bmp != null && !bmp.isRecycled) bmp.recycle()
                    return@launch
                }
                val prevBmp = activeQrBitmap
                if (bmp != null) {
                    qrImageView.setImageBitmap(bmp)
                    activeQrBitmap = bmp
                    qrImageWrap.visibility = View.VISIBLE
                } else {
                    qrImageView.setImageDrawable(null)
                    activeQrBitmap = null
                    qrImageWrap.visibility = View.GONE
                    previewText.text = "Text exceeds 271-byte offline QR limit\n$textToEncode"
                }
                if (prevBmp != null && prevBmp != activeQrBitmap && !prevBmp.isRecycled) {
                    qrBox.post { if (!prevBmp.isRecycled) prevBmp.recycle() }
                }
            }

            val clean = LinkCleaner.clean(currentText)
            if (clean.isDirty) {
                cleanBannerBtn.visibility = View.VISIBLE
                cleanBannerBtn.text = "Clean ${clean.removedCount} Tracker(s)"
                cleanBannerBtn.setOnClickListener {
                    OrbitUi.haptic(it, HapticPreset.CONFIRM)
                    currentText = clean.cleaned
                    if (clipboardItemId != null) {
                        host.graph.clipboardVault.replaceItemText(clipboardItemId, clean.cleaned)
                    }
                    host.appContext.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("Cleaned URL", clean.cleaned))
                    Toast.makeText(host.appContext, R.string.ws_link_cleaned_qr_updated, Toast.LENGTH_SHORT).show()
                    renderQrState()
                }
            } else {
                cleanBannerBtn.visibility = View.GONE
            }
        }
        renderQrState()

        val actionRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val backBtn = TextView(ctx).apply {
            text = context.getString(R.string.settings_back)
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(12).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TICK)
                closeQrView()
            }
        }
        val copyBtn = TextView(ctx).apply {
            text = context.getString(R.string.ws_copy)
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(12).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.CONFIRM)
                host.appContext.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("QR Text", currentText))
                Toast.makeText(host.appContext, R.string.ws_copied, Toast.LENGTH_SHORT).show()
            }
        }
        val pinBtn = TextView(ctx).apply {
            text = context.getString(R.string.ws_pin)
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onPrimaryContainer)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = OrbitUi.rippleCard(palette.primaryContainer, dp(12).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.CONFIRM)
                host.dismissOverlay(true)
                host.pinText("Pinned Reference", currentText)
            }
        }

        actionRow.addView(backBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        actionRow.addView(copyBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        actionRow.addView(pinBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        qrBox.addView(actionRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
    }

    fun closeQrView() {
        val qrBox = host.qrContainer ?: return
        qrBox.removeAllViews()
        qrBox.visibility = View.GONE
        recycleQrBitmap()
        host.restoreMainView(refreshClipboard = true)
    }

    fun showSavePlaceView(
        fgPackage: String?,
        ctx: Context,
        palette: OrbitPalette,
        dp: (Int) -> Int
    ) {
        val box = host.savePlaceContainer ?: return
        host.prepareInlineSubView()
        box.removeAllViews()
        box.visibility = View.VISIBLE

        val cleanPkg = fgPackage?.trim()?.takeIf { it.isNotEmpty() && it != host.appContext.packageName }.orEmpty()
        val resolvedAppLabel = if (cleanPkg.isNotEmpty()) {
            host.graph.catalog.snapshot.value.apps.firstOrNull { it.key.packageName == cleanPkg }?.label
                ?: runCatching {
                    val ai = host.appContext.packageManager.getApplicationInfo(cleanPkg, 0)
                    host.appContext.packageManager.getApplicationLabel(ai).toString()
                }.getOrNull().orEmpty()
        } else {
            ""
        }
        val defaultName = resolvedAppLabel.ifBlank { "" }
        val passiveFix = InstantPlaceCardEngine.readPassiveLocation(host.appContext)
        val hasFine = InstantPlaceCardEngine.hasFineLocationPermission(host.appContext)
        var matchAnyBranch = host.graph.store.prefs.value.onlineFeaturesEnabled

        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(8))
        }
        headerRow.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.ws_save_instant_place)
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.settings_back)
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(10).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TICK)
                closeSavePlaceView()
            }
        })
        box.addView(headerRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        val maxBodyH = (ctx.resources.displayMetrics.heightPixels * 0.54f).roundToInt()
        val bodyScroll = object : ScrollView(ctx) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val mode = MeasureSpec.getMode(heightMeasureSpec)
                val size = MeasureSpec.getSize(heightMeasureSpec)
                val cappedH = if (mode == MeasureSpec.UNSPECIFIED) maxBodyH else min(size, maxBodyH)
                super.onMeasure(
                    widthMeasureSpec,
                    MeasureSpec.makeMeasureSpec(cappedH, MeasureSpec.AT_MOST)
                )
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val bodyCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        bodyScroll.addView(bodyCol, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ))
        box.addView(bodyScroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        val nameInput = EditText(ctx).apply {
            setText(defaultName)
            hint = ctx.getString(R.string.ws_place_name_e_g_costco)
            textSize = 14f
            maxLines = 1
            isSingleLine = true
            setTextColor(palette.onSurface)
            setHintTextColor(palette.onSurfaceVariant)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(palette.surfaceContainerHighest)
                setStroke(dp(1), OrbitUi.frostedStrokeColor(palette, subtle = true))
            }
        }
        bodyCol.addView(nameInput, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) })

        val statusRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(8))
        }
        val locStatusText = when {
            passiveFix != null && hasFine -> "Current location ready (350m)"
            passiveFix != null -> "Current location ready (1500m)"
            else -> "No location fix yet — Maps/Any Branch"
        }
        statusRow.addView(TextView(ctx).apply {
            text = locStatusText
            textSize = 11f
            setTextColor(palette.onSurfaceVariant)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })

        val anyBranchChip = TextView(ctx).apply {
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(9), dp(5), dp(9), dp(5))
        }
        fun renderAnyBranchChip() {
            anyBranchChip.text = if (matchAnyBranch) "Any Branch: ON" else "Any Branch: OFF"
            anyBranchChip.setTextColor(if (matchAnyBranch) palette.onPrimaryContainer else palette.onSurfaceVariant)
            anyBranchChip.background = OrbitUi.rippleCard(
                if (matchAnyBranch) palette.primaryContainer else palette.surfaceContainerHighest,
                dp(10).toFloat(),
                palette
            )
        }
        renderAnyBranchChip()
        anyBranchChip.setOnClickListener {
            OrbitUi.haptic(it, HapticPreset.TICK)
            matchAnyBranch = !matchAnyBranch
            renderAnyBranchChip()
        }
        statusRow.addView(anyBranchChip)
        bodyCol.addView(statusRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        fun currentPlaceName(): String {
            val typed = nameInput.text?.toString()?.trim().orEmpty()
            return typed.ifBlank { defaultName.ifBlank { cleanPkg.ifBlank { "My Place" } } }
        }

        fun buildActionOptionRow(
            iconRes: Int,
            title: String,
            subtitle: String,
            highlight: Boolean = false,
            onClick: () -> Unit
        ): View {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = OrbitUi.rippleCard(
                    if (highlight) palette.primaryContainer else palette.surfaceContainerHighest,
                    dp(14).toFloat(),
                    palette
                )
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.CONFIRM)
                    onClick()
                }
            }
            val fgColor = if (highlight) palette.onPrimaryContainer else palette.onSurface
            val subColor = if (highlight) palette.onPrimaryContainer else palette.onSurfaceVariant
            row.addView(ImageView(ctx).apply {
                setImageDrawable(ContextCompat.getDrawable(ctx, iconRes))
                setColorFilter(if (highlight) palette.onPrimaryContainer else palette.primary)
            }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(10) })
            val textCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            textCol.addView(TextView(ctx).apply {
                text = title
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(fgColor)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            textCol.addView(TextView(ctx).apply {
                text = subtitle
                textSize = 11f
                setTextColor(subColor)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            return row
        }

        val existingCards = host.graph.store.placeCards.value
        val existingCard = InstantPlaceCardEngine.findExistingCardForQuickSave(
            cards = existingCards,
            targetPackage = cleanPkg,
            placeName = defaultName
        )

        if (existingCard != null && passiveFix != null) {
            bodyCol.addView(
                buildActionOptionRow(
                    iconRes = R.drawable.ic_pin,
                    title = ctx.getString(R.string.ws_add_this_location_as_another_branch),
                    subtitle = "Adds current pin to \"${existingCard.name}\"",
                    highlight = true
                ) {
                    host.dismissOverlay(true)
                    host.addPlaceBranchHere(existingCard.id)
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            )
        }

        bodyCol.addView(
            buildActionOptionRow(
                iconRes = R.drawable.ic_qr_code,
                title = ctx.getString(R.string.ws_capture_qr_pass_on_screen),
                subtitle = ctx.getString(R.string.ws_saves_current_screen_offline_no_google_photo),
                highlight = existingCard == null
            ) {
                val chosenName = currentPlaceName()
                host.dismissOverlay(true)
                host.savePlaceCaptureScreen(chosenName, cleanPkg, matchAnyBranch)
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        )

        if (cleanPkg.isNotEmpty()) {
            val shortcuts = loadForegroundAppShortcuts(cleanPkg)
            shortcuts.forEach { sc ->
                val scLabel = (sc.shortLabel ?: sc.longLabel)?.toString()?.trim()
                    .orEmpty()
                    .ifBlank { sc.id }
                bodyCol.addView(
                    buildActionOptionRow(
                        iconRes = R.drawable.ic_sparkle,
                        title = "Shortcut: $scLabel",
                        subtitle = "Jumps directly via ${resolvedAppLabel.ifBlank { cleanPkg }} shortcut"
                    ) {
                        val chosenName = currentPlaceName()
                        host.dismissOverlay(true)
                        host.savePlaceAppOrShortcut(chosenName, cleanPkg, sc.id, scLabel, matchAnyBranch)
                    },
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                )
            }

            bodyCol.addView(
                buildActionOptionRow(
                    iconRes = R.drawable.ic_apps,
                    title = "Open ${resolvedAppLabel.ifBlank { cleanPkg }}",
                    subtitle = ctx.getString(R.string.ws_str_1_tap_launch_whenever_you_re_nearby)
                ) {
                    val chosenName = currentPlaceName()
                    host.dismissOverlay(true)
                    host.savePlaceAppOrShortcut(chosenName, cleanPkg, "", "", matchAnyBranch)
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(4) }
            )
        }
    }

    fun closeSavePlaceView() {
        val box = host.savePlaceContainer ?: return
        box.removeAllViews()
        box.visibility = View.GONE
        host.restoreMainView(refreshClipboard = false)
    }

    fun clear() {
        qrJob?.cancel()
        qrJob = null
        val qrBox = host.qrContainer
        qrBox?.removeAllViews()
        host.savePlaceContainer?.removeAllViews()
        recycleQrBitmap(qrBox)
    }

    private fun recycleQrBitmap(postHost: View? = host.qrContainer) {
        val bmp = activeQrBitmap
        activeQrBitmap = null
        if (bmp != null && !bmp.isRecycled) {
            if (postHost != null) {
                postHost.post { if (!bmp.isRecycled) bmp.recycle() }
            } else {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }
        }
    }

    private fun loadForegroundAppShortcuts(packageName: String): List<ShortcutInfo> {
        val la = host.appContext.getSystemService(LauncherApps::class.java) ?: return emptyList()
        if (!la.hasShortcutHostPermission()) return emptyList()
        val query = LauncherApps.ShortcutQuery().apply {
            setPackage(packageName)
            setQueryFlags(
                LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC
            )
        }
        return runCatching {
            la.getShortcuts(query, Process.myUserHandle()).orEmpty().take(3)
        }.getOrDefault(emptyList())
    }
}
