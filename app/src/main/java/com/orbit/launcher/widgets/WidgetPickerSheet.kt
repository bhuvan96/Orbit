package com.orbit.launcher.widgets

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.UserManager
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import kotlin.math.roundToInt

/**
 * Searchable Material 3 Expressive BottomSheetDialog listing all installed AppWidgetProviders
 * across user profiles (Personal & Work), with smart fallback for Pop-up Widgets.
 */
object WidgetPickerSheet {

    private data class WidgetChoice(
        val info: AppWidgetProviderInfo,
        val label: String,
        val appName: String
    )

    fun show(
        context: Context,
        filterPackage: String? = null,
        onPicked: (AppWidgetProviderInfo) -> Unit
    ) {
        val mgr = AppWidgetManager.getInstance(context)
        val userMgr = context.getSystemService(UserManager::class.java)
        val pm = context.packageManager
        val palette = OrbitTheme.resolve(context)

        val rawProviders = LinkedHashMap<String, AppWidgetProviderInfo>()
        val profiles = runCatching { userMgr?.userProfiles }.getOrNull().orEmpty()
        for (profile in profiles) {
            val list = runCatching { mgr.getInstalledProvidersForProfile(profile) }.getOrDefault(emptyList())
            for (info in list) {
                val key = "${info.provider.flattenToShortString()}@${info.profile.hashCode()}"
                rawProviders.putIfAbsent(key, info)
            }
        }
        if (rawProviders.isEmpty()) {
            for (info in runCatching { mgr.installedProviders }.getOrDefault(emptyList())) {
                val key = "${info.provider.flattenToShortString()}@${info.profile.hashCode()}"
                rawProviders.putIfAbsent(key, info)
            }
        }

        val allWidgets = rawProviders.values
            .asSequence()
            .map { info ->
                val appLabel = runCatching {
                    val appInfo = pm.getApplicationInfo(info.provider.packageName, 0)
                    pm.getApplicationLabel(appInfo).toString()
                }.getOrDefault(info.provider.packageName)
                val label = runCatching { info.loadLabel(pm) }.getOrDefault("Widget")
                WidgetChoice(info, label, appLabel)
            }
            .sortedWith(compareBy({ it.appName.lowercase() }, { it.label.lowercase() }))
            .toList()

        val matchingWidgets = if (filterPackage != null) {
            allWidgets.filter { it.info.provider.packageName == filterPackage }
        } else {
            allWidgets
        }
        val hasAppSpecificMatch = filterPackage != null && matchingWidgets.isNotEmpty()
        var showingAllForPopup = filterPackage == null || !hasAppSpecificMatch

        val subtitleText = when {
            filterPackage != null && hasAppSpecificMatch ->
                "${matchingWidgets.size} for this app • Tap below to browse all"
            filterPackage != null ->
                "No app-specific widget • Showing all ${allWidgets.size} widgets"
            else ->
                "${allWidgets.size} available on device"
        }

        val dialog = OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = if (filterPackage != null) "Choose Pop-up Widget" else "Add Widget",
            subtitle = subtitleText,
            scrollable = false
        ) { sheet, contentCol ->
            val searchBox = EditText(context).apply {
                hint = "Filter widgets by app or name…"
                textSize = 15f
                isSingleLine = true
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(dp(context, 16), dp(context, 11), dp(context, 16), dp(context, 11))
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 22).toFloat()
                    setColor(palette.surfaceContainerHighest)
                    setStroke(dp(context, 1), (0x26 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
                }
            }
            contentCol.addView(
                searchBox,
                LinearLayout.LayoutParams(LayoutParamsMatch, LayoutParamsWrap).apply {
                    bottomMargin = dp(context, if (hasAppSpecificMatch) 8 else 12)
                }
            )

            var activeSource: List<WidgetChoice> = if (showingAllForPopup) allWidgets else matchingWidgets
            var filtered: List<WidgetChoice> = activeSource

            val recycler = RecyclerView(context).apply {
                layoutManager = LinearLayoutManager(context)
                overScrollMode = View.OVER_SCROLL_NEVER
            }

            fun applyFilter(queryRaw: String) {
                val q = queryRaw.trim().lowercase()
                filtered = if (q.isEmpty()) {
                    activeSource
                } else {
                    activeSource.filter {
                        it.label.lowercase().contains(q) || it.appName.lowercase().contains(q)
                    }
                }
                recycler.adapter?.notifyDataSetChanged()
            }

            if (hasAppSpecificMatch) {
                val togglePill = TextView(context).apply {
                    textSize = 12.5f
                    gravity = Gravity.CENTER
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setPadding(dp(context, 14), dp(context, 7), dp(context, 14), dp(context, 7))
                    text = "Show all widgets (${allWidgets.size})"
                    setTextColor(palette.primary)
                    background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(context, 16).toFloat(), palette)
                    setOnClickListener {
                        showingAllForPopup = !showingAllForPopup
                        activeSource = if (showingAllForPopup) allWidgets else matchingWidgets
                        text = if (showingAllForPopup) {
                            "Show only app widgets (${matchingWidgets.size})"
                        } else {
                            "Show all widgets (${allWidgets.size})"
                        }
                        applyFilter(searchBox.text?.toString().orEmpty())
                    }
                }
                contentCol.addView(
                    togglePill,
                    LinearLayout.LayoutParams(LayoutParamsWrap, LayoutParamsWrap).apply {
                        bottomMargin = dp(context, 10)
                    }
                )
            }

            val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount(): Int = filtered.size

                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                    val row = LinearLayout(parent.context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(context, 14), dp(context, 11), dp(context, 14), dp(context, 11))
                        layoutParams = RecyclerView.LayoutParams(LayoutParamsMatch, LayoutParamsWrap).apply {
                            bottomMargin = dp(context, 3)
                        }
                    }
                    val preview = ImageView(parent.context).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    }
                    val col = LinearLayout(parent.context).apply { orientation = LinearLayout.VERTICAL }
                    val title = TextView(parent.context).apply {
                        textSize = 15f
                        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(palette.onSurface)
                    }
                    val sub = TextView(parent.context).apply {
                        textSize = 12.5f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(palette.onSurfaceVariant)
                    }
                    col.addView(title)
                    col.addView(sub)
                    row.addView(
                        preview,
                        LinearLayout.LayoutParams(dp(context, 56), dp(context, 44)).apply {
                            marginEnd = dp(context, 12)
                        }
                    )
                    row.addView(col, LinearLayout.LayoutParams(0, LayoutParamsWrap, 1f))
                    return object : RecyclerView.ViewHolder(row) {}
                }

                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                    val item = filtered[position]
                    val row = holder.itemView as LinearLayout
                    val pos = OrbitUi.SegmentPos.forIndex(position, filtered.size)
                    row.background = OrbitUi.segmentedCard(
                        fillColor = palette.surfaceContainerHighest,
                        pos = pos,
                        largePx = dp(context, 20).toFloat(),
                        smallPx = dp(context, 6).toFloat(),
                        palette = palette,
                        strokeColor = (0x1A shl 24) or (palette.outlineVariant and 0x00FFFFFF),
                        strokePx = dp(context, 1)
                    )
                    val preview = row.getChildAt(0) as ImageView
                    val col = row.getChildAt(1) as LinearLayout
                    val title = col.getChildAt(0) as TextView
                    val sub = col.getChildAt(1) as TextView

                    title.text = item.label
                    val wDp = item.info.minWidth.coerceAtLeast(40)
                    val hDp = item.info.minHeight.coerceAtLeast(40)
                    sub.text = "${item.appName} • ${wDp}x${hDp}dp"
                    val drawable = runCatching {
                        item.info.loadPreviewImage(context, context.resources.displayMetrics.densityDpi)
                            ?: item.info.loadIcon(context, context.resources.displayMetrics.densityDpi)
                    }.getOrNull()
                    preview.setImageDrawable(drawable)

                    row.setOnClickListener {
                        sheet.dismiss()
                        onPicked(item.info)
                    }
                }
            }
            recycler.adapter = adapter

            searchBox.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    applyFilter(s?.toString().orEmpty())
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })

            contentCol.addView(recycler, LinearLayout.LayoutParams(LayoutParamsMatch, dp(context, 400)))
        }
        dialog.show()
    }

    private const val LayoutParamsMatch = ViewGroup.LayoutParams.MATCH_PARENT
    private const val LayoutParamsWrap = ViewGroup.LayoutParams.WRAP_CONTENT
    private fun dp(context: Context, v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()
}
