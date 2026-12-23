package com.orbit.launcher.billing

import kotlinx.serialization.Serializable

object OrbitProSkus {
    const val ANNUAL = "orbit_pro_annual"
    const val LIFETIME = "orbit_pro_lifetime"
    const val MANAGE_SUBSCRIPTION_URL =
        "https://play.google.com/store/account/subscriptions?sku=$ANNUAL&package=com.orbit.launcher"
    const val FREE_PLACE_CARD_LIMIT = 2
}

@Serializable
enum class ProTier {
    FREE,
    PRO_ANNUAL,
    PRO_LIFETIME
}

enum class ProPlanOption {
    ANNUAL,
    LIFETIME
}

enum class ProFeatureGroup(val title: String) {
    CALM_INTELLIGENCE("Calm Intelligence"),
    POWER_COCKPIT("Power Cockpit")
}

enum class DebugEntitlementOverride(val label: String) {
    PLAY_LIVE("Play Live"),
    FORCE_FREE("Free"),
    FORCE_ANNUAL("Annual"),
    FORCE_LIFETIME("Lifetime")
}

enum class OrbitProFeature(
    val id: String,
    val displayName: String,
    val highlightPitch: String,
    val group: ProFeatureGroup
) {
    SMART_CHECK_IN(
        id = "smart_check_in",
        displayName = "Smart Check-In",
        highlightPitch = "Gentle yes/no nudges below Smartspace for stale reminders & parked cars.",
        group = ProFeatureGroup.CALM_INTELLIGENCE
    ),
    SMART_AUTO_MINDFUL(
        id = "smart_auto_mindful",
        displayName = "Smart Auto-Mindful",
        highlightPitch = "Automatically trigger a calm Mindful Pause after a daily single-app limit.",
        group = ProFeatureGroup.CALM_INTELLIGENCE
    ),
    CATCH_UP_CAPSULE(
        id = "catch_up_capsule",
        displayName = "Catch-Up Capsule",
        highlightPitch = "Focus Digest & VIP rules that group non-urgent alerts while VIPs punch through.",
        group = ProFeatureGroup.CALM_INTELLIGENCE
    ),
    SMART_PARKED_CAR(
        id = "smart_parked_car",
        displayName = "Smart Parked Car",
        highlightPitch = "Auto-mark parking on car Bluetooth disconnect with meter timers & pillar photos.",
        group = ProFeatureGroup.CALM_INTELLIGENCE
    ),
    PICKUP_RADAR(
        id = "pickup_radar",
        displayName = "Pickup & Locker Radar",
        highlightPitch = "Surface order pickup numbers & locker PINs automatically in Smartspace.",
        group = ProFeatureGroup.CALM_INTELLIGENCE
    ),
    GHOST_ACTIONS(
        id = "ghost_actions",
        displayName = "Contextual Ghost Actions",
        highlightPitch = "Smart one-tap actions for meeting joins, commutes & evening routines.",
        group = ProFeatureGroup.CALM_INTELLIGENCE
    ),
    DEPARTURE_CARD(
        id = "departure_card",
        displayName = "Before You Leave Brief",
        highlightPitch = "Pre-departure summary with weather, battery, route & upcoming event context.",
        group = ProFeatureGroup.CALM_INTELLIGENCE
    ),
    UNLIMITED_PLACE_CARDS(
        id = "unlimited_place_cards",
        displayName = "Unlimited Place Cards",
        highlightPitch = "Save 3+ Instant Place Cards & enable online branch matching anywhere.",
        group = ProFeatureGroup.POWER_COCKPIT
    ),
    WIDGET_STACKS(
        id = "widget_stacks",
        displayName = "Smart Widget Stacks",
        highlightPitch = "Stack multiple widgets in one slot with automatic context-aware rotation.",
        group = ProFeatureGroup.POWER_COCKPIT
    ),
    SMART_AND_LARGE_FOLDERS(
        id = "smart_and_large_folders",
        displayName = "Large & Smart Folders",
        highlightPitch = "Expand folders to 2×2 quick-tap grids or dynamic live Smart Folders.",
        group = ProFeatureGroup.POWER_COCKPIT
    ),
    EDGE_FLICK(
        id = "edge_flick",
        displayName = "Edge Flick & Cmd+Tab",
        highlightPitch = "One-thumb overlay drawer, instant app switcher, clipboard pins & passes.",
        group = ProFeatureGroup.POWER_COCKPIT
    ),
    CUSTOM_THEMES_AND_BLUR(
        id = "custom_themes_and_blur",
        displayName = "Accent Palettes & Glass Blur",
        highlightPitch = "Unlock all 6 curated accent palettes and custom hardware/scrim blur styles.",
        group = ProFeatureGroup.POWER_COCKPIT
    ),
    PRO_STARTER_PRESETS(
        id = "pro_starter_presets",
        displayName = "Pro Starter Presets",
        highlightPitch = "One-tap Focus & Calm and Power Cockpit workspace presets.",
        group = ProFeatureGroup.POWER_COCKPIT
    ),
    PRIVATE_VAULT(
        id = "private_vault",
        displayName = "Private Vault",
        highlightPitch = "Biometric-protected space for hidden apps & private quick notes.",
        group = ProFeatureGroup.POWER_COCKPIT
    ),
    BACKUP_EXPORT(
        id = "backup_export",
        displayName = "Backup Export",
        highlightPitch = "Export your Orbit layout, preferences & notes to portable .orbit.json files.",
        group = ProFeatureGroup.POWER_COCKPIT
    );

    companion object {
        fun fromId(raw: String?): OrbitProFeature? {
            if (raw.isNullOrBlank()) return null
            return entries.firstOrNull { it.id.equals(raw.trim(), ignoreCase = true) }
        }
    }
}

@Serializable
data class ProEntitlementState(
    val tier: ProTier = ProTier.FREE,
    val productId: String? = null,
    val purchaseTimeMs: Long = 0L,
    val lastVerifiedAtMs: Long = 0L,
    val pendingPurchase: Boolean = false,
    val autoRenewing: Boolean = false
) {
    val isPro: Boolean
        get() = tier == ProTier.PRO_ANNUAL || tier == ProTier.PRO_LIFETIME
}

data class ProCatalogState(
    val annualPriceLabel: String? = null,
    val annualHasEligibleTrial: Boolean = false,
    val annualTrialLabel: String? = null,
    val annualTrialCtaLabel: String? = null,
    val annualOfferToken: String? = null,
    val lifetimePriceLabel: String? = null,
    val isLoading: Boolean = false,
    val storeUnavailableReason: String? = null
) {
    val hasAnnualOffer: Boolean
        get() = !annualOfferToken.isNullOrBlank() && !annualPriceLabel.isNullOrBlank()

    val hasLifetimeOffer: Boolean
        get() = !lifetimePriceLabel.isNullOrBlank()
}

data class PricingPhaseSnapshot(
    val formattedPrice: String,
    val priceAmountMicros: Long,
    val billingPeriod: String,
    val billingCycleCount: Int = 1
)

data class SubscriptionOfferSnapshot(
    val offerToken: String,
    val pricingPhases: List<PricingPhaseSnapshot>
)

data class SelectedAnnualOffer(
    val offerToken: String,
    val recurringPriceLabel: String,
    val hasEligibleTrial: Boolean,
    val trialBadgeLabel: String?,
    val trialCtaLabel: String?
)

data class VerifiedPlayPurchase(
    val productId: String,
    val purchaseTimeMs: Long,
    val isPurchased: Boolean,
    val isPending: Boolean,
    val isAcknowledged: Boolean,
    val isAutoRenewing: Boolean
)

/**
 * Pure ISO-8601 Play Billing period parser & multi-phase offer selector.
 * Ensures `$0` intro trial offers extract both the trial duration AND the non-zero recurring
 * price from the same `SubscriptionOfferDetails`, and falls back cleanly for returning users.
 */
object BillingOfferParser {

    private val isoPeriodRegex = Regex("^P(\\d+)([DWMY])$", RegexOption.IGNORE_CASE)

    fun formatTrialLabels(billingPeriod: String, billingCycleCount: Int = 1): Pair<String, String>? {
        val match = isoPeriodRegex.matchEntire(billingPeriod.trim()) ?: return null
        val baseCount = match.groupValues[1].toIntOrNull() ?: return null
        if (baseCount <= 0) return null
        val cycles = billingCycleCount.coerceAtLeast(1)
        val count = baseCount * cycles
        val unit = match.groupValues[2].uppercase()
        return when {
            (unit == "D" && count == 30) || (unit == "M" && count == 1) ->
                "30-day free trial" to "Start 30-Day Free Trial"
            (unit == "D" && count == 7) || (unit == "W" && count == 1) ->
                "7-day free trial" to "Start 7-Day Free Trial"
            (unit == "D" && count == 14) || (unit == "W" && count == 2) ->
                "14-day free trial" to "Start 14-Day Free Trial"
            unit == "D" ->
                "$count-day free trial" to "Start $count-Day Free Trial"
            unit == "W" -> {
                val days = count * 7
                "$days-day free trial" to "Start $days-Day Free Trial"
            }
            unit == "M" ->
                "$count-month free trial" to "Start $count-Month Free Trial"
            unit == "Y" ->
                "$count-year free trial" to "Start $count-Year Free Trial"
            else -> null
        }
    }

    fun selectBestAnnualOffer(offers: List<SubscriptionOfferSnapshot>): SelectedAnnualOffer? {
        if (offers.isEmpty()) return null

        // Prefer an eligible offer containing a $0 intro phase paired with a recurring > $0 phase
        for (offer in offers) {
            if (offer.offerToken.isBlank()) continue
            val freePhase = offer.pricingPhases.firstOrNull { it.priceAmountMicros == 0L }
            val recurringPhase = offer.pricingPhases.lastOrNull { it.priceAmountMicros > 0L }
            if (freePhase != null && recurringPhase != null) {
                val labels = formatTrialLabels(freePhase.billingPeriod, freePhase.billingCycleCount)
                if (labels != null) {
                    return SelectedAnnualOffer(
                        offerToken = offer.offerToken,
                        recurringPriceLabel = formatAnnualPrice(recurringPhase.formattedPrice),
                        hasEligibleTrial = true,
                        trialBadgeLabel = labels.first,
                        trialCtaLabel = labels.second
                    )
                }
            }
        }

        // Fall back to base recurring offer (e.g., returning user ineligible for free trial)
        for (offer in offers) {
            if (offer.offerToken.isBlank()) continue
            val recurringPhase = offer.pricingPhases.lastOrNull { it.priceAmountMicros > 0L }
            if (recurringPhase != null) {
                return SelectedAnnualOffer(
                    offerToken = offer.offerToken,
                    recurringPriceLabel = formatAnnualPrice(recurringPhase.formattedPrice),
                    hasEligibleTrial = false,
                    trialBadgeLabel = null,
                    trialCtaLabel = null
                )
            }
        }

        return null
    }

    fun formatAnnualPrice(formattedPrice: String): String {
        val clean = formattedPrice.trim()
        return if (clean.contains("/")) clean else "$clean / year"
    }

    fun formatLifetimePrice(formattedPrice: String): String {
        val clean = formattedPrice.trim()
        return "$clean once"
    }
}
