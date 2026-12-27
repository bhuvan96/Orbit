package com.orbit.launcher.widgets

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.widget.Toast
import com.orbit.launcher.AppGraph

/**
 * Shared state machine for restoring pending home, feed, and pop-up widgets from
 * [com.orbit.launcher.onboarding.OnboardingActivity] and [com.orbit.launcher.SettingsActivity],
 * handling both `ACTION_APPWIDGET_BIND` grants and mandatory widget configuration activities.
 */
internal class PendingWidgetRestoreFlow(
    private val activity: Activity,
    private val graph: AppGraph,
    private val launchBindIntent: (Intent) -> Unit,
    private val onRestored: (restoredCount: Int, report: WidgetBackupRestorer.WidgetRestoreReport) -> Unit,
    private val onCanceledOrEmpty: () -> Unit
) {
    private var pendingCandidate: WidgetBackupRestorer.FirstBindCandidate? = null
    private var pendingWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID

    fun startRestoreNext(): Boolean {
        val candidate = WidgetBackupRestorer.findFirstBindCandidate(
            context = activity,
            widgetManager = graph.widgetManager,
            layout = graph.store.layout.value
        ) ?: run {
            cleanup()
            onCanceledOrEmpty()
            return false
        }
        cleanup()
        val widgetId = runCatching { graph.widgetHost.allocateAppWidgetId() }
            .getOrDefault(AppWidgetManager.INVALID_APPWIDGET_ID)
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            Toast.makeText(activity, "Could not allocate widget ID", Toast.LENGTH_SHORT).show()
            onCanceledOrEmpty()
            return false
        }
        val bound = runCatching {
            graph.widgetManager.bindAppWidgetIdIfAllowed(
                widgetId,
                candidate.info.profile,
                candidate.info.provider,
                null
            )
        }.getOrDefault(false)
        if (bound) {
            maybeConfigureOrCommit(candidate, widgetId)
        } else {
            pendingCandidate = candidate
            pendingWidgetId = widgetId
            val bindIntent = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, candidate.info.provider)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, candidate.info.profile)
            }
            runCatching { launchBindIntent(bindIntent) }.onFailure {
                cleanup()
                Toast.makeText(activity, "Could not open widget permission prompt", Toast.LENGTH_SHORT).show()
                onCanceledOrEmpty()
            }
        }
        return true
    }

    fun onBindResult(resultCode: Int) {
        val candidate = pendingCandidate
        val widgetId = pendingWidgetId
        if (resultCode == Activity.RESULT_OK &&
            candidate != null &&
            widgetId != AppWidgetManager.INVALID_APPWIDGET_ID
        ) {
            maybeConfigureOrCommit(candidate, widgetId)
        } else {
            cleanup()
            onCanceledOrEmpty()
        }
    }

    fun onConfigureResult(resultCode: Int) {
        val candidate = pendingCandidate
        val widgetId = pendingWidgetId
        if (resultCode == Activity.RESULT_OK &&
            candidate != null &&
            widgetId != AppWidgetManager.INVALID_APPWIDGET_ID
        ) {
            commitAndSweep(candidate, widgetId)
        } else {
            cleanup()
            onCanceledOrEmpty()
        }
    }

    fun attemptSilentSweepOnly(): WidgetBackupRestorer.WidgetRestoreReport? {
        val layout = graph.store.layout.value
        if (!layout.hasPendingRestorableWidgets()) return null
        val report = WidgetBackupRestorer.attemptSilentRestore(
            context = activity,
            widgetManager = graph.widgetManager,
            widgetHost = graph.widgetHost,
            layout = layout
        )
        return if (report.restoredCount > 0) {
            graph.store.updateLayout { report.layout }
            report
        } else {
            null
        }
    }

    fun cleanup() {
        val widgetId = pendingWidgetId
        pendingCandidate = null
        pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            runCatching { graph.widgetHost.deleteAppWidgetId(widgetId) }
        }
    }

    private fun maybeConfigureOrCommit(
        candidate: WidgetBackupRestorer.FirstBindCandidate,
        widgetId: Int
    ) {
        if (WidgetBackupRestorer.needsMandatoryConfiguration(candidate.info)) {
            pendingCandidate = candidate
            pendingWidgetId = widgetId
            runCatching {
                graph.widgetHost.startAppWidgetConfigureActivityForResult(
                    activity,
                    widgetId,
                    0,
                    REQUEST_CONFIGURE_PENDING_WIDGET,
                    null
                )
            }.onFailure {
                commitAndSweep(candidate, widgetId)
            }
        } else {
            commitAndSweep(candidate, widgetId)
        }
    }

    private fun commitAndSweep(
        candidate: WidgetBackupRestorer.FirstBindCandidate,
        widgetId: Int
    ) {
        pendingCandidate = null
        pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        val prefs = graph.store.prefs.value
        val afterFirst = WidgetBackupRestorer.commitSingleRestoredWidget(
            layout = graph.store.layout.value,
            candidate = candidate,
            widgetId = widgetId,
            cols = prefs.gridColumns,
            gridRows = prefs.gridRows
        )
        val report = WidgetBackupRestorer.attemptSilentRestore(
            context = activity,
            widgetManager = graph.widgetManager,
            widgetHost = graph.widgetHost,
            layout = afterFirst
        )
        graph.store.updateLayout { report.layout }
        onRestored(1 + report.restoredCount, report)
    }

    companion object {
        const val REQUEST_CONFIGURE_PENDING_WIDGET = 7711
    }
}
