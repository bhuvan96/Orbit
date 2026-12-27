package com.orbit.launcher.ui

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import com.orbit.launcher.R
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette

/**
 * Persistent M3 Expressive search pill for Settings Hub live filtering.
 */
class SettingsSearchBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private val searchIcon: ImageView
    private val input: EditText
    private val clearBtn: ImageView
    private var suppressCallbacks = false

    var onQueryChanged: (String) -> Unit = {}

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(OrbitSpacing.MIN_TOUCH_DP)
        setPadding(dp(14), dp(4), dp(6), dp(4))

        searchIcon = ImageView(context).apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_search))
            contentDescription = context.getString(R.string.common_search_settings)
        }

        input = EditText(context).apply {
            hint = context.getString(R.string.common_search_settings_grid_blur_edge_place)
            textSize = 14.5f
            isSingleLine = true
            maxLines = 1
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = null
            setPadding(dp(10), dp(10), dp(6), dp(10))
            doAfterTextChanged { editable ->
                val text = editable?.toString().orEmpty()
                clearBtn.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
                if (!suppressCallbacks) {
                    onQueryChanged(text)
                }
            }
        }

        clearBtn = ImageView(context).apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_close))
            contentDescription = context.getString(R.string.ws_clear_search)
            visibility = View.GONE
            setPadding(dp(14), dp(14), dp(14), dp(14))
            setOnClickListener {
                OrbitFeedback.haptic(this, HapticPreset.TAP)
                setQuery("", notify = true)
            }
        }

        addView(searchIcon, LayoutParams(dp(20), dp(20)))
        addView(input, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(clearBtn, LayoutParams(dp(OrbitSpacing.MIN_TOUCH_DP), dp(OrbitSpacing.MIN_TOUCH_DP)))
    }

    fun applyPalette(palette: OrbitPalette) {
        background = OrbitSurfaces.frostedPanelDrawable(
            palette = palette,
            radiusPx = dp(OrbitRadii.PILL).toFloat(),
            strokePx = dp(1),
            elevated = true
        )
        searchIcon.setColorFilter(palette.primary)
        input.setTextColor(palette.onSurface)
        input.setHintTextColor(palette.onSurfaceVariant)
        clearBtn.setColorFilter(palette.onSurfaceVariant)
        clearBtn.background = OrbitSurfaces.rippleCard(
            fillColor = 0,
            radiusPx = dp(24).toFloat(),
            palette = palette
        )
    }

    fun currentQuery(): String = input.text?.toString().orEmpty()

    fun setQuery(text: String, notify: Boolean = true) {
        if (input.text?.toString() == text) return
        suppressCallbacks = !notify
        input.setText(text)
        input.setSelection(text.length)
        suppressCallbacks = false
        clearBtn.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        if (notify) {
            onQueryChanged(text)
        }
    }
}

/**
 * Compatibility facade forwarding to [OrbitFeedback].
 */
object OrbitUiKit {
    fun highlightRowPulse(target: View, palette: OrbitPalette) {
        OrbitFeedback.highlightRowPulse(target, palette)
    }
}
