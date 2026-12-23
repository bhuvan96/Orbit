package com.orbit.launcher.billing

import com.orbit.launcher.BuildConfig
import com.orbit.launcher.core.OrbitCapabilities
import com.orbit.launcher.core.OrbitStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Single source of truth for Orbit Pro feature gating across Settings, Home, Smartspace,
 * Edge Overlay, and Starter Presets.
 *
 * Edition & security rules:
 * - `full` (sideload) edition grants Pro automatically by default unless overridden in a
 *   `BuildConfig.DEBUG` build via [setDebugOverride].
 * - `play` edition strictly enforces Google Play Billing entitlements verified by
 *   [OrbitBillingManager], with a 7-day offline grace window for Annual and indefinite offline
 *   caching for Lifetime.
 * - Release builds (`isDebugBuildProvider() == false`) ALWAYS ignore [debugOverride].
 */
class ProEntitlementManager(
    private val store: OrbitStore? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val isDebugBuildProvider: () -> Boolean = { BuildConfig.DEBUG },
    private val isPlayEditionProvider: () -> Boolean = { OrbitCapabilities.isPlayEdition },
    private val onPersist: ((ProEntitlementState) -> Unit)? = null
) {
    companion object {
        const val ANNUAL_OFFLINE_GRACE_MS = 7L * 24L * 60L * 60L * 1000L
    }

    private val inMemoryPersisted = MutableStateFlow(store?.proEntitlement?.value ?: ProEntitlementState())

    private fun currentPersisted(): ProEntitlementState =
        store?.proEntitlement?.value ?: inMemoryPersisted.value

    private fun persistState(next: ProEntitlementState) {
        inMemoryPersisted.value = next
        store?.updateProEntitlement(next)
        onPersist?.invoke(next)
    }

    private val _debugOverride = MutableStateFlow(DebugEntitlementOverride.PLAY_LIVE)
    val debugOverride: StateFlow<DebugEntitlementOverride> = _debugOverride.asStateFlow()

    private val _entitlement = MutableStateFlow(resolveEffectiveState(currentPersisted(), clock()))
    val entitlement: StateFlow<ProEntitlementState> = _entitlement.asStateFlow()

    init {
        if (store != null) {
            scope.launch {
                store.proEntitlement.collect { persisted ->
                    inMemoryPersisted.value = persisted
                    _entitlement.value = resolveEffectiveState(persisted, clock())
                }
            }
        }
    }

    val isDebugPreviewAvailable: Boolean
        get() = isDebugBuildProvider()

    fun setDebugOverride(override: DebugEntitlementOverride) {
        if (!isDebugBuildProvider()) return
        _debugOverride.value = override
        _entitlement.value = resolveEffectiveState(currentPersisted(), clock())
    }

    fun refreshEffectiveState(nowMs: Long = clock()): ProEntitlementState {
        val resolved = resolveEffectiveState(currentPersisted(), nowMs)
        _entitlement.value = resolved
        return resolved
    }

    fun isPro(nowMs: Long = clock()): Boolean =
        resolveEffectiveState(currentPersisted(), nowMs).isPro

    fun hasAccess(feature: OrbitProFeature, nowMs: Long = clock()): Boolean {
        return isPro(nowMs)
    }

    /**
     * Free users get up to [OrbitProSkus.FREE_PLACE_CARD_LIMIT] (2) Instant Place Cards.
     * Creating a 3rd+ card or enabling online branch matching requires Pro.
     */
    fun canAddPlaceCard(existingCount: Int, nowMs: Long = clock()): Boolean {
        return existingCount < OrbitProSkus.FREE_PLACE_CARD_LIMIT ||
            hasAccess(OrbitProFeature.UNLIMITED_PLACE_CARDS, nowMs)
    }

    /**
     * Zero-lockout guarantee: if the user already has hidden apps or private notes in the vault
     * (e.g., after an Annual subscription expires), they can always open the vault to access or
     * unhide them. Only opening an empty vault or adding new vaulted items requires Pro.
     */
    fun canOpenPrivateVault(hasExistingVaultItems: Boolean, nowMs: Long = clock()): Boolean {
        return hasExistingVaultItems || hasAccess(OrbitProFeature.PRIVATE_VAULT, nowMs)
    }

    /**
     * For Pro features whose underlying `OrbitPrefs` flag defaults to `true`
     * (`catchUpCapsuleEnabled`, `departureCardEnabled`, `pickupRadarEnabled`,
     * `ghostActionsEnabled`, `smartCheckInEnabled`), Settings switches must show unchecked
     * when the user does not have Pro access so a `PRO` pill never sits next to an ON switch.
     */
    fun effectiveSwitchChecked(
        feature: OrbitProFeature,
        rawPrefEnabled: Boolean,
        nowMs: Long = clock()
    ): Boolean = hasAccess(feature, nowMs) && rawPrefEnabled

    /**
     * Applies an authoritative `BillingResponseCode.OK` purchase list from Google Play Billing.
     * Lifetime always takes precedence over Annual. Pending or unacknowledged purchases never
     * unlock Pro. An empty authoritative list revokes cached Play entitlement cleanly.
     */
    fun applyAuthoritativePurchases(
        purchases: List<VerifiedPlayPurchase>,
        nowMs: Long = clock()
    ): ProEntitlementState {
        val current = currentPersisted()
        val activeLifetime = purchases.firstOrNull {
            it.productId == OrbitProSkus.LIFETIME && it.isPurchased && it.isAcknowledged
        }
        val activeAnnual = purchases.firstOrNull {
            it.productId == OrbitProSkus.ANNUAL && it.isPurchased && it.isAcknowledged
        }
        val hasPending = purchases.any {
            (it.productId == OrbitProSkus.LIFETIME || it.productId == OrbitProSkus.ANNUAL) && it.isPending
        }

        val next = when {
            activeLifetime != null -> ProEntitlementState(
                tier = ProTier.PRO_LIFETIME,
                productId = OrbitProSkus.LIFETIME,
                purchaseTimeMs = activeLifetime.purchaseTimeMs,
                lastVerifiedAtMs = nowMs,
                pendingPurchase = false,
                autoRenewing = false
            )
            activeAnnual != null -> ProEntitlementState(
                tier = ProTier.PRO_ANNUAL,
                productId = OrbitProSkus.ANNUAL,
                purchaseTimeMs = activeAnnual.purchaseTimeMs,
                lastVerifiedAtMs = nowMs,
                pendingPurchase = false,
                autoRenewing = activeAnnual.isAutoRenewing
            )
            hasPending -> ProEntitlementState(
                tier = ProTier.FREE,
                productId = purchases.firstOrNull { it.isPending }?.productId ?: current.productId,
                purchaseTimeMs = 0L,
                lastVerifiedAtMs = nowMs,
                pendingPurchase = true,
                autoRenewing = false
            )
            else -> ProEntitlementState(
                tier = ProTier.FREE,
                productId = null,
                purchaseTimeMs = 0L,
                lastVerifiedAtMs = nowMs,
                pendingPurchase = false,
                autoRenewing = false
            )
        }

        persistState(next)
        val resolved = resolveEffectiveState(next, nowMs)
        _entitlement.value = resolved
        return resolved
    }

    /**
     * Records a `PENDING` purchase (e.g., cash/bank payment) without unlocking Pro yet,
     * preserving any already-active Pro tier if one exists.
     */
    fun recordPendingPurchase(productId: String, nowMs: Long = clock()): ProEntitlementState {
        val current = currentPersisted()
        val next = if (current.isPro) {
            current.copy(pendingPurchase = true)
        } else {
            ProEntitlementState(
                tier = ProTier.FREE,
                productId = productId,
                purchaseTimeMs = 0L,
                lastVerifiedAtMs = nowMs,
                pendingPurchase = true,
                autoRenewing = false
            )
        }
        persistState(next)
        val resolved = resolveEffectiveState(next, nowMs)
        _entitlement.value = resolved
        return resolved
    }

    /**
     * Transient Play Billing failures (`NETWORK_ERROR`, `SERVICE_UNAVAILABLE`,
     * `SERVICE_DISCONNECTED`) must NEVER revoke cached Pro entitlements.
     */
    fun noteTransientBillingError(nowMs: Long = clock()): ProEntitlementState {
        return refreshEffectiveState(nowMs)
    }

    internal fun resolveEffectiveState(
        persisted: ProEntitlementState,
        nowMs: Long
    ): ProEntitlementState {
        if (isDebugBuildProvider()) {
            when (_debugOverride.value) {
                DebugEntitlementOverride.FORCE_FREE -> return ProEntitlementState(
                    tier = ProTier.FREE,
                    pendingPurchase = persisted.pendingPurchase
                )
                DebugEntitlementOverride.FORCE_ANNUAL -> return ProEntitlementState(
                    tier = ProTier.PRO_ANNUAL,
                    productId = OrbitProSkus.ANNUAL,
                    purchaseTimeMs = nowMs,
                    lastVerifiedAtMs = nowMs,
                    pendingPurchase = false,
                    autoRenewing = true
                )
                DebugEntitlementOverride.FORCE_LIFETIME -> return ProEntitlementState(
                    tier = ProTier.PRO_LIFETIME,
                    productId = OrbitProSkus.LIFETIME,
                    purchaseTimeMs = nowMs,
                    lastVerifiedAtMs = nowMs,
                    pendingPurchase = false,
                    autoRenewing = false
                )
                DebugEntitlementOverride.PLAY_LIVE -> Unit
            }
        }

        if (!isPlayEditionProvider()) {
            return ProEntitlementState(
                tier = ProTier.PRO_LIFETIME,
                productId = OrbitProSkus.LIFETIME,
                purchaseTimeMs = persisted.purchaseTimeMs,
                lastVerifiedAtMs = nowMs,
                pendingPurchase = false,
                autoRenewing = false
            )
        }

        return when (persisted.tier) {
            ProTier.PRO_LIFETIME -> {
                if (persisted.productId == OrbitProSkus.LIFETIME && !persisted.pendingPurchase) {
                    persisted
                } else {
                    ProEntitlementState(tier = ProTier.FREE, pendingPurchase = persisted.pendingPurchase)
                }
            }
            ProTier.PRO_ANNUAL -> {
                val withinGrace = persisted.lastVerifiedAtMs > 0L &&
                    nowMs >= persisted.lastVerifiedAtMs - (60L * 60L * 1000L) &&
                    (nowMs - persisted.lastVerifiedAtMs) <= ANNUAL_OFFLINE_GRACE_MS
                if (persisted.productId == OrbitProSkus.ANNUAL && withinGrace && !persisted.pendingPurchase) {
                    persisted
                } else {
                    ProEntitlementState(
                        tier = ProTier.FREE,
                        productId = persisted.productId,
                        purchaseTimeMs = persisted.purchaseTimeMs,
                        lastVerifiedAtMs = persisted.lastVerifiedAtMs,
                        pendingPurchase = persisted.pendingPurchase,
                        autoRenewing = false
                    )
                }
            }
            ProTier.FREE -> persisted
        }
    }
}
