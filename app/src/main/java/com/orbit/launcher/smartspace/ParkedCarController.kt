package com.orbit.launcher.smartspace

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.orbit.launcher.LauncherActivity
import com.orbit.launcher.R
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.ParkedCarSession
import java.io.File
import kotlin.math.max

/**
 * Pure Kotlin policy & formatting helpers for Orbit's Zero-GPS Smart Parked Car Card.
 */
object ParkedCarPolicy {

    private val CAR_KEYWORDS = arrayOf(
        "tucson",
        "hyundai",
        "mycar",
        "carplay",
        "android auto",
        "uconnect",
        "ford sync",
        "honda",
        "toyota",
        "mazda",
        "subaru",
        "kia",
        "bmw",
        "audi",
        "mercedes",
        "tesla",
        "volvo",
        "chevrolet",
        "nissan",
        "lexus",
        "acura",
        "volkswagen",
        "vw ",
        "car audio",
        "car bt",
        "handsfree"
    )

    fun matchesCarDevice(
        deviceName: String?,
        configuredFilter: String,
        isCarAudioClass: Boolean = false
    ): Boolean {
        val filter = configuredFilter.trim()
        if (filter.isNotEmpty()) {
            return deviceName?.contains(filter, ignoreCase = true) == true
        }
        if (isCarAudioClass) return true
        val lower = deviceName?.trim()?.lowercase().orEmpty()
        if (lower.isEmpty()) return false
        return CAR_KEYWORDS.any { keyword -> lower.contains(keyword) }
    }

    fun formatParkedElapsed(parkedAtMs: Long, nowMs: Long): String {
        val elapsedMs = (nowMs - parkedAtMs).coerceAtLeast(0L)
        val totalMins = (elapsedMs / 60_000L).toInt()
        if (totalMins < 1) return "Just parked"
        if (totalMins < 60) return "${totalMins}m ago"
        val hours = totalMins / 60
        val remMins = totalMins % 60
        return if (remMins == 0) "${hours}h ago" else "${hours}h ${remMins}m ago"
    }

    fun formatMeterRemaining(meterEndsAtMs: Long, nowMs: Long): String? {
        if (meterEndsAtMs <= 0L) return null
        val remMs = meterEndsAtMs - nowMs
        if (remMs <= 0L) return "Meter expired!"
        val totalMins = ((remMs + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
        return if (totalMins < 60) {
            "Meter: ${totalMins}m left"
        } else {
            val h = totalMins / 60
            val m = totalMins % 60
            if (m == 0) "Meter: ${h}h left" else "Meter: ${h}h ${m}m left"
        }
    }

    fun isMeterUrgent(meterEndsAtMs: Long, nowMs: Long): Boolean {
        if (meterEndsAtMs <= 0L) return false
        return (meterEndsAtMs - nowMs) <= 10L * 60_000L
    }
}

/**
 * Event-driven, Zero-GPS Smart Parked Car detector.
 *
 * Battery & privacy guarantees:
 * - Zero GPS, zero location permissions, zero background polling.
 * - Registers its Bluetooth ACL broadcast receiver ONLY when enabled + BLUETOOTH_CONNECT granted.
 * - Automatically clears parked state & pillar photos the moment the paired car reconnects.
 */
class ParkedCarController(
    context: Context,
    private val store: OrbitStore
) {
    private val appContext = context.applicationContext
    private val bluetoothAdapter: BluetoothAdapter? =
        appContext.getSystemService(BluetoothManager::class.java)?.adapter

    @Volatile
    private var receiverRegistered = false

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action != BluetoothDevice.ACTION_ACL_DISCONNECTED &&
                action != BluetoothDevice.ACTION_ACL_CONNECTED
            ) {
                return
            }
            val prefs = store.prefs.value
            if (!prefs.parkedCarEnabled || !hasBluetoothPermission()) return
            val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                ?: return
            val rawName = try {
                device.name
            } catch (_: SecurityException) {
                null
            }
            val cleanName = AudioDeviceNameFormatter.clean(rawName.orEmpty()).ifBlank { rawName.orEmpty() }
            val isCarClass = try {
                device.bluetoothClass?.deviceClass == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO
            } catch (_: SecurityException) {
                false
            }

            if (!ParkedCarPolicy.matchesCarDevice(rawName ?: cleanName, prefs.parkedCarDeviceName, isCarClass)) {
                return
            }

            when (action) {
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    recordCarParked(cleanName.ifBlank { "My Car" })
                }
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    if (store.parkedCar.value != null) {
                        clearParkedSession()
                    }
                }
            }
        }
    }

    fun syncRegistration() {
        val shouldWatch = store.prefs.value.parkedCarEnabled &&
            hasBluetoothPermission()
        synchronized(this) {
            if (shouldWatch && !receiverRegistered) {
                val filter = IntentFilter().apply {
                    addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
                    addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                }
                runCatching {
                    ContextCompat.registerReceiver(
                        appContext,
                        btReceiver,
                        filter,
                        ContextCompat.RECEIVER_EXPORTED
                    )
                    receiverRegistered = true
                }
            } else if (!shouldWatch && receiverRegistered) {
                runCatching { appContext.unregisterReceiver(btReceiver) }
                receiverRegistered = false
            }
        }
    }

    private val cleanupHandler = Handler(Looper.getMainLooper())
    private var pendingPhotoCleanupRunnable: Runnable? = null

    fun recordCarParked(deviceName: String, nowMs: Long = System.currentTimeMillis()) {
        val cleanDevice = deviceName.trim().ifBlank { "My Car" }.take(80)
        val existing = store.parkedCar.value
        if (existing != null &&
            existing.deviceName.equals(cleanDevice, ignoreCase = true) &&
            (nowMs - existing.parkedAtMs) in 0L..90_000L
        ) {
            return
        }
        cancelPendingPhotoCleanup()
        cancelMeterAlarm()
        dismissMeterNotification()
        deleteAllPhotos()
        store.setParkedCar(
            ParkedCarSession(
                parkedAtMs = nowMs,
                deviceName = cleanDevice
            )
        )
    }

    fun updateNote(note: String) {
        val clean = note.trim().take(120)
        store.updateParkedCar { current ->
            current?.copy(note = clean)
        }
    }

    fun createPendingPhotoTarget(): Pair<String, Uri>? {
        val dir = photoDir()
        val fileName = "pillar_${System.currentTimeMillis()}.jpg"
        val file = File(dir, fileName)
        val uri = runCatching {
            FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
        }.getOrNull() ?: return null
        return fileName to uri
    }

    fun attachPhoto(fileName: String) {
        cancelPendingPhotoCleanup()
        val safeName = File(fileName).name
        val dir = photoDir()
        val file = File(dir, safeName)
        if (!file.exists() || file.length() <= 0L) {
            file.delete()
            return
        }
        dir.listFiles()?.forEach { f ->
            if (f.name != safeName) f.delete()
        }
        store.updateParkedCar { current ->
            current?.copy(photoFileName = safeName)
        }
    }

    fun removePhoto() {
        deleteAllPhotos()
        store.updateParkedCar { current ->
            current?.copy(photoFileName = null)
        }
    }

    fun loadPhotoBitmap(fileName: String?, maxPx: Int = 720): Bitmap? {
        if (fileName.isNullOrBlank()) return null
        val file = File(photoDir(), File(fileName).name)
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
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val raw = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null
            val rotated = applyExifRotation(file, raw)
            if (rotated !== raw) raw.recycle()
            rotated
        }.getOrNull()
    }

    fun startMeterTimer(minutes: Int, nowMs: Long = System.currentTimeMillis()) {
        if (minutes <= 0) return
        val endsAtMs = nowMs + minutes * 60_000L
        store.updateParkedCar { current ->
            current?.copy(meterEndsAtMs = endsAtMs)
        }
        scheduleMeterAlarm(endsAtMs, endsAtMs - nowMs)
        dismissMeterNotification()
    }

    fun cancelMeterTimer() {
        cancelMeterAlarm()
        dismissMeterNotification()
        store.updateParkedCar { current ->
            current?.copy(meterEndsAtMs = 0L)
        }
    }

    fun clearParkedSession(deletePhotos: Boolean = true) {
        cancelPendingPhotoCleanup()
        cancelMeterAlarm()
        dismissMeterNotification()
        if (deletePhotos) {
            deleteAllPhotos()
        }
        store.setParkedCar(null)
    }

    /**
     * Restores a previously cleared parked car session (e.g. from the 5s Smart Check-In Undo bar)
     * and cancels any pending deferred photo deletion so pillar photos remain intact.
     */
    fun restoreParkedSession(session: ParkedCarSession) {
        cancelPendingPhotoCleanup()
        store.setParkedCar(session)
        val remMs = session.meterEndsAtMs - System.currentTimeMillis()
        if (remMs > 60_000L) {
            val mins = ((remMs + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
            startMeterTimer(mins)
        }
    }

    /**
     * Schedules deferred deletion of parked car photos after an Undo window expires.
     * Automatically aborts if a parked session has been restored or a new park started.
     */
    fun scheduleDeferredPhotoCleanup(delayMs: Long = 5_000L) {
        cancelPendingPhotoCleanup()
        val runnable = Runnable {
            pendingPhotoCleanupRunnable = null
            if (store.parkedCar.value == null) {
                deleteAllPhotos()
            }
        }
        pendingPhotoCleanupRunnable = runnable
        cleanupHandler.postDelayed(runnable, delayMs.coerceAtLeast(0L))
    }

    /**
     * Flushes any pending deferred photo cleanup immediately (e.g. on Activity onStop) or
     * cleans up orphaned photo files on startup when no parked session is active.
     */
    fun flushDeferredPhotoCleanupIfCleared() {
        val hadPending = pendingPhotoCleanupRunnable != null
        cancelPendingPhotoCleanup()
        if (hadPending && store.parkedCar.value == null) {
            deleteAllPhotos()
        }
    }

    fun cleanupOrphanedPhotosIfCleared() {
        if (pendingPhotoCleanupRunnable == null && store.parkedCar.value == null) {
            deleteAllPhotos()
        }
    }

    private fun cancelPendingPhotoCleanup() {
        pendingPhotoCleanupRunnable?.let { cleanupHandler.removeCallbacks(it) }
        pendingPhotoCleanupRunnable = null
    }

    fun onMeterAlarmFired(expectedEndsAtMs: Long) {
        val current = store.parkedCar.value ?: return
        if (current.meterEndsAtMs <= 0L) return
        if (expectedEndsAtMs > 0L && kotlin.math.abs(current.meterEndsAtMs - expectedEndsAtMs) > 5_000L) {
            return
        }
        postMeterExpiredNotification(current)
    }

    fun listBondedBluetoothDeviceNames(): List<String> {
        if (!hasBluetoothPermission()) return emptyList()
        val adapter = bluetoothAdapter ?: return emptyList()
        return try {
            adapter.bondedDevices.orEmpty()
                .mapNotNull { dev ->
                    try {
                        dev.name
                    } catch (_: SecurityException) {
                        null
                    }
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                }
                .distinct()
                .sorted()
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun hasBluetoothPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    private fun photoDir(): File = File(appContext.filesDir, PHOTO_DIR).apply { mkdirs() }

    private fun deleteAllPhotos() {
        File(appContext.filesDir, PHOTO_DIR).listFiles()?.forEach { it.delete() }
    }

    private fun scheduleMeterAlarm(endsAtMs: Long, delayMs: Long) {
        val am = appContext.getSystemService(AlarmManager::class.java) ?: return
        cancelMeterAlarm()
        val intent = Intent(appContext, ParkedCarReceiver::class.java).apply {
            action = ACTION_METER_EXPIRED
            putExtra(EXTRA_METER_ENDS_AT_MS, endsAtMs)
        }
        val pi = PendingIntent.getBroadcast(
            appContext,
            REQ_METER_ALARM,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val triggerElapsed = SystemClock.elapsedRealtime() + delayMs.coerceAtLeast(1_000L)
        runCatching {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerElapsed, pi)
        }
    }

    private fun cancelMeterAlarm() {
        val am = appContext.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            appContext,
            REQ_METER_ALARM,
            Intent(appContext, ParkedCarReceiver::class.java).apply { action = ACTION_METER_EXPIRED },
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) {
            runCatching { am.cancel(pi) }
            pi.cancel()
        }
    }

    private fun dismissMeterNotification() {
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.cancel(NOTIFICATION_ID) }
    }

    private fun postMeterExpiredNotification(session: ParkedCarSession) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Parking Meter Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "One-shot alert when a parked car meter timer finishes"
            enableVibration(true)
        }
        nm.createNotificationChannel(channel)

        val openIntent = Intent(appContext, LauncherActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val openPi = PendingIntent.getActivity(
            appContext,
            REQ_OPEN_HOME,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val details = buildString {
            append(session.deviceName)
            if (session.note.isNotBlank()) {
                append(" • ").append(session.note)
            }
        }
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ride)
            .setContentTitle("Parking meter time is up")
            .setContentText(details)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, notification) }
    }

    private fun applyExifRotation(file: File, src: Bitmap): Bitmap {
        val orient = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val deg = when (orient) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (deg == 0f) return src
        val matrix = Matrix().apply { postRotate(deg) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
    }

    companion object {
        const val ACTION_METER_EXPIRED = "com.orbit.launcher.action.PARKED_METER_EXPIRED"
        const val EXTRA_METER_ENDS_AT_MS = "extra_meter_ends_at_ms"
        private const val PHOTO_DIR = "parked_car"
        private const val CHANNEL_ID = "orbit_parked_car"
        private const val NOTIFICATION_ID = 4109
        private const val REQ_METER_ALARM = 4110
        private const val REQ_OPEN_HOME = 4111
    }
}
