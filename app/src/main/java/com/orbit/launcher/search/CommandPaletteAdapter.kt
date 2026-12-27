package com.orbit.launcher.search

import com.orbit.launcher.ui.dp
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.materialswitch.MaterialSwitch
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.ui.OrbitUi
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure Kotlin helper for Google-style autocomplete highlighting:
 * returns the matched typed prefix length so the untyped suffix can be emphasized in bold.
 */
object SuggestionTextFormatter {
    fun prefixMatchLength(rawInput: String, suggestion: String): Int {
        val trimmed = rawInput.trimStart()
        val core = when {
            trimmed.startsWith("?") -> trimmed.substring(1).trimStart()
            trimmed.length >= 2 && (trimmed[0] == 'g' || trimmed[0] == 'G') && trimmed[1] == ' ' ->
                trimmed.substring(2).trimStart()
            else -> trimmed
        }
        if (core.isEmpty() || core.length >= suggestion.length) return 0
        return if (suggestion.startsWith(core, ignoreCase = true)) core.length else 0
    }
}

internal data class PaletteAdapterRow(
    val result: SearchResult,
    val highlightQuery: String = ""
)

/**
 * DiffUtil-backed ListAdapter and reusable ViewHolder for Command Palette search results.
 */
internal class CommandPaletteAdapter(
    private val paletteProvider: () -> OrbitPalette,
    private val iconPipelineProvider: () -> IconPipeline?,
    private val findAppByPackage: (String, Long?) -> AppEntry?,
    private val isGroupExpanded: (String) -> Boolean,
    private val onResultClick: (SearchResult, View) -> Unit,
    private val onToggleNotificationGroup: (String, Int) -> Unit,
    private val onExpandedNotificationClick: (NotificationEntry, List<String>) -> Unit,
    private val onPinShortcutResult: (SearchResult.ShortcutResult) -> Unit = {},
    private val onFillSuggestion: (String) -> Unit = {},
    private val onToggleSetting: ((SearchResult.SettingResult, Boolean) -> Unit)? = null,
    private val queryProvider: () -> String = { "" }
) : ListAdapter<PaletteAdapterRow, CommandPaletteAdapter.PaletteVH>(SearchResultDiffCallback) {

    fun submit(newItems: List<SearchResult>) {
        val activeQuery = queryProvider()
        val rows = newItems.map { item ->
            PaletteAdapterRow(
                result = item,
                highlightQuery = if (item is SearchResult.WebSuggestion && !item.isDirectAnswer && item.url.isNullOrBlank()) {
                    activeQuery
                } else {
                    ""
                }
            )
        }
        submitList(rows)
    }

    fun indexOf(id: String): Int = currentList.indexOfFirst { it.result.id == id }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PaletteVH {
        val density = parent.resources.displayMetrics.density
        val card = LinearLayout(parent.context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = RecyclerView.LayoutParams(
                RecyclerView.LayoutParams.MATCH_PARENT,
                RecyclerView.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (6 * density).roundToInt()
            }
        }
        return PaletteVH(card)
    }

    override fun onBindViewHolder(holder: PaletteVH, position: Int) {
        val row = getItem(position)
        holder.bind(row.result, row.highlightQuery)
    }

    private object SearchResultDiffCallback : DiffUtil.ItemCallback<PaletteAdapterRow>() {
        override fun areItemsTheSame(oldItem: PaletteAdapterRow, newItem: PaletteAdapterRow): Boolean =
            oldItem.result.id == newItem.result.id && oldItem.result::class == newItem.result::class

        override fun areContentsTheSame(oldItem: PaletteAdapterRow, newItem: PaletteAdapterRow): Boolean =
            oldItem == newItem
    }

    inner class PaletteVH(val card: LinearLayout) : RecyclerView.ViewHolder(card) {
        private val density = card.resources.displayMetrics.density
        private var lastFillPaletteHash: Int = Int.MIN_VALUE
        private val cardBg = GradientDrawable().apply {
            cornerRadius = itemView.dp(20).toFloat()
        }
        private val pillBg = GradientDrawable().apply {
            cornerRadius = itemView.dp(14).toFloat()
        }
        private val headerRow = LinearLayout(card.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(itemView.dp(12), itemView.dp(8), itemView.dp(12), itemView.dp(8))
        }
        private val expandedContainer = LinearLayout(card.context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(itemView.dp(10), 0, itemView.dp(10), itemView.dp(8))
        }
        private val mediumTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        private val icon = ImageView(card.context)
        private val col = LinearLayout(card.context).apply { orientation = LinearLayout.VERTICAL }
        private val title = TextView(card.context).apply {
            textSize = 15f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = mediumTypeface
        }
        private val subtitle = TextView(card.context).apply {
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val pill = TextView(card.context).apply {
            textSize = 11.5f
            maxLines = 1
            isSingleLine = true
            setPadding(itemView.dp(10), itemView.dp(4), itemView.dp(10), itemView.dp(4))
        }
        private val toggleSwitch = MaterialSwitch(card.context).apply {
            visibility = View.GONE
            isFocusable = false
        }
        private val fillButton = ImageView(card.context).apply {
            setImageDrawable(ContextCompat.getDrawable(card.context, R.drawable.ic_north_west))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(itemView.dp(14), itemView.dp(14), itemView.dp(14), itemView.dp(14))
            contentDescription = itemView.context.getString(R.string.palette_insert_suggestion_into_search_bar)
            isClickable = true
            isFocusable = true
            visibility = View.GONE
        }

        init {
            card.background = cardBg
            pill.background = pillBg
            headerRow.addView(icon, LinearLayout.LayoutParams(itemView.dp(34), itemView.dp(34)).apply { marginEnd = itemView.dp(10) })
            col.addView(title)
            col.addView(subtitle)
            headerRow.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            headerRow.addView(
                pill,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = itemView.dp(8)
                }
            )
            headerRow.addView(
                toggleSwitch,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = itemView.dp(8)
                }
            )
            headerRow.addView(
                fillButton,
                LinearLayout.LayoutParams(itemView.dp(48), itemView.dp(48)).apply {
                    marginStart = itemView.dp(2)
                }
            )
            card.addView(
                headerRow,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
            card.addView(
                expandedContainer,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }

        fun bind(item: SearchResult, highlightQuery: String = "") {
            val palette = paletteProvider()
            cardBg.setColor(palette.surfaceContainerHigh)
            headerRow.setPadding(itemView.dp(12), itemView.dp(8), itemView.dp(12), itemView.dp(8))
            title.setTextColor(palette.onSurface)
            title.textSize = 15f
            title.maxLines = 1
            title.setLineSpacing(0f, 1f)
            title.typeface = mediumTypeface
            subtitle.setTextColor(palette.onSurfaceVariant)
            subtitle.maxLines = 1
            subtitle.visibility = View.VISIBLE
            pillBg.setColor(palette.primaryContainer)
            pill.setTextColor(palette.onPrimaryContainer)
            pill.setOnClickListener(null)
            pill.isClickable = false
            pill.isFocusable = false
            toggleSwitch.setOnCheckedChangeListener(null)
            toggleSwitch.visibility = View.GONE
            fillButton.visibility = View.GONE
            fillButton.setOnClickListener(null)
            if (expandedContainer.childCount > 0) {
                expandedContainer.removeAllViews()
            }
            expandedContainer.visibility = View.GONE
            icon.clearColorFilter()
            icon.setTag(R.id.orbit_icon_tag, null)

            when (item) {
                is SearchResult.Calculation -> {
                    setGlyph(R.drawable.ic_sparkle, palette)
                    title.text = item.formattedResult
                    subtitle.text = item.subtitle
                    pill.text = itemView.context.getString(R.string.ws_copy)
                    pill.visibility = View.VISIBLE
                }
                is SearchResult.TimerAction -> {
                    setGlyph(R.drawable.ic_tune, palette)
                    title.text = item.title
                    subtitle.text = item.subtitle
                    pill.text = itemView.context.getString(R.string.palette_start)
                    pill.visibility = View.VISIBLE
                }
                is SearchResult.QuickCaptureAction -> {
                    setGlyph(R.drawable.ic_note, palette)
                    title.text = item.text
                    subtitle.text = if (item.isTask) "Save as local task" else "Save as quick note"
                    pill.text = itemView.context.getString(R.string.palette_save)
                    pill.visibility = View.VISIBLE
                }
                is SearchResult.AppBangAction -> {
                    if (!item.preferredPackage.isNullOrBlank()) {
                        bindPackageIconOrGlyph(item.preferredPackage, R.drawable.ic_open_in_new, palette)
                    } else {
                        setGlyph(R.drawable.ic_open_in_new, palette)
                    }
                    title.text = "${item.appTitle}: ${item.query}"
                    subtitle.text = itemView.context.getString(R.string.palette_instant_deep_link_zero_network_search)
                    pill.text = itemView.context.getString(R.string.action_open)
                    pill.visibility = View.VISIBLE
                }
                is SearchResult.SnippetResult -> {
                    setGlyph(R.drawable.ic_copy, palette)
                    title.text = ";${item.snippet.trigger} — ${item.snippet.label}"
                    subtitle.maxLines = 2
                    subtitle.text = item.snippet.body
                    pill.text = itemView.context.getString(R.string.ws_copy)
                    pill.visibility = View.VISIBLE
                }
                is SearchResult.SystemCommand -> {
                    setGlyph(commandGlyphRes(item.commandId), palette)
                    title.text = item.title
                    subtitle.text = item.subtitle
                    pill.text = if (item.isSlashCommand) "Enter" else "Run"
                    pill.visibility = View.VISIBLE
                    pill.setOnClickListener(null)
                    pill.isClickable = false
                }
                is SearchResult.AppResult -> {
                    icon.setPadding(0, 0, 0, 0)
                    iconPipelineProvider()?.bind(icon, item.entry, itemView.dp(44))
                    title.text = item.entry.label
                    subtitle.text = when (item.entry.profile) {
                        ProfileKind.WORK -> "Work"
                        ProfileKind.PRIVATE -> "Private Space"
                        ProfileKind.CLONE -> "Clone"
                        else -> "App"
                    }
                    pill.visibility = View.GONE
                    pill.setOnClickListener(null)
                    pill.isClickable = false
                }
                is SearchResult.ShortcutResult -> {
                    val pipeline = iconPipelineProvider()
                    if (pipeline != null) {
                        icon.setPadding(0, 0, 0, 0)
                        pipeline.bindShortcut(
                            imageView = icon,
                            packageName = item.shortcut.`package`,
                            shortcutId = item.shortcut.id,
                            userSerial = item.userSerial,
                            parentEntry = findAppByPackage(item.shortcut.`package`, item.userSerial),
                            sizePx = itemView.dp(34),
                            shortcutInfo = item.shortcut,
                            showParentBadge = true
                        )
                    } else {
                        setGlyph(R.drawable.ic_apps, palette)
                    }
                    title.text = item.label
                    subtitle.text = "${item.appLabel} • Shortcut"
                    pill.text = itemView.context.getString(R.string.ws_pin)
                    pill.visibility = View.VISIBLE
                    pill.isClickable = true
                    pill.setOnClickListener { onPinShortcutResult(item) }
                }
                is SearchResult.NotificationResult -> {
                    bindPackageIconOrGlyph(item.packageName, R.drawable.ic_sparkle, palette)
                    title.text = item.title
                    if (!item.systemSummary.isNullOrBlank()) {
                        subtitle.maxLines = 2
                        subtitle.text = "✦ ${item.subtitle}"
                    } else if (!item.priorityTag.isNullOrBlank()) {
                        subtitle.text = "${item.priorityTag} · ${item.subtitle}"
                    } else {
                        subtitle.text = item.subtitle
                    }
                    pill.text = itemView.context.getString(R.string.action_open)
                    pill.visibility = View.VISIBLE
                }
                is SearchResult.NotificationGroup -> {
                    bindPackageIconOrGlyph(item.packageName, R.drawable.ic_sparkle, palette)
                    val expanded = isGroupExpanded(item.id)
                    title.text = "${item.appLabel} • ${item.entries.size} notifications"
                    subtitle.maxLines = if (expanded) 1 else 2
                    subtitle.text = if (expanded) {
                        "Tap a notification to open"
                    } else if (!item.systemSummary.isNullOrBlank()) {
                        "✦ ${item.systemSummary}"
                    } else {
                        val summary = item.entries
                            .map { it.title.ifBlank { it.text } }
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                            .ifBlank { "Tap to expand" }
                        if (!item.priorityTag.isNullOrBlank()) "${item.priorityTag} · $summary" else summary
                    }
                    pill.text = if (expanded) "Hide ▴" else "${item.entries.size} ▾"
                    pill.visibility = View.VISIBLE

                    if (expanded) {
                        expandedContainer.visibility = View.VISIBLE
                        val divider = View(card.context).apply {
                            setBackgroundColor((0x28 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
                        }
                        expandedContainer.addView(
                            divider,
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, itemView.dp(1)).apply {
                                bottomMargin = itemView.dp(5)
                            }
                        )
                        val groupDismissKeys = item.entries
                            .filter { it.autoCancel && it.key.isNotBlank() }
                            .map { it.key }
                        item.entries.forEachIndexed { idx, entry ->
                            expandedContainer.addView(
                                buildExpandedNotificationRow(entry, groupDismissKeys, palette),
                                LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT
                                ).apply {
                                    if (idx < item.entries.lastIndex) bottomMargin = itemView.dp(4)
                                }
                            )
                        }
                    }
                }
                is SearchResult.ContactResult -> {
                    setGlyph(R.drawable.ic_info, palette)
                    title.text = item.displayName
                    subtitle.text = item.phoneNumber
                    pill.text = itemView.context.getString(R.string.palette_dial)
                    pill.visibility = View.VISIBLE
                }
                is SearchResult.SettingResult -> {
                    setGlyph(R.drawable.ic_settings, palette)
                    title.text = item.item.title
                    subtitle.text = item.item.subtitle
                    val checked = item.toggleChecked
                    if (checked != null && onToggleSetting != null) {
                        pill.visibility = View.GONE
                        toggleSwitch.visibility = View.VISIBLE
                        toggleSwitch.isChecked = checked
                        toggleSwitch.setOnCheckedChangeListener { _, isChecked ->
                            onToggleSetting.invoke(item, isChecked)
                        }
                    } else {
                        pill.text = itemView.context.getString(R.string.action_open)
                        pill.visibility = View.VISIBLE
                    }
                }
                is SearchResult.CalendarEventResult -> {
                    setGlyph(R.drawable.ic_calendar, palette)
                    val ev = item.event
                    val timeFmt = SimpleDateFormat("EEE h:mm a", Locale.getDefault())
                    val timeText = timeFmt.format(Date(ev.startMs))
                    title.text = ev.title
                    subtitle.text = if (!ev.location.isNullOrBlank()) "$timeText · ${ev.location}" else timeText
                    pill.text = itemView.context.getString(R.string.action_open)
                    pill.visibility = View.VISIBLE
                }
                is SearchResult.NoteResult -> {
                    setGlyph(R.drawable.ic_note, palette)
                    title.text = item.note.text
                    subtitle.text = if (item.note.isTask) "Saved Task" else "Saved Note"
                    pill.text = itemView.context.getString(R.string.ws_copy)
                    pill.visibility = View.VISIBLE
                }
                is SearchResult.WebSearch -> {
                    icon.setImageDrawable(ContextCompat.getDrawable(card.context, R.drawable.ic_google_g))
                    icon.setPadding(itemView.dp(5), itemView.dp(5), itemView.dp(5), itemView.dp(5))
                    title.textSize = 14.5f
                    title.maxLines = 2
                    title.setLineSpacing(0f, 1.12f)
                    title.text = "Search Google for \"${item.query}\""
                    subtitle.text = itemView.context.getString(R.string.palette_open_in_google_search)
                    pill.visibility = View.GONE
                }
                is SearchResult.WebSuggestion -> {
                    val glyph = when {
                        item.isDirectAnswer -> R.drawable.ic_sparkle
                        !item.url.isNullOrBlank() -> R.drawable.ic_open_in_new
                        else -> R.drawable.ic_search
                    }
                    setGlyph(glyph, palette)
                    title.textSize = 14f
                    title.maxLines = 2
                    title.setLineSpacing(0f, 1.15f)
                    if (!item.isDirectAnswer && item.url.isNullOrBlank()) {
                        val effectiveQuery = highlightQuery.ifEmpty { queryProvider() }
                        val prefixLen = SuggestionTextFormatter.prefixMatchLength(effectiveQuery, item.query)
                        if (prefixLen > 0) {
                            val span = SpannableString(item.query)
                            span.setSpan(
                                ForegroundColorSpan(palette.onSurfaceVariant),
                                0,
                                prefixLen,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                            span.setSpan(
                                StyleSpan(Typeface.NORMAL),
                                0,
                                prefixLen,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                            span.setSpan(
                                ForegroundColorSpan(palette.onSurface),
                                prefixLen,
                                item.query.length,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                            span.setSpan(
                                StyleSpan(Typeface.BOLD),
                                prefixLen,
                                item.query.length,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                            title.typeface = Typeface.DEFAULT
                            title.text = span
                        } else {
                            title.text = item.query
                        }
                        val richSub = item.subtitle?.takeIf { it.isNotBlank() }
                        if (richSub != null) {
                            subtitle.text = richSub
                            subtitle.visibility = View.VISIBLE
                        } else {
                            subtitle.visibility = View.GONE
                        }
                        pill.visibility = View.GONE
                        headerRow.setPadding(itemView.dp(12), itemView.dp(6), itemView.dp(4), itemView.dp(6))
                        if (lastFillPaletteHash != palette.paletteHash) {
                            lastFillPaletteHash = palette.paletteHash
                            fillButton.setColorFilter(palette.onSurfaceVariant)
                            fillButton.background = OrbitUi.rippleCard(
                                fillColor = Color.TRANSPARENT,
                                radiusPx = itemView.dp(24).toFloat(),
                                palette = palette
                            )
                        }
                        fillButton.visibility = View.VISIBLE
                        fillButton.setOnClickListener { onFillSuggestion(item.query) }
                    } else {
                        title.text = item.query
                        subtitle.text = item.subtitle?.takeIf { it.isNotBlank() }
                            ?: if (item.isDirectAnswer) "Answer" else "Website"
                        subtitle.visibility = View.VISIBLE
                        pill.text = if (item.isDirectAnswer) "Copy" else "Open"
                        pill.visibility = View.VISIBLE
                    }
                }
            }

            if (item !is SearchResult.ShortcutResult) {
                pill.setOnClickListener(null)
                pill.isClickable = false
            }

            if (item is SearchResult.NotificationGroup) {
                headerRow.setOnClickListener {
                    onToggleNotificationGroup(item.id, bindingAdapterPosition)
                }
                headerRow.setOnLongClickListener(null)
            } else {
                headerRow.setOnClickListener { onResultClick(item, card) }
                when (item) {
                    is SearchResult.ShortcutResult -> {
                        headerRow.setOnLongClickListener {
                            onPinShortcutResult(item)
                            true
                        }
                    }
                    is SearchResult.WebSuggestion -> {
                        headerRow.setOnLongClickListener {
                            onFillSuggestion(item.query)
                            true
                        }
                    }
                    else -> headerRow.setOnLongClickListener(null)
                }
            }
        }

        private fun commandGlyphRes(commandId: String): Int = when {
            commandId == "flashlight" -> R.drawable.ic_flashlight
            commandId == "lock" -> R.drawable.ic_lock
            commandId == SlashCommandRegistry.CMD_OPEN_VAULT -> R.drawable.ic_lock
            commandId == SlashCommandRegistry.CMD_MANAGE_SNIPPETS -> R.drawable.ic_copy
            commandId == SlashCommandRegistry.CMD_MANAGE_BANGS -> R.drawable.ic_open_in_new
            commandId == "orbit_settings" -> R.drawable.ic_settings
            commandId == "open_backup" -> R.drawable.ic_share
            commandId == "open_drawer" -> R.drawable.ic_apps
            commandId == "open_feed" -> R.drawable.ic_sparkle
            commandId == "toggle_edit" -> R.drawable.ic_reorder
            commandId == "audio_output" -> R.drawable.ic_speaker
            commandId.startsWith("focus_") -> R.drawable.ic_shield
            commandId.startsWith(SlashCommandRegistry.CMD_JUMP_PAGE_PREFIX) -> R.drawable.ic_chevron_right
            else -> R.drawable.ic_tune
        }

        private fun buildExpandedNotificationRow(
            entry: NotificationEntry,
            groupDismissKeys: List<String>,
            palette: OrbitPalette
        ): LinearLayout {
            val subRow = LinearLayout(card.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(itemView.dp(10), itemView.dp(6), itemView.dp(10), itemView.dp(6))
                background = GradientDrawable().apply {
                    cornerRadius = itemView.dp(14).toFloat()
                    setColor(palette.surfaceContainerHighest)
                }
            }
            val textCol = LinearLayout(card.context).apply {
                orientation = LinearLayout.VERTICAL
            }
            val entryTitle = TextView(card.context).apply {
                text = entry.title
                textSize = 13.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurface)
            }
            textCol.addView(entryTitle)
            val bodyText = entry.systemSummary?.takeIf { it.isNotBlank() }?.let { "✦ $it" } ?: entry.text
            if (bodyText.isNotBlank()) {
                val entryBody = TextView(card.context).apply {
                    text = bodyText
                    textSize = 12f
                    maxLines = if (!entry.systemSummary.isNullOrBlank()) 2 else 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(palette.onSurfaceVariant)
                }
                textCol.addView(entryBody)
            }
            val openPill = TextView(card.context).apply {
                text = itemView.context.getString(R.string.action_open)
                textSize = 11f
                maxLines = 1
                isSingleLine = true
                setPadding(itemView.dp(9), itemView.dp(3), itemView.dp(9), itemView.dp(3))
                background = GradientDrawable().apply {
                    cornerRadius = itemView.dp(12).toFloat()
                    setColor(palette.primaryContainer)
                }
                setTextColor(palette.onPrimaryContainer)
            }
            subRow.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            subRow.addView(
                openPill,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = itemView.dp(8)
                }
            )
            subRow.setOnClickListener {
                onExpandedNotificationClick(entry, groupDismissKeys)
            }
            return subRow
        }

        private fun bindPackageIconOrGlyph(packageName: String, fallbackResId: Int, palette: OrbitPalette) {
            val app = findAppByPackage(packageName, null)
            val pipeline = iconPipelineProvider()
            if (app != null && pipeline != null) {
                icon.setPadding(0, 0, 0, 0)
                pipeline.bind(icon, app, itemView.dp(34))
            } else {
                setGlyph(fallbackResId, palette)
            }
        }

        private fun setGlyph(resId: Int, palette: OrbitPalette) {
            icon.setImageDrawable(ContextCompat.getDrawable(card.context, resId))
            icon.setColorFilter(palette.primary)
            icon.setPadding(itemView.dp(7), itemView.dp(7), itemView.dp(7), itemView.dp(7))
        }

    }
}
