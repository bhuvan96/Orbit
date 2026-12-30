package com.orbit.launcher.apps

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserManager
import android.util.LruCache
import android.widget.ImageView
import com.orbit.launcher.R
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.IconShape
import com.orbit.launcher.core.OrbitLog
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Active global rendering configuration for [IconPipeline].
 */
data class IconRenderStyle(
    val shape: IconShape = IconShape.SQUIRCLE,
    val themedIcons: Boolean = false,
    val autoMonochrome: Boolean = false,
    val paletteHash: Int = 0,
    val plateColor: Int = 0xFF1F2B3D.toInt(),
    val glyphColor: Int = 0xFFD8E6FF.toInt()
) {
    val effectivePaletteHash: Int
        get() = if (themedIcons) paletteHash else 0

    companion object {
        fun from(prefs: OrbitPrefs, palette: OrbitPalette): IconRenderStyle = IconRenderStyle(
            shape = prefs.iconShape,
            themedIcons = prefs.themedIcons,
            autoMonochrome = prefs.autoMonochrome,
            paletteHash = palette.paletteHash,
            plateColor = palette.primaryContainer,
            glyphColor = palette.onPrimaryContainer
        )
    }
}

/**
 * Cache key uniquely identifying a rendered icon bitmap across shape, Material You theming,
 * auto-monochrome synthesis, and live wallpaper palette changes.
 */
data class IconCacheKey(
    val storageKey: String,
    val packageName: String,
    val sizePx: Int,
    val paused: Boolean,
    val shape: IconShape,
    val themedIcons: Boolean,
    val autoMonochrome: Boolean,
    val paletteHash: Int
)

/**
 * Two-lane priority off-UI-thread icon renderer with bounded LruCache,
 * Material 3 Expressive icon shape masks, and Universal Auto-Monochrome Material You icons.
 */
class IconPipeline(
    private val context: Context,
    private val activityInfoLookup: ((AppKey) -> LauncherActivityInfo?)? = null
) {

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
    private val userManager = context.getSystemService(UserManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val seqGen = AtomicLong(0L)

    @Volatile
    private var activeStyle: IconRenderStyle = IconRenderStyle()

    private val workerCount = if (Runtime.getRuntime().availableProcessors() >= 4) 2 else 1

    private val executor = ThreadPoolExecutor(
        workerCount,
        workerCount,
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

    private val cache = object : LruCache<IconCacheKey, Bitmap>(maxCacheBytes) {
        override fun sizeOf(key: IconCacheKey, value: Bitmap): Int = value.allocationByteCount
    }

    private val silhouetteCache = object : LruCache<String, IntArray>(2 * 1024 * 1024) {
        override fun sizeOf(key: String, value: IntArray): Int = (value.size * 4).coerceAtLeast(1)
    }

    private val inFlightCallbacks = ConcurrentHashMap<IconCacheKey, MutableList<(Bitmap) -> Unit>>()

    private val placeholderBitmaps = ConcurrentHashMap<IconShape, Bitmap>()

    private fun placeholderBitmapFor(shape: IconShape): Bitmap =
        placeholderBitmaps.getOrPut(shape) {
            val size = 64
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = 0x24808694
            }
            canvas.drawPath(ExpressiveIconShapes.getPath(shape, size), paint)
            bmp
        }

    /**
     * Updates the active icon shape, theming mode, and wallpaper palette tokens.
     * Returns true when visual styling changed so callers can rebind visible views.
     */
    fun updateStyle(style: IconRenderStyle): Boolean {
        if (activeStyle == style) return false
        val previous = activeStyle
        activeStyle = style
        // Evict stale entries when palette or shape changes to respect Android 17 memory budgets
        if (previous.shape != style.shape ||
            previous.themedIcons != style.themedIcons ||
            previous.autoMonochrome != style.autoMonochrome ||
            previous.effectivePaletteHash != style.effectivePaletteHash
        ) {
            cache.evictAll()
        }
        return true
    }

    fun currentStyle(): IconRenderStyle = activeStyle

    fun keyFor(
        entry: AppEntry,
        sizePx: Int,
        style: IconRenderStyle = activeStyle
    ): IconCacheKey = buildCacheKey(
        storageKey = entry.key.storageKey,
        packageName = entry.key.packageName,
        sizePx = sizePx,
        paused = entry.isPaused,
        style = style
    )

    fun getCached(entry: AppEntry, sizePx: Int): Bitmap? {
        return cache.get(keyFor(entry, sizePx, activeStyle))
    }

    fun bind(imageView: ImageView, entry: AppEntry, sizePx: Int) {
        val style = activeStyle
        val key = keyFor(entry, sizePx, style)
        val prevKey = imageView.getTag(R.id.orbit_icon_tag) as? IconCacheKey
        imageView.setTag(R.id.orbit_icon_tag, key)

        val cached = cache.get(key)
        if (cached != null && !cached.isRecycled) {
            imageView.setImageBitmap(cached)
            return
        }

        // Zero-flicker cache miss: preserve current image if rebinding the same app (e.g. live
        // wallpaper or shape update); otherwise show a cached matching-shape placeholder bitmap.
        if (prevKey?.storageKey != key.storageKey || imageView.drawable == null) {
            imageView.setImageBitmap(placeholderBitmapFor(style.shape))
        }

        val viewRef = WeakReference(imageView)
        var shouldDispatch = false
        val callback: (Bitmap) -> Unit = { bitmap ->
            mainHandler.post {
                val target = viewRef.get() ?: return@post
                if (target.getTag(R.id.orbit_icon_tag) == key) {
                    target.setImageBitmap(bitmap)
                }
            }
        }
        inFlightCallbacks.compute(key) { _, existing ->
            if (existing == null) {
                shouldDispatch = true
                mutableListOf(callback)
            } else {
                existing.add(callback)
                existing
            }
        }
        if (!shouldDispatch) return

        enqueue(PRIORITY_UI) {
            var bitmap: Bitmap? = null
            var waiters: List<(Bitmap) -> Unit> = emptyList()
            try {
                bitmap = cache.get(key) ?: renderIcon(entry, key.sizePx, style)?.also {
                    cache.put(key, it)
                }
            } finally {
                waiters = inFlightCallbacks.remove(key).orEmpty()
            }
            if (bitmap != null && !bitmap.isRecycled) {
                for (w in waiters) w(bitmap)
            }
        }
    }

    fun bindShortcut(
        imageView: ImageView,
        packageName: String,
        shortcutId: String,
        userSerial: Long,
        parentEntry: AppEntry?,
        sizePx: Int,
        shortcutInfo: ShortcutInfo? = null,
        showParentBadge: Boolean = true
    ) {
        val style = activeStyle
        val storageKey = "sc::$packageName/$shortcutId@$userSerial:${if (showParentBadge) 1 else 0}"
        val key = buildCacheKey(
            storageKey = storageKey,
            packageName = packageName,
            sizePx = sizePx,
            paused = parentEntry?.isPaused == true,
            style = style
        )
        val prevKey = imageView.getTag(R.id.orbit_icon_tag) as? IconCacheKey
        imageView.setTag(R.id.orbit_icon_tag, key)

        val cached = cache.get(key)
        if (cached != null && !cached.isRecycled) {
            imageView.setImageBitmap(cached)
            return
        }

        if (prevKey?.storageKey != key.storageKey || imageView.drawable == null) {
            imageView.setImageBitmap(placeholderBitmapFor(style.shape))
        }

        val viewRef = WeakReference(imageView)
        enqueue(PRIORITY_UI) {
            val bitmap = cache.get(key) ?: renderShortcutIcon(
                packageName = packageName,
                shortcutId = shortcutId,
                userSerial = userSerial,
                parentEntry = parentEntry,
                shortcutInfo = shortcutInfo,
                sizePx = key.sizePx,
                style = style,
                showParentBadge = showParentBadge
            )?.also { cache.put(key, it) }

            if (bitmap != null && !bitmap.isRecycled) {
                mainHandler.post {
                    val target = viewRef.get() ?: return@post
                    if (target.getTag(R.id.orbit_icon_tag) == key) {
                        target.setImageBitmap(bitmap)
                    }
                }
            }
        }
    }

    fun loadSyncForDrawable(entry: AppEntry, sizePx: Int): Bitmap? {
        val style = activeStyle
        val key = keyFor(entry, sizePx, style)
        return cache.get(key) ?: renderIcon(entry, key.sizePx, style)?.also {
            cache.put(key, it)
        }
    }

    fun loadFolderIconsAsync(
        entries: List<AppEntry?>,
        sizePx: Int,
        onLoaded: (List<Bitmap?>) -> Unit
    ) {
        val style = activeStyle
        enqueue(PRIORITY_UI) {
            val bitmaps = entries.map { entry ->
                if (entry == null) {
                    null
                } else {
                    val key = keyFor(entry, sizePx, style)
                    cache.get(key) ?: renderIcon(entry, key.sizePx, style)?.also { cache.put(key, it) }
                }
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
        val silKeys = silhouetteCache.snapshot().keys
        for (key in silKeys) {
            val pkg = key.substringBefore('/')
            if (pkg in packages) {
                silhouetteCache.remove(key)
            }
        }
    }

    fun clearCache() {
        cache.evictAll()
        silhouetteCache.evictAll()
    }

    @Suppress("DEPRECATION")
    fun trimMemory(level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                cache.evictAll()
                silhouetteCache.evictAll()
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
                level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                cache.trimToSize(maxCacheBytes / 2)
                silhouetteCache.trimToSize(1024 * 1024)
            }
        }
    }

    fun prewarm(entries: List<AppEntry>, sizePx: Int) {
        if (entries.isEmpty()) return
        val style = activeStyle
        // Enqueue per-item low-priority tasks so visible UI bind() requests always preempt prewarming.
        for (entry in entries) {
            val key = keyFor(entry, sizePx, style)
            if (cache.get(key) != null) continue
            enqueue(PRIORITY_PREWARM) {
                if (cache.get(key) == null && activeStyle == style) {
                    renderIcon(entry, key.sizePx, style)?.let { cache.put(key, it) }
                }
            }
        }
    }

    private fun enqueue(priority: Int, action: () -> Unit) {
        executor.execute(PriorityTask(priority, seqGen.incrementAndGet(), action))
    }

    private fun renderIcon(entry: AppEntry, sizePx: Int, style: IconRenderStyle): Bitmap? {
        val safeSize = sizePx.coerceIn(48, 256)
        val rawDrawable = resolveRawDrawable(entry) ?: return null

        val themedBitmap = if (style.themedIcons) {
            renderThemedOrNull(rawDrawable, safeSize, style, entry.key.storageKey)
        } else {
            null
        }

        val shaped = themedBitmap ?: renderFullColorShaped(rawDrawable, safeSize, style.shape)

        val finalBitmap = if (entry.profile != ProfileKind.PERSONAL) {
            val user = entry.user ?: Process.myUserHandle()
            val badged = runCatching {
                context.packageManager.getUserBadgedIcon(BitmapDrawable(context.resources, shaped), user)
            }.getOrNull()
            if (badged != null) {
                val badgedOut = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
                val bc = Canvas(badgedOut)
                badged.setBounds(0, 0, safeSize, safeSize)
                badged.draw(bc)
                shaped.recycle()
                badgedOut
            } else shaped
        } else shaped

        return applyPausedIfNeeded(finalBitmap, entry.isPaused)
    }

    private fun renderFullColorShaped(
        rawDrawable: Drawable,
        safeSize: Int,
        shape: IconShape
    ): Bitmap {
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
            // Legacy / OEM pre-masked icons often carry oversized transparent margins; render at working
            // size and normalize visible alpha bounds so they match adaptive icon visual weight.
            val copy = rawDrawable.constantState?.newDrawable(context.resources)?.mutate() ?: rawDrawable.mutate()
            val probe = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
            val probeCanvas = Canvas(probe)
            copy.setBounds(0, 0, safeSize, safeSize)
            copy.draw(probeCanvas)
            val normBounds = findVisibleAlphaBounds(probe)
            val contentW = normBounds.width()
            val contentH = normBounds.height()
            val maxDim = maxOf(contentW, contentH)
            if (maxDim > 0 && maxDim < (safeSize * 0.84f).roundToInt()) {
                val targetSpan = (safeSize * 0.88f)
                val scale = (targetSpan / maxDim.toFloat()).coerceIn(1f, 1.45f)
                val dstW = contentW * scale
                val dstH = contentH * scale
                val left = (safeSize - dstW) * 0.5f
                val top = (safeSize - dstH) * 0.5f
                val dst = RectF(left, top, left + dstW, top + dstH)
                rawCanvas.drawBitmap(probe, normBounds, dst, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            } else {
                rawCanvas.drawBitmap(probe, 0f, 0f, null)
            }
            probe.recycle()
        }

        val out = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(rawBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        canvas.drawPath(ExpressiveIconShapes.getPath(shape, safeSize), shaderPaint)
        rawBmp.recycle()
        return out
    }

    private fun findVisibleAlphaBounds(bitmap: Bitmap): Rect {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                val alpha = (pixels[rowOff + x] ushr 24) and 0xFF
                if (alpha > 20) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        return if (maxX < minX || maxY < minY) Rect(0, 0, w, h) else Rect(minX, minY, maxX + 1, maxY + 1)
    }

    private fun renderThemedOrNull(
        rawDrawable: Drawable,
        safeSize: Int,
        style: IconRenderStyle,
        silhouetteKey: String? = null
    ): Bitmap? {
        // Path 1: Native Android 13+ AdaptiveIconDrawable <monochrome> layer
        if (rawDrawable is AdaptiveIconDrawable) {
            val mono = rawDrawable.monochrome
            if (mono != null) {
                return renderNativeMonochrome(mono, safeSize, style)
            }
        }

        // Path 2: Universal Auto-Monochrome silhouette synthesis (Android 16 QPR2 / 17 parity)
        if (!style.autoMonochrome) return null
        return renderAutoMonochrome(rawDrawable, safeSize, style, silhouetteKey)
    }

    private fun renderNativeMonochrome(
        monochromeDrawable: Drawable,
        safeSize: Int,
        style: IconRenderStyle
    ): Bitmap {
        val out = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val shapePath = ExpressiveIconShapes.getPath(style.shape, safeSize)

        val platePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.FILL
            color = style.plateColor
        }
        canvas.drawPath(shapePath, platePaint)

        val copy = monochromeDrawable.constantState?.newDrawable(context.resources)?.mutate()
            ?: monochromeDrawable.mutate()
        copy.colorFilter = PorterDuffColorFilter(style.glyphColor, PorterDuff.Mode.SRC_IN)
        val pad = (safeSize * 0.25f).roundToInt()

        canvas.save()
        canvas.clipPath(shapePath)
        copy.setBounds(-pad, -pad, safeSize + pad, safeSize + pad)
        copy.draw(canvas)
        canvas.restore()
        return out
    }

    private fun renderAutoMonochrome(
        rawDrawable: Drawable,
        safeSize: Int,
        style: IconRenderStyle,
        silhouetteKey: String? = null
    ): Bitmap {
        // Sample at a compact working resolution (max 96px) for fast off-UI-thread extraction
        val sampleSize = safeSize.coerceAtMost(96)
        val isAdaptiveFgOnly = rawDrawable is AdaptiveIconDrawable && rawDrawable.foreground != null
        val silCacheKey = silhouetteKey?.let { "$it|$isAdaptiveFgOnly|$sampleSize" }
        val alphaMask = silCacheKey?.let { silhouetteCache.get(it) } ?: run {
            val scratch = Bitmap.createBitmap(sampleSize, sampleSize, Bitmap.Config.ARGB_8888)
            val sc = Canvas(scratch)
            if (isAdaptiveFgOnly) {
                val fg = (rawDrawable as AdaptiveIconDrawable).foreground!!
                val copyFg = fg.constantState?.newDrawable(context.resources)?.mutate() ?: fg.mutate()
                val pad = (sampleSize * 0.22f).roundToInt()
                copyFg.setBounds(-pad, -pad, sampleSize + pad, sampleSize + pad)
                copyFg.draw(sc)
            } else {
                val copy = rawDrawable.constantState?.newDrawable(context.resources)?.mutate() ?: rawDrawable.mutate()
                copy.setBounds(0, 0, sampleSize, sampleSize)
                copy.draw(sc)
            }

            val pixels = IntArray(sampleSize * sampleSize)
            scratch.getPixels(pixels, 0, sampleSize, 0, 0, sampleSize, sampleSize)
            scratch.recycle()

            AutoMonochromeEngine.extractSilhouetteAlpha(pixels, sampleSize, sampleSize).also { mask ->
                if (silCacheKey != null) silhouetteCache.put(silCacheKey, mask)
            }
        }
        val tintedPixels = AutoMonochromeEngine.tintMask(alphaMask, style.glyphColor)
        val glyphBmp = Bitmap.createBitmap(tintedPixels, sampleSize, sampleSize, Bitmap.Config.ARGB_8888)

        val out = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val shapePath = ExpressiveIconShapes.getPath(style.shape, safeSize)

        val platePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.FILL
            color = style.plateColor
        }
        canvas.drawPath(shapePath, platePaint)

        // Adaptive foregrounds already contain safe-zone padding; legacy icons get a clean 16% inset
        val inset = if (isAdaptiveFgOnly) {
            (safeSize * 0.04f).roundToInt()
        } else {
            (safeSize * 0.16f).roundToInt()
        }
        val dstRect = Rect(inset, inset, safeSize - inset, safeSize - inset)
        val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        canvas.save()
        canvas.clipPath(shapePath)
        canvas.drawBitmap(glyphBmp, null, dstRect, drawPaint)
        canvas.restore()
        glyphBmp.recycle()

        return out
    }

    private fun renderShortcutIcon(
        packageName: String,
        shortcutId: String,
        userSerial: Long,
        parentEntry: AppEntry?,
        shortcutInfo: ShortcutInfo?,
        sizePx: Int,
        style: IconRenderStyle,
        showParentBadge: Boolean
    ): Bitmap? {
        val safeSize = sizePx.coerceIn(48, 256)
        val la = launcherApps
        val resolvedInfo = shortcutInfo ?: runCatching {
            if (la == null || !la.hasShortcutHostPermission()) return@runCatching null
            val user = if (userSerial > 0L) {
                userManager?.getUserForSerialNumber(userSerial) ?: Process.myUserHandle()
            } else {
                Process.myUserHandle()
            }
            val sq = LauncherApps.ShortcutQuery()
                .setPackage(packageName)
                .setShortcutIds(listOf(shortcutId))
                .setQueryFlags(
                    LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED or
                        LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                        LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST
                )
            la.getShortcuts(sq, user)?.firstOrNull()
        }.getOrNull()

        val rawDrawable = resolvedInfo?.let { info ->
            runCatching {
                la?.getShortcutIconDrawable(info, context.resources.displayMetrics.densityDpi)
            }.getOrNull()
        } ?: parentEntry?.let { resolveRawDrawable(it) }
            ?: runCatching { context.packageManager.getApplicationIcon(packageName) }.getOrNull()
            ?: return null

        val scSilKey = "$packageName/sc::$shortcutId@$userSerial"
        val themed = if (style.themedIcons) renderThemedOrNull(rawDrawable, safeSize, style, scSilKey) else null
        val base = themed ?: renderFullColorShaped(rawDrawable, safeSize, style.shape)

        if (!showParentBadge || parentEntry == null) {
            return applyPausedIfNeeded(base, parentEntry?.isPaused == true)
        }

        // Composite a crisp circular parent-app corner badge in bottom-right
        val badgeSize = (safeSize * 0.38f).roundToInt().coerceAtLeast(18)
        val parentKey = keyFor(parentEntry, badgeSize, style)
        val parentBmp = cache.get(parentKey) ?: renderIcon(parentEntry, badgeSize, style)?.also {
            cache.put(parentKey, it)
        }
        if (parentBmp == null || parentBmp.isRecycled) {
            return applyPausedIfNeeded(base, parentEntry.isPaused)
        }

        val out = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(base, 0f, 0f, bmpPaint)
        base.recycle()

        val ringPad = (safeSize * 0.03f).coerceAtLeast(2f)
        val cx = safeSize - badgeSize * 0.5f - ringPad * 0.5f
        val cy = safeSize - badgeSize * 0.5f - ringPad * 0.5f
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (style.themedIcons) style.plateColor else Color.WHITE
            alpha = 235
        }
        canvas.drawCircle(cx, cy, badgeSize * 0.5f + ringPad, ringPaint)

        val dst = RectF(
            cx - badgeSize * 0.5f,
            cy - badgeSize * 0.5f,
            cx + badgeSize * 0.5f,
            cy + badgeSize * 0.5f
        )
        canvas.drawBitmap(parentBmp, null, dst, bmpPaint)
        return applyPausedIfNeeded(out, parentEntry.isPaused)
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
            ?: OrbitLog.runLogged("IconPipeline", "getActivityIcon") {
                context.packageManager.getActivityIcon(entry.componentName)
            }.getOrNull()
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

    companion object {
        private const val PRIORITY_UI = 0
        private const val PRIORITY_PREWARM = 1

        private fun bucketSizePx(sizePx: Int): Int = when {
            sizePx <= 64 -> 64
            sizePx <= 112 -> 112
            sizePx <= 176 -> 176
            else -> 256
        }

        fun buildCacheKey(
            storageKey: String,
            packageName: String,
            sizePx: Int,
            paused: Boolean,
            style: IconRenderStyle
        ): IconCacheKey = IconCacheKey(
            storageKey = storageKey,
            packageName = packageName,
            sizePx = bucketSizePx(sizePx),
            paused = paused,
            shape = style.shape,
            themedIcons = style.themedIcons,
            autoMonochrome = style.autoMonochrome,
            paletteHash = style.effectivePaletteHash
        )
    }
}
