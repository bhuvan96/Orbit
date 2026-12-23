package com.orbit.launcher

import com.orbit.launcher.billing.BillingOfferParser
import com.orbit.launcher.billing.DebugEntitlementOverride
import com.orbit.launcher.billing.OrbitProFeature
import com.orbit.launcher.billing.OrbitProSheet
import com.orbit.launcher.billing.OrbitProSkus
import com.orbit.launcher.billing.PricingPhaseSnapshot
import com.orbit.launcher.billing.ProCatalogState
import com.orbit.launcher.billing.ProEntitlementManager
import com.orbit.launcher.billing.ProEntitlementState
import com.orbit.launcher.billing.ProPlanOption
import com.orbit.launcher.billing.ProTier
import com.orbit.launcher.billing.SubscriptionOfferSnapshot
import com.orbit.launcher.billing.VerifiedPlayPurchase
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.settings.SettingsPresetsEngine
import com.orbit.launcher.settings.StarterPresetId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for Orbit Pro entitlement transitions, feature gates, Play Billing offer parsing,
 * offline grace windows, zero-lockout expiry safeguards, and default-true switch UX.
 */
class ProEntitlementAndBillingTest {

    @Test
    fun entitlementTransitions_pendingAnnualLifetimeAndRevocation() {
        var nowMs = 1_760_000_000_000L
        var persisted: ProEntitlementState? = null
        val mgr = ProEntitlementManager(
            clock = { nowMs },
            isDebugBuildProvider = { false },
            isPlayEditionProvider = { true },
            onPersist = { persisted = it }
        )

        // Starts Free
        assertFalse(mgr.isPro())
        assertEquals(ProTier.FREE, mgr.entitlement.value.tier)

        // Pending purchase does NOT unlock Pro
        mgr.recordPendingPurchase(OrbitProSkus.ANNUAL, nowMs)
        assertFalse("Pending purchase must not unlock Pro prematurely", mgr.isPro())
        assertTrue(mgr.entitlement.value.pendingPurchase)
        assertEquals(OrbitProSkus.ANNUAL, mgr.entitlement.value.productId)

        // Unacknowledged PURCHASED record must NOT unlock Pro
        mgr.applyAuthoritativePurchases(
            listOf(
                VerifiedPlayPurchase(
                    productId = OrbitProSkus.ANNUAL,
                    purchaseTimeMs = nowMs,
                    isPurchased = true,
                    isPending = false,
                    isAcknowledged = false,
                    isAutoRenewing = true
                )
            ),
            nowMs = nowMs
        )
        assertFalse("Unacknowledged purchase must never unlock Pro", mgr.isPro())

        // Acknowledged Annual unlocks PRO_ANNUAL
        mgr.applyAuthoritativePurchases(
            listOf(
                VerifiedPlayPurchase(
                    productId = OrbitProSkus.ANNUAL,
                    purchaseTimeMs = nowMs,
                    isPurchased = true,
                    isPending = false,
                    isAcknowledged = true,
                    isAutoRenewing = true
                )
            ),
            nowMs = nowMs
        )
        assertTrue(mgr.isPro())
        assertEquals(ProTier.PRO_ANNUAL, mgr.entitlement.value.tier)
        assertFalse(mgr.entitlement.value.pendingPurchase)
        assertEquals(ProTier.PRO_ANNUAL, persisted?.tier)

        // Lifetime takes precedence over Annual if user holds both
        nowMs += 60_000L
        mgr.applyAuthoritativePurchases(
            listOf(
                VerifiedPlayPurchase(
                    productId = OrbitProSkus.ANNUAL,
                    purchaseTimeMs = nowMs - 60_000L,
                    isPurchased = true,
                    isPending = false,
                    isAcknowledged = true,
                    isAutoRenewing = true
                ),
                VerifiedPlayPurchase(
                    productId = OrbitProSkus.LIFETIME,
                    purchaseTimeMs = nowMs,
                    isPurchased = true,
                    isPending = false,
                    isAcknowledged = true,
                    isAutoRenewing = false
                )
            ),
            nowMs = nowMs
        )
        assertTrue(mgr.isPro())
        assertEquals(ProTier.PRO_LIFETIME, mgr.entitlement.value.tier)

        // Authoritative OK query returning empty revokes to FREE
        nowMs += 60_000L
        mgr.applyAuthoritativePurchases(emptyList(), nowMs = nowMs)
        assertFalse(mgr.isPro())
        assertEquals(ProTier.FREE, mgr.entitlement.value.tier)
    }

    @Test
    fun offlineGrace_annualRetains7DaysThenPauses_lifetimeRetainsIndefinitely() {
        var nowMs = 1_760_000_000_000L
        val mgr = ProEntitlementManager(
            clock = { nowMs },
            isDebugBuildProvider = { false },
            isPlayEditionProvider = { true }
        )

        // Grant Annual
        mgr.applyAuthoritativePurchases(
            listOf(
                VerifiedPlayPurchase(
                    productId = OrbitProSkus.ANNUAL,
                    purchaseTimeMs = nowMs,
                    isPurchased = true,
                    isPending = false,
                    isAcknowledged = true,
                    isAutoRenewing = true
                )
            ),
            nowMs = nowMs
        )
        assertTrue(mgr.isPro())

        // Day 6 offline + transient billing error -> still Pro
        nowMs += 6L * 24L * 60L * 60L * 1000L
        mgr.noteTransientBillingError(nowMs)
        assertTrue("Annual must remain active within 7-day offline grace", mgr.isPro())

        // Day 8 offline -> Annual offline grace expired, gracefully paused to FREE
        nowMs += 2L * 24L * 60L * 60L * 1000L
        val afterGrace = mgr.refreshEffectiveState(nowMs)
        assertFalse("Annual must pause once 7-day offline grace is exceeded", mgr.isPro())
        assertEquals(ProTier.FREE, afterGrace.tier)

        // Grant Lifetime
        mgr.applyAuthoritativePurchases(
            listOf(
                VerifiedPlayPurchase(
                    productId = OrbitProSkus.LIFETIME,
                    purchaseTimeMs = nowMs,
                    isPurchased = true,
                    isPending = false,
                    isAcknowledged = true,
                    isAutoRenewing = false
                )
            ),
            nowMs = nowMs
        )
        assertTrue(mgr.isPro())

        // 90 days offline + transient billing error -> Lifetime stays unlocked indefinitely
        nowMs += 90L * 24L * 60L * 60L * 1000L
        val lifetimeAfter90d = mgr.noteTransientBillingError(nowMs)
        assertTrue("Lifetime must remain unlocked indefinitely offline", mgr.isPro())
        assertEquals(ProTier.PRO_LIFETIME, lifetimeAfter90d.tier)
    }

    @Test
    fun everyProFeatureGateAndZeroLockoutAllowancesBehaveCorrectly() {
        val mgr = ProEntitlementManager(
            isDebugBuildProvider = { true },
            isPlayEditionProvider = { true }
        )

        // Free tier checks
        assertFalse(mgr.isPro())
        for (feature in OrbitProFeature.entries) {
            assertFalse("Free user must not have Pro feature $feature", mgr.hasAccess(feature))
            assertEquals(feature, OrbitProFeature.fromId(feature.id))
        }

        // Place Card allowance: Free gets up to 2 cards, 3rd requires Pro
        assertTrue("Free user can create 1st Place Card", mgr.canAddPlaceCard(existingCount = 0))
        assertTrue("Free user can create 2nd Place Card", mgr.canAddPlaceCard(existingCount = 1))
        assertFalse("Free user cannot create 3rd Place Card", mgr.canAddPlaceCard(existingCount = 2))
        assertFalse("Free user cannot create 4th Place Card", mgr.canAddPlaceCard(existingCount = 3))

        // Zero-lockout Private Vault: empty vault gated, non-empty vault stays openable!
        assertFalse(
            "Empty Private Vault requires Pro to open",
            mgr.canOpenPrivateVault(hasExistingVaultItems = false)
        )
        assertTrue(
            "Non-empty Private Vault must remain openable on expiry (zero-lockout)",
            mgr.canOpenPrivateVault(hasExistingVaultItems = true)
        )

        // Free Starter Presets vs Pro Starter Presets
        assertFalse(SettingsPresetsEngine.isProPreset(StarterPresetId.CLEAN_ORBIT))
        assertFalse(SettingsPresetsEngine.isProPreset(StarterPresetId.COMPACT_ONE_HAND))
        assertTrue(SettingsPresetsEngine.isProPreset(StarterPresetId.FOCUS_CALM))
        assertTrue(SettingsPresetsEngine.isProPreset(StarterPresetId.POWER_COCKPIT))

        // Apply preset with hasProAccess = false never silently flips Pro-only flags on
        val freeBase = OrbitPrefs(
            catchUpCapsuleEnabled = false,
            pickupRadarEnabled = false,
            departureCardEnabled = false,
            ghostActionsEnabled = false
        )
        val afterFocus = SettingsPresetsEngine.apply(StarterPresetId.FOCUS_CALM, freeBase, hasProAccess = false)
        assertFalse("hasProAccess=false must not enable Catch-Up Capsule", afterFocus.catchUpCapsuleEnabled)
        val afterPower = SettingsPresetsEngine.apply(StarterPresetId.POWER_COCKPIT, freeBase, hasProAccess = false)
        assertFalse("hasProAccess=false must not enable Pickup Radar", afterPower.pickupRadarEnabled)
        assertFalse("hasProAccess=false must not enable Departure Card", afterPower.departureCardEnabled)
        assertFalse("hasProAccess=false must not enable Ghost Actions", afterPower.ghostActionsEnabled)

        // Unlock via debug preview (in debug build) -> all features & 3+ Place Cards unlock
        mgr.setDebugOverride(DebugEntitlementOverride.FORCE_ANNUAL)
        assertTrue(mgr.isPro())
        for (feature in OrbitProFeature.entries) {
            assertTrue("Pro user must have access to $feature", mgr.hasAccess(feature))
        }
        assertTrue("Pro user can add 3rd+ Place Card", mgr.canAddPlaceCard(existingCount = 2))
        assertTrue("Pro user can open empty Private Vault", mgr.canOpenPrivateVault(hasExistingVaultItems = false))
    }

    @Test
    fun defaultTrueSwitchUx_rendersUncheckedWhenFreeAndTrueWhenUnlocked() {
        val mgr = ProEntitlementManager(
            isDebugBuildProvider = { true },
            isPlayEditionProvider = { true }
        )
        val defaultPrefs = OrbitPrefs()

        // Confirm these 5 flags default to true in OrbitPrefs
        assertTrue(defaultPrefs.smartCheckInEnabled)
        assertTrue(defaultPrefs.pickupRadarEnabled)
        assertTrue(defaultPrefs.ghostActionsEnabled)
        assertTrue(defaultPrefs.departureCardEnabled)
        assertTrue(defaultPrefs.catchUpCapsuleEnabled)

        // Free user MUST see all 5 switches unchecked (no confusing ON toggle for a locked feature)
        assertFalse(mgr.effectiveSwitchChecked(OrbitProFeature.SMART_CHECK_IN, defaultPrefs.smartCheckInEnabled))
        assertFalse(mgr.effectiveSwitchChecked(OrbitProFeature.PICKUP_RADAR, defaultPrefs.pickupRadarEnabled))
        assertFalse(mgr.effectiveSwitchChecked(OrbitProFeature.GHOST_ACTIONS, defaultPrefs.ghostActionsEnabled))
        assertFalse(mgr.effectiveSwitchChecked(OrbitProFeature.DEPARTURE_CARD, defaultPrefs.departureCardEnabled))
        assertFalse(mgr.effectiveSwitchChecked(OrbitProFeature.CATCH_UP_CAPSULE, defaultPrefs.catchUpCapsuleEnabled))

        // Unlock Pro -> switches immediately reflect true without mutating prefs
        mgr.setDebugOverride(DebugEntitlementOverride.FORCE_LIFETIME)
        assertTrue(mgr.effectiveSwitchChecked(OrbitProFeature.SMART_CHECK_IN, defaultPrefs.smartCheckInEnabled))
        assertTrue(mgr.effectiveSwitchChecked(OrbitProFeature.PICKUP_RADAR, defaultPrefs.pickupRadarEnabled))
        assertTrue(mgr.effectiveSwitchChecked(OrbitProFeature.GHOST_ACTIONS, defaultPrefs.ghostActionsEnabled))
        assertTrue(mgr.effectiveSwitchChecked(OrbitProFeature.DEPARTURE_CARD, defaultPrefs.departureCardEnabled))
        assertTrue(mgr.effectiveSwitchChecked(OrbitProFeature.CATCH_UP_CAPSULE, defaultPrefs.catchUpCapsuleEnabled))
        assertFalse(mgr.effectiveSwitchChecked(OrbitProFeature.SMART_CHECK_IN, rawPrefEnabled = false))
    }

    @Test
    fun billingOfferParser_extractsTrialAndRecurringPrice_andFallsBackForReturningUsers() {
        // 1. Eligible user sees multi-phase offer ($0 30-day trial + $9.99/yr recurring) AND base offer
        val trialOffer = SubscriptionOfferSnapshot(
            offerToken = "tok_trial_30d",
            pricingPhases = listOf(
                PricingPhaseSnapshot(formattedPrice = "$0.00", priceAmountMicros = 0L, billingPeriod = "P30D"),
                PricingPhaseSnapshot(formattedPrice = "$9.99", priceAmountMicros = 9_990_000L, billingPeriod = "P1Y")
            )
        )
        val baseOffer = SubscriptionOfferSnapshot(
            offerToken = "tok_base_annual",
            pricingPhases = listOf(
                PricingPhaseSnapshot(formattedPrice = "$9.99", priceAmountMicros = 9_990_000L, billingPeriod = "P1Y")
            )
        )

        val selectedTrial = BillingOfferParser.selectBestAnnualOffer(listOf(baseOffer, trialOffer))
        assertNotNull(selectedTrial)
        assertEquals("tok_trial_30d", selectedTrial!!.offerToken)
        assertEquals("$9.99 / year", selectedTrial.recurringPriceLabel)
        assertTrue(selectedTrial.hasEligibleTrial)
        assertEquals("30-day free trial", selectedTrial.trialBadgeLabel)
        assertEquals("Start 30-Day Free Trial", selectedTrial.trialCtaLabel)

        val trialCatalog = ProCatalogState(
            annualPriceLabel = selectedTrial.recurringPriceLabel,
            annualHasEligibleTrial = selectedTrial.hasEligibleTrial,
            annualTrialLabel = selectedTrial.trialBadgeLabel,
            annualTrialCtaLabel = selectedTrial.trialCtaLabel,
            annualOfferToken = selectedTrial.offerToken,
            lifetimePriceLabel = "$24.99 once"
        )
        assertEquals(
            "Start 30-Day Free Trial",
            OrbitProSheet.computePrimaryCtaLabel(ProPlanOption.ANNUAL, trialCatalog)
        )
        assertEquals(
            "Unlock Lifetime",
            OrbitProSheet.computePrimaryCtaLabel(ProPlanOption.LIFETIME, trialCatalog)
        )

        // 2. Returning user (already consumed trial) receives ONLY base offer — no trial badge/copy!
        val selectedReturning = BillingOfferParser.selectBestAnnualOffer(listOf(baseOffer))
        assertNotNull(selectedReturning)
        assertEquals("tok_base_annual", selectedReturning!!.offerToken)
        assertEquals("$9.99 / year", selectedReturning.recurringPriceLabel)
        assertFalse(selectedReturning.hasEligibleTrial)
        assertNull(selectedReturning.trialBadgeLabel)
        assertNull(selectedReturning.trialCtaLabel)

        val returningCatalog = ProCatalogState(
            annualPriceLabel = selectedReturning.recurringPriceLabel,
            annualHasEligibleTrial = false,
            annualTrialLabel = null,
            annualTrialCtaLabel = null,
            annualOfferToken = selectedReturning.offerToken,
            lifetimePriceLabel = "$24.99 once"
        )
        assertEquals(
            "Continue with Annual",
            OrbitProSheet.computePrimaryCtaLabel(ProPlanOption.ANNUAL, returningCatalog)
        )
    }

    @Test
    fun billingOfferParser_formatsIso8601TrialDurationsAccurately() {
        assertEquals("30-day free trial" to "Start 30-Day Free Trial", BillingOfferParser.formatTrialLabels("P30D"))
        assertEquals("30-day free trial" to "Start 30-Day Free Trial", BillingOfferParser.formatTrialLabels("P1M"))
        assertEquals("7-day free trial" to "Start 7-Day Free Trial", BillingOfferParser.formatTrialLabels("P7D"))
        assertEquals("7-day free trial" to "Start 7-Day Free Trial", BillingOfferParser.formatTrialLabels("P1W"))
        assertEquals("14-day free trial" to "Start 14-Day Free Trial", BillingOfferParser.formatTrialLabels("P14D"))
        assertEquals("14-day free trial" to "Start 14-Day Free Trial", BillingOfferParser.formatTrialLabels("P2W"))
        // Multi-cycle trials (billingCycleCount > 1)
        assertEquals(
            "14-day free trial" to "Start 14-Day Free Trial",
            BillingOfferParser.formatTrialLabels("P1W", billingCycleCount = 2)
        )
        assertEquals(
            "14-day free trial" to "Start 14-Day Free Trial",
            BillingOfferParser.formatTrialLabels("P7D", billingCycleCount = 2)
        )
        assertEquals(
            "3-month free trial" to "Start 3-Month Free Trial",
            BillingOfferParser.formatTrialLabels("P1M", billingCycleCount = 3)
        )
        val multiCycleOffer = SubscriptionOfferSnapshot(
            offerToken = "tok_2w_cycles",
            pricingPhases = listOf(
                PricingPhaseSnapshot("$0.00", 0L, "P1W", billingCycleCount = 2),
                PricingPhaseSnapshot("$9.99", 9_990_000L, "P1Y", billingCycleCount = 0)
            )
        )
        val parsed = BillingOfferParser.selectBestAnnualOffer(listOf(multiCycleOffer))
        assertNotNull(parsed)
        assertEquals("14-day free trial", parsed!!.trialBadgeLabel)
        assertEquals("Start 14-Day Free Trial", parsed.trialCtaLabel)
        assertNull(BillingOfferParser.formatTrialLabels("INVALID"))
    }

    @Test
    fun pendingUpgradePurchasePreservesAlreadyActiveProTier() {
        val nowMs = 1_760_000_000_000L
        val mgr = ProEntitlementManager(
            clock = { nowMs },
            isDebugBuildProvider = { false },
            isPlayEditionProvider = { true }
        )

        // Active Annual subscriber
        mgr.applyAuthoritativePurchases(
            listOf(
                VerifiedPlayPurchase(
                    productId = OrbitProSkus.ANNUAL,
                    purchaseTimeMs = nowMs,
                    isPurchased = true,
                    isPending = false,
                    isAcknowledged = true,
                    isAutoRenewing = true
                )
            ),
            nowMs = nowMs
        )
        assertTrue(mgr.isPro())
        assertEquals(ProTier.PRO_ANNUAL, mgr.entitlement.value.tier)

        // Initiates a pending cash/bank Lifetime upgrade -> MUST stay Pro (never downgraded to FREE)
        val afterPending = mgr.recordPendingPurchase(OrbitProSkus.LIFETIME, nowMs + 5_000L)
        assertTrue("Active Annual subscriber must remain Pro while Lifetime purchase is pending", mgr.isPro())
        assertEquals(ProTier.PRO_ANNUAL, afterPending.tier)
        assertTrue(afterPending.pendingPurchase)
    }
}
