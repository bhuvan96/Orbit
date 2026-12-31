package com.orbit.launcher.home

import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.Toast
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.orbit.launcher.AppGraph
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.core.AppDailyUsage
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.PendingIntentHelper
import com.orbit.launcher.core.UsageAccessSource
import com.orbit.launcher.mindful.MindfulPauseReason
import com.orbit.launcher.mindful.MindfulTimerManager
import com.orbit.launcher.smartspace.SmartCheckInEngine
import com.orbit.launcher.smartspace.SmartCheckInKind
import com.orbit.launcher.smartspace.SmartCheckInPrompt
import com.orbit.launcher.workspace.HomeCockpitView
import com.orbit.launcher.workspace.MindfulPauseOverlay
import com.orbit.launcher.workspace.PrivateVaultController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Gates app launches behind manual/auto mindful pauses, handles mindful notification cancel
 * intents, executes Smart Check-In prompts, and routes Private Vault unlocks.
 */
internal class MindfulLaunchGate(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val graph: AppGraph,
    private val mindfulPauseOverlay: MindfulPauseOverlay,
    private val privateVaultController: PrivateVaultController
) {
    fun handleMindfulNotificationIntent(incoming: Intent?) {
        if (incoming?.getBooleanExtra(MindfulTimerManager.EXTRA_CANCEL_MINDFUL_NOTIF, false) == true) {
            incoming.removeExtra(MindfulTimerManager.EXTRA_CANCEL_MINDFUL_NOTIF)
            val pkg = incoming.getStringExtra(MindfulTimerManager.EXTRA_PACKAGE)?.takeIf { it.isNotBlank() }
            graph.mindfulTimer.cancelSession(pkg)
        }
    }

    fun openPrivateVaultWithGate() {
        privateVaultController.requestUnlock()
    }

    fun handleSmartCheckInYes(prompt: SmartCheckInPrompt, pageView: HomeCockpitView) {
        when (prompt.kind) {
            SmartCheckInKind.EXPIRED_PARKING_METER,
            SmartCheckInKind.STALE_PARKED_CAR -> {
                val snapshot = graph.store.parkedCar.value
                graph.parkedCarController.clearParkedSession(deletePhotos = false)
                graph.parkedCarController.scheduleDeferredPhotoCleanup(5_000L)
                if (snapshot != null) {
                    pageView.smartCheckInStrip.showUndoBanner(
                        message = "Parked car cleared",
                        durationMs = 5_000L,
                        onUndo = { graph.parkedCarController.restoreParkedSession(snapshot) },
                        onExpiredWithoutUndo = { graph.parkedCarController.flushDeferredPhotoCleanupIfCleared() }
                    )
                }
            }
            SmartCheckInKind.HANGING_NOTIFICATION -> {
                val launched = PendingIntentHelper.sendOrLaunchPackage(
                    context = context,
                    pendingIntent = prompt.contentIntent,
                    packageName = prompt.packageName
                )
                if (!launched) {
                    Toast.makeText(context, R.string.ws_could_not_open_app, Toast.LENGTH_SHORT).show()
                }
                graph.store.snoozeSmartCheckIn(
                    promptId = prompt.id,
                    durationMs = SmartCheckInEngine.HANGING_NOTIF_YES_SUPPRESS_MS,
                    applyGlobalCooldown = false
                )
            }
            SmartCheckInKind.STALE_PINNED_NOTE -> {
                val noteId = prompt.noteId ?: return
                val prev = graph.store.notes.value.firstOrNull { it.id == noteId }
                graph.store.setNoteDoneAndPinned(noteId, done = true, pinned = false)
                if (prev != null) {
                    pageView.smartCheckInStrip.showUndoBanner(
                        message = "Task marked done",
                        durationMs = 5_000L,
                        onUndo = {
                            graph.store.setNoteDoneAndPinned(
                                id = noteId,
                                done = prev.done,
                                pinned = prev.pinned
                            )
                        }
                    )
                }
            }
            SmartCheckInKind.LATE_NIGHT_WORK_FOCUS -> {
                graph.store.updatePrefs { it.copy(focusMode = FocusMode.ALL) }
                pageView.smartCheckInStrip.showUndoBanner(
                    message = "Work Focus turned off",
                    durationMs = 5_000L,
                    onUndo = { graph.store.updatePrefs { it.copy(focusMode = FocusMode.WORK) } }
                )
            }
        }
    }

    fun handleSmartCheckInNo(prompt: SmartCheckInPrompt) {
        graph.store.snoozeSmartCheckIn(
            promptId = prompt.id,
            durationMs = SmartCheckInEngine.snoozeDurationFor(prompt.kind),
            applyGlobalCooldown = true
        )
    }

    fun launchAppWithMindfulCheck(entry: AppEntry, source: View?) {
        val prefs = graph.store.prefs.value
        val pkg = entry.key.packageName
        if (graph.mindfulTimer.hasActiveGraceFor(pkg)) {
            graph.appLauncher.launch(entry, source)
            return
        }

        val strict = graph.smartspace.contextModes.value.strictMindfulPause
        val isManualMindful = pkg in prefs.mindfulPackages
        val hasUsagePermission = UsageAccessSource.hasPermission(context)

        if (isManualMindful) {
            val manualReason = MindfulPauseReason.Manual(strictMode = strict)
            if (prefs.usageAccessEnabled && hasUsagePermission) {
                val cachedUsage = UsageAccessSource.getCachedTodayUsageForPackage(pkg)
                if (cachedUsage != null) {
                    mindfulPauseOverlay.open(
                        entry = entry,
                        anchor = source,
                        iconPipeline = graph.iconPipeline,
                        dailyUsageSummary = UsageAccessSource.formatDailyUsage(cachedUsage),
                        strictMode = strict,
                        reason = manualReason
                    )
                    return
                }
                lifecycleOwner.lifecycleScope.launch {
                    val summary = withTimeoutOrNull(250L) {
                        withContext(Dispatchers.IO) {
                            UsageAccessSource.getTodayUsageForPackage(context, pkg)
                                ?.let { UsageAccessSource.formatDailyUsage(it) }
                        }
                    }
                    mindfulPauseOverlay.open(
                        entry = entry,
                        anchor = source,
                        iconPipeline = graph.iconPipeline,
                        dailyUsageSummary = summary,
                        strictMode = strict,
                        reason = manualReason
                    )
                }
            } else {
                mindfulPauseOverlay.open(
                    entry = entry,
                    anchor = source,
                    iconPipeline = graph.iconPipeline,
                    dailyUsageSummary = null,
                    strictMode = strict,
                    reason = manualReason
                )
            }
            return
        }

        // Smart Auto-Mindful: strictly requires real Usage Access screen time (never guesses from Accessibility)
        if (prefs.compulsiveCheckGuardEnabled &&
            hasUsagePermission &&
            !graph.compulsiveCheckDetector.isExempt(
                packageName = pkg,
                orbitPackage = context.packageName,
                hiddenApps = prefs.hiddenApps,
                permanentMindfulPackages = prefs.mindfulPackages,
                dynamicExemptPackages = graph.dynamicUtilityPackages,
                userExemptPackages = prefs.autoMindfulExemptPackages
            ) &&
            !graph.compulsiveCheckDetector.isSnoozed(pkg)
        ) {
            val appCategory = graph.compulsiveCheckDetector.resolveAppCategory(context, pkg)
            if (!com.orbit.launcher.mindful.CompulsiveCheckDetector.isEligibleForScope(
                    packageName = pkg,
                    appCategory = appCategory,
                    scope = prefs.autoMindfulScope
                )
            ) {
                graph.appLauncher.launch(entry, source)
                return
            }
            val cachedUsage = UsageAccessSource.getCachedTodayUsageForPackage(pkg)
            if (cachedUsage != null) {
                evaluateAutoMindfulAndLaunch(
                    entry = entry,
                    source = source,
                    usage = cachedUsage,
                    appCategory = appCategory,
                    strictMode = strict,
                    prefs = prefs
                )
                return
            }
            lifecycleOwner.lifecycleScope.launch {
                val usage = withTimeoutOrNull(250L) {
                    withContext(Dispatchers.IO) {
                        UsageAccessSource.getTodayUsageForPackage(context, pkg)
                    }
                }
                evaluateAutoMindfulAndLaunch(
                    entry = entry,
                    source = source,
                    usage = usage,
                    appCategory = appCategory,
                    strictMode = strict,
                    prefs = prefs
                )
            }
            return
        }

        graph.appLauncher.launch(entry, source)
    }

    private fun evaluateAutoMindfulAndLaunch(
        entry: AppEntry,
        source: View?,
        usage: AppDailyUsage?,
        appCategory: Int,
        strictMode: Boolean,
        prefs: OrbitPrefs
    ) {
        val decision = graph.compulsiveCheckDetector.evaluateDecision(
            packageName = entry.key.packageName,
            todayUsageMs = usage?.totalForegroundMs,
            dailyLimitMinutes = prefs.autoMindfulDailyLimitMinutes,
            enabled = true,
            orbitPackage = context.packageName,
            hiddenApps = prefs.hiddenApps,
            permanentMindfulPackages = prefs.mindfulPackages,
            dynamicExemptPackages = graph.dynamicUtilityPackages,
            userExemptPackages = prefs.autoMindfulExemptPackages,
            scope = prefs.autoMindfulScope,
            appCategory = appCategory
        )
        if (decision != null) {
            mindfulPauseOverlay.open(
                entry = entry,
                anchor = source,
                iconPipeline = graph.iconPipeline,
                dailyUsageSummary = usage?.let { UsageAccessSource.formatDailyUsage(it) },
                strictMode = strictMode,
                reason = MindfulPauseReason.DailyLimit(decision.spentMinutes, decision.limitMinutes)
            )
        } else {
            graph.appLauncher.launch(entry, source)
        }
    }
}
