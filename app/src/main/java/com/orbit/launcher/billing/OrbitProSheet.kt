package com.orbit.launcher.billing

import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.orbit.launcher.R
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitCapabilities
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.ui.OrbitRadii
import com.orbit.launcher.ui.OrbitSpacing
import com.orbit.launcher.ui.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Material 3 Expressive bottom sheet for discovering and purchasing Orbit Pro via Google Play Billing.
 *
 * - Strictly driven by [OrbitPalette] tokens (zero hardcoded light/dark colors).
 * - Automatically stacks Annual & Lifetime plan cards vertically on compact (< 360dp) or high
 *   font-scale (>= 1.3×) viewports so text never truncates or overlaps.
 * - Shows trial badge & "Start <N>-Day Free Trial" CTA ONLY when Play Billing returns an eligible
 *   `$0` intro phase on `orbit_pro_annual`.
 * - Every interactive control reserves >= 48dp touch targets and full TalkBack descriptions.
 */
object OrbitProSheet {

    const val TAG_HIGHLIGHT_CARD = "orbit_pro_highlight_card"
    const val TAG_PLAN_ANNUAL = "orbit_pro_plan_annual"
    const val TAG_PLAN_LIFETIME = "orbit_pro_plan_lifetime"
    const val TAG_PRIMARY_CTA = "orbit_pro_primary_cta"
    const val TAG_RESTORE_BTN = "orbit_pro_restore_btn"
    const val TAG_MANAGE_BTN = "orbit_pro_manage_btn"
    const val TAG_STATUS_TEXT = "orbit_pro_status_text"
    const val TAG_PLANS_CONTAINER = "orbit_pro_plans_container"
    const val TAG_FOOTER_CONTAINER = "orbit_pro_footer_container"

    fun show(
        activity: ComponentActivity,
        palette: OrbitPalette,
        entitlementManager: ProEntitlementManager,
        billingManager: OrbitBillingManager,
        highlightFeature: OrbitProFeature? = null,
        onUnlocked: (() -> Unit)? = null
    ): BottomSheetDialog {
        if (activity.isFinishing || activity.isDestroyed) {
            return BottomSheetDialog(activity)
        }
        val wasProAtOpen = entitlementManager.isPro()
        if (wasProAtOpen && onUnlocked != null) {
            onUnlocked()
            return BottomSheetDialog(activity)
        }
        billingManager.refreshForPaywall()

        var selectedPlan = ProPlanOption.ANNUAL
        var unlockedCallbackFired = false
        val jobs = ArrayList<Job>(3)
        var startCollectors: (() -> Unit)? = null

        val dialog = OrbitUi.createBottomSheet(
            context = activity,
            palette = palette,
            title = "Orbit Pro",
            subtitle = "Calm intelligence, zero clutter — no ads, ever."
        ) { sheetDialog, col ->
            val compactLayout = activity.resources.configuration.screenWidthDp < 360 ||
                activity.resources.configuration.fontScale >= 1.3f

            // 1. Contextual highlight card when triggered by a specific Pro feature
            if (highlightFeature != null) {
                val highlightCard = LinearLayout(activity).apply {
                    tag = TAG_HIGHLIGHT_CARD
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(activity.dp(14), activity.dp(12), activity.dp(14), activity.dp(12))
                    background = OrbitUi.rippleCard(
                        fillColor = palette.primaryContainer,
                        radiusPx = activity.dp(OrbitRadii.CARD_OUTER).toFloat(),
                        palette = palette
                    )
                }
                val iconView = ImageView(activity).apply {
                    setImageDrawable(ContextCompat.getDrawable(activity, R.drawable.ic_sparkle))
                    setColorFilter(palette.onPrimaryContainer)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                highlightCard.addView(
                    iconView,
                    LinearLayout.LayoutParams(activity.dp(20), activity.dp(20)).apply {
                        marginEnd = activity.dp(10)
                    }
                )
                val highlightTextCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                highlightTextCol.addView(TextView(activity).apply {
                    text = "Unlock ${highlightFeature.displayName} & 14+ Pro tools"
                    textSize = 14f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.onPrimaryContainer)
                })
                highlightTextCol.addView(TextView(activity).apply {
                    text = highlightFeature.highlightPitch
                    textSize = 12.5f
                    setTextColor(palette.onPrimaryContainer)
                    alpha = 0.88f
                    setPadding(0, activity.dp(2), 0, 0)
                })
                highlightCard.addView(
                    highlightTextCol,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                )
                col.addView(
                    highlightCard,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = activity.dp(12) }
                )
            }

            // 2. Active status / pending banner (reactive)
            val activeStatusBanner = TextView(activity).apply {
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(activity.dp(14), activity.dp(10), activity.dp(14), activity.dp(10))
                visibility = View.GONE
            }
            col.addView(
                activeStatusBanner,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = activity.dp(10) }
            )

            // 3. Scannable 2-group Pro highlights (ordered so highlighted group comes first)
            val groupsOrdered = if (highlightFeature?.group == ProFeatureGroup.POWER_COCKPIT) {
                listOf(ProFeatureGroup.POWER_COCKPIT, ProFeatureGroup.CALM_INTELLIGENCE)
            } else {
                listOf(ProFeatureGroup.CALM_INTELLIGENCE, ProFeatureGroup.POWER_COCKPIT)
            }
            groupsOrdered.forEachIndexed { idx, group ->
                val groupCard = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(activity.dp(14), activity.dp(11), activity.dp(14), activity.dp(11))
                    background = OrbitUi.segmentedCard(
                        fillColor = palette.surfaceContainerHigh,
                        pos = OrbitUi.SegmentPos.forIndex(idx, groupsOrdered.size),
                        largePx = activity.dp(OrbitRadii.CARD_OUTER).toFloat(),
                        smallPx = activity.dp(OrbitRadii.CARD_INNER).toFloat(),
                        palette = palette,
                        strokeColor = OrbitUi.frostedStrokeColor(palette, subtle = true),
                        strokePx = activity.dp(1)
                    )
                }
                groupCard.addView(TextView(activity).apply {
                    text = group.title
                    textSize = 13f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.primary)
                })
                val summaryLine = when (group) {
                    ProFeatureGroup.CALM_INTELLIGENCE ->
                        "Smart Check-In • Smart Auto-Mindful • Smart Parked Car • Catch-Up Capsule • Pickup Radar • Ghost Actions • Before You Leave"
                    ProFeatureGroup.POWER_COCKPIT ->
                        "Smart Widget Stacks • 2×2 & Smart Folders • Edge Flick & Cmd+Tab • Unlimited Place Cards • Private Vault • Accent Palettes & Blur • Pro Presets • Backup Export"
                }
                groupCard.addView(TextView(activity).apply {
                    text = summaryLine
                    textSize = 12.5f
                    setTextColor(palette.onSurfaceVariant)
                    setPadding(0, activity.dp(3), 0, 0)
                })
                col.addView(
                    groupCard,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = if (idx == 0) activity.dp(2) else activity.dp(14) }
                )
            }

            // 4. Plan Selector Cards (Annual default vs Lifetime)
            val plansContainer = LinearLayout(activity).apply {
                tag = TAG_PLANS_CONTAINER
                orientation = if (compactLayout) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            }

            val annualTitle = TextView(activity).apply {
                text = "Annual"
                textSize = 14f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            val annualSelectedPill = TextView(activity).apply {
                text = "Selected"
                textSize = 10.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(activity.dp(8), activity.dp(2), activity.dp(8), activity.dp(2))
            }
            val annualPriceView = TextView(activity).apply {
                textSize = 17f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            val annualTrialBadge = TextView(activity).apply {
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(activity.dp(8), activity.dp(3), activity.dp(8), activity.dp(3))
                visibility = View.GONE
            }
            val annualDisclosure = TextView(activity).apply {
                text = "Renews yearly unless cancelled in Google Play"
                textSize = 11.5f
            }

            val annualCard = LinearLayout(activity).apply {
                tag = TAG_PLAN_ANNUAL
                orientation = LinearLayout.VERTICAL
                isClickable = true
                isFocusable = true
                minimumHeight = activity.dp(OrbitSpacing.MIN_TOUCH_DP)
                setPadding(activity.dp(14), activity.dp(12), activity.dp(14), activity.dp(12))

                val topRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                topRow.addView(annualTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                topRow.addView(annualSelectedPill)
                addView(topRow)
                addView(annualPriceView, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = activity.dp(4) })
                addView(annualTrialBadge, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = activity.dp(6) })
                addView(annualDisclosure, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = activity.dp(6) })
            }

            val lifetimeTitle = TextView(activity).apply {
                text = "Lifetime"
                textSize = 14f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            val lifetimeSelectedPill = TextView(activity).apply {
                text = "Selected"
                textSize = 10.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(activity.dp(8), activity.dp(2), activity.dp(8), activity.dp(2))
            }
            val lifetimePriceView = TextView(activity).apply {
                textSize = 17f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            val lifetimeBadge = TextView(activity).apply {
                text = "Pay once, yours forever"
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(activity.dp(8), activity.dp(3), activity.dp(8), activity.dp(3))
            }
            val lifetimeSub = TextView(activity).apply {
                text = "One-time purchase • No subscription"
                textSize = 11.5f
            }

            val lifetimeCard = LinearLayout(activity).apply {
                tag = TAG_PLAN_LIFETIME
                orientation = LinearLayout.VERTICAL
                isClickable = true
                isFocusable = true
                minimumHeight = activity.dp(OrbitSpacing.MIN_TOUCH_DP)
                setPadding(activity.dp(14), activity.dp(12), activity.dp(14), activity.dp(12))

                val topRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                topRow.addView(lifetimeTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                topRow.addView(lifetimeSelectedPill)
                addView(topRow)
                addView(lifetimePriceView, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = activity.dp(4) })
                addView(lifetimeBadge, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = activity.dp(6) })
                addView(lifetimeSub, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = activity.dp(6) })
            }

            if (compactLayout) {
                plansContainer.addView(
                    annualCard,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = activity.dp(10) }
                )
                plansContainer.addView(
                    lifetimeCard,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            } else {
                plansContainer.addView(
                    annualCard,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        marginEnd = activity.dp(8)
                    }
                )
                plansContainer.addView(
                    lifetimeCard,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                )
            }
            col.addView(
                plansContainer,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = activity.dp(14) }
            )

            // 5. Primary CTA Pill Button (>= 52dp)
            val primaryCta = TextView(activity).apply {
                tag = TAG_PRIMARY_CTA
                gravity = Gravity.CENTER
                textSize = 15f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onPrimary)
                minimumHeight = activity.dp(52)
                isClickable = true
                isFocusable = true
                setPadding(activity.dp(18), activity.dp(12), activity.dp(18), activity.dp(12))
                background = OrbitUi.rippleCard(
                    fillColor = palette.primary,
                    radiusPx = activity.dp(OrbitRadii.PILL).toFloat(),
                    palette = palette
                )
            }
            col.addView(
                primaryCta,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = activity.dp(10) }
            )

            // 6. Status / feedback line
            val statusText = TextView(activity).apply {
                tag = TAG_STATUS_TEXT
                textSize = 12.5f
                gravity = Gravity.CENTER_HORIZONTAL
                setTextColor(palette.onSurfaceVariant)
                visibility = View.GONE
                setPadding(activity.dp(8), activity.dp(2), activity.dp(8), activity.dp(8))
            }
            col.addView(
                statusText,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )

            // 7. Footer Row: Restore Purchases + Manage in Play (>= 48dp touch targets)
            val footerRow = LinearLayout(activity).apply {
                tag = TAG_FOOTER_CONTAINER
                orientation = if (compactLayout) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            val restoreBtn = TextView(activity).apply {
                tag = TAG_RESTORE_BTN
                text = "Restore Purchases"
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.primary)
                gravity = Gravity.CENTER
                minimumHeight = activity.dp(OrbitSpacing.MIN_TOUCH_DP)
                minimumWidth = activity.dp(OrbitSpacing.MIN_TOUCH_DP)
                isClickable = true
                isFocusable = true
                contentDescription = "Restore Google Play purchases"
                setPadding(activity.dp(14), activity.dp(10), activity.dp(14), activity.dp(10))
                background = OrbitUi.rippleCard(
                    fillColor = 0x00000000,
                    radiusPx = activity.dp(OrbitRadii.PILL).toFloat(),
                    palette = palette
                )
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    statusText.text = "Checking Google Play purchases…"
                    statusText.visibility = View.VISIBLE
                    billingManager.restorePurchases()
                }
            }
            val manageBtn = TextView(activity).apply {
                tag = TAG_MANAGE_BTN
                text = "Manage in Play"
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurfaceVariant)
                gravity = Gravity.CENTER
                minimumHeight = activity.dp(OrbitSpacing.MIN_TOUCH_DP)
                minimumWidth = activity.dp(OrbitSpacing.MIN_TOUCH_DP)
                isClickable = true
                isFocusable = true
                contentDescription = "Manage Orbit Pro subscription in Google Play"
                setPadding(activity.dp(14), activity.dp(10), activity.dp(14), activity.dp(10))
                background = OrbitUi.rippleCard(
                    fillColor = 0x00000000,
                    radiusPx = activity.dp(OrbitRadii.PILL).toFloat(),
                    palette = palette
                )
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    openManageSubscriptions(activity)
                }
            }
            footerRow.addView(restoreBtn)
            footerRow.addView(manageBtn)
            col.addView(
                footerRow,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )

            // 8. Play Billing transparency disclosure
            col.addView(TextView(activity).apply {
                text = "Handled securely by Google Play. Annual subscriptions renew automatically unless cancelled in Google Play."
                textSize = 11.5f
                gravity = Gravity.CENTER_HORIZONTAL
                setTextColor(palette.onSurfaceVariant)
                alpha = 0.85f
                setPadding(activity.dp(8), activity.dp(4), activity.dp(8), activity.dp(4))
            })

            fun applyPlanCardVisuals(
                card: LinearLayout,
                selected: Boolean,
                titleView: TextView,
                selectedPill: TextView,
                priceView: TextView,
                badgeView: TextView,
                subView: TextView
            ) {
                card.background = OrbitUi.rippleCard(
                    fillColor = if (selected) palette.primaryContainer else palette.surfaceContainerHigh,
                    radiusPx = activity.dp(OrbitRadii.CARD_OUTER).toFloat(),
                    palette = palette,
                    strokeColor = if (selected) palette.primary else palette.outlineVariant,
                    strokePx = activity.dp(if (selected) 2 else 1)
                )
                val primaryInk = if (selected) palette.onPrimaryContainer else palette.onSurface
                val secondaryInk = if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant
                titleView.setTextColor(primaryInk)
                priceView.setTextColor(primaryInk)
                subView.setTextColor(secondaryInk)
                subView.alpha = if (selected) 0.88f else 0.9f

                selectedPill.visibility = if (selected) View.VISIBLE else View.GONE
                selectedPill.setTextColor(palette.onPrimary)
                selectedPill.background = GradientDrawable().apply {
                    cornerRadius = activity.dp(OrbitRadii.PILL).toFloat()
                    setColor(palette.primary)
                }

                badgeView.setTextColor(if (selected) palette.onPrimary else palette.primary)
                badgeView.background = GradientDrawable().apply {
                    cornerRadius = activity.dp(OrbitRadii.PILL).toFloat()
                    setColor(if (selected) palette.primary else palette.surfaceContainerHighest)
                }
            }

            fun renderState() {
                val catalog = billingManager.catalog.value
                val entitlement = entitlementManager.entitlement.value

                // Active or pending banner
                when {
                    entitlement.isPro -> {
                        activeStatusBanner.visibility = View.VISIBLE
                        activeStatusBanner.setTextColor(palette.onPrimaryContainer)
                        activeStatusBanner.background = OrbitUi.rippleCard(
                            fillColor = palette.primaryContainer,
                            radiusPx = activity.dp(OrbitRadii.CARD_OUTER).toFloat(),
                            palette = palette
                        )
                        activeStatusBanner.text = when (entitlement.tier) {
                            ProTier.PRO_LIFETIME -> "Orbit Pro Active — Lifetime"
                            ProTier.PRO_ANNUAL -> "Orbit Pro Active — Annual"
                            ProTier.FREE -> ""
                        }
                    }
                    entitlement.pendingPurchase -> {
                        activeStatusBanner.visibility = View.VISIBLE
                        activeStatusBanner.setTextColor(palette.onSurface)
                        activeStatusBanner.background = OrbitUi.rippleCard(
                            fillColor = palette.surfaceContainerHighest,
                            radiusPx = activity.dp(OrbitRadii.CARD_OUTER).toFloat(),
                            palette = palette
                        )
                        activeStatusBanner.text =
                            "Purchase pending in Google Play — Pro unlocks automatically once confirmed."
                    }
                    else -> {
                        activeStatusBanner.visibility = View.GONE
                    }
                }

                // Prices & dynamic trial eligibility
                annualPriceView.text = when {
                    !catalog.annualPriceLabel.isNullOrBlank() -> catalog.annualPriceLabel
                    catalog.isLoading -> "Loading price…"
                    else -> "Annual Plan"
                }
                if (catalog.annualHasEligibleTrial && !catalog.annualTrialLabel.isNullOrBlank()) {
                    annualTrialBadge.text = catalog.annualTrialLabel
                    annualTrialBadge.visibility = View.VISIBLE
                } else {
                    annualTrialBadge.visibility = View.GONE
                }

                lifetimePriceView.text = when {
                    !catalog.lifetimePriceLabel.isNullOrBlank() -> catalog.lifetimePriceLabel
                    catalog.isLoading -> "Loading price…"
                    else -> "Lifetime Unlock"
                }

                val annualSelected = selectedPlan == ProPlanOption.ANNUAL
                applyPlanCardVisuals(
                    card = annualCard,
                    selected = annualSelected,
                    titleView = annualTitle,
                    selectedPill = annualSelectedPill,
                    priceView = annualPriceView,
                    badgeView = annualTrialBadge,
                    subView = annualDisclosure
                )
                applyPlanCardVisuals(
                    card = lifetimeCard,
                    selected = !annualSelected,
                    titleView = lifetimeTitle,
                    selectedPill = lifetimeSelectedPill,
                    priceView = lifetimePriceView,
                    badgeView = lifetimeBadge,
                    subView = lifetimeSub
                )

                val trialSuffix = if (catalog.annualHasEligibleTrial && !catalog.annualTrialLabel.isNullOrBlank()) {
                    ", ${catalog.annualTrialLabel}"
                } else {
                    ""
                }
                annualCard.contentDescription =
                    "Annual plan, ${annualPriceView.text}$trialSuffix. ${if (annualSelected) "Selected" else "Not selected"}."
                lifetimeCard.contentDescription =
                    "Lifetime plan, ${lifetimePriceView.text}, pay once yours forever. ${if (!annualSelected) "Selected" else "Not selected"}."

                // Primary CTA label
                if (entitlement.isPro) {
                    primaryCta.text = "Orbit Pro Unlocked"
                    primaryCta.isEnabled = false
                    primaryCta.alpha = 0.7f
                } else {
                    primaryCta.isEnabled = true
                    primaryCta.alpha = 1f
                    primaryCta.text = computePrimaryCtaLabel(selectedPlan, catalog)
                }
                primaryCta.contentDescription = primaryCta.text

                // Manage button visibility
                manageBtn.visibility = if (entitlement.tier == ProTier.PRO_ANNUAL || OrbitCapabilities.isPlayEdition) {
                    View.VISIBLE
                } else {
                    View.GONE
                }

                // Store unavailable note (only when not Pro & no explicit transient status already set)
                if (!entitlement.isPro && !catalog.storeUnavailableReason.isNullOrBlank() && statusText.text.isNullOrBlank()) {
                    statusText.text = catalog.storeUnavailableReason
                    statusText.visibility = View.VISIBLE
                }
            }

            annualCard.setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.TAP)
                selectedPlan = ProPlanOption.ANNUAL
                renderState()
            }
            lifetimeCard.setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.TAP)
                selectedPlan = ProPlanOption.LIFETIME
                renderState()
            }
            primaryCta.setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.TAP)
                if (!entitlementManager.isPro()) {
                    billingManager.launchPurchase(activity, selectedPlan)
                }
            }

            renderState()

            startCollectors = {
                jobs += activity.lifecycleScope.launch {
                    billingManager.catalog.collect { renderState() }
                }
                jobs += activity.lifecycleScope.launch {
                    entitlementManager.entitlement.collect { state ->
                        renderState()
                        if (!wasProAtOpen && state.isPro && !unlockedCallbackFired && onUnlocked != null) {
                            unlockedCallbackFired = true
                            sheetDialog.dismiss()
                            onUnlocked()
                        }
                    }
                }
                jobs += activity.lifecycleScope.launch {
                    billingManager.events.collect { event ->
                        when (event) {
                            is BillingEvent.PurchaseUnlocked -> {
                                Toast.makeText(activity, "Welcome to Orbit Pro!", Toast.LENGTH_SHORT).show()
                                if (!unlockedCallbackFired) {
                                    unlockedCallbackFired = true
                                    sheetDialog.dismiss()
                                    onUnlocked?.invoke()
                                }
                            }
                            is BillingEvent.PurchasePending -> {
                                statusText.text = event.message
                                statusText.visibility = View.VISIBLE
                                renderState()
                            }
                            BillingEvent.PurchaseCancelled -> {
                                statusText.text = "Purchase cancelled."
                                statusText.visibility = View.VISIBLE
                            }
                            is BillingEvent.RestoreResult -> {
                                statusText.text = event.message
                                statusText.visibility = View.VISIBLE
                                if (event.restored && !unlockedCallbackFired) {
                                    unlockedCallbackFired = true
                                    Toast.makeText(activity, event.message, Toast.LENGTH_SHORT).show()
                                    sheetDialog.dismiss()
                                    onUnlocked?.invoke()
                                }
                            }
                            is BillingEvent.InfoMessage -> {
                                statusText.text = event.message
                                statusText.visibility = View.VISIBLE
                            }
                        }
                    }
                }
            }
        }

        dialog.setOnDismissListener {
            jobs.forEach { it.cancel() }
            jobs.clear()
        }
        if (!activity.isFinishing && !activity.isDestroyed) {
            dialog.show()
            startCollectors?.invoke()
        }
        return dialog
    }

    fun computePrimaryCtaLabel(selectedPlan: ProPlanOption, catalog: ProCatalogState): String =
        when (selectedPlan) {
            ProPlanOption.ANNUAL -> {
                if (catalog.annualHasEligibleTrial && !catalog.annualTrialCtaLabel.isNullOrBlank()) {
                    catalog.annualTrialCtaLabel
                } else {
                    "Continue with Annual"
                }
            }
            ProPlanOption.LIFETIME -> "Unlock Lifetime"
        }

    fun openManageSubscriptions(activity: ComponentActivity) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(OrbitProSkus.MANAGE_SUBSCRIPTION_URL))
        runCatching { activity.startActivity(intent) }
            .onFailure {
                Toast.makeText(
                    activity,
                    "Open Google Play › Payments & subscriptions to manage Orbit Pro.",
                    Toast.LENGTH_LONG
                ).show()
            }
    }
}
