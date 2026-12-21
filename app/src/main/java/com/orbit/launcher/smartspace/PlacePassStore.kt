package com.orbit.launcher.smartspace

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Local private storage for offline Instant Place Card passes (e.g., QR screenshots,
 * membership cards, event tickets). Downscales images before writing to keep disk & RAM tiny.
 */
object PlacePassStore {

    private const val DIR_NAME = "place_passes"
    private const val MAX_STORED_PX = 1440

    private fun passDir(context: Context): File =
        File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }

    private fun sanitizeCardId(cardId: String): String =
        cardId.replace(Regex("[^A-Za-z0-9_-]"), "").take(48).ifEmpty { "pass" }

    fun savePassImageFromUri(context: Context, cardId: String, sourceUri: Uri): String? {
        val resolver = context.applicationContext.contentResolver
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(sourceUri)?.use { input ->
                BitmapFactory.decodeStream(input, null, bounds)
            } ?: return null
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0) return null

            var sample = 1
            while (max(w, h) / sample > MAX_STORED_PX * 2) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = resolver.openInputStream(sourceUri)?.use { input ->
                BitmapFactory.decodeStream(input, null, decodeOpts)
            } ?: return null

            val exifDeg = runCatching {
                resolver.openInputStream(sourceUri)?.use { input ->
                    when (ExifInterface(input).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                } ?: 0f
            }.getOrDefault(0f)

            val rotated = if (exifDeg != 0f) {
                val matrix = Matrix().apply { postRotate(exifDeg) }
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also {
                    if (it !== decoded && !decoded.isRecycled) decoded.recycle()
                }
            } else {
                decoded
            }

            val finalBitmap = resizeDownToMaxPx(rotated)
            try {
                writePassJpeg(context, cardId, finalBitmap)
            } finally {
                if (!finalBitmap.isRecycled) finalBitmap.recycle()
            }
        }.getOrNull()
    }

    fun savePassBitmap(context: Context, cardId: String, sourceBitmap: Bitmap): String? {
        if (sourceBitmap.isRecycled || sourceBitmap.width <= 0 || sourceBitmap.height <= 0) return null
        return runCatching {
            val scaled = if (max(sourceBitmap.width, sourceBitmap.height) > MAX_STORED_PX) {
                val scale = MAX_STORED_PX.toFloat() / max(sourceBitmap.width, sourceBitmap.height).toFloat()
                val dstW = (sourceBitmap.width * scale).roundToInt().coerceAtLeast(1)
                val dstH = (sourceBitmap.height * scale).roundToInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(sourceBitmap, dstW, dstH, true)
            } else {
                sourceBitmap
            }
            try {
                writePassJpeg(context, cardId, scaled)
            } finally {
                if (scaled !== sourceBitmap && !scaled.isRecycled) {
                    scaled.recycle()
                }
            }
        }.getOrNull()
    }

    private fun resizeDownToMaxPx(source: Bitmap): Bitmap {
        if (max(source.width, source.height) <= MAX_STORED_PX) return source
        val scale = MAX_STORED_PX.toFloat() / max(source.width, source.height).toFloat()
        val dstW = (source.width * scale).roundToInt().coerceAtLeast(1)
        val dstH = (source.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, dstW, dstH, true).also {
            if (it !== source && !source.isRecycled) source.recycle()
        }
    }

    private fun writePassJpeg(context: Context, cardId: String, bitmap: Bitmap): String? {
        val fileName = "pass_${sanitizeCardId(cardId)}.jpg"
        val dest = File(passDir(context), fileName)
        FileOutputStream(dest).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        return if (dest.exists() && dest.length() > 0L) fileName else null
    }

    fun loadPassBitmap(context: Context, fileName: String?, maxPx: Int = 1200): Bitmap? {
        if (fileName.isNullOrBlank()) return null
        val safeName = File(fileName).name
        val file = File(passDir(context), safeName)
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0) return null
            var sample = 1
            while (max(w, h) / sample > maxPx * 2) {
                sample *= 2
            }
            BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        }.getOrNull()
    }

    fun deletePassImage(context: Context, fileName: String?) {
        if (fileName.isNullOrBlank()) return
        val file = File(passDir(context), File(fileName).name)
        if (file.exists()) {
            file.delete()
        }
    }
}
