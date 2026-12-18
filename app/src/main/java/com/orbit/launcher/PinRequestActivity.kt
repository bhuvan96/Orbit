package com.orbit.launcher

import android.appwidget.AppWidgetManager
import android.content.pm.LauncherApps
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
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
        val palette = OrbitTheme.resolve(this)

        when (req.requestType) {
            LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT -> {
                val sc = req.shortcutInfo
                val label = (sc?.shortLabel ?: sc?.longLabel)?.toString()?.trim()?.ifEmpty { null } ?: "Shortcut"
                val sheet = OrbitUi.createBottomSheet(
                    context = this,
                    palette = palette,
                    title = getString(R.string.pin_shortcut_title),
                    subtitle = getString(R.string.pin_shortcut_subtitle, label),
                    scrollable = false
                ) { dialog, col ->
                    col.addView(
                        OrbitUi.sheetActionRow(
                            context = this,
                            palette = palette,
                            iconRes = R.drawable.ic_add,
                            title = getString(R.string.pin_shortcut_confirm),
                            pos = OrbitUi.SegmentPos.TOP,
                            tintPrimary = true
                        ) {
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
                                        pageIndex = layout.primaryPageIndex(),
                                        gridColumns = prefs.gridColumns,
                                        gridRows = prefs.gridRows,
                                        newPageIdProvider = { "page_${UUID.randomUUID()}" }
                                    ).first
                                }
                            }
                            dialog.dismiss()
                        }
                    )
                    col.addView(
                        OrbitUi.sheetActionRow(
                            context = this,
                            palette = palette,
                            iconRes = R.drawable.ic_close,
                            title = getString(R.string.action_cancel),
                            pos = OrbitUi.SegmentPos.BOTTOM,
                            bottomMarginDp = 0
                        ) {
                            dialog.dismiss()
                        }
                    )
                }
                sheet.setOnDismissListener { if (!isFinishing) finish() }
                sheet.show()
            }

            LauncherApps.PinItemRequest.REQUEST_TYPE_APPWIDGET -> {
                val info = req.getAppWidgetProviderInfo(this)
                val label = info?.loadLabel(packageManager) ?: "Widget"
                val sheet = OrbitUi.createBottomSheet(
                    context = this,
                    palette = palette,
                    title = getString(R.string.pin_widget_title),
                    subtitle = getString(R.string.pin_widget_subtitle, label),
                    scrollable = false
                ) { dialog, col ->
                    col.addView(
                        OrbitUi.sheetActionRow(
                            context = this,
                            palette = palette,
                            iconRes = R.drawable.ic_widgets,
                            title = getString(R.string.pin_widget_confirm),
                            pos = OrbitUi.SegmentPos.TOP,
                            tintPrimary = true
                        ) {
                            val widgetId = graph.widgetHost.allocateAppWidgetId()
                            val extras = Bundle().apply {
                                putInt(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                            }
                            if (req.accept(extras)) {
                                graph.store.updateLayout { layout ->
                                    layout.withUpdatedPage(layout.primaryPageIndex()) { p ->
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
                            dialog.dismiss()
                        }
                    )
                    col.addView(
                        OrbitUi.sheetActionRow(
                            context = this,
                            palette = palette,
                            iconRes = R.drawable.ic_close,
                            title = getString(R.string.action_cancel),
                            pos = OrbitUi.SegmentPos.BOTTOM,
                            bottomMarginDp = 0
                        ) {
                            dialog.dismiss()
                        }
                    )
                }
                sheet.setOnDismissListener { if (!isFinishing) finish() }
                sheet.show()
            }

            else -> finish()
        }
    }
}
