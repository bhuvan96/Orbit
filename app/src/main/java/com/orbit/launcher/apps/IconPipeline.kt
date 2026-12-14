package com.orbit.launcher.apps

import android.content.Context
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.LruCache
import android.widget.ImageView
import com.orbit.launcher.R
import com.orbit.launcher.core.AppKey
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Two-lane priority off-UI-thread icon renderer with bounded LruCache.
 *
 * Improvements for 120Hz fluidity:
 * - Visible UI icon binds ([PRIORITY_UI]) always preempt background [prewarm] tasks.
 * - Zero blank-flash on cache miss: keeps existing bitmap when rebinding the same app,
 *   or displays a subtle reused squircle placeholder when recycling a view to a different app.
 * - Reuses cached [LauncherActivityInfo] from [AppCatalog] to avoid per-icon IPC.
 * - Supports targeted package invalidation when apps update or change icons.
 */
class IconPipeline(
    private val context: Context,
    private val activityInfoLookup: ((AppKey) -> LauncherActivityInfo?)? = null
) {

    private data class IconKey(
        val storageKey: String,
        val packageName: String,
        val sizePx: Int,
        val paused: Boolean
    )

    private class PriorityTask(
        val priority: Int,
        val seq: Long,
        private val action: () -> Unit
    ) : Runnable, Comparable<PriorityTask> {
        override fun run() = action()

        override fun compareTo(other: PriorityTask): Int {
            val p = priority.compareTo(other.priority)
            return if (p != 0) p else seq.compareTo(other.seq)
        }
    }

    private val launcherApps = context.getSystemService(LauncherApps::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val seqGen = AtomicLong(0L)

    private val executor = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        PriorityBlockingQueue()
    ) { runnable ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            runnable.run()
        }, "OrbitIconThread").apply { isDaemon = true }
    }

    private val maxCacheBytes = min(
        16 * 1024 * 1024,
        (Runtime.getRuntime().maxMemory() / 12L).toInt()
    )

    private val cache = object : LruCache<IconKey, Bitmap>(maxCacheBytes) {
        override fun sizeOf(key: IconKey, value: Bitmap): Int = value.allocationByteCount
    }

    private val placeholderDrawable: GradientDrawable by lazy {
        val density = context.resources.displayMetrics.density
        GradientDrawable().apply {
            cornerRadius = 16f * density
            setColor(0x22808694)
        }
    }

    private fun keyFor(entry: AppEntry, sizePx: Int): IconKey = IconKey(
        storageKey = entry.key.storageKey,
        packageName = entry.key.packageName,
        sizePx = sizePx,
        paused = entry.isPaused
    )

    fun getCached(entry: AppEntry, sizePx: Int): Bitmap? {
        return cache.get(keyFor(entry, sizePx))
    }

    fun bind(imageView: ImageView, entry: AppEntry, sizePx: Int) {
        val key = keyFor(entry, sizePx)
        val prevKey = imageView.getTag(R.id.orbit_icon_tag) as? IconKey
        imageView.setTag(R.id.orbit_icon_tag, key)

        val cached = cache.get(key)
        if (cached != null && !cached.isRecycled) {
            imageView.setImageBitmap(cached)
            return
        }

        // Zero-flicker cache miss: preserve current image if rebinding the same app;
        // otherwise show a subtle placeholder so recycled tiles never show a stale neighbor icon.
        if (prevKey?.storageKey != key.storageKey || imageView.drawable == null) {
            imageView.setImageDrawable(placeholderDrawable)
        }

        enqueue(PRIORITY_UI) {
            val bitmap = cache.get(key) ?: renderIcon(entry, sizePx)?.also {
                cache.put(key, it)
            }
            if (bitmap != null && !bitmap.isRecycled) {
                mainHandler.post {
                    if (imageView.getTag(R.id.orbit_icon_tag) == key) {
                        imageView.setImageBitmap(bitmap)
                    }
                }
            }
        }
    }

    fun loadSyncForDrawable(entry: AppEntry, sizePx: Int): Bitmap? {
        val key = keyFor(entry, sizePx)
        return cache.get(key) ?: renderIcon(entry, sizePx)?.also {
            cache.put(key, it)
        }
    }

    fun loadFolderIconsAsync(
        entries: List<AppEntry?>,
        sizePx: Int,
        onLoaded: (List<Bitmap?>) -> Unit
    ) {
        enqueue(PRIORITY_UI) {
            val bitmaps = entries.map { entry ->
                if (entry == null) null else loadSyncForDrawable(entry, sizePx)
            }
            mainHandler.post { onLoaded(bitmaps) }
        }
    }

    fun invalidatePackages(packages: Set<String>) {
        if (packages.isEmpty()) return
        val snapshotKeys = cache.snapshot().keys
        for (key in snapshotKeys) {
            if (key.packageName in packages) {
                cache.remove(key)
            }
        }
    }

    fun clearCache() {
        cache.evictAll()
    }

    fun prewarm(entries: List<AppEntry>, sizePx: Int) {
        if (entries.isEmpty()) return
        // Enqueue per-item low-priority tasks so visible UI bind() requests always preempt prewarming.
        for (entry in entries) {
            val key = keyFor(entry, sizePx)
            if (cache.get(key) != null) continue
            enqueue(PRIORITY_PREWARM) {
                if (cache.get(key) == null) {
                    renderIcon(entry, sizePx)?.let { cache.put(key, it) }
                }
            }
        }
    }

    private fun enqueue(priority: Int, action: () -> Unit) {
        executor.execute(PriorityTask(priority, seqGen.incrementAndGet(), action))
    }

    private fun renderIcon(entry: AppEntry, sizePx: Int): Bitmap? {
        val safeSize = sizePx.coerceIn(48, 256)
        val rawDrawable = resolveRawDrawable(entry) ?: return null

        val rawBmp = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val rawCanvas = Canvas(rawBmp)
        if (rawDrawable is AdaptiveIconDrawable) {
            val pad = (safeSize * 0.25f).roundToInt()
            rawDrawable.background?.let { bg ->
                val copyBg = bg.constantState?.newDrawable(context.resources)?.mutate() ?: bg.mutate()
                copyBg.setBounds(-pad, -pad, safeSize + pad, safeSize + pad)
                copyBg.draw(rawCanvas)
            }
            rawDrawable.foreground?.let { fg ->
                val copyFg = fg.constantState?.newDrawable(context.resources)?.mutate() ?: fg.mutate()
                copyFg.setBounds(-pad, -pad, safeSize + pad, safeSize + pad)
                copyFg.draw(rawCanvas)
            }
        } else {
            val copy = rawDrawable.constantState?.newDrawable(context.resources)?.mutate() ?: rawDrawable.mutate()
            copy.setBounds(0, 0, safeSize, safeSize)
            copy.draw(rawCanvas)
        }

        val out = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val radius = safeSize * PIXEL_CORNER_RADIUS_FRACTION
        val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(rawBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(
            RectF(0f, 0f, safeSize.toFloat(), safeSize.toFloat()),
            radius,
            radius,
            shaderPaint
        )
        rawBmp.recycle()

        val finalBitmap = if (entry.profile != ProfileKind.PERSONAL) {
            val user = entry.user ?: Process.myUserHandle()
            val badged = runCatching {
                context.packageManager.getUserBadgedIcon(BitmapDrawable(context.resources, out), user)
            }.getOrNull()
            if (badged != null) {
                val badgedOut = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
                val bc = Canvas(badgedOut)
                badged.setBounds(0, 0, safeSize, safeSize)
                badged.draw(bc)
                out.recycle()
                badgedOut
            } else out
        } else out

        return applyPausedIfNeeded(finalBitmap, entry.isPaused)
    }

    private fun resolveRawDrawable(entry: AppEntry): Drawable? {
        val cachedInfo = activityInfoLookup?.invoke(entry.key)
        val activityInfo = cachedInfo ?: runCatching {
            val la = launcherApps ?: return@runCatching null
            val user = entry.user ?: Process.myUserHandle()
            la.getActivityList(entry.key.packageName, user)
                .firstOrNull { it.componentName == entry.componentName }
        }.getOrNull()
        return activityInfo?.getIcon(context.resources.displayMetrics.densityDpi)
            ?: runCatching { context.packageManager.getActivityIcon(entry.componentName) }.getOrNull()
    }

    private fun applyPausedIfNeeded(bitmap: Bitmap, paused: Boolean): Bitmap {
        if (!paused) return bitmap
        val dimmed = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            alpha = 140
            colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
        }
        Canvas(dimmed).drawBitmap(bitmap, 0f, 0f, paint)
        bitmap.recycle()
        return dimmed
    }

    private companion object {
        const val PRIORITY_UI = 0
        const val PRIORITY_PREWARM = 1
        const val PIXEL_CORNER_RADIUS_FRACTION = 0.315f
    }
}
