package com.orbit.launcher.smartspace

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.lang.reflect.Method

data class BluetoothDeviceBattery(
    val name: String,
    val address: String,
    val batteryPercent: Int
)

/**
 * Passive Bluetooth connected device battery reader.
 * Never scans; only reads bonded connected devices when BLUETOOTH_CONNECT is granted.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BluetoothBatterySource(private val context: Context) {

    private val bluetoothAdapter: BluetoothAdapter? =
        context.getSystemService(BluetoothManager::class.java)?.adapter
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    private val _devices = MutableStateFlow<List<BluetoothDeviceBattery>>(emptyList())
    val devices: StateFlow<List<BluetoothDeviceBattery>> = _devices.asStateFlow()

    @Volatile
    private var active = false

    @Volatile
    private var refreshJob: Job? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (active) refresh(debounceMs = BROADCAST_DEBOUNCE_MS)
        }
    }

    fun onActive() {
        if (active) return
        active = true
        if (!hasPermission()) {
            _devices.value = emptyList()
            return
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction("android.bluetooth.device.action.BATTERY_LEVEL_CHANGED")
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        runCatching {
            ContextCompat.registerReceiver(
                context,
                receiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
        }
        refresh()
    }

    fun onInactive() {
        if (!active) return
        active = false
        refreshJob?.cancel()
        runCatching { context.unregisterReceiver(receiver) }
    }

    fun refresh(debounceMs: Long = 0L) {
        if (!active || !hasPermission()) {
            _devices.value = emptyList()
            return
        }
        refreshJob?.cancel()
        refreshJob = scope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            if (!active) return@launch
            val adapter = bluetoothAdapter
            if (adapter == null || !adapter.isEnabled) {
                _devices.value = emptyList()
                return@launch
            }
            if (!hasPermission()) {
                _devices.value = emptyList()
                return@launch
            }
            val list = ArrayList<BluetoothDeviceBattery>()
            try {
                val bonded = adapter.bondedDevices.orEmpty()
                for (device in bonded) {
                    if (!isConnected(device)) continue
                    val level = getBatteryLevel(device)
                    if (level in 0..100) {
                        val rawName = try {
                            device.name.orEmpty()
                        } catch (_: SecurityException) {
                            ""
                        }
                        val label = AudioDeviceNameFormatter.clean(rawName).ifBlank { "Bluetooth" }
                        list += BluetoothDeviceBattery(label, device.address, level)
                    }
                }
            } catch (_: SecurityException) {
                // Permission revoked mid-read
            } catch (_: Throwable) {
                // Defensive guard for OEM Bluetooth stack quirks
            }
            if (active) {
                _devices.value = list
            }
        }
    }

    private fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    private fun isConnected(device: BluetoothDevice): Boolean {
        if (reflectionBlocked) return false
        val method = isConnectedMethod ?: return false
        return try {
            method.invoke(device) as? Boolean ?: false
        } catch (t: Throwable) {
            if (isReflectionBlockedError(t)) reflectionBlocked = true
            false
        }
    }

    private fun getBatteryLevel(device: BluetoothDevice): Int {
        if (reflectionBlocked) return -1
        val method = getBatteryMethod ?: return -1
        return try {
            method.invoke(device) as? Int ?: -1
        } catch (t: Throwable) {
            if (isReflectionBlockedError(t)) reflectionBlocked = true
            -1
        }
    }

    private fun isReflectionBlockedError(t: Throwable): Boolean {
        val cause = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
        return cause is SecurityException ||
            cause is IllegalAccessException ||
            cause is UnsupportedOperationException ||
            cause is NoSuchMethodError
    }

    private companion object {
        const val BROADCAST_DEBOUNCE_MS = 150L

        @Volatile
        var reflectionBlocked: Boolean = false

        val getBatteryMethod: Method? = runCatching {
            BluetoothDevice::class.java.getMethod("getBatteryLevel")
        }.getOrNull()

        val isConnectedMethod: Method? = runCatching {
            BluetoothDevice::class.java.getMethod("isConnected")
        }.getOrNull()
    }
}
