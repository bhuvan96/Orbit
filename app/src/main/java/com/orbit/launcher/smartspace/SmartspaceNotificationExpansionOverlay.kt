package com.orbit.launcher.smartspace

import com.orbit.launcher.ui.dp
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.PersistableBundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.R
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.PendingIntentHelper
import com.orbit.launcher.core.SpringPhysics
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Anchored Material 3 Expressive floating card that expands directly below (or above, when
 * Smartspace is at the bottom) the Smartspace pill to display all unread notifications for
 * a selected app, curated strictly in order:
 * Important -> News -> Suggested -> Promotions -> Other.
 *
 * Home screen icons and widgets never shift underneath.
 */
class SmartspaceNotificationExpansionOverlay(context: Context) : FrameLayout(context) {

    private val scrim = View(context)
    private val card = LinearLayout(context)
    private val headerRow = LinearLayout(context)
    private val appIconView = ImageView(context)
    private val appTitleView = TextView(context)
    private val countPill = TextView(context)
    private val digestTouchWrap = FrameLayout(context)
    private val digestPill = TextView(context)
    private val clearAllTouchWrap = FrameLayout(context)
    private val clearAllPill = TextView(context)
    private val headerDivider = View(context)
    private val scrollView = ScrollView(context)
    private val listContainer = LinearLayout(context)

    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var activePackageName: String = ""
    private var activeAppLabel: String = ""
    private var activeAnchorRect: Rect = Rect()
    private var openAboveAnchor: Boolean = false
    private var lastRenderedSignature: String = ""
    private var expandedReplyKey: String? = null
    private var expandedSnoozeKey: String? = null
    private val replyDrafts = HashMap<String, String>()

    var onBlurProgress: ((Float) -> Unit)? = null
    var onDismissed: (() -> Unit)? = null
    var isPackageInDigest: ((String) -> Boolean)? = null
    var onToggleDigestPackage: ((packageName: String, appLabel: String, inDigest: Boolean) -> Unit)? = null

    private var closing: Boolean = false
    val isOpen: Boolean get() = visibility == VISIBLE && !closing

    init {
        visibility = GONE
        elevation = dp(26).toFloat()
        clipChildren = false
        clipToPadding = false
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            if (isOpen) {
                post { if (isOpen) positionCardRelativeToAnchor() }
            }
            insets
        }

        scrim.apply {
            setBackgroundColor(scrimTintColor())
            isClickable = true
            contentDescription = context.getString(R.string.ws_close_expanded_notifications)
            setOnClickListener { dismiss() }
        }
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        card.apply {
            orientation = LinearLayout.VERTICAL
            elevation = dp(18).toFloat()
            isClickable = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }

        // Header: App icon + App name + unread count + Clear all pill (48dp touch target)
        headerRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(8), dp(8))
        }

        appIconView.apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = null
        }
        headerRow.addView(
            appIconView,
            LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(10) }
        )

        appTitleView.apply {
            textSize = 15.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        headerRow.addView(
            appTitleView,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            }
        )

        countPill.apply {
            textSize = 11.5f
            maxLines = 1
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(8), dp(3), dp(8), dp(3))
        }
        headerRow.addView(
            countPill,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        )

        // Flexible spacer pushing Digest & Clear all cleanly to the trailing edge
        headerRow.addView(
            View(context),
            LinearLayout.LayoutParams(0, 1, 1f)
        )

        digestPill.apply {
            text = context.getString(R.string.ws_digest)
            textSize = 11.8f
            gravity = Gravity.CENTER
            isDuplicateParentStateEnabled = true
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        digestTouchWrap.apply {
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(R.string.ws_route_this_app_to_quiet_digest_in_feed)
            addView(
                digestPill,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            )
            setOnClickListener {
                val pkg = activePackageName
                if (pkg.isBlank()) return@setOnClickListener
                val nextInDigest = !(isPackageInDigest?.invoke(pkg) ?: false)
                OrbitUi.haptic(it, HapticPreset.CONFIRM)
                onToggleDigestPackage?.invoke(pkg, activeAppLabel.ifBlank { pkg }, nextInDigest)
                updateDigestPillAppearance(nextInDigest)
                if (nextInDigest) {
                    Toast.makeText(context, "${activeAppLabel.ifBlank { pkg }} moved to Quiet Digest", Toast.LENGTH_SHORT).show()
                    dismiss()
                }
            }
        }
        headerRow.addView(
            digestTouchWrap,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply { marginEnd = dp(2) }
        )

        clearAllPill.apply {
            text = context.getString(R.string.ws_clear_all)
            textSize = 12.5f
            gravity = Gravity.CENTER
            isDuplicateParentStateEnabled = true
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        clearAllTouchWrap.apply {
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(R.string.ws_clear_all_notifications_for_this_app)
            addView(
                clearAllPill,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            )
            setOnClickListener {
                val pkg = activePackageName
                if (pkg.isNotBlank()) {
                    OrbitUi.haptic(it, HapticPreset.CONFIRM)
                    OrbitNotificationListener.dismissPackageNotifications(pkg)
                }
                dismiss()
            }
        }
        headerRow.addView(
            clearAllTouchWrap,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48))
        )

        card.addView(
            headerRow,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )

        card.addView(
            headerDivider,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(1)).apply {
                marginStart = dp(16)
                marginEnd = dp(16)
            }
        )

        listContainer.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(12))
        }
        scrollView.apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(
                listContainer,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            )
        }
        card.addView(
            scrollView,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )

        addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        applyPalette(palette)
    }

    fun applyPalette(palette: OrbitPalette, blurActive: Boolean = OrbitUi.blurEnabled) {
        this.palette = palette
        scrim.setBackgroundColor(OrbitUi.overlayScrimColor(palette, OrbitUi.OverlayScrimStyle.ANCHORED_POPUP, blurActive))
        styleCardChrome()
        if (isOpen && activePackageName.isNotBlank()) {
            lastRenderedSignature = ""
            updateSnapshot(OrbitNotificationListener.snapshot.value)
        }
    }

    private fun scrimTintColor(): Int =
        OrbitUi.overlayScrimColor(palette, OrbitUi.OverlayScrimStyle.ANCHORED_POPUP)

    private fun styleCardChrome() {
        val bgAlpha = if (palette.isNightMode) 0xEB else 0xF7
        card.background = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor((bgAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF))
            setStroke(dp(1), (0x3D shl 24) or (palette.outlineVariant and 0x00FFFFFF))
        }
        appTitleView.setTextColor(palette.onSurface)
        countPill.background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(palette.primaryContainer)
        }
        countPill.setTextColor(palette.onPrimaryContainer)
        clearAllPill.background = OrbitUi.rippleCard(
            fillColor = palette.surfaceContainerHighest,
            radiusPx = dp(16).toFloat(),
            palette = palette,
            strokeColor = (0x33 shl 24) or (palette.outlineVariant and 0x00FFFFFF),
            strokePx = dp(1)
        )
        clearAllPill.setTextColor(palette.primary)
        updateDigestPillAppearance(isPackageInDigest?.invoke(activePackageName) ?: false)
        headerDivider.setBackgroundColor((0x2E shl 24) or (palette.outlineVariant and 0x00FFFFFF))
    }

    private fun updateDigestPillAppearance(inDigest: Boolean) {
        digestPill.text = if (inDigest) "In Digest" else "Digest"
        digestPill.background = OrbitUi.rippleCard(
            fillColor = if (inDigest) palette.primaryContainer else palette.surfaceContainerHighest,
            radiusPx = dp(16).toFloat(),
            palette = palette,
            strokeColor = (0x33 shl 24) or (palette.outlineVariant and 0x00FFFFFF),
            strokePx = dp(1)
        )
        digestPill.setTextColor(if (inDigest) palette.onPrimaryContainer else palette.onSurfaceVariant)
        digestTouchWrap.visibility = if (onToggleDigestPackage != null) VISIBLE else GONE
    }

    fun show(
        packageName: String,
        anchorRect: Rect,
        snapshot: NotificationSnapshot,
        appIconBitmap: Bitmap? = null,
        appIconDrawable: Drawable? = null
    ) {
        val curated = SmartspaceNotificationCurator.curateForPackage(snapshot.notifications, packageName)
        if (curated == null) {
            dismissImmediate()
            return
        }

        closing = false
        scrim.animate().cancel()
        card.animate().cancel()
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_Y)
        SpringPhysics.cancel(card, DynamicAnimation.ALPHA)

        activePackageName = packageName
        activeAppLabel = curated.appLabel
        activeAnchorRect = Rect(anchorRect)
        lastRenderedSignature = ""
        expandedReplyKey = null
        expandedSnoozeKey = null

        bindAppIcon(packageName, appIconBitmap, appIconDrawable)
        styleCardChrome()
        renderCurated(curated)

        visibility = VISIBLE
        scrim.alpha = 0f
        card.alpha = 0f
        card.translationX = 0f

        post {
            if (!isOpen) return@post
            val (cardW, cardH) = positionCardRelativeToAnchor()
            val slideOffset = if (openAboveAnchor) dp(12).toFloat() else -dp(12).toFloat()
            card.pivotX = cardW * 0.5f
            card.pivotY = if (openAboveAnchor) cardH.toFloat() else 0f
            card.scaleX = 0.94f
            card.scaleY = 0.94f
            card.translationX = 0f
            card.translationY = slideOffset

            scrim.animate().cancel()
            scrim.animate()
                .alpha(1f)
                .setDuration(180L)
                .setUpdateListener { anim ->
                    if (isOpen) onBlurProgress?.invoke(anim.animatedFraction * 0.65f)
                }
                .start()

            SpringPhysics.cancel(card, DynamicAnimation.SCALE_X)
            SpringPhysics.cancel(card, DynamicAnimation.SCALE_Y)
            SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_X)
            SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_Y)
            SpringPhysics.cancel(card, DynamicAnimation.ALPHA)
            SpringPhysics.animate(
                card,
                DynamicAnimation.SCALE_X,
                1f,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = SpringForce.STIFFNESS_MEDIUM
            )
            SpringPhysics.animate(
                card,
                DynamicAnimation.SCALE_Y,
                1f,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = SpringForce.STIFFNESS_MEDIUM
            )
            SpringPhysics.animate(
                card,
                DynamicAnimation.TRANSLATION_Y,
                0f,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = SpringForce.STIFFNESS_MEDIUM
            )
            SpringPhysics.animate(
                card,
                DynamicAnimation.ALPHA,
                1f,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = SpringForce.STIFFNESS_MEDIUM
            )
        }
    }

    fun updateSnapshot(snapshot: NotificationSnapshot) {
        if (!isOpen || activePackageName.isBlank()) return
        val curated = SmartspaceNotificationCurator.curateForPackage(snapshot.notifications, activePackageName)
        if (curated == null) {
            dismiss()
            return
        }
        val sig = buildSignature(curated)
        if (sig == lastRenderedSignature) return
        val prevScrollY = scrollView.scrollY
        renderCurated(curated)
        scrollView.post {
            if (!isOpen) return@post
            positionCardRelativeToAnchor()
            scrollView.scrollTo(0, prevScrollY)
        }
    }

    fun dismiss() {
        if (!isOpen) return
        closing = true
        hideKeyboard()
        activePackageName = ""
        activeAppLabel = ""
        lastRenderedSignature = ""
        expandedReplyKey = null
        expandedSnoozeKey = null
        replyDrafts.clear()
        val slideOffset = if (openAboveAnchor) dp(10).toFloat() else -dp(10).toFloat()
        val startScrimAlpha = scrim.alpha.coerceIn(0f, 1f)
        scrim.animate().cancel()
        card.animate().cancel()
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_Y)
        SpringPhysics.cancel(card, DynamicAnimation.ALPHA)
        scrim.animate()
            .alpha(0f)
            .setDuration(140L)
            .setUpdateListener { anim ->
                if (closing) {
                    onBlurProgress?.invoke(startScrimAlpha * (1f - anim.animatedFraction) * 0.65f)
                }
            }
            .start()
        card.animate()
            .alpha(0f)
            .scaleX(0.95f)
            .scaleY(0.95f)
            .translationX(0f)
            .translationY(slideOffset)
            .setDuration(140L)
            .withEndAction {
                if (!closing) return@withEndAction
                closing = false
                visibility = GONE
                scrim.alpha = 0f
                card.scaleX = 1f
                card.scaleY = 1f
                card.translationX = 0f
                card.translationY = 0f
                card.alpha = 1f
                onBlurProgress?.invoke(0f)
                onDismissed?.invoke()
            }
            .start()
    }

    fun dismissImmediate() {
        val wasVisible = visibility == VISIBLE || closing
        closing = false
        hideKeyboard()
        activePackageName = ""
        activeAppLabel = ""
        lastRenderedSignature = ""
        expandedReplyKey = null
        expandedSnoozeKey = null
        replyDrafts.clear()
        scrim.animate().cancel()
        card.animate().cancel()
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_Y)
        SpringPhysics.cancel(card, DynamicAnimation.ALPHA)
        scrim.alpha = 0f
        card.scaleX = 1f
        card.scaleY = 1f
        card.translationX = 0f
        card.translationY = 0f
        card.alpha = 1f
        visibility = GONE
        if (wasVisible) {
            onBlurProgress?.invoke(0f)
            onDismissed?.invoke()
        }
    }

    private fun hideKeyboard() {
        val imm = context.getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(windowToken, 0)
    }

    fun onPredictiveBackStart() {
        if (!isOpen) return
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(card, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(card, DynamicAnimation.TRANSLATION_Y)
        SpringPhysics.cancel(card, DynamicAnimation.ALPHA)
    }

    fun onPredictiveBackProgress(progress: Float, fromLeft: Boolean) {
        if (!isOpen) return
        val p = progress.coerceIn(0f, 1f)
        val scale = 1f - p * 0.08f
        val shiftX = (if (fromLeft) 1f else -1f) * dp(16) * p
        val shiftY = (if (openAboveAnchor) 1f else -1f) * dp(8) * p
        card.scaleX = scale
        card.scaleY = scale
        card.translationX = shiftX
        card.translationY = shiftY
        card.alpha = 1f - p * 0.25f
        scrim.alpha = 1f - p * 0.45f
        onBlurProgress?.invoke(scrim.alpha * 0.65f)
    }

    fun onPredictiveBackCancel() {
        if (!isOpen) return
        val startScrimAlpha = scrim.alpha.coerceIn(0f, 1f)
        scrim.animate().cancel()
        scrim.animate()
            .alpha(1f)
            .setDuration(140L)
            .setUpdateListener { anim ->
                if (isOpen) {
                    val cur = startScrimAlpha + (1f - startScrimAlpha) * anim.animatedFraction
                    onBlurProgress?.invoke(cur * 0.65f)
                }
            }
            .start()
        SpringPhysics.animate(card, DynamicAnimation.SCALE_X, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(card, DynamicAnimation.SCALE_Y, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(card, DynamicAnimation.TRANSLATION_X, 0f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(card, DynamicAnimation.TRANSLATION_Y, 0f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(card, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
    }

    private fun bindAppIcon(packageName: String, bmp: Bitmap?, drawable: Drawable?) {
        appIconView.clearColorFilter()
        when {
            bmp != null -> appIconView.setImageBitmap(bmp)
            drawable != null -> appIconView.setImageDrawable(drawable)
            else -> {
                val pmIcon = runCatching { context.packageManager.getApplicationIcon(packageName) }.getOrNull()
                if (pmIcon != null) {
                    appIconView.setImageDrawable(pmIcon)
                } else {
                    appIconView.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_sparkle))
                    appIconView.setColorFilter(palette.primary)
                }
            }
        }
    }

    private fun buildSignature(curated: CuratedAppNotifications): String {
        val sb = StringBuilder(160)
        sb.append(curated.appLabel).append('|').append(curated.totalCount).append('|')
            .append(expandedReplyKey).append('|').append(expandedSnoozeKey).append('|')
        for (g in curated.groups) {
            sb.append(g.section.ordinal).append(':')
            for (item in g.items) {
                sb.append(item.key).append('#').append(item.title).append('#')
                    .append(item.text).append('#').append(item.expandedText.orEmpty())
                    .append('#').append(item.otpCode.orEmpty())
                    .append('#').append(item.postTimeMs)
                    .append('#').append(item.canReply).append(';')
            }
        }
        return sb.toString()
    }

    private fun renderCurated(curated: CuratedAppNotifications) {
        lastRenderedSignature = buildSignature(curated)
        appTitleView.text = curated.appLabel
        countPill.text = curated.totalCount.toString()
        val hasClearable = curated.groups.any { g -> g.items.any { it.isClearable || it.autoCancel } }
        clearAllTouchWrap.visibility = if (hasClearable) VISIBLE else GONE

        listContainer.removeAllViews()
        val nowMs = System.currentTimeMillis()

        for ((groupIndex, group) in curated.groups.withIndex()) {
            if (curated.showSectionHeaders) {
                listContainer.addView(buildSectionHeader(group, isFirst = groupIndex == 0))
            }
            for ((itemIndex, item) in group.items.withIndex()) {
                val isLastOverall = groupIndex == curated.groups.lastIndex && itemIndex == group.items.lastIndex
                listContainer.addView(buildNotificationRow(item, nowMs, isLastOverall))
            }
        }
    }

    private fun buildSectionHeader(group: CuratedNotificationGroup, isFirst: Boolean): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), if (isFirst) dp(2) else dp(10), dp(4), dp(6))
        }
        val dot = View(context).apply {
            val dotColor = when (group.section) {
                NotificationCurationSection.IMPORTANT -> palette.primary
                NotificationCurationSection.NEWS -> palette.onPrimaryContainer
                NotificationCurationSection.SUGGESTED -> palette.onSurfaceVariant
                NotificationCurationSection.PROMOTIONS -> (0xAA shl 24) or (palette.onSurfaceVariant and 0x00FFFFFF)
                NotificationCurationSection.OTHER -> palette.outlineVariant
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(dotColor)
            }
        }
        row.addView(dot, LinearLayout.LayoutParams(dp(6), dp(6)).apply { marginEnd = dp(6) })

        val label = TextView(context).apply {
            text = "${group.section.title.uppercase()} • ${group.items.size}"
            textSize = 11f
            letterSpacing = 0.06f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(
                if (group.section == NotificationCurationSection.IMPORTANT) palette.primary
                else palette.onSurfaceVariant
            )
        }
        row.addView(label, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        return row
    }

    private fun buildNotificationRow(
        item: ActiveNotificationItem,
        nowMs: Long,
        isLast: Boolean
    ): View {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = OrbitUi.rippleCard(
                fillColor = palette.surface,
                radiusPx = dp(16).toFloat(),
                palette = palette,
                strokeColor = (0x26 shl 24) or (palette.outlineVariant and 0x00FFFFFF),
                strokePx = dp(1)
            )
            isClickable = true
            isFocusable = true
            setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.TAP)
                val launched = PendingIntentHelper.sendOrLaunchPackage(
                    context = context,
                    pendingIntent = item.contentIntent,
                    packageName = item.packageName
                )
                dismiss()
                if (launched && item.autoCancel && item.key.isNotBlank()) {
                    OrbitNotificationListener.dismissNotification(item.key)
                }
            }
        }

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(4), dp(6))
        }

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val topLine = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleText = TextView(context).apply {
            text = item.title.ifBlank { item.appLabel }
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        }
        topLine.addView(
            titleText,
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
        )

        val ageText = formatRelativeAge(item.postTimeMs, nowMs)
        if (ageText.isNotEmpty()) {
            val timeView = TextView(context).apply {
                text = ageText
                textSize = 11.5f
                maxLines = 1
                setTextColor(palette.onSurfaceVariant)
            }
            topLine.addView(
                timeView,
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            )
        }
        textCol.addView(
            topLine,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )

        val bodyContent = item.expandedText?.takeIf { it.isNotBlank() }
            ?: item.text.ifBlank { item.systemSummary.orEmpty() }
        if (bodyContent.isNotBlank()) {
            val bodyView = TextView(context).apply {
                text = bodyContent
                textSize = 12.8f
                maxLines = 4
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(palette.onSurfaceVariant)
                setLineSpacing(dp(1).toFloat(), 1.05f)
            }
            textCol.addView(
                bodyView,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(2)
                }
            )
        }

        row.addView(
            textCol,
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) }
        )

        if (item.isClearable || item.autoCancel) {
            val dismissBtnWrap = FrameLayout(context).apply {
                isClickable = true
                isFocusable = true
                contentDescription = "Clear notification: ${item.title.ifBlank { item.appLabel }}"
                setOnClickListener {
                    OrbitUi.haptic(it, HapticPreset.TICK)
                    OrbitNotificationListener.dismissNotification(item.key)
                }
            }
            val dismissVisual = TextView(context).apply {
                text = "×"
                textSize = 15f
                gravity = Gravity.CENTER
                isDuplicateParentStateEnabled = true
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurfaceVariant)
                background = OrbitUi.rippleCard(
                    fillColor = palette.surfaceContainerHighest,
                    radiusPx = dp(15).toFloat(),
                    palette = palette
                )
            }
            dismissBtnWrap.addView(
                dismissVisual,
                LayoutParams(dp(30), dp(30), Gravity.CENTER)
            )
            row.addView(
                dismissBtnWrap,
                LinearLayout.LayoutParams(dp(48), dp(48))
            )
        }

        container.addView(
            row,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )

        // Action strip: 1-tap Copy OTP (if present) + inline Quick-Reply (if RemoteInput present) + 1-tap Snooze
        val actionStrip = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), dp(2))
        }

        val otp = item.otpCode?.takeIf { it.isNotBlank() }
        if (otp != null) {
            actionStrip.addView(
                buildRowActionChip(
                    label = "Copy $otp",
                    highlighted = true,
                    cd = "Copy sign-in code"
                ) {
                    OrbitUi.haptic(it, HapticPreset.CONFIRM)
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    val clip = ClipData.newPlainText("Sign-in code", otp).apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            description.extras = PersistableBundle().apply {
                                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                            }
                        }
                    }
                    cm?.setPrimaryClip(clip)
                    Toast.makeText(context, R.string.ws_code_copied, Toast.LENGTH_SHORT).show()
                }
            )
        }

        if (item.canReply) {
            val isReplying = expandedReplyKey == item.key
            actionStrip.addView(
                buildRowActionChip(
                    label = if (isReplying) "Cancel reply" else "Reply",
                    highlighted = isReplying,
                    cd = "Reply inline to ${item.title.ifBlank { item.appLabel }}"
                ) {
                    OrbitUi.haptic(it, HapticPreset.TICK)
                    expandedReplyKey = if (isReplying) null else item.key
                    expandedSnoozeKey = null
                    lastRenderedSignature = ""
                    updateSnapshot(OrbitNotificationListener.snapshot.value)
                }
            )
        }

        val isSnoozing = expandedSnoozeKey == item.key
        actionStrip.addView(
            buildRowActionChip(
                label = if (isSnoozing) "Snooze ▾" else "Snooze",
                highlighted = isSnoozing,
                cd = "Snooze notification"
            ) {
                OrbitUi.haptic(it, HapticPreset.TICK)
                expandedSnoozeKey = if (isSnoozing) null else item.key
                expandedReplyKey = null
                lastRenderedSignature = ""
                updateSnapshot(OrbitNotificationListener.snapshot.value)
            }
        )

        container.addView(
            actionStrip,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )

        // Inline Snooze duration selector (15m / 1h / Tonight)
        if (isSnoozing) {
            val snoozeRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), 0, dp(8), dp(6))
            }
            val options = listOf(
                "15m" to 15L * 60L * 1000L,
                "1h" to 60L * 60L * 1000L,
                "Tonight" to OrbitNotificationListener.computeTonightSnoozeMs(nowMs)
            )
            for ((label, durationMs) in options) {
                snoozeRow.addView(
                    buildRowActionChip(
                        label = label,
                        highlighted = true,
                        cd = "Snooze for $label"
                    ) {
                        OrbitUi.haptic(it, HapticPreset.CONFIRM)
                        expandedSnoozeKey = null
                        val snoozed = OrbitNotificationListener.snoozeNotification(item.key, durationMs)
                        Toast.makeText(
                            context,
                            if (snoozed) "Snoozed for $label" else "Unable to snooze notification",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                )
            }
            container.addView(
                snoozeRow,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            )
        }

        // Inline RemoteInput Quick-Reply composer
        if (item.canReply && expandedReplyKey == item.key) {
            val replyRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(2), dp(8), dp(10))
            }
            val input = EditText(context).apply {
                hint = item.replyHint ?: "Reply…"
                textSize = 13.5f
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                setHorizontallyScrolling(false)
                maxLines = 3
                imeOptions = EditorInfo.IME_ACTION_SEND
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(palette.surfaceContainerHighest)
                    setStroke(dp(1), (0x44 shl 24) or (palette.primary and 0x00FFFFFF))
                }
            }
            val savedDraft = replyDrafts[item.key]
            if (!savedDraft.isNullOrEmpty()) {
                input.setText(savedDraft)
                input.setSelection(savedDraft.length)
            }
            input.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val cur = s?.toString().orEmpty()
                    if (cur.isEmpty()) replyDrafts.remove(item.key) else replyDrafts[item.key] = cur
                }
            })
            fun submitReply() {
                val msg = input.text?.toString()?.trim().orEmpty()
                if (msg.isEmpty()) return
                val sent = OrbitNotificationListener.sendInlineReply(context, item.key, msg)
                if (sent) {
                    OrbitUi.haptic(input, HapticPreset.CONFIRM)
                    replyDrafts.remove(item.key)
                    hideKeyboard()
                    expandedReplyKey = null
                    Toast.makeText(context, R.string.ws_reply_sent, Toast.LENGTH_SHORT).show()
                    lastRenderedSignature = ""
                    updateSnapshot(OrbitNotificationListener.snapshot.value)
                } else {
                    Toast.makeText(context, R.string.ws_reply_action_unavailable, Toast.LENGTH_SHORT).show()
                }
            }
            input.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    submitReply()
                    true
                } else false
            }
            replyRow.addView(
                input,
                LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) }
            )
            replyRow.addView(
                buildRowActionChip(
                    label = "Send",
                    highlighted = true,
                    cd = "Send reply"
                ) { submitReply() }
            )
            container.addView(
                replyRow,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            )
            input.post {
                input.requestFocus()
                val imm = context.getSystemService(InputMethodManager::class.java)
                imm?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            }
        }

        return container.apply {
            layoutParams = LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
            ).apply {
                if (!isLast) bottomMargin = dp(6)
            }
        }
    }

    private fun buildRowActionChip(
        label: String,
        highlighted: Boolean,
        cd: String,
        onClick: (View) -> Unit
    ): View {
        val wrap = FrameLayout(context).apply {
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            contentDescription = cd
            setOnClickListener(onClick)
        }
        val pill = TextView(context).apply {
            text = label
            textSize = 11.5f
            gravity = Gravity.CENTER
            isDuplicateParentStateEnabled = true
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            setTextColor(if (highlighted) palette.onPrimaryContainer else palette.onSurfaceVariant)
            background = OrbitUi.rippleCard(
                fillColor = if (highlighted) palette.primaryContainer else palette.surfaceContainerHighest,
                radiusPx = dp(12).toFloat(),
                palette = palette
            )
        }
        wrap.addView(pill, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        wrap.layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply {
            marginEnd = dp(2)
        }
        return wrap
    }

    private fun positionCardRelativeToAnchor(): Pair<Int, Int> {
        val parentW = width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val parentH = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val windowInsets = ViewCompat.getRootWindowInsets(this)
        val rootInsets = windowInsets
            ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val imeBottom = windowInsets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
        val sidePad = max(dp(10), max(rootInsets?.left ?: 0, rootInsets?.right ?: 0) + dp(8))
        val topSafe = rootInsets?.top?.takeIf { it > 0 }?.let { it + dp(10) } ?: dp(44)
        val systemBottomSafe = rootInsets?.bottom?.takeIf { it > 0 }?.let { it + dp(12) } ?: dp(24)
        val bottomSafe = max(systemBottomSafe, imeBottom + dp(10))

        val anchorW = activeAnchorRect.width()
        val desiredW = when {
            anchorW > dp(200) -> min(anchorW, min(parentW - sidePad * 2, dp(560)))
            else -> min(parentW - sidePad * 2, dp(560))
        }
        val left = if (anchorW > dp(200)) {
            activeAnchorRect.left.coerceIn(sidePad, max(sidePad, parentW - desiredW - sidePad))
        } else {
            ((parentW - desiredW) / 2).coerceAtLeast(sidePad)
        }

        val gap = dp(8)
        val spaceBelow = (parentH - bottomSafe) - (activeAnchorRect.bottom + gap)
        val spaceAbove = (activeAnchorRect.top - gap) - topSafe
        openAboveAnchor = spaceBelow < dp(210) && spaceAbove > spaceBelow

        val availableH = max(dp(140), parentH - topSafe - bottomSafe)
        val maxCardH = min(
            min((parentH * 0.54f).roundToInt(), availableH),
            max(dp(180), if (openAboveAnchor) spaceAbove else spaceBelow).coerceAtMost(availableH)
        )

        // Measure header + list to bound ScrollView height cleanly
        val widthSpec = MeasureSpec.makeMeasureSpec(desiredW, MeasureSpec.EXACTLY)
        headerRow.measure(widthSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        listContainer.measure(widthSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val headerH = headerRow.measuredHeight + dp(1)
        val maxScrollH = (maxCardH - headerH).coerceAtLeast(dp(100))
        val desiredScrollH = min(listContainer.measuredHeight, maxScrollH)

        val svLp = scrollView.layoutParams as LinearLayout.LayoutParams
        if (svLp.height != desiredScrollH) {
            svLp.height = desiredScrollH
            scrollView.layoutParams = svLp
        }

        val totalCardH = headerH + desiredScrollH
        val maxTop = max(topSafe, parentH - bottomSafe - totalCardH)
        val top = if (openAboveAnchor) {
            (activeAnchorRect.top - gap - totalCardH).coerceIn(topSafe, maxTop)
        } else {
            (activeAnchorRect.bottom + gap).coerceIn(topSafe, maxTop)
        }

        val cardLp = card.layoutParams as LayoutParams
        cardLp.width = desiredW
        cardLp.height = ViewGroup.LayoutParams.WRAP_CONTENT
        cardLp.leftMargin = left
        cardLp.topMargin = top
        card.layoutParams = cardLp
        return desiredW to totalCardH
    }

    private fun formatRelativeAge(postTimeMs: Long, nowMs: Long): String {
        if (postTimeMs <= 0L) return ""
        val diff = (nowMs - postTimeMs).coerceAtLeast(0L)
        val mins = diff / 60_000L
        return when {
            mins < 1L -> "Now"
            mins < 60L -> "${mins}m"
            mins < 24L * 60L -> "${mins / 60L}h"
            else -> "${mins / (24L * 60L)}d"
        }
    }

}
