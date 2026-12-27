package com.orbit.launcher.widgets

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Process
import android.os.UserManager
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.PopupWidgetBinding
import com.orbit.launcher.core.WidgetProviderBackup

/**
 * Resolves portable widget provider descriptors on export and restores them cleanly on import
 * via silent `bindAppWidgetIdIfAllowed` sweeps or a single user-approved `ACTION_APPWIDGET_BIND`
 * flow — never leaking unattached AppWidget IDs or spinning in background loops.
 */
object WidgetBackupRestorer {

    data class WidgetRestoreReport(
        val layout: OrbitLayout,
        val restoredCount: Int,
        val needsBindCount: Int,
        val needsConfigCount: Int,
        val missingAppCount: Int
    ) {
        val remainingPendingCount: Int
            get() = needsBindCount + needsConfigCount + missingAppCount
    }

    data class PendingWidgetSummary(
        val totalPending: Int,
        val installableNeedingBind: Int,
        val installableNeedingConfig: Int,
        val missingAppCount: Int
    ) {
        val totalRestorable: Int
            get() = installableNeedingBind + installableNeedingConfig
    }

    data class FirstBindCandidate(
        val kind: Kind,
        val pageId: String?,
        val widgetItemId: String?,
        val appStorageKey: String?,
        val backup: WidgetProviderBackup,
        val info: AppWidgetProviderInfo
    ) {
        enum class Kind { HOME_ITEM, POPUP, FEED }
    }

    fun normalizeComponentKey(raw: String): String? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        return runCatching {
            ComponentName.unflattenFromString(clean)?.flattenToString()
        }.getOrNull() ?: run {
            val slash = clean.indexOf('/')
            if (slash <= 0 || slash >= clean.lastIndex) return@run null
            val pkg = clean.substring(0, slash)
            val cls = clean.substring(slash + 1)
            val fq = if (cls.startsWith('.')) pkg + cls else cls
            "$pkg/$fq"
        }
    }

    fun resolveProviderBackup(
        context: Context,
        widgetManager: AppWidgetManager,
        appWidgetId: Int
    ): WidgetProviderBackup? {
        if (appWidgetId <= 0) return null
        val info = runCatching { widgetManager.getAppWidgetInfo(appWidgetId) }.getOrNull() ?: return null
        val provider = info.provider ?: return null
        val pm = context.packageManager
        val label = runCatching { info.loadLabel(pm) }.getOrNull()?.trim().orEmpty()
        return WidgetProviderBackup(
            providerComponent = provider.flattenToString(),
            label = label.take(80),
            packageName = provider.packageName.take(120)
        )
    }

    fun buildInstalledProviderIndex(
        context: Context,
        widgetManager: AppWidgetManager
    ): Map<String, AppWidgetProviderInfo> {
        val index = LinkedHashMap<String, AppWidgetProviderInfo>()
        val myHandle = Process.myUserHandle()
        val userMgr = context.getSystemService(UserManager::class.java)
        val profiles = runCatching { userMgr?.userProfiles }.getOrNull().orEmpty()

        fun register(info: AppWidgetProviderInfo) {
            val key = info.provider?.flattenToString() ?: return
            val existing = index[key]
            if (existing == null || (existing.profile != myHandle && info.profile == myHandle)) {
                index[key] = info
            }
        }

        for (profile in profiles) {
            val list = runCatching { widgetManager.getInstalledProvidersForProfile(profile) }
                .getOrDefault(emptyList())
            list.forEach(::register)
        }
        if (index.isEmpty()) {
            runCatching { widgetManager.installedProviders }
                .getOrDefault(emptyList())
                .forEach(::register)
        }
        return index
    }

    fun findProviderInfo(
        index: Map<String, AppWidgetProviderInfo>,
        providerComponent: String
    ): AppWidgetProviderInfo? {
        val normalized = normalizeComponentKey(providerComponent) ?: return null
        return index[normalized] ?: index[providerComponent.trim()]
    }

    fun findProviderInfoForProfile(
        context: Context,
        widgetManager: AppWidgetManager,
        providerComponent: String,
        preferredUserSerial: Long = 0L,
        fallbackIndex: Map<String, AppWidgetProviderInfo>? = null
    ): AppWidgetProviderInfo? {
        val normalized = normalizeComponentKey(providerComponent) ?: return null
        if (preferredUserSerial != 0L) {
            val userMgr = context.getSystemService(UserManager::class.java)
            val targetUser = runCatching { userMgr?.getUserForSerialNumber(preferredUserSerial) }.getOrNull()
            if (targetUser != null) {
                val profileProviders = runCatching {
                    widgetManager.getInstalledProvidersForProfile(targetUser)
                }.getOrDefault(emptyList())
                val matched = profileProviders.firstOrNull { info ->
                    val key = info.provider?.flattenToString() ?: return@firstOrNull false
                    key == normalized || key == providerComponent.trim()
                }
                if (matched != null) return matched
            }
        }
        return findProviderInfo(fallbackIndex ?: buildInstalledProviderIndex(context, widgetManager), providerComponent)
    }

    fun needsMandatoryConfiguration(info: AppWidgetProviderInfo): Boolean {
        if (info.configure == null) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            (info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL) == 0
        } else {
            true
        }
    }

    fun attemptSilentRestore(
        context: Context,
        widgetManager: AppWidgetManager,
        widgetHost: AppWidgetHost,
        layout: OrbitLayout
    ): WidgetRestoreReport {
        if (!layout.hasPendingRestorableWidgets()) {
            return WidgetRestoreReport(layout, 0, 0, 0, 0)
        }
        val providerIndex = buildInstalledProviderIndex(context, widgetManager)
        var restored = 0
        var needsBind = 0
        var needsConfig = 0
        var missing = 0

        fun trySilentBind(info: AppWidgetProviderInfo): Int {
            val newId = runCatching { widgetHost.allocateAppWidgetId() }.getOrDefault(AppWidgetManager.INVALID_APPWIDGET_ID)
            if (newId == AppWidgetManager.INVALID_APPWIDGET_ID) return AppWidgetManager.INVALID_APPWIDGET_ID
            val ok = runCatching {
                widgetManager.bindAppWidgetIdIfAllowed(newId, info.profile, info.provider, null)
            }.getOrDefault(false)
            if (!ok) {
                runCatching { widgetHost.deleteAppWidgetId(newId) }
                return AppWidgetManager.INVALID_APPWIDGET_ID
            }
            return newId
        }

        val updatedPages = layout.effectivePages().map { page ->
            if (page.widgets.none { it.pendingRestoreProviders.isNotEmpty() }) return@map page
            val nextWidgets = page.widgets.map { widget ->
                if (widget.pendingRestoreProviders.isEmpty()) return@map widget
                val newIds = widget.widgetIds.toMutableList()
                val remaining = ArrayList<WidgetProviderBackup>(widget.pendingRestoreProviders.size)
                for (spec in widget.pendingRestoreProviders) {
                    val info = findProviderInfo(providerIndex, spec.providerComponent)
                    when {
                        info == null -> {
                            missing++
                            remaining += spec
                        }
                        needsMandatoryConfiguration(info) -> {
                            needsConfig++
                            remaining += spec
                        }
                        else -> {
                            val boundId = trySilentBind(info)
                            if (boundId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                                restored++
                                newIds += boundId
                            } else {
                                needsBind++
                                remaining += spec
                            }
                        }
                    }
                }
                val safeActive = if (newIds.isNotEmpty()) {
                    widget.activeIndex.coerceIn(0, newIds.lastIndex)
                } else {
                    0
                }
                widget.copy(
                    widgetIds = newIds,
                    activeIndex = safeActive,
                    pendingRestoreProviders = remaining
                )
            }
            page.copy(widgets = nextWidgets)
        }

        val nextPopupBindings = LinkedHashMap(layout.popupWidgets)
        val remainingPopups = ArrayList<com.orbit.launcher.core.BackupPopupWidgetSpec>()
        for (spec in layout.pendingPopupWidgets) {
            val preferredSerial = AppKey.parse(spec.appStorageKey)?.userSerial ?: 0L
            val info = findProviderInfoForProfile(
                context = context,
                widgetManager = widgetManager,
                providerComponent = spec.providerComponent,
                preferredUserSerial = preferredSerial,
                fallbackIndex = providerIndex
            )
            when {
                info == null -> {
                    missing++
                    remainingPopups += spec
                }
                needsMandatoryConfiguration(info) -> {
                    needsConfig++
                    remainingPopups += spec
                }
                else -> {
                    val boundId = trySilentBind(info)
                    if (boundId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                        restored++
                        nextPopupBindings[spec.appStorageKey] = PopupWidgetBinding(
                            appStorageKey = spec.appStorageKey,
                            appWidgetId = boundId,
                            providerComponent = info.provider.flattenToString(),
                            heightDp = spec.heightDp
                        )
                    } else {
                        needsBind++
                        remainingPopups += spec
                    }
                }
            }
        }

        var nextFeedWidgetId = layout.feedWidgetId
        var nextPendingFeed = layout.pendingFeedWidget
        if (nextFeedWidgetId <= 0 && nextPendingFeed != null) {
            val info = findProviderInfo(providerIndex, nextPendingFeed.providerComponent)
            when {
                info == null -> missing++
                needsMandatoryConfiguration(info) -> needsConfig++
                else -> {
                    val boundId = trySilentBind(info)
                    if (boundId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                        restored++
                        nextFeedWidgetId = boundId
                        nextPendingFeed = null
                    } else {
                        needsBind++
                    }
                }
            }
        }

        val nextLayout = layout
            .withPages(updatedPages)
            .copy(
                popupWidgets = nextPopupBindings,
                pendingPopupWidgets = remainingPopups,
                feedWidgetId = nextFeedWidgetId,
                pendingFeedWidget = nextPendingFeed
            )

        return WidgetRestoreReport(
            layout = nextLayout,
            restoredCount = restored,
            needsBindCount = needsBind,
            needsConfigCount = needsConfig,
            missingAppCount = missing
        )
    }

    fun summarizePendingWidgets(
        context: Context,
        widgetManager: AppWidgetManager,
        layout: OrbitLayout
    ): PendingWidgetSummary {
        if (!layout.hasPendingRestorableWidgets()) {
            return PendingWidgetSummary(0, 0, 0, 0)
        }
        val providerIndex = buildInstalledProviderIndex(context, widgetManager)
        var total = 0
        var needsBind = 0
        var needsConfig = 0
        var missing = 0

        fun classify(comp: String, preferredUserSerial: Long = 0L) {
            total++
            val info = findProviderInfoForProfile(
                context = context,
                widgetManager = widgetManager,
                providerComponent = comp,
                preferredUserSerial = preferredUserSerial,
                fallbackIndex = providerIndex
            )
            when {
                info == null -> missing++
                needsMandatoryConfiguration(info) -> needsConfig++
                else -> needsBind++
            }
        }

        for (page in layout.effectivePages()) {
            for (widget in page.widgets) {
                for (spec in widget.pendingRestoreProviders) {
                    classify(spec.providerComponent)
                }
            }
        }
        for (spec in layout.pendingPopupWidgets) {
            val preferredSerial = AppKey.parse(spec.appStorageKey)?.userSerial ?: 0L
            classify(spec.providerComponent, preferredSerial)
        }
        if (layout.feedWidgetId <= 0 && layout.pendingFeedWidget != null) {
            classify(layout.pendingFeedWidget.providerComponent)
        }
        return PendingWidgetSummary(total, needsBind, needsConfig, missing)
    }

    fun findFirstBindCandidate(
        context: Context,
        widgetManager: AppWidgetManager,
        layout: OrbitLayout
    ): FirstBindCandidate? {
        val providerIndex = buildInstalledProviderIndex(context, widgetManager)
        var configFallback: FirstBindCandidate? = null

        fun inspect(candidate: FirstBindCandidate): FirstBindCandidate? {
            if (!needsMandatoryConfiguration(candidate.info)) return candidate
            if (configFallback == null) configFallback = candidate
            return null
        }

        for (page in layout.effectivePages()) {
            for (widget in page.widgets) {
                for (spec in widget.pendingRestoreProviders) {
                    val info = findProviderInfo(providerIndex, spec.providerComponent) ?: continue
                    val found = inspect(
                        FirstBindCandidate(
                            kind = FirstBindCandidate.Kind.HOME_ITEM,
                            pageId = page.id,
                            widgetItemId = widget.id,
                            appStorageKey = null,
                            backup = spec,
                            info = info
                        )
                    )
                    if (found != null) return found
                }
            }
        }
        for (spec in layout.pendingPopupWidgets) {
            val preferredSerial = AppKey.parse(spec.appStorageKey)?.userSerial ?: 0L
            val info = findProviderInfoForProfile(
                context = context,
                widgetManager = widgetManager,
                providerComponent = spec.providerComponent,
                preferredUserSerial = preferredSerial,
                fallbackIndex = providerIndex
            ) ?: continue
            val found = inspect(
                FirstBindCandidate(
                    kind = FirstBindCandidate.Kind.POPUP,
                    pageId = null,
                    widgetItemId = null,
                    appStorageKey = spec.appStorageKey,
                    backup = WidgetProviderBackup(spec.providerComponent, spec.label, spec.providerComponent.substringBefore('/')),
                    info = info
                )
            )
            if (found != null) return found
        }
        val feedSpec = layout.pendingFeedWidget
        if (layout.feedWidgetId <= 0 && feedSpec != null) {
            val info = findProviderInfo(providerIndex, feedSpec.providerComponent)
            if (info != null) {
                val found = inspect(
                    FirstBindCandidate(
                        kind = FirstBindCandidate.Kind.FEED,
                        pageId = null,
                        widgetItemId = null,
                        appStorageKey = null,
                        backup = feedSpec,
                        info = info
                    )
                )
                if (found != null) return found
            }
        }
        return configFallback
    }

    fun commitSingleRestoredWidget(
        layout: OrbitLayout,
        candidate: FirstBindCandidate,
        widgetId: Int,
        cols: Int,
        gridRows: Int
    ): OrbitLayout {
        if (widgetId <= 0) return layout
        return when (candidate.kind) {
            FirstBindCandidate.Kind.HOME_ITEM -> {
                val pageId = candidate.pageId ?: return layout
                val itemId = candidate.widgetItemId ?: return layout
                val pages = layout.effectivePages()
                val pageIdx = pages.indexOfFirst { it.id == pageId }
                if (pageIdx < 0) return layout
                val primaryIdx = layout.primaryPageIndex()
                layout.withUpdatedPage(pageIdx) { p ->
                    val rows = p.gridRows(pageIdx == primaryIdx, gridRows)
                    p.applyRestoredWidgetToItem(
                        widgetItemId = itemId,
                        newAppWidgetId = widgetId,
                        restoredProviderComponent = candidate.backup.providerComponent,
                        cols = cols.coerceIn(3, 6),
                        rows = rows
                    )
                }
            }
            FirstBindCandidate.Kind.POPUP -> {
                val key = candidate.appStorageKey ?: return layout
                val spec = layout.pendingPopupWidgets.firstOrNull { it.appStorageKey == key }
                val binding = PopupWidgetBinding(
                    appStorageKey = key,
                    appWidgetId = widgetId,
                    providerComponent = candidate.info.provider.flattenToString(),
                    heightDp = spec?.heightDp ?: 220
                )
                layout.copy(
                    popupWidgets = layout.popupWidgets + (key to binding),
                    pendingPopupWidgets = layout.pendingPopupWidgets.filterNot { it.appStorageKey == key }
                )
            }
            FirstBindCandidate.Kind.FEED -> {
                layout.copy(
                    feedWidgetId = widgetId,
                    pendingFeedWidget = null
                )
            }
        }
    }
}
