package com.orbit.launcher.workspace

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.CatalogSnapshot
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.search.InlineGhostEditText
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp

/**
 * Owns App Drawer chrome widgets: Private Space lock banner, inline search app strip,
 * Frequent/Smart predictions strip, profile chip tabs, and bottom inline search capsule.
 */
internal class AppDrawerHeaderView(
    private val context: Context,
    private val onQueryChanged: (String) -> Unit,
    private val onSubmitSearch: (View) -> Unit,
    private val onOpenSettings: () -> Unit,
    private val onUnlockPrivateSpace: () -> Unit
) {
    val privateLockCard = LinearLayout(context)
    private val privateLockTitle = TextView(context)
    private val privateLockBtn = TextView(context)

    val searchAppsCard = LinearLayout(context)
    private val searchAppsHeader = TextView(context)
    private val searchAppsRow = LinearLayout(context)

    val bottomThumbChrome = LinearLayout(context)
    val frequentCard = LinearLayout(context)
    val frequentHeader = TextView(context)
    private val frequentRow = LinearLayout(context)
    val profileRow = LinearLayout(context)
    val searchRow = LinearLayout(context)
    private val searchIcon = ImageView(context)
    val searchInput = InlineGhostEditText(context)
    val slashBtn = TextView(context)
    val clearSearchBtn = ImageView(context)
    private val settingsBtn = ImageView(context)

    private val frequentTilePool = ArrayList<IconTileView>(5)
    private val searchAppTilePool = ArrayList<IconTileView>(4)
    private var lastProfileChipKey: Int = 0

    init {
        privateLockCard.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(10))
            visibility = View.GONE
        }
        privateLockTitle.apply {
            text = context.getString(R.string.ws_private_space_is_locked)
            textSize = 14f
        }
        privateLockBtn.apply {
            text = context.getString(R.string.settings_unlock)
            textSize = 13f
            setPadding(context.dp(12), context.dp(6), context.dp(12), context.dp(6))
            setOnClickListener { onUnlockPrivateSpace() }
        }
        privateLockCard.addView(privateLockTitle, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        privateLockCard.addView(privateLockBtn)

        searchAppsCard.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(8))
            visibility = View.GONE
        }
        searchAppsHeader.apply {
            text = context.getString(R.string.palette_apps)
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        searchAppsRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        searchAppsCard.addView(
            searchAppsHeader,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(4)
                marginStart = context.dp(4)
            }
        )
        searchAppsCard.addView(
            searchAppsRow,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )

        bottomThumbChrome.apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, context.dp(6), context.dp(6), 0)
        }

        frequentCard.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            clipChildren = false
            clipToPadding = false
            setPadding(context.dp(12), context.dp(8), context.dp(12), context.dp(6))
            visibility = View.GONE
        }
        frequentHeader.apply {
            text = context.getString(R.string.ws_frequent)
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        frequentRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        frequentCard.addView(
            frequentHeader,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(4)
                marginStart = context.dp(4)
            }
        )
        frequentCard.addView(
            frequentRow,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )
        bottomThumbChrome.addView(
            frequentCard,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(8)
            }
        )

        profileRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        bottomThumbChrome.addView(
            profileRow,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(8)
            }
        )

        searchRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(52)
            setPadding(context.dp(14), context.dp(2), context.dp(4), context.dp(2))
            setOnClickListener {
                searchInput.requestFocus()
                showSoftKeyboard()
            }
        }
        searchIcon.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_search))
            contentDescription = context.getString(R.string.ws_search)
            layoutParams = LinearLayout.LayoutParams(context.dp(20), context.dp(20)).apply {
                marginEnd = context.dp(10)
            }
        }
        searchInput.apply {
            hint = context.getString(R.string.search_hint)
            background = null
            textSize = 15f
            maxLines = 1
            isSingleLine = true
            minHeight = context.dp(48)
            gravity = Gravity.CENTER_VERTICAL
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setOnEditorActionListener { _, actionId, event ->
                val isSubmit = actionId == EditorInfo.IME_ACTION_SEARCH ||
                    actionId == EditorInfo.IME_ACTION_GO ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                if (isSubmit) {
                    onSubmitSearch(searchRow)
                    true
                } else {
                    false
                }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    onQueryChanged(s?.toString().orEmpty())
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        slashBtn.apply {
            text = "/"
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            contentDescription = context.getString(R.string.ws_run_slash_command)
            setOnClickListener {
                searchInput.setText("/")
                searchInput.setSelection(1)
                searchInput.requestFocus()
                showSoftKeyboard()
            }
        }
        clearSearchBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_close))
            contentDescription = context.getString(R.string.ws_clear_search)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(context.dp(12), context.dp(12), context.dp(12), context.dp(12))
            visibility = View.GONE
            setOnClickListener {
                searchInput.setText("")
                searchInput.requestFocus()
            }
        }
        settingsBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_settings))
            contentDescription = context.getString(R.string.ws_launcher_settings)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(context.dp(12), context.dp(12), context.dp(12), context.dp(12))
            setOnClickListener { onOpenSettings() }
        }
        searchRow.addView(searchIcon)
        searchRow.addView(searchInput, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        searchRow.addView(slashBtn, LinearLayout.LayoutParams(context.dp(48), context.dp(48)).apply {
            marginEnd = context.dp(2)
        })
        searchRow.addView(clearSearchBtn, LinearLayout.LayoutParams(context.dp(48), context.dp(48)))
        searchRow.addView(settingsBtn, LinearLayout.LayoutParams(context.dp(48), context.dp(48)))
        bottomThumbChrome.addView(
            searchRow,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )
    }

    fun applyTheme(palette: OrbitPalette, prefs: OrbitPrefs) {
        frequentCard.background = OrbitUi.frostedPanelDrawable(
            palette = palette,
            radiusPx = context.dp(22).toFloat(),
            strokePx = context.dp(1),
            elevated = false,
            blurActive = prefs.blurEnabled
        )
        frequentHeader.setTextColor(palette.primary)
        searchAppsCard.background = OrbitUi.frostedPanelDrawable(
            palette = palette,
            radiusPx = context.dp(22).toFloat(),
            strokePx = context.dp(1),
            elevated = false,
            blurActive = prefs.blurEnabled
        )
        searchAppsHeader.setTextColor(palette.onSurfaceVariant)
        searchRow.background = OrbitUi.frostedCard(
            palette = palette,
            radiusPx = context.dp(26).toFloat(),
            strokePx = context.dp(1),
            elevated = true,
            blurActive = prefs.blurEnabled
        )
        searchIcon.setColorFilter(palette.primary)
        searchInput.setTextColor(palette.onSurface)
        searchInput.setHintTextColor(palette.onSurfaceVariant)
        searchInput.setGhostColor((0x84 shl 24) or (palette.onSurfaceVariant and 0x00FFFFFF))
        slashBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, context.dp(12).toFloat(), palette)
        slashBtn.setTextColor(palette.primary)
        clearSearchBtn.setColorFilter(palette.onSurfaceVariant)
        clearSearchBtn.background = OrbitUi.rippleCard(0x00000000, context.dp(19).toFloat(), palette)
        settingsBtn.setColorFilter(palette.onSurfaceVariant)
        settingsBtn.background = OrbitUi.rippleCard(0x00000000, context.dp(20).toFloat(), palette)
        privateLockCard.background = OrbitUi.frostedPanelDrawable(
            palette = palette,
            radiusPx = context.dp(20).toFloat(),
            strokePx = context.dp(1),
            elevated = false,
            blurActive = prefs.blurEnabled
        )
        privateLockTitle.setTextColor(palette.onSurface)
        privateLockBtn.background = OrbitUi.rippleCard(palette.primaryContainer, context.dp(14).toFloat(), palette)
        privateLockBtn.setTextColor(palette.onPrimaryContainer)
        lastProfileChipKey = 0
    }

    fun clearSearchAppsStrip() {
        searchAppsRow.removeAllViews()
        searchAppsCard.visibility = View.GONE
    }

    fun bindSearchAppsStrip(
        entries: List<AppEntry>,
        iconPipeline: IconPipeline?,
        palette: OrbitPalette,
        prefs: OrbitPrefs,
        layout: OrbitLayout,
        badgeCounts: Map<String, Int>,
        canBeginDrag: Boolean,
        isDrawerOpen: () -> Boolean,
        onArmTile: (AppEntry, IconTileView) -> Unit,
        onClick: (AppEntry, IconTileView) -> Unit,
        onLongPress: (AppEntry, IconTileView) -> Unit,
        onSwipeUp: (AppEntry, IconTileView) -> Unit
    ) {
        val visible = AppDrawerListAdapter.bindTileStrip(
            context = context,
            row = searchAppsRow,
            pool = searchAppTilePool,
            entries = entries,
            iconPipeline = iconPipeline,
            palette = palette,
            prefs = prefs,
            layout = layout,
            badgeCounts = badgeCounts,
            iconSizeDp = 46,
            canBeginDrag = canBeginDrag,
            isDrawerOpen = isDrawerOpen,
            onArmTile = onArmTile,
            onClick = onClick,
            onLongPress = onLongPress,
            onSwipeUp = onSwipeUp
        )
        searchAppsCard.visibility = if (visible) View.VISIBLE else View.GONE
    }

    fun bindFrequentStrip(
        entries: List<AppEntry>,
        iconPipeline: IconPipeline?,
        palette: OrbitPalette,
        prefs: OrbitPrefs,
        layout: OrbitLayout,
        badgeCounts: Map<String, Int>,
        canBeginDrag: Boolean,
        isDrawerOpen: () -> Boolean,
        onArmTile: (AppEntry, IconTileView) -> Unit,
        onClick: (AppEntry, IconTileView) -> Unit,
        onLongPress: (AppEntry, IconTileView) -> Unit,
        onSwipeUp: (AppEntry, IconTileView) -> Unit
    ) {
        AppDrawerListAdapter.bindTileStrip(
            context = context,
            row = frequentRow,
            pool = frequentTilePool,
            entries = entries,
            iconPipeline = iconPipeline,
            palette = palette,
            prefs = prefs,
            layout = layout,
            badgeCounts = badgeCounts,
            iconSizeDp = 44,
            canBeginDrag = canBeginDrag,
            isDrawerOpen = isDrawerOpen,
            onArmTile = onArmTile,
            onClick = onClick,
            onLongPress = onLongPress,
            onSwipeUp = onSwipeUp
        )
    }

    fun rebuildProfileChips(
        snapshot: CatalogSnapshot,
        selectedProfile: ProfileKind,
        palette: OrbitPalette,
        onSelect: (ProfileKind) -> Unit
    ): ProfileKind {
        val showTabs = snapshot.hasWorkProfile || snapshot.hasPrivateSpace
        if (!showTabs) return ProfileKind.PERSONAL
        val resolvedProfile = when {
            selectedProfile == ProfileKind.WORK && !snapshot.hasWorkProfile -> ProfileKind.PERSONAL
            selectedProfile == ProfileKind.PRIVATE && !snapshot.hasPrivateSpace -> ProfileKind.PERSONAL
            else -> selectedProfile
        }
        val key = (resolvedProfile.ordinal * 31) +
            (if (snapshot.hasWorkProfile) 2 else 0) +
            (if (snapshot.hasPrivateSpace) 4 else 0) +
            (if (snapshot.isPrivateSpaceLocked) 8 else 0) +
            (palette.paletteHash * 17)
        if (key == lastProfileChipKey && profileRow.childCount > 0) {
            return resolvedProfile
        }
        lastProfileChipKey = key

        profileRow.removeAllViews()
        addChip("Personal", ProfileKind.PERSONAL, resolvedProfile, palette, onSelect)
        if (snapshot.hasWorkProfile) {
            addChip("Work", ProfileKind.WORK, resolvedProfile, palette, onSelect)
        }
        if (snapshot.hasPrivateSpace) {
            addChip(
                if (snapshot.isPrivateSpaceLocked) "Private 🔒" else "Private",
                ProfileKind.PRIVATE,
                resolvedProfile,
                palette,
                onSelect
            )
        }
        return resolvedProfile
    }

    private fun addChip(
        label: String,
        kind: ProfileKind,
        selectedProfile: ProfileKind,
        palette: OrbitPalette,
        onSelect: (ProfileKind) -> Unit
    ) {
        val selected = selectedProfile == kind
        val chip = TextView(context).apply {
            text = label
            textSize = 13f
            minHeight = context.dp(38)
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(16), context.dp(8), context.dp(16), context.dp(8))
            background = OrbitUi.rippleCard(
                fillColor = if (selected) palette.primaryContainer else palette.surfaceContainerHigh,
                radiusPx = context.dp(19).toFloat(),
                palette = palette
            )
            setTextColor(if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant)
            setOnClickListener {
                if (selectedProfile != kind) {
                    lastProfileChipKey = 0
                    onSelect(kind)
                }
            }
        }
        profileRow.addView(
            chip,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = context.dp(8)
            }
        )
    }

    fun showSoftKeyboard() {
        context.getSystemService(InputMethodManager::class.java)
            ?.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
    }

    fun hideSoftKeyboard() {
        context.getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(searchInput.windowToken, 0)
    }
}
