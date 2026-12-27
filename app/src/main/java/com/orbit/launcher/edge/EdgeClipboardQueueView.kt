package com.orbit.launcher.edge

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.orbit.launcher.AppGraph
import com.orbit.launcher.R
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.ShareHelper
import com.orbit.launcher.search.ClipKind
import com.orbit.launcher.search.ClipboardItem
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp

internal class EdgeClipboardQueueView(
    private val appContext: Context,
    private val graph: AppGraph,
    private val host: Host
) {
    interface Host {
        fun dismiss(immediate: Boolean)
        fun onPinText(title: String, text: String)
        fun onStartMultiPasteQueue(items: List<ClipboardItem>)
        fun onShowQr(rawText: String, title: String, clipboardItemId: String?, ctx: Context, palette: OrbitPalette)
        fun onHandleClipTap(item: ClipboardItem)
    }

    private var clipboardItemsContainer: LinearLayout? = null
    private var clipboardQueueBtn: TextView? = null
    private var clipboardClearBtn: TextView? = null
    private var clipboardQueueFooter: LinearLayout? = null
    private var clipboardStartQueueBtn: TextView? = null
    private var queueSelectionMode: Boolean = false
    private val selectedQueueIds = ArrayList<String>(MultiPasteQueueState.MAX_ITEMS)

    fun clear() {
        clipboardItemsContainer = null
        clipboardQueueBtn = null
        clipboardClearBtn = null
        clipboardQueueFooter = null
        clipboardStartQueueBtn = null
        queueSelectionMode = false
        selectedQueueIds.clear()
    }

    fun buildSection(ctx: Context, palette: OrbitPalette): View {
        val section = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(2), 0, ctx.dp(2), ctx.dp(6))
        }
        val header = TextView(ctx).apply {
            text = ctx.getString(R.string.ws_clipboard)
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurfaceVariant)
        }
        val queueBtn = TextView(ctx).apply {
            text = ctx.getString(R.string.ws_queue)
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(ctx.dp(8), ctx.dp(3), ctx.dp(8), ctx.dp(3))
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TICK)
                queueSelectionMode = !queueSelectionMode
                selectedQueueIds.clear()
                refresh(ctx, palette)
            }
        }
        clipboardQueueBtn = queueBtn

        val clearBtn = TextView(ctx).apply {
            text = ctx.getString(R.string.ws_clear)
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.primary)
            setPadding(ctx.dp(8), ctx.dp(2), ctx.dp(8), ctx.dp(2))
            background = OrbitUi.rippleCard(0x00000000, ctx.dp(10).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TICK)
                queueSelectionMode = false
                selectedQueueIds.clear()
                graph.clipboardVault.clear()
                refresh(ctx, palette)
            }
        }
        clipboardClearBtn = clearBtn

        topRow.addView(header, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        topRow.addView(queueBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            marginEnd = ctx.dp(4)
        })
        topRow.addView(clearBtn)
        section.addView(topRow)

        val itemsCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        clipboardItemsContainer = itemsCol
        section.addView(itemsCol)

        val queueFooter = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, ctx.dp(6), 0, 0)
        }
        val startQueueBtn = TextView(ctx).apply {
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(ctx.dp(12), ctx.dp(8), ctx.dp(12), ctx.dp(8))
            setOnClickListener {
                val allById = graph.clipboardVault.items().associateBy { it.id }
                val ordered = selectedQueueIds.mapNotNull { allById[it] }
                if (ordered.size < 2) {
                    Toast.makeText(appContext, R.string.ws_select_at_least_2_items_for_queue, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                OrbitUi.haptic(this, HapticPreset.CONFIRM)
                host.dismiss(immediate = true)
                host.onStartMultiPasteQueue(ordered)
            }
        }
        val cancelQueueBtn = TextView(ctx).apply {
            text = ctx.getString(R.string.action_cancel)
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurfaceVariant)
            setPadding(ctx.dp(12), ctx.dp(8), ctx.dp(12), ctx.dp(8))
            background = OrbitUi.rippleCard(palette.surfaceContainerHighest, ctx.dp(12).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TICK)
                queueSelectionMode = false
                selectedQueueIds.clear()
                refresh(ctx, palette)
            }
        }
        queueFooter.addView(startQueueBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = ctx.dp(6)
        })
        queueFooter.addView(cancelQueueBtn)
        clipboardQueueFooter = queueFooter
        clipboardStartQueueBtn = startQueueBtn
        section.addView(queueFooter)

        refresh(ctx, palette)
        return section
    }

    fun refresh(ctx: Context, palette: OrbitPalette) {
        val container = clipboardItemsContainer ?: return
        container.removeAllViews()
        val items = graph.clipboardVault.items().take(MultiPasteQueueState.MAX_ITEMS)
        if (items.size < 2) {
            queueSelectionMode = false
            selectedQueueIds.clear()
        } else {
            val validIds = items.mapTo(HashSet(items.size)) { it.id }
            selectedQueueIds.retainAll(validIds)
        }

        clipboardClearBtn?.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        clipboardQueueBtn?.apply {
            visibility = if (items.size >= 2) View.VISIBLE else View.GONE
            if (queueSelectionMode) {
                setTextColor(palette.onPrimaryContainer)
                background = OrbitUi.rippleCard(palette.primaryContainer, ctx.dp(10).toFloat(), palette)
            } else {
                setTextColor(palette.primary)
                background = OrbitUi.rippleCard((0x1C shl 24) or (palette.primary and 0x00FFFFFF), ctx.dp(10).toFloat(), palette)
            }
        }

        if (queueSelectionMode) {
            clipboardQueueFooter?.visibility = View.VISIBLE
            val ready = selectedQueueIds.size >= 2
            clipboardStartQueueBtn?.apply {
                text = if (ready) "Start Queue (${selectedQueueIds.size})" else "Select 2–5 items (${selectedQueueIds.size}/5)"
                setTextColor(if (ready) palette.onPrimaryContainer else palette.onSurfaceVariant)
                background = OrbitUi.rippleCard(
                    if (ready) palette.primaryContainer else palette.surfaceContainerHighest,
                    ctx.dp(12).toFloat(),
                    palette
                )
            }
        } else {
            clipboardQueueFooter?.visibility = View.GONE
        }

        if (items.isEmpty()) {
            container.addView(TextView(ctx).apply {
                text = ctx.getString(R.string.ws_copy_text_in_any_app_to_see_it_here)
                textSize = 12f
                setTextColor(palette.onSurfaceVariant)
                setPadding(ctx.dp(10), ctx.dp(10), ctx.dp(10), ctx.dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = ctx.dp(14).toFloat()
                    setColor((0x66 shl 24) or (palette.surfaceContainerHighest and 0x00FFFFFF))
                }
            })
            return
        }

        val resolvedIntent = if (!queueSelectionMode && graph.store.prefs.value.clipboardIntentChipEnabled) {
            ClipboardIntentResolver.resolve(items.first(), graph.store.fxCache.value)
        } else {
            null
        }
        if (resolvedIntent != null) {
            container.addView(buildIntentBanner(ctx, palette, items.first(), resolvedIntent, container), LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = ctx.dp(6)
            })
        }

        items.forEachIndexed { index, item ->
            container.addView(buildClipRow(ctx, palette, item), LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (index < items.lastIndex) bottomMargin = ctx.dp(5)
            })
        }
    }

    private fun buildIntentBanner(
        ctx: Context,
        palette: OrbitPalette,
        latestItem: ClipboardItem,
        resolvedIntent: ClipboardIntentResult,
        container: View
    ): View {
        val intentIconRes = when (resolvedIntent.action) {
            is ClipboardIntentAction.CleanAndShare -> R.drawable.ic_share
            is ClipboardIntentAction.InstantAnswer -> R.drawable.ic_sparkle
            is ClipboardIntentAction.NavigateAddress -> R.drawable.ic_north_west
            is ClipboardIntentAction.PinCode -> R.drawable.ic_pin
            is ClipboardIntentAction.ShowQr -> R.drawable.ic_qr_code
        }
        val triggerIntentAction = {
            when (val act = resolvedIntent.action) {
                is ClipboardIntentAction.CleanAndShare -> {
                    OrbitUi.haptic(container, HapticPreset.CONFIRM)
                    graph.clipboardVault.replaceItemText(latestItem.id, act.cleanedUrl)
                    appContext.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("Cleaned URL", act.cleanedUrl))
                    host.dismiss(immediate = true)
                    ShareHelper.shareText(appContext, act.cleanedUrl, "Share Clean Link")
                }
                is ClipboardIntentAction.InstantAnswer -> {
                    OrbitUi.haptic(container, HapticPreset.CONFIRM)
                    appContext.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("Answer", act.answer))
                    Toast.makeText(appContext, "Copied ${act.answer}", Toast.LENGTH_SHORT).show()
                }
                is ClipboardIntentAction.NavigateAddress -> {
                    OrbitUi.haptic(container, HapticPreset.TAP)
                    host.dismiss(immediate = true)
                    if (!ClipboardIntentResolver.launchAddressNavigation(appContext, act.address)) {
                        Toast.makeText(appContext, R.string.ws_no_maps_app_available, Toast.LENGTH_SHORT).show()
                    }
                }
                is ClipboardIntentAction.PinCode -> {
                    OrbitUi.haptic(container, HapticPreset.CONFIRM)
                    host.dismiss(immediate = true)
                    host.onPinText(act.label, act.code)
                }
                is ClipboardIntentAction.ShowQr -> {
                    OrbitUi.haptic(container, HapticPreset.TAP)
                    host.onShowQr(
                        rawText = act.content,
                        title = if (act.isWifi) "Wi-Fi QR" else "Clipboard QR",
                        clipboardItemId = latestItem.id,
                        ctx = ctx,
                        palette = palette
                    )
                }
            }
        }
        val intentBanner = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(10), ctx.dp(8), ctx.dp(8), ctx.dp(8))
            background = OrbitUi.rippleCard(
                fillColor = (0x24 shl 24) or (palette.primary and 0x00FFFFFF),
                radiusPx = ctx.dp(14).toFloat(),
                palette = palette,
                strokeColor = (0x55 shl 24) or (palette.primary and 0x00FFFFFF),
                strokePx = ctx.dp(1)
            )
            setOnClickListener { triggerIntentAction() }
        }
        intentBanner.addView(ImageView(ctx).apply {
            setImageDrawable(ContextCompat.getDrawable(ctx, intentIconRes))
            setColorFilter(palette.primary)
        }, LinearLayout.LayoutParams(ctx.dp(18), ctx.dp(18)).apply {
            marginEnd = ctx.dp(8)
        })
        val bannerTextCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }.apply {
            addView(TextView(ctx).apply {
                text = resolvedIntent.title
                textSize = 13f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurface)
            })
            addView(TextView(ctx).apply {
                text = resolvedIntent.subtitle
                textSize = 11f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(palette.onSurfaceVariant)
            })
        }
        intentBanner.addView(bannerTextCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = ctx.dp(6)
        })
        intentBanner.addView(TextView(ctx).apply {
            text = resolvedIntent.chipLabel
            textSize = 11f
            maxLines = 1
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onPrimaryContainer)
            setPadding(ctx.dp(9), ctx.dp(5), ctx.dp(9), ctx.dp(5))
            background = OrbitUi.rippleCard(palette.primaryContainer, ctx.dp(11).toFloat(), palette)
            setOnClickListener { triggerIntentAction() }
        })
        return intentBanner
    }

    private fun buildClipRow(
        ctx: Context,
        palette: OrbitPalette,
        item: ClipboardItem
    ): View {
        val iconRes = when (item.kind) {
            ClipKind.LINK -> R.drawable.ic_open_in_new
            ClipKind.PHONE -> R.drawable.ic_phone
            ClipKind.CODE -> R.drawable.ic_lock
            ClipKind.TEXT -> R.drawable.ic_copy
        }
        val queueOrder = if (queueSelectionMode) selectedQueueIds.indexOf(item.id) else -1
        val rowBgColor = if (queueOrder >= 0) {
            (0x28 shl 24) or (palette.primary and 0x00FFFFFF)
        } else {
            palette.surfaceContainerHighest
        }

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(10), ctx.dp(7), ctx.dp(8), ctx.dp(7))
            background = OrbitUi.rippleCard(rowBgColor, ctx.dp(14).toFloat(), palette)
            setOnClickListener {
                if (queueSelectionMode) {
                    OrbitUi.haptic(this, HapticPreset.TICK)
                    if (selectedQueueIds.contains(item.id)) {
                        selectedQueueIds.remove(item.id)
                    } else if (selectedQueueIds.size < MultiPasteQueueState.MAX_ITEMS) {
                        selectedQueueIds.add(item.id)
                    } else {
                        Toast.makeText(
                            appContext,
                            "Queue limit is ${MultiPasteQueueState.MAX_ITEMS} items",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    refresh(ctx, palette)
                } else {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    appContext.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("Clip", item.text))
                    Toast.makeText(appContext, R.string.ws_copied, Toast.LENGTH_SHORT).show()
                    host.dismiss(immediate = true)
                }
            }
        }

        if (queueSelectionMode) {
            val badge = TextView(ctx).apply {
                text = if (queueOrder >= 0) "${queueOrder + 1}" else ""
                textSize = 11f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (queueOrder >= 0) {
                        setColor(palette.primaryContainer)
                    } else {
                        setColor(Color.TRANSPARENT)
                        setStroke(ctx.dp(1), palette.outlineVariant)
                    }
                }
            }
            row.addView(badge, LinearLayout.LayoutParams(ctx.dp(20), ctx.dp(20)).apply {
                marginEnd = ctx.dp(8)
            })
        } else {
            row.addView(ImageView(ctx).apply {
                setImageDrawable(ContextCompat.getDrawable(ctx, iconRes))
                setColorFilter(palette.primary)
            }, LinearLayout.LayoutParams(ctx.dp(16), ctx.dp(16)).apply {
                marginEnd = ctx.dp(8)
            })
        }

        row.addView(TextView(ctx).apply {
            text = item.text.replace('\n', ' ')
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(palette.onSurface)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        if (!queueSelectionMode) {
            val cleanResult = if (item.kind == ClipKind.LINK) LinkCleaner.clean(item.text) else null
            if (cleanResult != null && cleanResult.isDirty) {
                row.addView(TextView(ctx).apply {
                    text = ctx.getString(R.string.ws_clean)
                    textSize = 11f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.onPrimaryContainer)
                    setPadding(ctx.dp(8), ctx.dp(4), ctx.dp(8), ctx.dp(4))
                    background = OrbitUi.rippleCard(palette.primaryContainer, ctx.dp(10).toFloat(), palette)
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticPreset.CONFIRM)
                        graph.clipboardVault.replaceItemText(item.id, cleanResult.cleaned)
                        appContext.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("Cleaned URL", cleanResult.cleaned))
                        Toast.makeText(
                            appContext,
                            "Cleaned ${cleanResult.removedCount} tracker(s) & copied",
                            Toast.LENGTH_SHORT
                        ).show()
                        refresh(ctx, palette)
                    }
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = ctx.dp(6)
                })
            } else if (item.kind == ClipKind.LINK || item.kind == ClipKind.PHONE) {
                val pillLabel = if (item.kind == ClipKind.LINK) "Open" else "Call"
                row.addView(TextView(ctx).apply {
                    text = pillLabel
                    textSize = 11f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.onPrimaryContainer)
                    setPadding(ctx.dp(8), ctx.dp(4), ctx.dp(8), ctx.dp(4))
                    background = OrbitUi.rippleCard(palette.primaryContainer, ctx.dp(10).toFloat(), palette)
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticPreset.TAP)
                        host.onHandleClipTap(item)
                    }
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = ctx.dp(6)
                })
            }

            row.addView(ImageView(ctx).apply {
                setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_qr_code))
                setColorFilter(palette.onSurfaceVariant)
                contentDescription = ctx.getString(R.string.ws_show_qr_code)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(ctx.dp(5), ctx.dp(5), ctx.dp(5), ctx.dp(5))
                background = OrbitUi.rippleCard(0x00000000, ctx.dp(10).toFloat(), palette)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    host.onShowQr(item.text, "Clipboard QR", item.id, ctx, palette)
                }
            }, LinearLayout.LayoutParams(ctx.dp(28), ctx.dp(28)).apply {
                marginStart = ctx.dp(4)
            })

            row.addView(ImageView(ctx).apply {
                setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_pin))
                setColorFilter(palette.onSurfaceVariant)
                contentDescription = ctx.getString(R.string.ws_pin_floating_card)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(ctx.dp(5), ctx.dp(5), ctx.dp(5), ctx.dp(5))
                background = OrbitUi.rippleCard(0x00000000, ctx.dp(10).toFloat(), palette)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.CONFIRM)
                    host.dismiss(immediate = true)
                    host.onPinText("Pinned Clip", item.text)
                }
            }, LinearLayout.LayoutParams(ctx.dp(28), ctx.dp(28)).apply {
                marginStart = ctx.dp(2)
            })
        }
        return row
    }
}
