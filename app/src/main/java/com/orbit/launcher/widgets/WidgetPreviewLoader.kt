package com.orbit.launcher.widgets

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.UserManager
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.content.ContextCompat
import com.orbit.launcher.R

internal data class WidgetChoice(
    val providerKey: String,
    val info: AppWidgetProviderInfo,
    val label: String,
    val appName: String,
    val description: String?,
    val colSpan: Int,
    val rowSpan: Int,
    val sizeLabel: String,
    val categories: Set<WidgetCategory>,
    val featuredScore: Int
)

internal data class WidgetAppGroup(
    val packageName: String,
    val appName: String,
    val appIcon: Drawable?,
    val widgets: List<WidgetChoice>
)

internal data class LoadedWidgetCatalog(
    val featured: List<WidgetChoice>,
    val groupedAll: List<WidgetAppGroup>,
    val matchingGroups: List<WidgetAppGroup>
)

/**
 * Shared widget catalog loader and LRU preview bitmap cache for WidgetPickerOverlay.
 */
internal object WidgetPreviewLoader {

    private val maxPreviewCacheBytes = minOf(
        12 * 1024 * 1024,
        (Runtime.getRuntime().maxMemory() / 16L).toInt().coerceAtLeast(4 * 1024 * 1024)
    )
    private val previewCache = object : LruCache<String, Bitmap>(maxPreviewCacheBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }

    @Volatile
    private var previewCacheNightMode: Boolean? = null

    fun onNightModeChanged(isNightMode: Boolean) {
        if (previewCacheNightMode != isNightMode) {
            previewCacheNightMode = isNightMode
            previewCache.evictAll()
        }
    }

    fun evictAll() {
        previewCache.evictAll()
    }

    fun trimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            previewCache.evictAll()
        }
    }

    private val previewExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "orbit-widget-preview").apply { isDaemon = true }
    }
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val layoutInflateQueue = ArrayDeque<() -> Unit>()
    private var inflateFrameScheduled = false

    private val inflateFrameCallback = android.view.Choreographer.FrameCallback {
        inflateFrameScheduled = false
        val task = layoutInflateQueue.removeFirstOrNull()
        task?.invoke()
        if (layoutInflateQueue.isNotEmpty()) {
            scheduleNextLayoutInflation()
        }
    }

    private fun scheduleNextLayoutInflation() {
        if (inflateFrameScheduled) return
        inflateFrameScheduled = true
        android.view.Choreographer.getInstance().postFrameCallback(inflateFrameCallback)
    }

    private fun applyBitmapToStage(context: Context, stage: FrameLayout, bmp: Bitmap) {
        val existingImg = if (stage.childCount == 1) stage.getChildAt(0) as? ImageView else null
        if (existingImg != null) {
            existingImg.scaleType = ImageView.ScaleType.FIT_CENTER
            existingImg.alpha = 1f
            existingImg.setImageBitmap(bmp)
        } else {
            stage.removeAllViews()
            val img = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageBitmap(bmp)
            }
            stage.addView(
                img,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER
                )
            )
        }
    }

    fun bindCachedPreview(
        context: Context,
        stage: FrameLayout,
        choice: WidgetChoice,
        widthPx: Int,
        heightPx: Int,
        isNightMode: Boolean
    ) {
        val themeTag = if (isNightMode) "d" else "l"
        val key = "${choice.providerKey}_${widthPx}x${heightPx}_$themeTag"
        stage.setTag(R.id.orbit_icon_tag, key)

        val cached = previewCache.get(key)
        if (cached != null && !cached.isRecycled) {
            applyBitmapToStage(context, stage, cached)
            return
        }

        // Lightweight placeholder immediately so picker scrolling never blocks Main thread
        val placeholderDrawable = ContextCompat.getDrawable(context, R.drawable.ic_widgets)
        val existingImg = if (stage.childCount == 1) stage.getChildAt(0) as? ImageView else null
        if (existingImg != null) {
            existingImg.scaleType = ImageView.ScaleType.CENTER
            existingImg.alpha = 0.35f
            existingImg.setImageDrawable(placeholderDrawable)
        } else {
            stage.removeAllViews()
            stage.addView(
                ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER
                    alpha = 0.35f
                    setImageDrawable(placeholderDrawable)
                },
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER
                )
            )
        }

        val appCtx = context.applicationContext
        val stageRef = java.lang.ref.WeakReference(stage)
        val hasPreviewLayout = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && choice.info.previewLayout != 0
        if (hasPreviewLayout) {
            layoutInflateQueue.addLast {
                val target = stageRef.get() ?: return@addLast
                if (target.getTag(R.id.orbit_icon_tag) != key || !target.isAttachedToWindow) return@addLast
                val bmp = WidgetPickerSheet.renderPreviewBitmap(target.context, choice.info, widthPx, heightPx)
                if (bmp != null) {
                    previewCacheNightMode = isNightMode
                    previewCache.put(key, bmp)
                    if (target.getTag(R.id.orbit_icon_tag) == key) {
                        applyBitmapToStage(target.context, target, bmp)
                    }
                } else {
                    WidgetPickerSheet.populateVisualPreview(target.context, target, choice.info)
                }
            }
            scheduleNextLayoutInflation()
        } else {
            previewExecutor.execute {
                val density = appCtx.resources.displayMetrics.densityDpi
                val drawable = runCatching {
                    choice.info.loadPreviewImage(appCtx, density) ?: choice.info.loadIcon(appCtx, density)
                }.getOrNull() ?: return@execute
                val w = widthPx.coerceAtLeast(64)
                val h = heightPx.coerceAtLeast(64)
                val bmp = runCatching {
                    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(out)
                    val dw = drawable.intrinsicWidth.takeIf { it > 0 } ?: w
                    val dh = drawable.intrinsicHeight.takeIf { it > 0 } ?: h
                    val scale = minOf(w.toFloat() / dw.toFloat(), h.toFloat() / dh.toFloat())
                    val rw = (dw * scale).toInt().coerceAtLeast(1)
                    val rh = (dh * scale).toInt().coerceAtLeast(1)
                    val left = (w - rw) / 2
                    val top = (h - rh) / 2
                    drawable.setBounds(left, top, left + rw, top + rh)
                    drawable.draw(canvas)
                    out
                }.getOrNull() ?: return@execute
                previewCacheNightMode = isNightMode
                previewCache.put(key, bmp)
                mainHandler.post {
                    val target = stageRef.get() ?: return@post
                    if (target.getTag(R.id.orbit_icon_tag) == key) {
                        applyBitmapToStage(target.context, target, bmp)
                    }
                }
            }
        }
    }

    fun queryInstalledWidgets(context: Context, filterPackage: String?): LoadedWidgetCatalog {
        val mgr = AppWidgetManager.getInstance(context)
        val userMgr = context.getSystemService(UserManager::class.java)
        val pm = context.packageManager

        val rawProviders = LinkedHashMap<String, AppWidgetProviderInfo>()
        val profiles = runCatching { userMgr?.userProfiles }.getOrNull().orEmpty()
        for (profile in profiles) {
            val list = runCatching { mgr.getInstalledProvidersForProfile(profile) }.getOrDefault(emptyList())
            for (info in list) {
                val key = "${info.provider.flattenToShortString()}@${info.profile.hashCode()}"
                rawProviders.putIfAbsent(key, info)
            }
        }
        if (rawProviders.isEmpty()) {
            for (info in runCatching { mgr.installedProviders }.getOrDefault(emptyList())) {
                val key = "${info.provider.flattenToShortString()}@${info.profile.hashCode()}"
                rawProviders.putIfAbsent(key, info)
            }
        }

        val allWidgets = rawProviders.entries
            .asSequence()
            .map { (providerKey, info) ->
                val appInfo = runCatching { pm.getApplicationInfo(info.provider.packageName, 0) }.getOrNull()
                val appLabel = appInfo?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() }
                    ?: info.provider.packageName
                val appCat = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && appInfo != null) {
                    appInfo.category
                } else {
                    -1
                }
                val label = runCatching { info.loadLabel(pm) }.getOrDefault("Widget")
                val desc = runCatching {
                    info.loadDescription(context)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                }.getOrNull()
                val (colSpan, rowSpan) = WidgetPickerSheet.computeGridSpan(info)
                val hasPreviewLayout = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.previewLayout != 0
                val hasPreviewImage = info.previewImage != 0
                val categories = WidgetCategoryClassifier.classify(
                    packageName = info.provider.packageName,
                    appName = appLabel,
                    widgetLabel = label,
                    appCategory = appCat,
                    hasPreviewLayout = hasPreviewLayout
                )
                val score = WidgetCategoryClassifier.featuredScore(
                    packageName = info.provider.packageName,
                    appName = appLabel,
                    widgetLabel = label,
                    hasPreviewLayout = hasPreviewLayout,
                    hasPreviewImage = hasPreviewImage
                )
                WidgetChoice(
                    providerKey = providerKey,
                    info = info,
                    label = label,
                    appName = appLabel,
                    description = desc,
                    colSpan = colSpan,
                    rowSpan = rowSpan,
                    sizeLabel = "${colSpan}×${rowSpan}",
                    categories = categories,
                    featuredScore = score
                )
            }
            .sortedWith(compareBy({ it.appName.lowercase() }, { it.label.lowercase() }))
            .toList()

        val featured = allWidgets
            .sortedByDescending { it.featuredScore }
            .distinctBy { it.info.provider.packageName }
            .take(10)

        val grouped = groupByApp(context, pm, allWidgets)
        val matching = if (filterPackage != null) {
            grouped.filter { it.packageName == filterPackage }
        } else {
            grouped
        }
        return LoadedWidgetCatalog(
            featured = featured,
            groupedAll = grouped,
            matchingGroups = matching
        )
    }

    private fun groupByApp(
        context: Context,
        pm: PackageManager,
        widgets: List<WidgetChoice>
    ): List<WidgetAppGroup> {
        val byPkg = LinkedHashMap<String, MutableList<WidgetChoice>>()
        for (w in widgets) {
            byPkg.getOrPut(w.info.provider.packageName) { ArrayList() }.add(w)
        }
        return byPkg.entries.map { (pkg, list) ->
            val icon = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
                ?: ContextCompat.getDrawable(context, R.drawable.ic_widgets)
            WidgetAppGroup(
                packageName = pkg,
                appName = list.first().appName,
                appIcon = icon,
                widgets = list
            )
        }.sortedBy { it.appName.lowercase() }
    }

    fun captureViewBitmap(view: View): Bitmap? {
        val w = view.width.takeIf { it > 0 } ?: return null
        val h = view.height.takeIf { it > 0 } ?: return null
        return runCatching {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
            bmp
        }.getOrNull()
    }
}
