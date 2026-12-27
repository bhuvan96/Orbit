package com.orbit.launcher.smartspace

import android.Manifest
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRoute2Info
import android.media.MediaRouter2
import android.media.RouteDiscoveryPreference
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.widget.Toast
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
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executor

enum class AudioRouteKind {
    PHONE,
    BLUETOOTH_AUDIO,
    WATCH,
    CAST,
    WIRED
}

data class AudioOutputDevice(
    val id: String,
    val name: String,
    val kind: AudioRouteKind,
    val isActive: Boolean,
    val isConnected: Boolean,
    val address: String? = null,
    val supportsMediaAudio: Boolean = true,
    val routeId: String? = null
)

data class AudioOutputSnapshot(
    val activeDeviceName: String = "Phone",
    val activeKind: AudioRouteKind = AudioRouteKind.PHONE,
    val devices: List<AudioOutputDevice> = emptyList()
)

fun AudioOutputSnapshot.hasExternalMediaAudioConnected(): Boolean =
    activeKind == AudioRouteKind.BLUETOOTH_AUDIO ||
        activeKind == AudioRouteKind.WIRED ||
        activeKind == AudioRouteKind.CAST ||
        devices.any {
            it.isConnected &&
                it.supportsMediaAudio &&
                it.kind != AudioRouteKind.PHONE &&
                it.kind != AudioRouteKind.WATCH
        }

object AudioOutputClassifier {

    private const val UUID_A2DP_SINK = "0000110b"
    private const val UUID_LE_AUDIO = "0000184e"
    private const val UUID_HEADSET = "00001108"
    private const val UUID_HANDSFREE = "0000111e"

    private val audioNameKeywords = listOf(
        "speaker", "home", "nest", "buds", "pod", "watch", "wear",
        "headphone", "earbud", "soundbar", "car", "audio",
        "jbl", "bose", "sony", "beats", "echo", "sonos"
    )

    fun classifyKind(name: String, audioDeviceType: Int, isCast: Boolean = false): AudioRouteKind {
        if (isCast) return AudioRouteKind.CAST
        val lower = name.lowercase()
        if (lower.contains("watch") || lower.contains("wear")) return AudioRouteKind.WATCH
        return when (audioDeviceType) {
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE -> AudioRouteKind.WIRED

            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_HEARING_AID -> AudioRouteKind.BLUETOOTH_AUDIO

            else -> AudioRouteKind.PHONE
        }
    }

    fun isAudioOrWearable(
        majorDeviceClass: Int?,
        uuidStrings: Collection<String>,
        label: String
    ): Boolean {
        if (majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO ||
            majorDeviceClass == BluetoothClass.Device.Major.WEARABLE
        ) {
            return true
        }
        val hasAudioUuid = uuidStrings.any { raw ->
            val u = raw.lowercase()
            u.startsWith(UUID_A2DP_SINK) ||
                u.startsWith(UUID_LE_AUDIO) ||
                u.startsWith(UUID_HEADSET) ||
                u.startsWith(UUID_HANDSFREE)
        }
        if (hasAudioUuid) return true

        val lower = label.lowercase()
        return audioNameKeywords.any { lower.contains(it) }
    }

    fun supportsMediaProfile(
        majorDeviceClass: Int?,
        uuidStrings: Collection<String>,
        kind: AudioRouteKind
    ): Boolean {
        if (kind == AudioRouteKind.PHONE || kind == AudioRouteKind.CAST || kind == AudioRouteKind.WIRED) {
            return true
        }
        if (majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO) {
            return true
        }
        val hasMediaUuid = uuidStrings.any { raw ->
            val u = raw.lowercase()
            u.startsWith(UUID_A2DP_SINK) || u.startsWith(UUID_LE_AUDIO)
        }
        if (hasMediaUuid) return true
        return kind != AudioRouteKind.WATCH
    }

    data class RouteCandidate(
        val id: String,
        val name: String,
        val isBuiltinSpeaker: Boolean,
        val isSystemRoute: Boolean = true
    )

    fun matchRouteId(
        device: AudioOutputDevice,
        candidates: List<RouteCandidate>,
        allowNonSystemFallback: Boolean = false
    ): String? {
        if (candidates.isEmpty()) return null
        val systemCandidates = candidates.filter { it.isSystemRoute }
        val searchPools = if (allowNonSystemFallback && systemCandidates.size < candidates.size) {
            listOf(systemCandidates, candidates)
        } else {
            listOf(systemCandidates)
        }

        val targetClean = AudioDeviceNameFormatter.clean(device.name).trim()
        for (pool in searchPools) {
            if (pool.isEmpty()) continue
            if (device.kind == AudioRouteKind.PHONE) {
                pool.firstOrNull { c ->
                    c.isBuiltinSpeaker ||
                        c.id.contains("ROUTE_ID_BUILTIN_SPEAKER", ignoreCase = true) ||
                        c.name.trim().equals("Phone", ignoreCase = true) ||
                        c.name.trim().equals("This phone", ignoreCase = true)
                }?.let { return it.id }
            }
            val explicitId = device.routeId?.trim()
            if (!explicitId.isNullOrEmpty()) {
                pool.firstOrNull { it.id == explicitId }?.let { return it.id }
            }
            val addr = device.address?.trim()
            if (!addr.isNullOrEmpty()) {
                pool.firstOrNull { it.id.contains(addr, ignoreCase = true) }?.let { return it.id }
            }
            val targetName = device.name.trim()
            if (targetName.isNotEmpty() || targetClean.isNotEmpty()) {
                pool.firstOrNull { cand ->
                    val raw = cand.name.trim()
                    val clean = AudioDeviceNameFormatter.clean(raw)
                    raw.equals(targetName, ignoreCase = true) ||
                        clean.equals(targetClean, ignoreCase = true)
                }?.let { return it.id }
            }
        }
        return null
    }

    fun buildSnapshot(
        selectedRouteName: String?,
        selectedRouteIsCast: Boolean,
        connectedOutputs: List<AudioOutputDevice>,
        bondedAudioDevices: List<AudioOutputDevice>
    ): AudioOutputSnapshot {
        val rawSelected = selectedRouteName?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { AudioDeviceNameFormatter.clean(it) }
        val explicitPhoneSelected = rawSelected != null &&
            (rawSelected.equals("Phone", ignoreCase = true) || rawSelected.equals("This phone", ignoreCase = true))
        val cleanSelected = rawSelected?.takeIf { !explicitPhoneSelected }
        val cleanedConnected = connectedOutputs.map { dev ->
            val cleaned = AudioDeviceNameFormatter.clean(dev.name)
            if (cleaned == dev.name) dev else dev.copy(name = cleaned)
        }
        val cleanedBonded = bondedAudioDevices.map { dev ->
            val cleaned = AudioDeviceNameFormatter.clean(dev.name)
            if (cleaned == dev.name) dev else dev.copy(name = cleaned)
        }
        val firstConnectedNonPhone = cleanedConnected.firstOrNull {
            it.kind != AudioRouteKind.PHONE && it.supportsMediaAudio
        }

        val activeName: String
        val activeKind: AudioRouteKind
        when {
            cleanSelected != null -> {
                activeName = cleanSelected
                activeKind = if (selectedRouteIsCast) {
                    AudioRouteKind.CAST
                } else {
                    cleanedConnected.firstOrNull { it.name.equals(cleanSelected, ignoreCase = true) }?.kind
                        ?: cleanedBonded.firstOrNull { it.name.equals(cleanSelected, ignoreCase = true) }?.kind
                        ?: classifyKind(cleanSelected, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, isCast = false)
                }
            }

            explicitPhoneSelected -> {
                activeName = "Phone"
                activeKind = AudioRouteKind.PHONE
            }

            firstConnectedNonPhone != null -> {
                activeName = firstConnectedNonPhone.name
                activeKind = firstConnectedNonPhone.kind
            }

            else -> {
                activeName = "Phone"
                activeKind = AudioRouteKind.PHONE
            }
        }

        val byKey = LinkedHashMap<String, AudioOutputDevice>()
        fun upsert(device: AudioOutputDevice) {
            val cleanName = AudioDeviceNameFormatter.clean(device.name).trim()
            val key = cleanName.lowercase()
            if (key.isEmpty()) return
            val existing = byKey[key]
            val matchesActive = cleanName.equals(activeName, ignoreCase = true) ||
                (activeKind == AudioRouteKind.PHONE && device.kind == AudioRouteKind.PHONE)
            val merged = if (existing == null) {
                device.copy(name = cleanName, isActive = matchesActive || device.isActive)
            } else {
                existing.copy(
                    isConnected = existing.isConnected || device.isConnected,
                    isActive = existing.isActive || device.isActive || matchesActive,
                    kind = if (existing.kind == AudioRouteKind.PHONE) device.kind else existing.kind,
                    address = existing.address ?: device.address,
                    supportsMediaAudio = existing.supportsMediaAudio || device.supportsMediaAudio,
                    routeId = existing.routeId ?: device.routeId
                )
            }
            byKey[key] = merged
        }

        upsert(
            AudioOutputDevice(
                id = "phone",
                name = "Phone",
                kind = AudioRouteKind.PHONE,
                isActive = activeKind == AudioRouteKind.PHONE,
                isConnected = true
            )
        )
        for (dev in cleanedConnected) upsert(dev)
        if (cleanSelected != null && byKey[cleanSelected.lowercase()] == null) {
            upsert(
                AudioOutputDevice(
                    id = "route_${cleanSelected.lowercase()}",
                    name = cleanSelected,
                    kind = activeKind,
                    isActive = true,
                    isConnected = true
                )
            )
        }
        for (bonded in cleanedBonded) upsert(bonded)

        val sorted = byKey.values.sortedWith(
            compareByDescending<AudioOutputDevice> { it.isActive }
                .thenByDescending { it.isConnected }
                .thenBy { it.kind == AudioRouteKind.PHONE }
                .thenBy { it.name.lowercase() }
        )

        return AudioOutputSnapshot(
            activeDeviceName = activeName,
            activeKind = activeKind,
            devices = sorted
        )
    }
}

object AudioOutputController {
    fun openSystemOutputSwitcher(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val routerOpened = runCatching {
                MediaRouter2.getInstance(context).showSystemOutputSwitcher()
            }.getOrDefault(false)
            if (routerOpened) return true
        }

        val volumeOpened = runCatching {
            context.startActivity(
                Intent(Settings.Panel.ACTION_VOLUME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        }.getOrDefault(false)
        if (volumeOpened) return true

        return openBluetoothDevices(context)
    }

    fun openBluetoothDevices(context: Context): Boolean =
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        }.getOrDefault(false)
}

/**
 * Strictly lifecycle-gated audio output & Bluetooth audio route reader.
 * Zero polling timers: updates reactively via AudioDeviceCallback and Bluetooth connection broadcasts.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AudioOutputSource(private val context: Context) {

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val bluetoothAdapter: BluetoothAdapter? =
        context.getSystemService(BluetoothManager::class.java)?.adapter
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val routerExecutor = Executor { runnable -> scope.launch { runnable.run() } }

    private val _snapshot = MutableStateFlow(AudioOutputSnapshot())
    val snapshot: StateFlow<AudioOutputSnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var active = false

    @Volatile
    private var refreshJob: Job? = null

    @Volatile
    private var switchJob: Job? = null

    @Volatile
    private var routerCallbacksRegistered = false

    @Volatile
    private var mediaDiscoveryRequested = false

    private val uiDiscoveryTokens = CopyOnWriteArraySet<String>()

    private val fullDiscoveryActive: Boolean
        get() = mediaDiscoveryRequested || uiDiscoveryTokens.isNotEmpty()

    @Volatile
    private var pendingTransferRouteId: String? = null

    @Volatile
    private var pendingTransferDeviceName: String? = null

    @Volatile
    private var pendingFallbackContext: WeakReference<Context>? = null

    private val routeCallback = object : MediaRouter2.RouteCallback() {
        override fun onRoutesUpdated(routes: MutableList<MediaRoute2Info>) {
            if (active && fullDiscoveryActive) refresh(debounceMs = BROADCAST_DEBOUNCE_MS)
        }
    }

    private val transferCallback = object : MediaRouter2.TransferCallback() {
        override fun onTransfer(
            oldController: MediaRouter2.RoutingController,
            newController: MediaRouter2.RoutingController
        ) {
            val targetName = pendingTransferDeviceName
            clearPendingTransfer()
            if (active) refresh()
            scope.launch {
                delay(250L)
                syncActiveStreamVolume()
            }
            if (!targetName.isNullOrBlank()) {
                mainHandler.post {
                    Toast.makeText(context, "Playing on $targetName", Toast.LENGTH_SHORT).show()
                }
            }
        }

        override fun onTransferFailure(requestedRoute: MediaRoute2Info) {
            Log.w(TAG, "MediaRouter2 transfer failed for ${requestedRoute.name} (${requestedRoute.id})")
            val ctx = pendingFallbackContext?.get()
            clearPendingTransfer()
            if (ctx != null) {
                mainHandler.post { AudioOutputController.openSystemOutputSwitcher(ctx) }
            }
        }
    }

    private val audioCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            if (active) refresh(debounceMs = BROADCAST_DEBOUNCE_MS)
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (active) refresh(debounceMs = BROADCAST_DEBOUNCE_MS)
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (active) refresh(debounceMs = BROADCAST_DEBOUNCE_MS)
        }
    }

    private fun clearPendingTransfer() {
        pendingTransferRouteId = null
        pendingTransferDeviceName = null
        pendingFallbackContext = null
    }

    /**
     * Activates lightweight passive audio route detection (AudioDeviceCallback + BT connection
     * broadcasts, zero MediaRouter2 radio/IPC discovery). Full route discovery is lazily armed
     * only while media is actively playing or the user opens Feed / AudioOutputSheet.
     */
    fun onActive(fullDiscovery: Boolean = false) {
        if (fullDiscovery) {
            mediaDiscoveryRequested = true
        }
        if (active) {
            syncDiscoveryState()
            return
        }
        active = true
        runCatching {
            audioManager?.registerAudioDeviceCallback(audioCallback, mainHandler)
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED)
            addAction("android.bluetooth.a2dp.profile.action.ACTIVE_DEVICE_CHANGED")
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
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
        refreshJob?.cancel()
        refreshJob = scope.launch {
            if (!active) return@launch
            if (fullDiscoveryActive) {
                runCatching {
                    val router = MediaRouter2.getInstance(context)
                    releaseStaleNonSystemControllers(router)
                }
                ensureRouterCallbacksRegistered()
            }
            refreshNow()
        }
    }

    fun setMediaDiscoveryActive(enabled: Boolean) {
        if (mediaDiscoveryRequested == enabled) return
        mediaDiscoveryRequested = enabled
        if (active) syncDiscoveryState()
    }

    fun acquireUiDiscovery(token: String) {
        if (!uiDiscoveryTokens.add(token)) return
        if (active) syncDiscoveryState()
    }

    fun releaseUiDiscovery(token: String) {
        if (!uiDiscoveryTokens.remove(token)) return
        if (active) syncDiscoveryState()
    }

    fun setUiDiscoveryActive(enabled: Boolean) {
        if (enabled) acquireUiDiscovery("default") else releaseUiDiscovery("default")
    }

    private fun syncDiscoveryState() {
        val wantFull = fullDiscoveryActive
        if (wantFull && !routerCallbacksRegistered) {
            refreshJob?.cancel()
            refreshJob = scope.launch {
                if (!active || !fullDiscoveryActive) return@launch
                runCatching {
                    val router = MediaRouter2.getInstance(context)
                    releaseStaleNonSystemControllers(router)
                }
                ensureRouterCallbacksRegistered()
                refreshNow()
            }
        } else if (!wantFull && routerCallbacksRegistered) {
            unregisterRouterCallbacksAsync()
        }
    }

    private fun unregisterRouterCallbacksAsync() {
        if (!routerCallbacksRegistered) return
        routerCallbacksRegistered = false
        scope.launch {
            if (routerCallbacksRegistered || (active && fullDiscoveryActive)) return@launch
            runCatching {
                val router = MediaRouter2.getInstance(context)
                router.unregisterRouteCallback(routeCallback)
                router.unregisterTransferCallback(transferCallback)
            }
        }
    }

    fun onInactive() {
        if (!active) return
        active = false
        mediaDiscoveryRequested = false
        uiDiscoveryTokens.clear()
        refreshJob?.cancel()
        switchJob?.cancel()
        clearPendingTransfer()
        runCatching { audioManager?.unregisterAudioDeviceCallback(audioCallback) }
        runCatching { context.unregisterReceiver(receiver) }
        unregisterRouterCallbacksAsync()
    }

    fun refresh(debounceMs: Long = 0L) {
        if (!active) return
        refreshJob?.cancel()
        refreshJob = scope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            if (!active) return@launch
            if (fullDiscoveryActive && !routerCallbacksRegistered) {
                runCatching {
                    val router = MediaRouter2.getInstance(context)
                    releaseStaleNonSystemControllers(router)
                }
                ensureRouterCallbacksRegistered()
            }
            refreshNow()
        }
    }

    fun switchToDevice(device: AudioOutputDevice, fallbackContext: Context) {
        switchJob?.cancel()
        var currentJob: Job? = null
        currentJob = scope.launch {
            try {
                val router = runCatching { MediaRouter2.getInstance(context) }.getOrNull()
                if (router == null) {
                    openFallbackUi(device, fallbackContext)
                    return@launch
                }

                releaseStaleNonSystemControllers(router)
                val sysController = runCatching { router.systemController }.getOrNull()
                val wasRegistered = routerCallbacksRegistered
                ensureRouterCallbacksRegistered()
                var liveRoutes = collectLiveMediaRoutes(router, sysController)
                if (!wasRegistered && liveRoutes.size <= 1) {
                    delay(150L)
                    liveRoutes = collectLiveMediaRoutes(router, sysController)
                }
                val systemCandidates = liveRoutes.values
                    .filter { it.isSystemRoute }
                    .map { route ->
                        AudioOutputClassifier.RouteCandidate(
                            id = route.id,
                            name = route.name.toString().trim(),
                            isBuiltinSpeaker = isBuiltinSpeakerRoute(route),
                            isSystemRoute = true
                        )
                    }
                val matchedId = AudioOutputClassifier.matchRouteId(device, systemCandidates)
                Log.i(TAG, "switchToDevice(${device.name}): systemRoutes=${systemCandidates.map { it.name }}, matched=$matchedId")
                val targetRoute = matchedId?.let { liveRoutes[it] }

                if (targetRoute == null) {
                    openFallbackUi(device, fallbackContext)
                    return@launch
                }

                val alreadySelected = runCatching {
                    sysController?.selectedRoutes?.any { it.id == targetRoute.id } == true
                }.getOrDefault(false)
                if (alreadySelected) {
                    syncActiveStreamVolume()
                    refreshNow()
                    return@launch
                }

                pendingTransferRouteId = targetRoute.id
                pendingTransferDeviceName = AudioDeviceNameFormatter.clean(device.name)
                pendingFallbackContext = WeakReference(fallbackContext)

                val transferCall = runCatching { router.transferTo(targetRoute) }
                if (transferCall.isFailure) {
                    Log.w(TAG, "transferTo threw for ${device.name}: ${transferCall.exceptionOrNull()}")
                    clearPendingTransfer()
                    mainHandler.post { AudioOutputController.openSystemOutputSwitcher(fallbackContext) }
                    return@launch
                }

                delay(350L)
                refreshNow()
                if (isRouteSelected(router, targetRoute.id)) {
                    syncActiveStreamVolume()
                    if (pendingTransferRouteId == targetRoute.id) {
                        val cleanName = AudioDeviceNameFormatter.clean(device.name)
                        clearPendingTransfer()
                        mainHandler.post {
                            Toast.makeText(context, "Playing on $cleanName", Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@launch
                }

                delay(550L)
                refreshNow()
                if (pendingTransferRouteId == targetRoute.id) {
                    if (isRouteSelected(router, targetRoute.id)) {
                        syncActiveStreamVolume()
                        val cleanName = AudioDeviceNameFormatter.clean(device.name)
                        clearPendingTransfer()
                        mainHandler.post {
                            Toast.makeText(context, "Playing on $cleanName", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        Log.w(TAG, "MediaRouter2 transfer did not select ${targetRoute.id} within 900ms; opening system switcher")
                        clearPendingTransfer()
                        mainHandler.post { AudioOutputController.openSystemOutputSwitcher(fallbackContext) }
                    }
                }
            } finally {
                if (switchJob === currentJob && !fullDiscoveryActive && routerCallbacksRegistered) {
                    unregisterRouterCallbacksAsync()
                }
            }
        }
        switchJob = currentJob
    }

    private fun releaseStaleNonSystemControllers(router: MediaRouter2) {
        runCatching {
            val sysCtrlId = runCatching { router.systemController.id }.getOrNull()
            router.controllers.forEach { ctrl ->
                if (sysCtrlId != null && ctrl.id != sysCtrlId) {
                    runCatching { ctrl.release() }
                }
            }
        }
    }

    private fun syncActiveStreamVolume() {
        val am = audioManager ?: return
        runCatching {
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (cur >= 0) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, cur, 0)
            }
        }
    }

    private fun openFallbackUi(device: AudioOutputDevice, fallbackContext: Context) {
        mainHandler.post {
            if (device.isConnected && device.supportsMediaAudio) {
                AudioOutputController.openSystemOutputSwitcher(fallbackContext)
            } else {
                AudioOutputController.openBluetoothDevices(fallbackContext)
            }
        }
    }

    private fun isRouteSelected(router: MediaRouter2, routeId: String): Boolean =
        runCatching { router.systemController.selectedRoutes.any { it.id == routeId } }.getOrDefault(false)

    private fun ensureRouterCallbacksRegistered() {
        if (routerCallbacksRegistered) return
        runCatching {
            val router = MediaRouter2.getInstance(context)
            val pref = RouteDiscoveryPreference.Builder(
                listOf(MediaRoute2Info.FEATURE_LIVE_AUDIO),
                false
            ).build()
            router.registerRouteCallback(routerExecutor, routeCallback, pref)
            router.registerTransferCallback(routerExecutor, transferCallback)
            routerCallbacksRegistered = true
        }
    }

    private fun refreshNow() {
        val wantFull = fullDiscoveryActive
        val (selectedRoute, routeDevices) = if (wantFull) readRoutes() else (null to emptyList())
        val connectedOutputs = readConnectedAudioOutputs() + routeDevices
        val bondedAudio = if (wantFull) readBondedAudioDevices() else emptyList()
        if (!active) return
        _snapshot.value = AudioOutputClassifier.buildSnapshot(
            selectedRouteName = selectedRoute?.first,
            selectedRouteIsCast = selectedRoute?.second ?: false,
            connectedOutputs = connectedOutputs,
            bondedAudioDevices = bondedAudio
        )
    }

    private fun collectLiveMediaRoutes(
        router: MediaRouter2,
        sysController: MediaRouter2.RoutingController?
    ): LinkedHashMap<String, MediaRoute2Info> {
        val byId = LinkedHashMap<String, MediaRoute2Info>()
        runCatching {
            sysController?.selectedRoutes?.forEach { byId.putIfAbsent(it.id, it) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                sysController?.transferableRoutes?.forEach { byId.putIfAbsent(it.id, it) }
            }
            router.routes.forEach { byId.putIfAbsent(it.id, it) }
        }
        return byId
    }

    private fun readRoutes(): Pair<Pair<String, Boolean>?, List<AudioOutputDevice>> {
        return runCatching {
            val router = MediaRouter2.getInstance(context)
            val sysController = router.systemController
            val selectedList = sysController.selectedRoutes
            val selected = selectedList.firstOrNull()
            val selectedPair = selected?.let { route ->
                val name = AudioDeviceNameFormatter.clean(route.name.toString())
                if (name.isEmpty()) null else name to isCastRoute(route)
            }

            val selectedIds = selectedList.mapTo(HashSet()) { it.id }
            val transferableIds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                sysController.transferableRoutes.mapTo(HashSet()) { it.id }
            } else {
                emptySet()
            }
            val allRoutes = collectLiveMediaRoutes(router, sysController).values

            val out = ArrayList<AudioOutputDevice>(allRoutes.size)
            for (route in allRoutes) {
                val isBuiltin = isBuiltinSpeakerRoute(route)
                if (isBuiltin) {
                    out += AudioOutputDevice(
                        id = "phone",
                        name = "Phone",
                        kind = AudioRouteKind.PHONE,
                        isActive = route.id in selectedIds,
                        isConnected = true,
                        supportsMediaAudio = true,
                        routeId = route.id
                    )
                    continue
                }
                val name = AudioDeviceNameFormatter.clean(route.name.toString())
                if (name.isEmpty() ||
                    name.equals("Phone", ignoreCase = true) ||
                    name.equals("This phone", ignoreCase = true)
                ) {
                    continue
                }
                val isCast = isCastRoute(route)
                val kind = AudioOutputClassifier.classifyKind(name, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, isCast = isCast)
                val isConnected = route.id in selectedIds ||
                    route.id in transferableIds ||
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        route.connectionState == MediaRoute2Info.CONNECTION_STATE_CONNECTED
                    } else {
                        true
                    }
                out += AudioOutputDevice(
                    id = "mr2_${route.id}",
                    name = name,
                    kind = kind,
                    isActive = route.id in selectedIds,
                    isConnected = isConnected,
                    supportsMediaAudio = true,
                    routeId = route.id
                )
            }
            selectedPair to out
        }.getOrDefault(null to emptyList())
    }

    private fun isBuiltinSpeakerRoute(route: MediaRoute2Info): Boolean {
        if (!route.isSystemRoute) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            route.type == MediaRoute2Info.TYPE_BUILTIN_SPEAKER
        } else {
            val clean = AudioDeviceNameFormatter.clean(route.name.toString())
            clean.equals("Phone", ignoreCase = true) ||
                clean.equals("This phone", ignoreCase = true) ||
                clean.equals("Speaker", ignoreCase = true)
        }
    }

    private fun isCastRoute(route: MediaRoute2Info): Boolean {
        if (!route.isSystemRoute) return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            route.type == MediaRoute2Info.TYPE_REMOTE_SPEAKER ||
                route.type == MediaRoute2Info.TYPE_REMOTE_AUDIO_VIDEO_RECEIVER ||
                route.type == MediaRoute2Info.TYPE_GROUP
        } else {
            false
        }
    }

    private fun readConnectedAudioOutputs(): List<AudioOutputDevice> {
        val am = audioManager ?: return emptyList()
        val devices = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull()
            ?: return emptyList()
        val modelLower = Build.MODEL.orEmpty().trim().lowercase()
        val out = ArrayList<AudioOutputDevice>()
        for (info in devices) {
            val rawName = AudioDeviceNameFormatter.clean(info.productName?.toString().orEmpty())
            if (info.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                val lower = rawName.lowercase()
                if (rawName.isEmpty() || lower == "phone" || lower == "speaker" ||
                    (modelLower.isNotEmpty() && lower == modelLower)
                ) {
                    continue
                }
            }
            val kind = AudioOutputClassifier.classifyKind(rawName, info.type)
            if (kind == AudioRouteKind.PHONE) continue
            val name = rawName.takeIf { it.isNotEmpty() } ?: when (kind) {
                AudioRouteKind.WATCH -> "Watch"
                AudioRouteKind.WIRED -> "Wired Audio"
                else -> "Bluetooth Audio"
            }
            out += AudioOutputDevice(
                id = "audio_${info.id}",
                name = name,
                kind = kind,
                isActive = false,
                isConnected = true,
                supportsMediaAudio = info.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            )
        }
        return out
    }

    private fun readBondedAudioDevices(): List<AudioOutputDevice> {
        val adapter = bluetoothAdapter ?: return emptyList()
        if (!hasBluetoothPermission() || !adapter.isEnabled) return emptyList()
        val out = ArrayList<AudioOutputDevice>()
        try {
            for (device in adapter.bondedDevices.orEmpty()) {
                val rawLabel = try {
                    device.name
                } catch (_: SecurityException) {
                    null
                }?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val label = AudioDeviceNameFormatter.clean(rawLabel)
                val major = try {
                    device.bluetoothClass?.majorDeviceClass
                } catch (_: SecurityException) {
                    null
                }
                val uuids = try {
                    device.uuids?.map { it.uuid.toString().lowercase() }.orEmpty()
                } catch (_: SecurityException) {
                    emptyList()
                }
                if (!AudioOutputClassifier.isAudioOrWearable(major, uuids, label)) continue

                val kind = AudioOutputClassifier.classifyKind(label, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
                val connected = isConnected(device)
                val supportsMedia = AudioOutputClassifier.supportsMediaProfile(major, uuids, kind)
                out += AudioOutputDevice(
                    id = "bt_${device.address}",
                    name = label,
                    kind = kind,
                    isActive = false,
                    isConnected = connected,
                    address = device.address,
                    supportsMediaAudio = supportsMedia
                )
            }
        } catch (_: SecurityException) {
            // Permission revoked mid-read
        } catch (_: Throwable) {
            // Defensive guard for OEM Bluetooth stack quirks
        }
        return out
    }

    private fun isConnected(device: BluetoothDevice): Boolean =
        runCatching { isConnectedMethod?.invoke(device) as? Boolean ?: false }.getOrDefault(false)

    private fun hasBluetoothPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    private companion object {
        const val TAG = "OrbitAudio"
        const val BROADCAST_DEBOUNCE_MS = 150L
        val isConnectedMethod: Method? = runCatching {
            BluetoothDevice::class.java.getMethod("isConnected")
        }.getOrNull()
    }
}
