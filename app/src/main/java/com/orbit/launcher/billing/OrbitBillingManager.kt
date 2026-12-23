package com.orbit.launcher.billing

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.acknowledgePurchase
import com.android.billingclient.api.queryProductDetails
import com.android.billingclient.api.queryPurchasesAsync
import com.orbit.launcher.core.OrbitCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

sealed interface BillingEvent {
    data class PurchaseUnlocked(val tier: ProTier) : BillingEvent
    data class PurchasePending(val message: String) : BillingEvent
    data object PurchaseCancelled : BillingEvent
    data class RestoreResult(val restored: Boolean, val message: String) : BillingEvent
    data class InfoMessage(val message: String) : BillingEvent
}

/**
 * Zero-battery Google Play Billing 7.1.1 manager for Orbit Pro.
 *
 * - Completely skips Play Billing IPC on `full` (sideload) edition cold start.
 * - Uses [PendingPurchasesParams.Builder.enableOneTimeProducts] per Play Billing 7.x guidelines.
 * - Throttles automatic foreground purchase syncs to cold start + once every 6 hours.
 * - Stops reconnect retries immediately when backgrounded so no background wakeups occur.
 * - Automatically acknowledges `PURCHASED` orders and preserves offline cache on transient errors.
 */
class OrbitBillingManager(
    context: Context,
    private val entitlementManager: ProEntitlementManager,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val isPlayEditionProvider: () -> Boolean = { OrbitCapabilities.isPlayEdition }
) : PurchasesUpdatedListener {

    companion object {
        const val AUTO_REFRESH_THROTTLE_MS = 6L * 60L * 60L * 1000L
        private const val MAX_RECONNECT_ATTEMPTS = 3
        private const val BASE_RETRY_DELAY_MS = 2_000L

        fun shouldInitializeBillingIpc(isPlayEdition: Boolean): Boolean = isPlayEdition
    }

    private val appContext = context.applicationContext
    private val operationMutex = Mutex()
    private val connectionLock = Any()
    private val activeForegroundCount = AtomicInteger(0)

    private var isConnecting: Boolean = false
    private var pendingForceCatalog: Boolean = false
    private var pendingForceSync: Boolean = false
    private var pendingUserRestore: Boolean = false

    @Volatile
    private var billingClient: BillingClient? = null

    @Volatile
    private var annualProductDetails: ProductDetails? = null

    @Volatile
    private var lifetimeProductDetails: ProductDetails? = null

    @Volatile
    private var lastAutoSyncAtMs: Long = 0L

    private var reconnectAttempt: Int = 0
    private var reconnectJob: Job? = null

    private val _catalog = MutableStateFlow(ProCatalogState())
    val catalog: StateFlow<ProCatalogState> = _catalog.asStateFlow()

    private val _events = MutableSharedFlow<BillingEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<BillingEvent> = _events.asSharedFlow()

    fun shouldInitializeBillingIpc(): Boolean = isPlayEditionProvider()

    /**
     * Connects lazily off the main thread in `play` edition only.
     * In `full` (sideload) edition this is a strict no-op (zero Play Billing IPC).
     */
    fun initializeOnAppStart() {
        if (!shouldInitializeBillingIpc()) return
        scope.launch(Dispatchers.IO) {
            ensureConnectedAndRun(forceCatalog = false, forcePurchaseSync = true, isUserRestore = false)
        }
    }

    fun onActivityResumed() {
        activeForegroundCount.incrementAndGet()
        entitlementManager.refreshEffectiveState(clock())
        if (!shouldInitializeBillingIpc()) return
        val now = clock()
        if (lastAutoSyncAtMs == 0L || (now - lastAutoSyncAtMs) >= AUTO_REFRESH_THROTTLE_MS) {
            scope.launch(Dispatchers.IO) {
                ensureConnectedAndRun(forceCatalog = false, forcePurchaseSync = true, isUserRestore = false)
            }
        }
    }

    fun onActivityPaused() {
        val remaining = activeForegroundCount.decrementAndGet().coerceAtLeast(0)
        if (remaining == 0) {
            activeForegroundCount.set(0)
            synchronized(connectionLock) {
                reconnectJob?.cancel()
                reconnectJob = null
                reconnectAttempt = 0
            }
        }
    }

    /** Called when OrbitProSheet opens to load localized Play Store offers & verify purchases. */
    fun refreshForPaywall() {
        if (!shouldInitializeBillingIpc()) {
            _catalog.value = ProCatalogState(
                isLoading = false,
                storeUnavailableReason = "Google Play Billing is active on Google Play builds."
            )
            return
        }
        _catalog.value = _catalog.value.copy(isLoading = true, storeUnavailableReason = null)
        scope.launch(Dispatchers.IO) {
            ensureConnectedAndRun(forceCatalog = true, forcePurchaseSync = true, isUserRestore = false)
        }
    }

    /** Manual Restore Purchases button — always bypasses the 6-hour throttle. */
    fun restorePurchases() {
        if (!shouldInitializeBillingIpc()) {
            val isProNow = entitlementManager.isPro()
            _events.tryEmit(
                BillingEvent.RestoreResult(
                    restored = isProNow,
                    message = if (isProNow) {
                        "Orbit Pro is active on this build."
                    } else {
                        "Google Play Billing is available on Google Play builds."
                    }
                )
            )
            return
        }
        scope.launch(Dispatchers.IO) {
            ensureConnectedAndRun(forceCatalog = false, forcePurchaseSync = true, isUserRestore = true)
        }
    }

    fun launchPurchase(activity: Activity, plan: ProPlanOption) {
        if (!shouldInitializeBillingIpc()) {
            _events.tryEmit(
                BillingEvent.InfoMessage(
                    "Purchases use Google Play Billing on the Google Play edition."
                )
            )
            return
        }
        val client = billingClient
        if (client == null || !client.isReady) {
            _events.tryEmit(
                BillingEvent.InfoMessage("Connecting to Google Play… Please try again in a moment.")
            )
            refreshForPaywall()
            return
        }

        val productParams = when (plan) {
            ProPlanOption.ANNUAL -> {
                val details = annualProductDetails
                val offerToken = _catalog.value.annualOfferToken
                if (details == null || offerToken.isNullOrBlank()) {
                    _events.tryEmit(
                        BillingEvent.InfoMessage(
                            "Annual plan is not available from Google Play yet. Check Play Console products or try again later."
                        )
                    )
                    return
                }
                BillingFlowParams.ProductDetailsParams.newBuilder()
                    .setProductDetails(details)
                    .setOfferToken(offerToken)
                    .build()
            }
            ProPlanOption.LIFETIME -> {
                val details = lifetimeProductDetails
                if (details == null) {
                    _events.tryEmit(
                        BillingEvent.InfoMessage(
                            "Lifetime unlock is not available from Google Play yet. Check Play Console products or try again later."
                        )
                    )
                    return
                }
                BillingFlowParams.ProductDetailsParams.newBuilder()
                    .setProductDetails(details)
                    .build()
            }
        }

        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productParams))
            .build()

        val result = client.launchBillingFlow(activity, flowParams)
        if (result.responseCode != BillingClient.BillingResponseCode.OK) {
            when (result.responseCode) {
                BillingClient.BillingResponseCode.USER_CANCELED ->
                    _events.tryEmit(BillingEvent.PurchaseCancelled)
                BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED ->
                    restorePurchases()
                else ->
                    _events.tryEmit(
                        BillingEvent.InfoMessage(
                            result.debugMessage.ifBlank { "Google Play Billing could not start purchase." }
                        )
                    )
            }
        }
    }

    override fun onPurchasesUpdated(billingResult: BillingResult, purchases: MutableList<Purchase>?) {
        when (billingResult.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                val list = purchases.orEmpty()
                if (list.isNotEmpty()) {
                    scope.launch(Dispatchers.IO) {
                        processUpdatedPurchases(list)
                    }
                }
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> {
                _events.tryEmit(BillingEvent.PurchaseCancelled)
            }
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                restorePurchases()
            }
            else -> {
                entitlementManager.noteTransientBillingError(clock())
                _events.tryEmit(
                    BillingEvent.InfoMessage(
                        billingResult.debugMessage.ifBlank { "Google Play Billing returned an error. Please try again." }
                    )
                )
            }
        }
    }

    private suspend fun ensureConnectedAndRun(
        forceCatalog: Boolean,
        forcePurchaseSync: Boolean,
        isUserRestore: Boolean
    ) {
        val client = getOrCreateClient()
        if (client.isReady) {
            runConnectedTasks(client, forceCatalog, forcePurchaseSync, isUserRestore)
            return
        }

        val shouldStartConnection = synchronized(connectionLock) {
            pendingForceCatalog = pendingForceCatalog || forceCatalog
            pendingForceSync = pendingForceSync || forcePurchaseSync
            pendingUserRestore = pendingUserRestore || isUserRestore
            if (isConnecting) {
                false
            } else {
                isConnecting = true
                true
            }
        }
        if (!shouldStartConnection) {
            return
        }

        try {
            client.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    val mergedCatalog: Boolean
                    val mergedSync: Boolean
                    val mergedRestore: Boolean
                    synchronized(connectionLock) {
                        isConnecting = false
                        mergedCatalog = pendingForceCatalog
                        mergedSync = pendingForceSync
                        mergedRestore = pendingUserRestore
                        pendingForceCatalog = false
                        pendingForceSync = false
                        pendingUserRestore = false
                        if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                            reconnectAttempt = 0
                            reconnectJob?.cancel()
                            reconnectJob = null
                        }
                    }

                    if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                        scope.launch(Dispatchers.IO) {
                            runConnectedTasks(client, mergedCatalog, mergedSync, mergedRestore)
                        }
                    } else {
                        entitlementManager.noteTransientBillingError(clock())
                        _catalog.value = _catalog.value.copy(
                            isLoading = false,
                            storeUnavailableReason = "Google Play Store is currently unavailable."
                        )
                        if (mergedRestore) {
                            _events.tryEmit(
                                BillingEvent.RestoreResult(
                                    restored = false,
                                    message = "Could not reach Google Play. Check your connection and try again."
                                )
                            )
                        }
                    }
                }

                override fun onBillingServiceDisconnected() {
                    val hadPendingRestore: Boolean
                    val hadPendingCatalog: Boolean
                    synchronized(connectionLock) {
                        isConnecting = false
                        hadPendingCatalog = pendingForceCatalog
                        hadPendingRestore = pendingUserRestore
                        pendingForceCatalog = false
                        pendingForceSync = false
                        pendingUserRestore = false
                    }
                    entitlementManager.noteTransientBillingError(clock())
                    if (hadPendingCatalog || _catalog.value.isLoading) {
                        _catalog.value = _catalog.value.copy(
                            isLoading = false,
                            storeUnavailableReason = "Google Play Store disconnected. Please try again."
                        )
                    }
                    if (hadPendingRestore) {
                        _events.tryEmit(
                            BillingEvent.RestoreResult(
                                restored = false,
                                message = "Google Play connection interrupted. Please try again."
                            )
                        )
                    }
                    scheduleBoundedReconnectIfForeground()
                }
            })
        } catch (_: Throwable) {
            val hadPendingRestore: Boolean
            synchronized(connectionLock) {
                isConnecting = false
                hadPendingRestore = pendingUserRestore
                pendingForceCatalog = false
                pendingForceSync = false
                pendingUserRestore = false
            }
            entitlementManager.noteTransientBillingError(clock())
            _catalog.value = _catalog.value.copy(
                isLoading = false,
                storeUnavailableReason = "Google Play Billing could not initialize on this device."
            )
            if (hadPendingRestore) {
                _events.tryEmit(
                    BillingEvent.RestoreResult(
                        restored = false,
                        message = "Google Play Billing could not initialize on this device."
                    )
                )
            }
        }
    }

    private fun scheduleBoundedReconnectIfForeground() {
        if (!shouldInitializeBillingIpc()) return
        if (activeForegroundCount.get() <= 0) return
        synchronized(connectionLock) {
            if (reconnectAttempt >= MAX_RECONNECT_ATTEMPTS) return
            reconnectJob?.cancel()
            val attempt = ++reconnectAttempt
            val delayMs = BASE_RETRY_DELAY_MS * (1L shl (attempt - 1))
            reconnectJob = scope.launch(Dispatchers.IO) {
                delay(delayMs)
                if (activeForegroundCount.get() > 0 && shouldInitializeBillingIpc()) {
                    ensureConnectedAndRun(forceCatalog = false, forcePurchaseSync = false, isUserRestore = false)
                }
            }
        }
    }

    private suspend fun runConnectedTasks(
        client: BillingClient,
        forceCatalog: Boolean,
        forcePurchaseSync: Boolean,
        isUserRestore: Boolean
    ) {
        operationMutex.withLock {
            if (!client.isReady) return
            if (forceCatalog || (annualProductDetails == null && lifetimeProductDetails == null)) {
                queryCatalogLocked(client)
            }
            if (forcePurchaseSync) {
                syncPurchasesLocked(client, isUserRestore)
            }
        }
    }

    private suspend fun queryCatalogLocked(client: BillingClient) {
        val subsParams = QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(OrbitProSkus.ANNUAL)
                        .setProductType(BillingClient.ProductType.SUBS)
                        .build()
                )
            )
            .build()
        val inAppParams = QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(OrbitProSkus.LIFETIME)
                        .setProductType(BillingClient.ProductType.INAPP)
                        .build()
                )
            )
            .build()

        val subsResult = client.queryProductDetails(subsParams)
        val inAppResult = client.queryProductDetails(inAppParams)

        val annualDetails = subsResult.productDetailsList
            ?.firstOrNull { it.productId == OrbitProSkus.ANNUAL }
        val lifetimeDetails = inAppResult.productDetailsList
            ?.firstOrNull { it.productId == OrbitProSkus.LIFETIME }

        annualProductDetails = annualDetails
        lifetimeProductDetails = lifetimeDetails

        val selectedAnnual = annualDetails?.subscriptionOfferDetails
            ?.map { offer ->
                SubscriptionOfferSnapshot(
                    offerToken = offer.offerToken,
                    pricingPhases = offer.pricingPhases.pricingPhaseList.map { phase ->
                        PricingPhaseSnapshot(
                            formattedPrice = phase.formattedPrice,
                            priceAmountMicros = phase.priceAmountMicros,
                            billingPeriod = phase.billingPeriod,
                            billingCycleCount = phase.billingCycleCount
                        )
                    }
                )
            }
            ?.let(BillingOfferParser::selectBestAnnualOffer)

        val lifetimePrice = lifetimeDetails?.oneTimePurchaseOfferDetails?.formattedPrice
            ?.takeIf { it.isNotBlank() }
            ?.let(BillingOfferParser::formatLifetimePrice)

        val unavailableReason = when {
            selectedAnnual != null || lifetimePrice != null -> null
            subsResult.billingResult.responseCode != BillingClient.BillingResponseCode.OK &&
                inAppResult.billingResult.responseCode != BillingClient.BillingResponseCode.OK ->
                "Google Play Store is temporarily unreachable."
            else ->
                "Products are not published on Google Play Console yet."
        }

        _catalog.value = ProCatalogState(
            annualPriceLabel = selectedAnnual?.recurringPriceLabel,
            annualHasEligibleTrial = selectedAnnual?.hasEligibleTrial == true,
            annualTrialLabel = selectedAnnual?.trialBadgeLabel,
            annualTrialCtaLabel = selectedAnnual?.trialCtaLabel,
            annualOfferToken = selectedAnnual?.offerToken,
            lifetimePriceLabel = lifetimePrice,
            isLoading = false,
            storeUnavailableReason = unavailableReason
        )
    }

    private suspend fun syncPurchasesLocked(client: BillingClient, isUserRestore: Boolean) {
        val subsParams = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.SUBS)
            .build()
        val inAppParams = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP)
            .build()

        val subsResult = client.queryPurchasesAsync(subsParams)
        val inAppResult = client.queryPurchasesAsync(inAppParams)

        val subsOk = subsResult.billingResult.responseCode == BillingClient.BillingResponseCode.OK
        val inAppOk = inAppResult.billingResult.responseCode == BillingClient.BillingResponseCode.OK
        if (!subsOk || !inAppOk) {
            entitlementManager.noteTransientBillingError(clock())
            if (isUserRestore) {
                _events.tryEmit(
                    BillingEvent.RestoreResult(
                        restored = false,
                        message = "Could not verify purchases with Google Play right now. Please try again."
                    )
                )
            }
            return
        }

        val allRawPurchases = subsResult.purchasesList + inAppResult.purchasesList
        val (verified, anyAckFailed) = acknowledgeAndMapPurchases(client, allRawPurchases)
        if (anyAckFailed) {
            // Do not revoke or overwrite entitlement when acknowledgement fails due to transient network error.
            entitlementManager.noteTransientBillingError(clock())
            if (isUserRestore) {
                _events.tryEmit(
                    BillingEvent.RestoreResult(
                        restored = false,
                        message = "Could not confirm your purchase with Google Play right now. Please try again."
                    )
                )
            }
            return
        }
        val updated = entitlementManager.applyAuthoritativePurchases(verified, clock())
        lastAutoSyncAtMs = clock()

        if (isUserRestore) {
            val msg = when {
                updated.isPro -> "Orbit Pro restored!"
                updated.pendingPurchase ->
                    "Purchase pending in Google Play — Pro unlocks automatically once confirmed."
                else -> "No active Orbit Pro purchase found for this Google account."
            }
            _events.tryEmit(BillingEvent.RestoreResult(restored = updated.isPro, message = msg))
        }
    }

    private suspend fun processUpdatedPurchases(updatedPurchases: List<Purchase>) {
        val client = billingClient ?: return
        operationMutex.withLock {
            var anyPending = false
            var anyJustUnlocked = false
            var anyAckFailed = false
            val relevant = updatedPurchases.filter { purchase ->
                purchase.products.any { it == OrbitProSkus.ANNUAL || it == OrbitProSkus.LIFETIME }
            }
            if (relevant.isEmpty()) return

            for (purchase in relevant) {
                val productId = purchase.products.firstOrNull {
                    it == OrbitProSkus.LIFETIME || it == OrbitProSkus.ANNUAL
                } ?: continue
                if (purchase.purchaseState == Purchase.PurchaseState.PENDING) {
                    anyPending = true
                    entitlementManager.recordPendingPurchase(productId, clock())
                } else if (purchase.purchaseState == Purchase.PurchaseState.PURCHASED) {
                    val ackOk = if (purchase.isAcknowledged) {
                        true
                    } else {
                        val ackParams = AcknowledgePurchaseParams.newBuilder()
                            .setPurchaseToken(purchase.purchaseToken)
                            .build()
                        client.acknowledgePurchase(ackParams).responseCode ==
                            BillingClient.BillingResponseCode.OK
                    }
                    if (ackOk) {
                        anyJustUnlocked = true
                    } else {
                        anyAckFailed = true
                    }
                }
            }

            if (anyJustUnlocked) {
                // Re-query both SUBS and INAPP authoritatively so Lifetime precedence & metadata stay exact
                syncPurchasesLocked(client, isUserRestore = false)
                val tier = entitlementManager.entitlement.value.tier
                if (tier != ProTier.FREE) {
                    withContext(Dispatchers.Main.immediate) {
                        _events.tryEmit(BillingEvent.PurchaseUnlocked(tier))
                    }
                }
            } else if (anyAckFailed) {
                entitlementManager.noteTransientBillingError(clock())
                withContext(Dispatchers.Main.immediate) {
                    _events.tryEmit(
                        BillingEvent.InfoMessage(
                            "Google Play could not confirm your purchase right now. Tap Restore Purchases once back online."
                        )
                    )
                }
            } else if (anyPending) {
                withContext(Dispatchers.Main.immediate) {
                    _events.tryEmit(
                        BillingEvent.PurchasePending(
                            "Purchase pending in Google Play — Pro unlocks automatically once confirmed."
                        )
                    )
                }
            }
        }
    }

    private suspend fun acknowledgeAndMapPurchases(
        client: BillingClient,
        purchases: List<Purchase>
    ): Pair<List<VerifiedPlayPurchase>, Boolean> {
        val out = ArrayList<VerifiedPlayPurchase>(purchases.size)
        var anyAckFailed = false
        for (purchase in purchases) {
            val productId = purchase.products.firstOrNull {
                it == OrbitProSkus.LIFETIME || it == OrbitProSkus.ANNUAL
            } ?: continue
            val isPurchased = purchase.purchaseState == Purchase.PurchaseState.PURCHASED
            val isPending = purchase.purchaseState == Purchase.PurchaseState.PENDING
            val acknowledged = when {
                !isPurchased -> false
                purchase.isAcknowledged -> true
                else -> {
                    val ackParams = AcknowledgePurchaseParams.newBuilder()
                        .setPurchaseToken(purchase.purchaseToken)
                        .build()
                    val ok = client.acknowledgePurchase(ackParams).responseCode ==
                        BillingClient.BillingResponseCode.OK
                    if (!ok) anyAckFailed = true
                    ok
                }
            }
            out += VerifiedPlayPurchase(
                productId = productId,
                purchaseTimeMs = purchase.purchaseTime,
                isPurchased = isPurchased,
                isPending = isPending,
                isAcknowledged = acknowledged,
                isAutoRenewing = purchase.isAutoRenewing
            )
        }
        return out to anyAckFailed
    }

    private fun getOrCreateClient(): BillingClient {
        billingClient?.let { return it }
        synchronized(this) {
            billingClient?.let { return it }
            val created = BillingClient.newBuilder(appContext)
                .setListener(this)
                .enablePendingPurchases(
                    PendingPurchasesParams.newBuilder()
                        .enableOneTimeProducts()
                        .build()
                )
                .build()
            billingClient = created
            return created
        }
    }
}
