package com.orbit.launcher

import android.appwidget.AppWidgetManager
import android.content.pm.LauncherApps
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.WorkspaceItem
import java.util.UUID

/**
 * Handles external Pin Shortcut and Pin Widget requests when Orbit is the default launcher.
 */
class PinRequestActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val launcherApps = getSystemService(LauncherApps::class.java)
        val req = runCatching { launcherApps?.getPinItemRequest(intent) }.getOrNull()
        if (req == null || !req.isValid) {
            finish()
            return
        }

        val graph = (application as OrbitApp).graph

        when (req.requestType) {
            LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT -> {
                val sc = req.shortcutInfo
                val label = (sc?.shortLabel ?: sc?.longLabel)?.toString()?.trim()?.ifEmpty { null } ?: "Shortcut"
                AlertDialog.Builder(this)
                    .setTitle("Pin to Home")
                    .setMessage("Add \"$label\" to Orbit Home?")
                    .setPositiveButton("Add") { _, _ ->
                        if (req.accept() && sc != null) {
                            val userSerial = graph.appLauncher.userSerialFor(sc.userHandle)
                            val shortcutItem = WorkspaceItem.Shortcut(
                                id = "sc_${UUID.randomUUID()}",
                                packageName = sc.`package`,
                                shortcutId = sc.id,
                                label = label,
                                userSerial = userSerial
                            )
                            val prefs = graph.store.prefs.value
                            graph.store.updateLayout { layout ->
                                layout.pinShortcutToHome(
                                    shortcut = shortcutItem,
                                    pageIndex = 0,
                                    gridColumns = prefs.gridColumns,
                                    gridRows = prefs.gridRows,
                                    newPageIdProvider = { "page_${UUID.randomUUID()}" }
                                ).first
                            }
                        }
                        finish()
                    }
                    .setNegativeButton("Cancel") { _, _ -> finish() }
                    .setOnCancelListener { finish() }
                    .show()
            }

            LauncherApps.PinItemRequest.REQUEST_TYPE_APPWIDGET -> {
                val info = req.getAppWidgetProviderInfo(this)
                val label = info?.loadLabel(packageManager) ?: "Widget"
                AlertDialog.Builder(this)
                    .setTitle("Pin Widget")
                    .setMessage("Add \"$label\" to your Home Widget Stack?")
                    .setPositiveButton("Add") { _, _ ->
                        val widgetId = graph.widgetHost.allocateAppWidgetId()
                        val extras = Bundle().apply {
                            putInt(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                        }
                        if (req.accept(extras)) {
                            graph.store.updateLayout { layout ->
                                layout.withUpdatedPage(0) { p ->
                                    val ids = p.widgetStack.widgetIds + widgetId
                                    p.copy(
                                        widgetStack = p.widgetStack.copy(
                                            widgetIds = ids,
                                            activeIndex = ids.lastIndex,
                                            dismissedEmpty = false
                                        )
                                    )
                                }
                            }
                        } else {
                            graph.widgetHost.deleteAppWidgetId(widgetId)
                        }
                        finish()
                    }
                    .setNegativeButton("Cancel") { _, _ -> finish() }
                    .setOnCancelListener { finish() }
                    .show()
            }

            else -> finish()
        }
    }
}
