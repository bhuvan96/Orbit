package com.orbit.launcher.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import com.orbit.launcher.R
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitUi
import kotlin.math.roundToInt

/**
 * Shared spacing, corner radius, and layout tokens for Material 3 Expressive screens.
 */
object OrbitSpacing {
    const val XS = 4
    const val SM = 8
    const val MD = 12
    const val LG = 16
    const val XL = 24
    const val MIN_TOUCH_DP = 48
    const val MAX_CONTENT_WIDTH_DP = 600
}

object OrbitRadii {
    const val CARD_OUTER = 22
    const val CARD_INNER = 6
    const val PILL = 24
    const val CHIP = 16
    const val SHEET = 28
}

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

fun View.dp(value: Int): Int = context.dp(value)

/**
 * Plain-English specification for a Play-compliant Prominent Permission Disclosure sheet.
 */
data class PermissionDisclosureSpec(
    val iconRes: Int,
    val title: String,
    val whatItEnables: String,
    val privacyGuarantee: String,
    val ifDeclined: String,
    val continueLabel: String = "Continue"
)

/**
 * Shared bottom sheet that clearly explains what an optional system permission does,
 * confirms on-device privacy, and notes fallback behavior before opening Android prompts.
 */
object PermissionDisclosureSheet {

    fun show(
        context: Context,
        palette: OrbitPalette,
        spec: PermissionDisclosureSpec,
        onContinue: () -> Unit
    ) {
        val dialog = OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = spec.title,
            subtitle = "Optional system permission — you stay in full control",
            scrollable = true
        ) { sheet, col ->
            fun dp(v: Int): Int = context.dp(v)

            val sections = listOf(
                Triple(spec.iconRes, "What it enables", spec.whatItEnables),
                Triple(R.drawable.ic_shield, "Privacy & On-Device", spec.privacyGuarantee),
                Triple(R.drawable.ic_info, "If you decline", spec.ifDeclined)
            )

            sections.forEachIndexed { idx, (iconRes, heading, body) ->
                val pos = OrbitUi.SegmentPos.forIndex(idx, sections.size)
                val card = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.TOP
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    background = OrbitUi.segmentedCard(
                        fillColor = palette.surfaceContainerHighest,
                        pos = pos,
                        largePx = dp(OrbitRadii.CARD_OUTER).toFloat(),
                        smallPx = dp(OrbitRadii.CARD_INNER).toFloat(),
                        palette = palette
                    )
                }
                val icon = ImageView(context).apply {
                    setImageDrawable(ContextCompat.getDrawable(context, iconRes))
                    setColorFilter(palette.primary)
                }
                val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                textCol.addView(TextView(context).apply {
                    text = heading
                    textSize = 13.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.onSurface)
                })
                textCol.addView(TextView(context).apply {
                    text = body
                    textSize = 12.5f
                    setTextColor(palette.onSurfaceVariant)
                    setPadding(0, dp(2), 0, 0)
                })
                card.addView(icon, LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                    marginEnd = dp(12)
                    topMargin = dp(2)
                })
                card.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                col.addView(
                    card,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = if (idx == sections.lastIndex) dp(14) else dp(2)
                    }
                )
            }

            val buttonRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val cancelBtn = TextView(context).apply {
                text = "Not Now"
                textSize = 14f
                gravity = Gravity.CENTER
                minHeight = dp(OrbitSpacing.MIN_TOUCH_DP)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurfaceVariant)
                background = OrbitUi.rippleCard(
                    fillColor = palette.surfaceContainerHighest,
                    radiusPx = dp(OrbitRadii.PILL).toFloat(),
                    palette = palette
                )
                setPadding(dp(14), dp(12), dp(14), dp(12))
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    sheet.dismiss()
                }
            }

            val continueBtn = TextView(context).apply {
                text = spec.continueLabel
                textSize = 14f
                gravity = Gravity.CENTER
                minHeight = dp(OrbitSpacing.MIN_TOUCH_DP)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
                background = OrbitUi.rippleCard(
                    fillColor = palette.primaryContainer,
                    radiusPx = dp(OrbitRadii.PILL).toFloat(),
                    palette = palette
                )
                setPadding(dp(14), dp(12), dp(14), dp(12))
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    sheet.dismiss()
                    onContinue()
                }
            }

            buttonRow.addView(
                cancelBtn,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            )
            buttonRow.addView(
                continueBtn,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f)
            )
            col.addView(buttonRow)
        }
        dialog.show()
    }
}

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
            contentDescription = "Search settings"
        }

        input = EditText(context).apply {
            hint = "Search settings (grid, blur, edge, place…)"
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
            contentDescription = "Clear search"
            visibility = View.GONE
            setPadding(dp(14), dp(14), dp(14), dp(14))
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TAP)
                setQuery("", notify = true)
            }
        }

        addView(searchIcon, LayoutParams(dp(20), dp(20)))
        addView(input, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(clearBtn, LayoutParams(dp(OrbitSpacing.MIN_TOUCH_DP), dp(OrbitSpacing.MIN_TOUCH_DP)))
    }

    fun applyPalette(palette: OrbitPalette) {
        background = OrbitUi.frostedPanelDrawable(
            palette = palette,
            radiusPx = dp(OrbitRadii.PILL).toFloat(),
            strokePx = dp(1),
            elevated = true
        )
        searchIcon.setColorFilter(palette.primary)
        input.setTextColor(palette.onSurface)
        input.setHintTextColor(palette.onSurfaceVariant)
        clearBtn.setColorFilter(palette.onSurfaceVariant)
        clearBtn.background = OrbitUi.rippleCard(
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
 * Shared visual utilities built on top of [OrbitUi] tokens.
 */
object OrbitUiKit {

    fun highlightRowPulse(target: View, palette: OrbitPalette) {
        val baseRgb = palette.primaryContainer and 0x00FFFFFF
        val overlay = GradientDrawable().apply {
            cornerRadius = target.dp(OrbitRadii.CARD_OUTER).toFloat()
            setColor((0x72 shl 24) or baseRgb)
        }
        target.foreground = overlay
        val animator = ValueAnimator.ofInt(0x78, 0).apply {
            duration = 550L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val alpha = anim.animatedValue as Int
                overlay.setColor((alpha shl 24) or baseRgb)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (target.foreground === overlay) {
                        target.foreground = null
                    }
                }

                override fun onAnimationCancel(animation: Animator) {
                    if (target.foreground === overlay) {
                        target.foreground = null
                    }
                }
            })
        }
        animator.start()
    }
}
