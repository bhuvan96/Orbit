package com.orbit.launcher.workspace

import android.content.Context
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.orbit.launcher.R
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.PendingIntentHelper
import com.orbit.launcher.smartspace.CatchUpPartition
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp

/**
 * Self-contained Quiet Digest / Catch-Up Capsule card rendered inside [FeedPaneView].
 */
internal class FeedDigestSectionView(
    context: Context,
    private val onRemoveDigestPackage: (String) -> Unit
) : LinearLayout(context) {
    private val headerTitle = TextView(context)
    private val clearBtn = TextView(context)
    private val clearWrap = FrameLayout(context)
    private val listCol = LinearLayout(context)

    private var expanded = false
    private var partition = CatchUpPartition(emptyList(), emptyList(), 0, false)
    private var focusMode: FocusMode = FocusMode.ALL
    private var palette: OrbitPalette? = null

    init {
        orientation = VERTICAL
        setPadding(context.dp(16), context.dp(10), context.dp(12), context.dp(14))
        visibility = GONE

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener {
                OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
                expanded = !expanded
                render()
            }
        }
        headerTitle.apply {
            text = context.getString(R.string.ws_catch_up_capsule)
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        clearBtn.apply {
            text = context.getString(R.string.ws_clear_all_2)
            textSize = 12f
            gravity = Gravity.CENTER
            isDuplicateParentStateEnabled = true
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(12), context.dp(5), context.dp(12), context.dp(5))
        }
        clearWrap.apply {
            minimumWidth = context.dp(48)
            minimumHeight = context.dp(48)
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(R.string.ws_clear_all_catch_up_capsule_notifications)
            setOnClickListener {
                OrbitUi.haptic(it, HapticFeedbackConstants.CONFIRM)
                val keys = partition.capsuleGroups
                    .flatMap { group -> group.items }
                    .mapNotNull { item ->
                        item.key.takeIf { k -> k.isNotBlank() && (item.isClearable || item.autoCancel) }
                    }
                if (keys.isNotEmpty()) OrbitNotificationListener.dismissNotifications(keys)
            }
            addView(clearBtn, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        header.addView(headerTitle, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(clearWrap, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(48)))
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        listCol.orientation = VERTICAL
        addView(listCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        background = OrbitUi.frostedCard(palette, context.dp(24).toFloat(), context.dp(1))
        headerTitle.setTextColor(palette.primary)
        clearBtn.setTextColor(palette.primary)
        clearBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, context.dp(14).toFloat(), palette)
        render()
    }

    fun update(partition: CatchUpPartition, focusMode: FocusMode) {
        this.partition = partition
        this.focusMode = focusMode
        render()
    }

    private fun render() {
        val p = palette ?: return
        val groups = partition.capsuleGroups
        if (groups.isEmpty()) {
            visibility = GONE
            listCol.removeAllViews()
            return
        }
        visibility = VISIBLE
        val count = partition.totalCapsuleCount
        val arrow = if (expanded) "▴" else "▾"
        headerTitle.text = if (partition.isFocusCaptureActive) {
            "Catch-Up Capsule • $count (${FocusModeFilter.label(focusMode)}) $arrow"
        } else {
            "Quiet Digest • $count $arrow"
        }
        clearWrap.visibility = if (groups.any { it.hasAnyClearable }) VISIBLE else GONE
        listCol.removeAllViews()
        if (!expanded) {
            val summaryApps = groups.take(3).joinToString(", ") { "${it.appLabel} (${it.items.size})" }
            listCol.addView(TextView(context).apply {
                text = "${groups.size} app${if (groups.size == 1) "" else "s"} held quietly: $summaryApps"
                textSize = 13f
                setTextColor(p.onSurfaceVariant)
            })
            return
        }

        for (group in groups.take(10)) {
            val lead = group.items.first()
            val openLatest: (View) -> Unit = { anchor ->
                OrbitUi.haptic(anchor, HapticFeedbackConstants.KEYBOARD_TAP)
                val launched = PendingIntentHelper.sendOrLaunchPackage(
                    context = context,
                    pendingIntent = lead.contentIntent,
                    packageName = group.packageName
                )
                if (launched && lead.autoCancel && lead.key.isNotBlank()) {
                    OrbitNotificationListener.dismissNotification(lead.key)
                }
            }
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(8), context.dp(8), context.dp(4), context.dp(8))
                isClickable = true
                isFocusable = true
                background = OrbitUi.rippleCard(p.surface, context.dp(14).toFloat(), p)
                setOnClickListener { openLatest(it) }
            }
            val col = LinearLayout(context).apply { orientation = VERTICAL }
            col.addView(TextView(context).apply {
                text = "${group.appLabel} • ${group.items.size}"
                textSize = 13.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(p.onSurface)
            })
            val previewText = listOfNotNull(
                lead.title.takeIf { it.isNotBlank() },
                lead.text.takeIf { it.isNotBlank() }
            ).joinToString(": ")
            if (previewText.isNotBlank()) {
                col.addView(TextView(context).apply {
                    text = previewText
                    textSize = 12f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(p.onSurfaceVariant)
                })
            }
            row.addView(col, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(4) })

            fun addCapsuleActionPill(label: String, cd: String, accent: Boolean, onClick: (View) -> Unit) {
                val wrap = FrameLayout(context).apply {
                    minimumWidth = context.dp(44)
                    minimumHeight = context.dp(48)
                    isClickable = true
                    isFocusable = true
                    contentDescription = cd
                    setOnClickListener(onClick)
                }
                val pill = TextView(context).apply {
                    text = label
                    textSize = 11f
                    gravity = Gravity.CENTER
                    isDuplicateParentStateEnabled = true
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setPadding(context.dp(8), context.dp(4), context.dp(8), context.dp(4))
                    setTextColor(if (accent) p.onPrimaryContainer else p.primary)
                    background = OrbitUi.rippleCard(
                        if (accent) p.primaryContainer else p.surfaceContainerHighest,
                        context.dp(10).toFloat(),
                        p
                    )
                }
                wrap.addView(pill, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
                row.addView(wrap, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(48)))
            }

            addCapsuleActionPill("Open", "Open ${group.appLabel}", true, openLatest)
            if (group.hasAnyClearable) {
                addCapsuleActionPill("Clear", "Clear ${group.appLabel} notifications", false) { v ->
                    OrbitUi.haptic(v, HapticFeedbackConstants.CONFIRM)
                    val keys = group.items.mapNotNull { item ->
                        item.key.takeIf { k -> k.isNotBlank() && (item.isClearable || item.autoCancel) }
                    }
                    if (keys.isNotEmpty()) OrbitNotificationListener.dismissNotifications(keys)
                }
            }
            if (group.isManualDigest) {
                addCapsuleActionPill("Restore", "Remove ${group.appLabel} from Quiet Digest", false) { v ->
                    OrbitUi.haptic(v, HapticFeedbackConstants.KEYBOARD_TAP)
                    onRemoveDigestPackage(group.packageName)
                    Toast.makeText(context, "${group.appLabel} restored to Smartspace", Toast.LENGTH_SHORT).show()
                }
            }

            listCol.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(6)
            })
        }
    }
}
