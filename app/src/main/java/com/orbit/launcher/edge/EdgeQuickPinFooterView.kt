package com.orbit.launcher.edge

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.orbit.launcher.AppGraph
import com.orbit.launcher.R
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.search.InlineGhostEditText
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp

internal object EdgeQuickPinFooterView {

    fun buildHeaderRow(
        ctx: Context,
        palette: OrbitPalette,
        side: EdgeSide,
        onDismiss: () -> Unit
    ): View {
        var swipeStartX = 0f
        var swipeActive = false
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(2), ctx.dp(2), ctx.dp(2), ctx.dp(2))
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        swipeStartX = ev.rawX
                        swipeActive = true
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!swipeActive) return@setOnTouchListener false
                        val dx = ev.rawX - swipeStartX
                        val outward = if (side == EdgeSide.RIGHT) dx else -dx
                        if (outward > ctx.dp(36)) {
                            swipeActive = false
                            OrbitUi.haptic(this, HapticPreset.TICK)
                            onDismiss()
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        swipeActive = false
                        false
                    }
                    else -> false
                }
            }
        }

        val badge = TextView(ctx).apply {
            text = ctx.getString(R.string.ws_orbit_edge)
            textSize = 10.5f
            letterSpacing = 0.08f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.primary)
            setPadding(ctx.dp(8), ctx.dp(3), ctx.dp(8), ctx.dp(3))
            background = GradientDrawable().apply {
                cornerRadius = ctx.dp(10).toFloat()
                setColor((0x20 shl 24) or (palette.primary and 0x00FFFFFF))
            }
        }

        val pillWrap = FrameLayout(ctx)
        val pill = View(ctx).apply {
            background = GradientDrawable().apply {
                cornerRadius = ctx.dp(999).toFloat()
                setColor((0x55 shl 24) or (palette.onSurfaceVariant and 0x00FFFFFF))
            }
        }
        pillWrap.addView(pill, FrameLayout.LayoutParams(ctx.dp(32), ctx.dp(4), Gravity.CENTER))

        val closeBtn = ImageView(ctx).apply {
            setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_close))
            setColorFilter(palette.onSurfaceVariant)
            contentDescription = ctx.getString(R.string.ws_close_edge_panel)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(ctx.dp(6), ctx.dp(6), ctx.dp(6), ctx.dp(6))
            background = OrbitUi.rippleCard(0x00000000, ctx.dp(14).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TICK)
                onDismiss()
            }
        }

        container.addView(badge, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        container.addView(pillWrap, LinearLayout.LayoutParams(0, ctx.dp(24), 1f))
        container.addView(closeBtn, LinearLayout.LayoutParams(ctx.dp(30), ctx.dp(30)))
        return container
    }

    fun buildQuickPinSection(
        ctx: Context,
        graph: AppGraph,
        palette: OrbitPalette,
        canPinScreenshot: Boolean,
        onPinLatestScreenshot: () -> Unit,
        onPinText: (String, String) -> Unit,
        onShowQr: (rawText: String, title: String, ctx: Context, palette: OrbitPalette) -> Unit,
        onDismissImmediate: () -> Unit
    ): View? {
        val publicNotes = graph.store.notes.value
            .asSequence()
            .filter { !it.isPrivate && it.text.isNotBlank() }
            .take(3)
            .toList()
        if (!canPinScreenshot && publicNotes.isEmpty()) return null

        val section = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        section.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.ws_pin_over_apps)
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurfaceVariant)
            setPadding(ctx.dp(2), 0, ctx.dp(2), ctx.dp(6))
        })

        val chipsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        if (canPinScreenshot) {
            val shotChip = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.dp(10), ctx.dp(7), ctx.dp(10), ctx.dp(7))
                background = OrbitUi.rippleCard(palette.surfaceContainerHighest, ctx.dp(14).toFloat(), palette)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.CONFIRM)
                    onDismissImmediate()
                    onPinLatestScreenshot()
                }
            }
            shotChip.addView(ImageView(ctx).apply {
                setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_image))
                setColorFilter(palette.primary)
            }, LinearLayout.LayoutParams(ctx.dp(15), ctx.dp(15)).apply { marginEnd = ctx.dp(6) })
            shotChip.addView(TextView(ctx).apply {
                text = ctx.getString(R.string.ws_latest_screenshot)
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurface)
            })
            chipsRow.addView(shotChip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (publicNotes.isNotEmpty()) marginEnd = ctx.dp(6)
            })
        }

        publicNotes.forEachIndexed { idx, note ->
            val noteChip = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.dp(10), ctx.dp(6), ctx.dp(6), ctx.dp(6))
                background = OrbitUi.rippleCard(palette.surfaceContainerHighest, ctx.dp(14).toFloat(), palette)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.CONFIRM)
                    onDismissImmediate()
                    onPinText(if (note.isTask) "Pinned Task" else "Pinned Note", note.text)
                }
            }
            noteChip.addView(ImageView(ctx).apply {
                setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_pin))
                setColorFilter(palette.primary)
            }, LinearLayout.LayoutParams(ctx.dp(14), ctx.dp(14)).apply { marginEnd = ctx.dp(5) })
            noteChip.addView(TextView(ctx).apply {
                text = note.text.replace('\n', ' ')
                textSize = 12f
                maxLines = 1
                maxWidth = ctx.dp(148)
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(palette.onSurface)
            })
            noteChip.addView(ImageView(ctx).apply {
                setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_qr_code))
                setColorFilter(palette.onSurfaceVariant)
                contentDescription = ctx.getString(R.string.ws_note_qr_code)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(ctx.dp(4), ctx.dp(4), ctx.dp(4), ctx.dp(4))
                background = OrbitUi.rippleCard(0x00000000, ctx.dp(8).toFloat(), palette)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    onShowQr(note.text, "Note QR", ctx, palette)
                }
            }, LinearLayout.LayoutParams(ctx.dp(24), ctx.dp(24)).apply { marginStart = ctx.dp(4) })

            chipsRow.addView(noteChip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (idx < publicNotes.lastIndex) marginEnd = ctx.dp(6)
            })
        }

        val hScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(chipsRow)
        }
        section.addView(hScroll)
        return section
    }

    fun buildUtilityFooter(
        ctx: Context,
        palette: OrbitPalette,
        searchInput: InlineGhostEditText,
        onFocusAndShowKeyboard: (View) -> Unit,
        onOpenPlace: (Context, OrbitPalette) -> Unit,
        onOpenHome: () -> Unit,
        onOpenSettings: () -> Unit
    ): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val actions = listOf(
            Triple(R.drawable.ic_note, "Note") {
                searchInput.hint = ctx.getString(R.string.ws_n_save_a_quick_note_or_t_task)
                searchInput.setText("n ")
                searchInput.setSelection(searchInput.text?.length ?: 0)
                onFocusAndShowKeyboard(searchInput)
            },
            Triple(R.drawable.ic_sparkle, "Calc") {
                searchInput.hint = ctx.getString(R.string.ws_try_15_of_84_or_50_usd_to_eur)
                searchInput.setText("")
                onFocusAndShowKeyboard(searchInput)
            },
            Triple(R.drawable.ic_pin, "Place") {
                onOpenPlace(ctx, palette)
            },
            Triple(R.drawable.ic_apps, "Home") {
                onOpenHome()
            },
            Triple(R.drawable.ic_settings, "Settings") {
                onOpenSettings()
            }
        )

        actions.forEachIndexed { idx, (iconRes, label, onClick) ->
            val pill = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(ctx.dp(4), ctx.dp(8), ctx.dp(4), ctx.dp(8))
                background = OrbitUi.rippleCard(palette.surfaceContainerHighest, ctx.dp(14).toFloat(), palette)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    onClick()
                }
            }
            pill.addView(ImageView(ctx).apply {
                setImageDrawable(ContextCompat.getDrawable(ctx, iconRes))
                setColorFilter(palette.primary)
            }, LinearLayout.LayoutParams(ctx.dp(18), ctx.dp(18)))
            pill.addView(TextView(ctx).apply {
                text = label
                textSize = 10.5f
                maxLines = 1
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurface)
                setPadding(0, ctx.dp(3), 0, 0)
            })
            row.addView(pill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx < actions.lastIndex) marginEnd = ctx.dp(5)
            })
        }
        return row
    }
}
