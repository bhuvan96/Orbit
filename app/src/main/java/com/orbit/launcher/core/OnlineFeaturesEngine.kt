package com.orbit.launcher.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import com.orbit.launcher.search.AsyncSearchProvider
import com.orbit.launcher.search.ExpressionEngine
import com.orbit.launcher.search.ExpressionMatch
import com.orbit.launcher.search.ImmediateDeferredPreview
import com.orbit.launcher.search.SearchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/**
 * Pure Kotlin TTL, backoff, and coordinate privacy policy for opt-in online features.
 * Tested directly in JVM unit tests.
 */
object OnlineCachePolicy {
    const val WEATHER_TTL_MS: Long = 45L * 60L * 1000L // 45 minutes
    const val FX_TTL_MS: Long = 6L * 60L * 60L * 1000L // 6 hours
    const val FAILURE_BACKOFF_MS: Long = 10L * 60L * 1000L // 10 minutes
    const val INITIAL_WEATHER_FAILURE_BACKOFF_MS: Long = 60L * 1000L // 60 seconds when cache is empty
    const val SUGGEST_FAILURE_BACKOFF_MS: Long = 45L * 1000L // 45 seconds after consecutive failures
    const val SUGGEST_FAILURE_THRESHOLD: Int = 2
    const val PASSIVE_LOCATION_MAX_AGE_MS: Long = 6L * 60L * 60L * 1000L // 6 hours
    const val STALE_LOCATION_FALLBACK_MAX_AGE_MS: Long = 72L * 60L * 60L * 1000L // 72 hours fallback for coarse weather
    const val FUTURE_CLOCK_SKEW_MS: Long = 5L * 60L * 1000L // tolerate minor GNSS/fused forward clock skew

    /** Rounds latitude/longitude to 2 decimals (~1.1 km neighborhood grid) before leaving device. */
    fun roundCoarseCoordinate(value: Double): Double = (value * 100.0).roundToInt() / 100.0

    fun selectBestCachedLocation(
        candidates: List<Pair<Long, Pair<Double, Double>>>,
        nowMs: Long,
        maxAgeMs: Long
    ): Pair<Double, Double>? {
        return candidates
            .asSequence()
            .filter { (timeMs, coords) ->
                timeMs > 0L &&
                    (nowMs - timeMs) in -FUTURE_CLOCK_SKEW_MS..maxAgeMs &&
                    coords.first.isFinite() &&
                    coords.second.isFinite() &&
                    coords.first in -90.0..90.0 &&
                    coords.second in -180.0..180.0
            }
            .maxByOrNull { it.first }
            ?.second
    }

    fun isWeatherStale(cache: CachedWeatherSnapshot?, nowMs: Long): Boolean {
        if (cache == null) return true
        return (nowMs - cache.fetchedAtMs) >= WEATHER_TTL_MS
    }

    fun isFxStale(cache: CachedFxRates?, nowMs: Long): Boolean {
        if (cache == null || cache.rates.isEmpty()) return true
        return (nowMs - cache.fetchedAtMs) >= FX_TTL_MS
    }

    fun isInBackoff(lastFailureMs: Long, nowMs: Long): Boolean {
        return lastFailureMs > 0L && (nowMs - lastFailureMs) < FAILURE_BACKOFF_MS
    }

    fun isWeatherInBackoff(lastFailureMs: Long, hasCachedWeather: Boolean, nowMs: Long): Boolean {
        if (lastFailureMs <= 0L) return false
        val windowMs = if (hasCachedWeather) FAILURE_BACKOFF_MS else INITIAL_WEATHER_FAILURE_BACKOFF_MS
        return (nowMs - lastFailureMs) < windowMs
    }

    fun isSuggestInBackoff(consecutiveFailures: Int, lastFailureMs: Long, nowMs: Long): Boolean {
        return consecutiveFailures >= SUGGEST_FAILURE_THRESHOLD &&
            lastFailureMs > 0L &&
            (nowMs - lastFailureMs) < SUGGEST_FAILURE_BACKOFF_MS
    }

    fun canPerformNetworkCall(
        prefs: OrbitPrefs,
        networkAvailable: Boolean,
        featureToggleEnabled: Boolean
    ): Boolean {
        return prefs.onlineFeaturesEnabled && featureToggleEnabled && networkAvailable
    }

    /**
     * Computes maximum precipitation probability across the next 6 hours starting from [currentTimeIso]
     * (e.g. "2026-05-11T14:15"), matching against Open-Meteo local hourly timestamps ("2026-05-11T14:00").
     */
    fun computeNext6HourMaxPrecip(
        currentTimeIso: String?,
        hourlyTimes: List<String>,
        hourlyPrecip: List<Int?>
    ): Int {
        if (hourlyPrecip.isEmpty()) return 0
        val currentHourPrefix = currentTimeIso?.takeIf { it.length >= 13 }?.substring(0, 13)
        val startIndex = if (currentHourPrefix != null && hourlyTimes.size == hourlyPrecip.size) {
            hourlyTimes.indexOfFirst { it.startsWith(currentHourPrefix) }.takeIf { it >= 0 } ?: 0
        } else {
            0
        }
        val endIndex = minOf(hourlyPrecip.size, startIndex + 6)
        var maxVal = 0
        for (i in startIndex until endIndex) {
            val v = hourlyPrecip[i] ?: continue
            if (v > maxVal) maxVal = v
        }
        return maxVal.coerceIn(0, 100)
    }
}

data class GeocodedCity(
    val displayName: String,
    val latitude: Double,
    val longitude: Double
)

/**
 * Pure Kotlin parser for Google Search autocomplete responses (`client=chrome`).
 * Extracts standard query suggestions, rich entity annotations, direct navigation URLs,
 * and calculator answers while deduplicating against the user's verbatim query.
 */
object GoogleSuggestParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(
        body: String,
        originalQuery: String,
        limit: Int = 5
    ): List<SearchResult.WebSuggestion> {
        if (body.isBlank() || limit <= 0) return emptyList()
        return runCatching {
            val root = json.parseToJsonElement(body).jsonArray
            if (root.size < 2) return@runCatching emptyList()
            val suggestions = root[1].jsonArray
            val descriptions = root.getOrNull(2)?.let { runCatching { it.jsonArray }.getOrNull() }
            val meta = root.getOrNull(4)?.let { runCatching { it.jsonObject }.getOrNull() }
            val types = meta?.get("google:suggesttype")?.let { runCatching { it.jsonArray }.getOrNull() }
            val details = meta?.get("google:suggestdetail")?.let { runCatching { it.jsonArray }.getOrNull() }

            val normalizedOriginal = originalQuery.trim().lowercase(Locale.US)
            val seen = HashSet<String>(limit * 2)
            val out = ArrayList<SearchResult.WebSuggestion>(limit)

            for (i in 0 until suggestions.size) {
                if (out.size >= limit) break
                val raw = runCatching { suggestions[i].jsonPrimitive.content }.getOrNull()?.trim().orEmpty()
                if (raw.isEmpty()) continue
                val type = types?.getOrNull(i)?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                    ?.uppercase(Locale.US)
                    ?: "QUERY"
                val desc = descriptions?.getOrNull(i)?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                    ?.trim()
                    .orEmpty()
                val detailObj = details?.getOrNull(i)?.let { runCatching { it.jsonObject }.getOrNull() }
                val detailTitle = detailObj?.get("t")?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                    ?.trim()
                    .orEmpty()
                val detailAnnotation = detailObj?.get("a")?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                    ?.trim()
                    .orEmpty()

                val suggestion = when (type) {
                    "CALCULATOR" -> {
                        val answer = raw.removePrefix("=").trim()
                        if (answer.isEmpty()) continue
                        SearchResult.WebSuggestion(
                            id = "gsug_calc_${answer.lowercase(Locale.US)}",
                            query = answer,
                            subtitle = "Google answer • Tap to copy",
                            url = null,
                            isDirectAnswer = true
                        )
                    }
                    "NAVIGATION" -> {
                        val isUrl = raw.startsWith("http://", ignoreCase = true) ||
                            raw.startsWith("https://", ignoreCase = true)
                        val host = runCatching { URL(if (isUrl) raw else "https://$raw").host.removePrefix("www.") }
                            .getOrNull()
                            .orEmpty()
                        val displayTitle = desc.ifBlank { detailTitle.ifBlank { host.ifBlank { raw } } }
                        val targetUrl = if (isUrl) raw else "https://$raw"
                        SearchResult.WebSuggestion(
                            id = "gsug_nav_${targetUrl.lowercase(Locale.US)}",
                            query = displayTitle,
                            subtitle = host.ifBlank { targetUrl },
                            url = targetUrl,
                            isDirectAnswer = false
                        )
                    }
                    "ENTITY" -> {
                        val label = detailTitle.ifBlank { raw }
                        val sub = detailAnnotation.ifBlank { desc }.takeIf { it.isNotBlank() }
                        SearchResult.WebSuggestion(
                            id = "gsug_${label.lowercase(Locale.US)}",
                            query = label,
                            subtitle = sub ?: "Google suggestion",
                            url = null,
                            isDirectAnswer = false
                        )
                    }
                    else -> {
                        if (raw.lowercase(Locale.US) == normalizedOriginal && desc.isBlank()) continue
                        SearchResult.WebSuggestion(
                            id = "gsug_${raw.lowercase(Locale.US)}",
                            query = raw,
                            subtitle = desc.takeIf { it.isNotBlank() },
                            url = null,
                            isDirectAnswer = false
                        )
                    }
                }

                val dedupeKey = "${suggestion.query.lowercase(Locale.US)}|${suggestion.url.orEmpty().lowercase(Locale.US)}"
                if (seen.add(dedupeKey)) {
                    out += suggestion
                }
            }
            out
        }.getOrDefault(emptyList())
    }
}

enum class WeatherRefreshStatus {
    IDLE,
    FETCHING,
    SUCCESS,
    MISSING_PERMISSION,
    LOCATION_SERVICES_DISABLED,
    NO_LOCATION_FIX,
    OFFLINE,
    NETWORK_ERROR
}

/**
 * Opt-in, keyless, zero-polling HTTPS engine for Weather/Rain/AQI (Open-Meteo),
 * Live Currency FX rates (Frankfurter), and live Google Search suggestions.
 *
 * Battery & Privacy invariants:
 * - Master switch [OrbitPrefs.onlineFeaturesEnabled] defaults to `false`: zero sockets opened when OFF.
 * - Zero background WorkManager/AlarmManager polling; network only runs on Home resume (if stale >45m)
 *   or explicit user search (`? <prompt>`, `g <prompt>`, currency query, or 4+ char Google-only query).
 * - Location reads ONLY cached last-known locations and single-shot FUSED/NETWORK coarse fixes
 *   — NEVER activates GPS radio, NEVER calls `requestLocationUpdates`, and rounds coordinates to ~1.1 km.
 * - Strict connect/read timeouts and failure backoff so flaky links never burn battery.
 */
class OnlineFeaturesEngine(
    private val context: Context,
    private val store: OrbitStore
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val weatherMutex = Mutex()
    private val fxMutex = Mutex()
    private val _weatherStatus = MutableStateFlow(WeatherRefreshStatus.IDLE)
    val weatherStatus: StateFlow<WeatherRefreshStatus> = _weatherStatus.asStateFlow()
    private val suggestCacheLock = Any()
    private val suggestCache = object : LinkedHashMap<String, Pair<Long, List<SearchResult.WebSuggestion>>>(SUGGEST_CACHE_MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, Pair<Long, List<SearchResult.WebSuggestion>>>?
        ): Boolean = size > SUGGEST_CACHE_MAX_ENTRIES
    }

    @Volatile
    private var lastWeatherFailureMs: Long = 0L

    @Volatile
    private var lastFxFailureMs: Long = 0L

    @Volatile
    private var lastSuggestFailureMs: Long = 0L

    @Volatile
    private var consecutiveSuggestFailures: Int = 0

    private sealed interface CoordinateResolution {
        data class Found(val lat: Double, val lon: Double, val label: String) : CoordinateResolution
        data object MissingPermission : CoordinateResolution
        data object LocationServicesDisabled : CoordinateResolution
        data object NoFix : CoordinateResolution
    }

    fun hasCoarseLocationPermission(): Boolean {
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return coarse || fine
    }

    fun isDeviceLocationEnabled(): Boolean {
        return runCatching {
            context.getSystemService(LocationManager::class.java)?.isLocationEnabled == true
        }.getOrDefault(false)
    }

    fun clearWeatherFailureBackoff() {
        lastWeatherFailureMs = 0L
    }

    fun requestWeatherRefreshAsync(scope: CoroutineScope, force: Boolean = true): Job =
        scope.launch { refreshWeatherIfNeeded(force = force) }

    @Volatile
    private var cachedNetworkAvailable: Boolean = false

    @Volatile
    private var cachedNetworkAtMs: Long = 0L

    fun isNetworkAvailable(): Boolean {
        val now = System.currentTimeMillis()
        if (cachedNetworkAtMs > 0L && (now - cachedNetworkAtMs) in 0L until 2_000L) {
            return cachedNetworkAvailable
        }
        val available = runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
            val active = cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(active) ?: return@runCatching false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        }.getOrDefault(false)
        cachedNetworkAvailable = available
        cachedNetworkAtMs = now
        return available
    }

    /**
     * Resolves coordinates strictly using coarse/fused providers (zero GPS wake):
     * 1) Fresh (<6h) cached fix from FUSED, NETWORK, PASSIVE, or GPS last-known location
     * 2) Single-shot coarse `getCurrentLocation` on FUSED (8s) then NETWORK (5s) (zero polling)
     * 3) Stale (<=72h) cached fix fallback for ~1.1 km neighborhood weather
     * 4) User's saved manual weather city coordinates
     */
    internal suspend fun resolveCoordinates(prefs: OrbitPrefs): Triple<Double, Double, String>? {
        return when (val result = resolveCoordinatesDetailed(prefs)) {
            is CoordinateResolution.Found -> Triple(result.lat, result.lon, result.label)
            CoordinateResolution.MissingPermission,
            CoordinateResolution.LocationServicesDisabled,
            CoordinateResolution.NoFix -> null
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun resolveCoordinatesDetailed(prefs: OrbitPrefs): CoordinateResolution {
        var passiveFailure: CoordinateResolution? = null
        if (prefs.passiveLocationEnabled) {
            if (hasCoarseLocationPermission()) {
                val lm = context.getSystemService(LocationManager::class.java)
                if (lm != null) {
                    val now = System.currentTimeMillis()
                    val providers = listOf(
                        LocationManager.FUSED_PROVIDER,
                        LocationManager.NETWORK_PROVIDER,
                        LocationManager.PASSIVE_PROVIDER,
                        LocationManager.GPS_PROVIDER
                    )
                    val cachedCandidates = providers.mapNotNull { provider ->
                        runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
                            ?.let { loc -> loc.time to (loc.latitude to loc.longitude) }
                    }
                    val fresh = OnlineCachePolicy.selectBestCachedLocation(
                        candidates = cachedCandidates,
                        nowMs = now,
                        maxAgeMs = OnlineCachePolicy.PASSIVE_LOCATION_MAX_AGE_MS
                    )
                    if (fresh != null) {
                        return CoordinateResolution.Found(
                            OnlineCachePolicy.roundCoarseCoordinate(fresh.first),
                            OnlineCachePolicy.roundCoarseCoordinate(fresh.second),
                            ""
                        )
                    }

                    val locationEnabled = runCatching { lm.isLocationEnabled }.getOrDefault(true)
                    if (locationEnabled) {
                        // Single-shot coarse-only lookup (never GPS_PROVIDER)
                        val current = fetchSingleShotCoarseLocation(
                            lm,
                            LocationManager.FUSED_PROVIDER,
                            FUSED_LOCATION_TIMEOUT_MS
                        ) ?: fetchSingleShotCoarseLocation(
                            lm,
                            LocationManager.NETWORK_PROVIDER,
                            NETWORK_LOCATION_TIMEOUT_MS
                        )
                        if (current != null &&
                            current.latitude.isFinite() &&
                            current.longitude.isFinite() &&
                            current.latitude in -90.0..90.0 &&
                            current.longitude in -180.0..180.0
                        ) {
                            return CoordinateResolution.Found(
                                OnlineCachePolicy.roundCoarseCoordinate(current.latitude),
                                OnlineCachePolicy.roundCoarseCoordinate(current.longitude),
                                ""
                            )
                        }
                    }

                    val staleFallback = OnlineCachePolicy.selectBestCachedLocation(
                        candidates = cachedCandidates,
                        nowMs = System.currentTimeMillis(),
                        maxAgeMs = OnlineCachePolicy.STALE_LOCATION_FALLBACK_MAX_AGE_MS
                    )
                    if (staleFallback != null) {
                        return CoordinateResolution.Found(
                            OnlineCachePolicy.roundCoarseCoordinate(staleFallback.first),
                            OnlineCachePolicy.roundCoarseCoordinate(staleFallback.second),
                            ""
                        )
                    }
                    passiveFailure = if (!locationEnabled) {
                        CoordinateResolution.LocationServicesDisabled
                    } else {
                        CoordinateResolution.NoFix
                    }
                } else {
                    passiveFailure = CoordinateResolution.NoFix
                }
            } else {
                passiveFailure = CoordinateResolution.MissingPermission
            }
        }
        val manualLat = prefs.manualWeatherLat
        val manualLon = prefs.manualWeatherLon
        if (manualLat != null &&
            manualLon != null &&
            manualLat.isFinite() &&
            manualLon.isFinite() &&
            manualLat in -90.0..90.0 &&
            manualLon in -180.0..180.0
        ) {
            return CoordinateResolution.Found(
                OnlineCachePolicy.roundCoarseCoordinate(manualLat),
                OnlineCachePolicy.roundCoarseCoordinate(manualLon),
                prefs.manualWeatherCity.trim()
            )
        }
        return passiveFailure ?: CoordinateResolution.MissingPermission
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchSingleShotCoarseLocation(
        lm: LocationManager,
        provider: String,
        timeoutMs: Long
    ): Location? {
        if (runCatching { !lm.isProviderEnabled(provider) }.getOrDefault(false)) return null
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val signal = CancellationSignal()
                cont.invokeOnCancellation { runCatching { signal.cancel() } }
                runCatching {
                    lm.getCurrentLocation(
                        provider,
                        signal,
                        context.mainExecutor
                    ) { loc ->
                        if (cont.isActive) cont.resume(loc)
                    }
                }.onFailure {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    /**
     * Refreshes weather snapshot if opt-in weather is enabled and cache is stale (or [force] is true).
     * Returns true if a fresh snapshot was saved.
     */
    suspend fun refreshWeatherIfNeeded(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val prefs = store.prefs.value
        val now = System.currentTimeMillis()
        val netAvailable = isNetworkAvailable()
        if (!OnlineCachePolicy.canPerformNetworkCall(prefs, netAvailable, prefs.onlineWeatherEnabled)) {
            if (prefs.onlineFeaturesEnabled && prefs.onlineWeatherEnabled && !netAvailable) {
                _weatherStatus.value = WeatherRefreshStatus.OFFLINE
                OrbitLog.w(TAG, "Weather refresh skipped: network unavailable")
            }
            return@withContext false
        }
        if (!force && !OnlineCachePolicy.isWeatherStale(store.weatherCache.value, now)) {
            return@withContext false
        }
        if (!force && OnlineCachePolicy.isWeatherInBackoff(lastWeatherFailureMs, store.weatherCache.value != null, now)) {
            return@withContext false
        }

        weatherMutex.withLock {
            val innerNow = System.currentTimeMillis()
            if (!force && !OnlineCachePolicy.isWeatherStale(store.weatherCache.value, innerNow)) {
                return@withLock false
            }
            if (!force && OnlineCachePolicy.isWeatherInBackoff(lastWeatherFailureMs, store.weatherCache.value != null, innerNow)) {
                return@withLock false
            }
            _weatherStatus.value = WeatherRefreshStatus.FETCHING
            try {
                val resolved = resolveCoordinatesDetailed(store.prefs.value)
                val coords = when (resolved) {
                    is CoordinateResolution.Found -> resolved
                    CoordinateResolution.MissingPermission -> {
                        _weatherStatus.value = WeatherRefreshStatus.MISSING_PERMISSION
                        OrbitLog.w(TAG, "Weather refresh skipped: missing location permission or manual city")
                        return@withLock false
                    }
                    CoordinateResolution.LocationServicesDisabled -> {
                        _weatherStatus.value = WeatherRefreshStatus.LOCATION_SERVICES_DISABLED
                        OrbitLog.w(TAG, "Weather refresh skipped: device location services disabled")
                        return@withLock false
                    }
                    CoordinateResolution.NoFix -> {
                        _weatherStatus.value = WeatherRefreshStatus.NO_LOCATION_FIX
                        OrbitLog.w(TAG, "Weather refresh skipped: no location fix available")
                        return@withLock false
                    }
                }
                val (lat, lon, locationLabel) = coords

                val weatherUrl = String.format(
                    Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f&current=temperature_2m,apparent_temperature,weather_code,is_day&hourly=precipitation_probability&forecast_days=2&timezone=auto",
                    lat,
                    lon
                )
                val body = httpGet(weatherUrl)
                if (body == null) {
                    lastWeatherFailureMs = System.currentTimeMillis()
                    _weatherStatus.value = WeatherRefreshStatus.NETWORK_ERROR
                    OrbitLog.w(TAG, "Weather refresh failed: HTTP request returned null")
                    return@withLock false
                }

                val parsed = runCatching {
                    val root = json.parseToJsonElement(body).jsonObject
                    val current = root["current"]?.jsonObject ?: return@runCatching null
                    val tempC = current["temperature_2m"]?.jsonPrimitive?.doubleOrNull ?: return@runCatching null
                    val feelsC = current["apparent_temperature"]?.jsonPrimitive?.doubleOrNull ?: tempC
                    val code = current["weather_code"]?.jsonPrimitive?.intOrNull ?: 0
                    val isDay = (current["is_day"]?.jsonPrimitive?.intOrNull ?: 1) == 1
                    val currentTimeIso = current["time"]?.jsonPrimitive?.contentOrNull

                    val hourlyObj = root["hourly"]?.jsonObject
                    val hourlyTimes = hourlyObj?.get("time")?.jsonArray
                        ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                        ?: emptyList()
                    val hourlyPrecip = hourlyObj?.get("precipitation_probability")?.jsonArray
                        ?.map { it.jsonPrimitive.intOrNull }
                        ?: emptyList()
                    val maxRainPct = OnlineCachePolicy.computeNext6HourMaxPrecip(
                        currentTimeIso = currentTimeIso,
                        hourlyTimes = hourlyTimes,
                        hourlyPrecip = hourlyPrecip
                    )

                    CachedWeatherSnapshot(
                        locationLabel = locationLabel,
                        temperatureC = tempC,
                        apparentTempC = feelsC,
                        weatherCode = code,
                        precipitationProbPct = maxRainPct.coerceIn(0, 100),
                        usAqi = null,
                        isDay = isDay,
                        lat = lat,
                        lon = lon,
                        fetchedAtMs = System.currentTimeMillis()
                    )
                }.getOrNull()

                if (parsed != null) {
                    lastWeatherFailureMs = 0L
                    store.saveWeatherCache(parsed)
                    _weatherStatus.value = WeatherRefreshStatus.SUCCESS
                    true
                } else {
                    lastWeatherFailureMs = System.currentTimeMillis()
                    _weatherStatus.value = WeatherRefreshStatus.NETWORK_ERROR
                    OrbitLog.w(TAG, "Weather refresh failed: could not parse response")
                    false
                }
            } catch (e: CancellationException) {
                if (_weatherStatus.value == WeatherRefreshStatus.FETCHING) {
                    _weatherStatus.value = WeatherRefreshStatus.IDLE
                }
                throw e
            }
        }
    }

    /**
     * Resolves a human-entered city name to coarse coordinates via Open-Meteo Geocoding API once
     * so manual weather requires zero location permissions.
     */
    suspend fun geocodeCity(cityQuery: String): GeocodedCity? = withContext(Dispatchers.IO) {
        val prefs = store.prefs.value
        val trimmed = cityQuery.trim()
        if (trimmed.length < 2) return@withContext null
        if (!OnlineCachePolicy.canPerformNetworkCall(prefs, isNetworkAvailable(), featureToggleEnabled = true)) {
            return@withContext null
        }
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val url = "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1&language=en&format=json"
        val body = httpGet(url) ?: return@withContext null
        runCatching {
            val first = json.parseToJsonElement(body).jsonObject["results"]
                ?.jsonArray?.firstOrNull()?.jsonObject ?: return@runCatching null
            val name = first["name"]?.jsonPrimitive?.content ?: trimmed
            val admin1 = first["admin1"]?.jsonPrimitive?.content.orEmpty()
            val countryCode = first["country_code"]?.jsonPrimitive?.content.orEmpty()
            val lat = first["latitude"]?.jsonPrimitive?.doubleOrNull ?: return@runCatching null
            val lon = first["longitude"]?.jsonPrimitive?.doubleOrNull ?: return@runCatching null
            val display = listOf(name, admin1.ifBlank { countryCode }).filter { it.isNotBlank() }.joinToString(", ")
            GeocodedCity(
                displayName = display,
                latitude = OnlineCachePolicy.roundCoarseCoordinate(lat),
                longitude = OnlineCachePolicy.roundCoarseCoordinate(lon)
            )
        }.getOrNull()
    }

    /**
     * Fetches USD-based FX rates from Frankfurter (ECB rates, keyless) on-demand when a currency
     * query is typed and the 6-hour disk cache is missing or stale.
     */
    suspend fun ensureFreshFxRates(force: Boolean = false): CachedFxRates? = withContext(Dispatchers.IO) {
        val cached = store.fxCache.value
        val now = System.currentTimeMillis()
        if (!force && !OnlineCachePolicy.isFxStale(cached, now)) return@withContext cached
        val prefs = store.prefs.value
        if (!OnlineCachePolicy.canPerformNetworkCall(prefs, isNetworkAvailable(), prefs.onlineAnswersEnabled)) {
            return@withContext cached
        }
        if (!force && OnlineCachePolicy.isInBackoff(lastFxFailureMs, now)) {
            return@withContext cached
        }

        fxMutex.withLock {
            val innerCached = store.fxCache.value
            val innerNow = System.currentTimeMillis()
            if (!force && !OnlineCachePolicy.isFxStale(innerCached, innerNow)) return@withLock innerCached
            if (!force && OnlineCachePolicy.isInBackoff(lastFxFailureMs, innerNow)) return@withLock innerCached

            val body = httpGet("https://api.frankfurter.app/latest?from=USD")
            if (body == null) {
                lastFxFailureMs = System.currentTimeMillis()
                return@withLock innerCached
            }

            val parsed = runCatching {
                val root = json.parseToJsonElement(body).jsonObject
                val ratesObj = root["rates"]?.jsonObject ?: return@runCatching null
                val map = HashMap<String, Double>(ratesObj.size + 1)
                map["USD"] = 1.0
                for ((code, elem) in ratesObj) {
                    val v = elem.jsonPrimitive.doubleOrNull
                    if (v != null && v > 0.0) map[code.uppercase(Locale.US)] = v
                }
                if (map.size <= 1) return@runCatching null
                val dateLabel = root["date"]?.jsonPrimitive?.content.orEmpty()
                CachedFxRates(
                    base = "USD",
                    rates = map,
                    dateLabel = dateLabel,
                    fetchedAtMs = System.currentTimeMillis()
                )
            }.getOrNull()

            if (parsed != null) {
                lastFxFailureMs = 0L
                store.saveFxCache(parsed)
                parsed
            } else {
                lastFxFailureMs = System.currentTimeMillis()
                innerCached
            }
        }
    }

    data class CachedGoogleSuggestions(
        val suggestions: List<SearchResult.WebSuggestion>,
        val isExactHit: Boolean
    )

    fun canFetchSuggestionsNow(): Boolean {
        val prefs = store.prefs.value
        if (!OnlineCachePolicy.canPerformNetworkCall(prefs, isNetworkAvailable(), prefs.onlineAnswersEnabled)) {
            return false
        }
        val now = System.currentTimeMillis()
        synchronized(suggestCacheLock) {
            return !OnlineCachePolicy.isSuggestInBackoff(consecutiveSuggestFailures, lastSuggestFailureMs, now)
        }
    }

    /**
     * Non-blocking in-memory cache lookup for Google Search suggestions.
     * Checks exact cache hits first, then prefix-filters recent cached suggestions (MRU order)
     * so typing forward or pressing Space updates suggestions at 0ms.
     */
    fun peekCachedGoogleSuggestions(
        query: String,
        limit: Int = MAX_GOOGLE_SUGGESTIONS
    ): CachedGoogleSuggestions {
        val prefs = store.prefs.value
        if (!prefs.onlineFeaturesEnabled || !prefs.onlineAnswersEnabled || limit <= 0) {
            return CachedGoogleSuggestions(emptyList(), isExactHit = false)
        }
        val clean = query.trim()
        if (clean.length < 2) return CachedGoogleSuggestions(emptyList(), isExactHit = false)

        val lang = Locale.getDefault().language.takeIf { it.isNotBlank() } ?: "en"
        val cleanLower = clean.lowercase(Locale.US)
        val cacheKey = "$lang|$limit|$cleanLower"
        val langPrefix = "$lang|"
        val now = System.currentTimeMillis()

        synchronized(suggestCacheLock) {
            val exact = suggestCache[cacheKey]
            if (exact != null && (now - exact.first) in 0L until SUGGEST_CACHE_TTL_MS) {
                return CachedGoogleSuggestions(exact.second.take(limit), isExactHit = true)
            }

            val entries = suggestCache.entries.toList()
            val matched = ArrayList<SearchResult.WebSuggestion>(limit)
            val seen = HashSet<String>(limit * 2)
            for (i in entries.lastIndex downTo 0) {
                val (key, pair) = entries[i]
                if (!key.startsWith(langPrefix)) continue
                if ((now - pair.first) !in 0L until SUGGEST_CACHE_TTL_MS) continue
                for (suggestion in pair.second) {
                    if (suggestion.isDirectAnswer || !suggestion.url.isNullOrBlank()) continue
                    if (suggestion.query.length > cleanLower.length &&
                        suggestion.query.startsWith(cleanLower, ignoreCase = true)
                    ) {
                        val dedupeKey = suggestion.query.lowercase(Locale.US)
                        if (seen.add(dedupeKey)) {
                            matched += suggestion
                            if (matched.size >= limit) {
                                return CachedGoogleSuggestions(matched, isExactHit = false)
                            }
                        }
                    }
                }
            }
            return CachedGoogleSuggestions(matched, isExactHit = false)
        }
    }

    internal fun putCachedGoogleSuggestionsForTests(
        query: String,
        suggestions: List<SearchResult.WebSuggestion>,
        limit: Int = MAX_GOOGLE_SUGGESTIONS,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        val clean = query.trim()
        if (clean.length < 2) return
        val lang = Locale.getDefault().language.takeIf { it.isNotBlank() } ?: "en"
        val cacheKey = "$lang|$limit|${clean.lowercase(Locale.US)}"
        synchronized(suggestCacheLock) {
            suggestCache[cacheKey] = timestampMs to suggestions
        }
    }

    /**
     * Fetches live Google Search autocomplete suggestions (matching Google Search bar suggestions,
     * including rich entity subtitles, navigation URLs, and calculator answers) when opt-in
     * online features & answers are enabled.
     */
    suspend fun fetchGoogleSuggestions(
        query: String,
        limit: Int = MAX_GOOGLE_SUGGESTIONS
    ): List<SearchResult.WebSuggestion> = withContext(Dispatchers.IO) {
        val prefs = store.prefs.value
        if (!OnlineCachePolicy.canPerformNetworkCall(prefs, isNetworkAvailable(), prefs.onlineAnswersEnabled)) {
            return@withContext emptyList()
        }
        val clean = query.trim()
        if (clean.length < 2) return@withContext emptyList()

        val lang = Locale.getDefault().language.takeIf { it.isNotBlank() } ?: "en"
        val cacheKey = "$lang|$limit|${clean.lowercase(Locale.US)}"
        val now = System.currentTimeMillis()
        synchronized(suggestCacheLock) {
            val cached = suggestCache[cacheKey]
            if (cached != null && (now - cached.first) in 0L until SUGGEST_CACHE_TTL_MS) {
                return@withContext cached.second.take(limit)
            }
            if (OnlineCachePolicy.isSuggestInBackoff(consecutiveSuggestFailures, lastSuggestFailureMs, now)) {
                return@withContext emptyList()
            }
        }

        val encoded = URLEncoder.encode(clean, "UTF-8")
        val url = "https://suggestqueries.google.com/complete/search?client=chrome&hl=$lang&ie=utf-8&oe=utf-8&q=$encoded"
        val connRef = AtomicReference<HttpURLConnection?>(null)
        val completionHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                connRef.getAndSet(null)?.let { conn ->
                    cancelExecutor.execute { runCatching { conn.disconnect() } }
                }
            }
        }
        val body = try {
            ensureActive()
            httpGet(
                urlString = url,
                connectTimeoutMs = SUGGEST_CONNECT_TIMEOUT_MS,
                readTimeoutMs = SUGGEST_READ_TIMEOUT_MS,
                connRef = connRef
            )
        } finally {
            completionHandle?.dispose()
        }
        ensureActive()
        if (body == null) {
            synchronized(suggestCacheLock) {
                consecutiveSuggestFailures = (consecutiveSuggestFailures + 1).coerceAtMost(10)
                lastSuggestFailureMs = System.currentTimeMillis()
            }
            return@withContext emptyList()
        }
        synchronized(suggestCacheLock) {
            consecutiveSuggestFailures = 0
            lastSuggestFailureMs = 0L
        }
        val parsed = GoogleSuggestParser.parse(body, originalQuery = clean, limit = limit)
        if (parsed.isNotEmpty()) {
            synchronized(suggestCacheLock) {
                suggestCache[cacheKey] = System.currentTimeMillis() to parsed
            }
        }
        parsed
    }

    private fun httpGet(
        urlString: String,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS,
        connRef: AtomicReference<HttpURLConnection?>? = null
    ): String? {
        var conn: HttpURLConnection? = null
        var completedCleanly = false
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "OrbitLauncher/1.0 (Android; privacy-first)")
                setRequestProperty("Accept", "application/json, text/javascript, */*;q=0.8")
                setRequestProperty("Connection", "keep-alive")
            }
            connRef?.set(conn)
            val code = conn.responseCode
            if (code !in 200..299) {
                runCatching { conn.errorStream?.close() }
                OrbitLog.w(TAG, "HTTP GET non-2xx: $code")
                return null
            }
            var truncated = false
            val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                val sb = StringBuilder(1024)
                var total = 0
                val buf = CharArray(1024)
                while (true) {
                    val read = reader.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_RESPONSE_CHARS) {
                        truncated = true
                        break
                    }
                    sb.append(buf, 0, read)
                }
                sb.toString()
            }
            if (!truncated) completedCleanly = true
            body
        } catch (t: Throwable) {
            OrbitLog.w(TAG, "HTTP GET failed: ${t.javaClass.simpleName}")
            null
        } finally {
            connRef?.set(null)
            if (!completedCleanly) {
                conn?.disconnect()
            }
        }
    }

    companion object {
        private const val TAG = "OnlineFeatures"
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 6_000
        private const val SUGGEST_CONNECT_TIMEOUT_MS = 2_500
        private const val SUGGEST_READ_TIMEOUT_MS = 3_000
        private const val FUSED_LOCATION_TIMEOUT_MS = 8_000L
        private const val NETWORK_LOCATION_TIMEOUT_MS = 5_000L
        private const val MAX_RESPONSE_CHARS = 128_000
        private const val MAX_GOOGLE_SUGGESTIONS = 5
        private const val SUGGEST_CACHE_MAX_ENTRIES = 64
        private const val SUGGEST_CACHE_TTL_MS = 5L * 60L * 1000L
        private val cancelExecutor by lazy {
            Executors.newSingleThreadExecutor { r ->
                Thread(r, "orbit-http-cancel").apply { isDaemon = true }
            }
        }
    }
}

/**
 * Deferred async Command Palette provider for opt-in online queries:
 * - Explicit `? <prompt>` or `g <prompt>` -> live Google Search suggestions & direct answers.
 * - Automatic Google Search suggestions when the query is at least 4 characters and Google is the ONLY result.
 * - Live currency query (e.g. `100 usd to inr`) -> refreshes 6h FX cache on-demand if missing/stale.
 */
class OnlinePaletteAsyncProvider(
    private val onlineEngine: OnlineFeaturesEngine,
    private val store: OrbitStore
) : AsyncSearchProvider {

    override val isDeferredOnline: Boolean = true

    override fun peekImmediateDeferred(
        query: String,
        googleOnlyResult: Boolean
    ): ImmediateDeferredPreview? {
        val prefs = store.prefs.value
        if (!prefs.onlineFeaturesEnabled || !prefs.onlineAnswersEnabled) return null
        val trimmed = query.trim()
        val prompt = when {
            trimmed.startsWith("?") -> trimmed.removePrefix("?").trim().takeIf { it.length >= 2 }
            trimmed.startsWith("g ", ignoreCase = true) -> trimmed.substring(2).trim().takeIf { it.length >= 2 }
            ExpressionEngine.isCurrencyQuery(trimmed) -> null
            googleOnlyResult && trimmed.length >= AUTO_SUGGEST_MIN_CHARS -> trimmed
            else -> null
        } ?: return null

        val cached = onlineEngine.peekCachedGoogleSuggestions(prompt)
        return ImmediateDeferredPreview(
            results = cached.suggestions,
            isExactCacheHit = cached.isExactHit,
            willFetchOnline = !cached.isExactHit && onlineEngine.canFetchSuggestionsNow()
        )
    }

    override suspend fun search(query: String): List<SearchResult> =
        searchDeferred(query, emptySet(), googleOnlyResult = false, elapsedSinceKeystrokeMs = 0L)

    override suspend fun searchDeferred(
        query: String,
        matchedAppPackages: Set<String>,
        googleOnlyResult: Boolean
    ): List<SearchResult> = searchDeferred(
        query = query,
        matchedAppPackages = matchedAppPackages,
        googleOnlyResult = googleOnlyResult,
        elapsedSinceKeystrokeMs = 0L
    )

    override suspend fun searchDeferred(
        query: String,
        matchedAppPackages: Set<String>,
        googleOnlyResult: Boolean,
        elapsedSinceKeystrokeMs: Long
    ): List<SearchResult> {
        val prefs = store.prefs.value
        if (!prefs.onlineFeaturesEnabled || !prefs.onlineAnswersEnabled) return emptyList()
        val trimmed = query.trim()

        // 1. Explicit `? <prompt>` -> actual Google Search suggestions (0ms on cache hit)
        if (trimmed.startsWith("?")) {
            val prompt = trimmed.removePrefix("?").trim()
            if (prompt.length < 2) return emptyList()
            val cached = onlineEngine.peekCachedGoogleSuggestions(prompt)
            if (cached.isExactHit) return cached.suggestions
            val waitMs = (EXPLICIT_SUGGEST_TOTAL_DEBOUNCE_MS - elapsedSinceKeystrokeMs).coerceAtLeast(0L)
            if (waitMs > 0L) delay(waitMs)
            return onlineEngine.fetchGoogleSuggestions(prompt)
        }

        // 2. Explicit `g <prompt>` -> live Google Search suggestions (0ms on cache hit)
        if (trimmed.startsWith("g ", ignoreCase = true)) {
            val prompt = trimmed.substring(2).trim()
            if (prompt.length < 2) return emptyList()
            val cached = onlineEngine.peekCachedGoogleSuggestions(prompt)
            if (cached.isExactHit) return cached.suggestions
            val waitMs = (EXPLICIT_SUGGEST_TOTAL_DEBOUNCE_MS - elapsedSinceKeystrokeMs).coerceAtLeast(0L)
            if (waitMs > 0L) delay(waitMs)
            return onlineEngine.fetchGoogleSuggestions(prompt)
        }

        // 3. Live currency conversion when cache was missing or stale (never fall through to Google Suggest)
        if (ExpressionEngine.isCurrencyQuery(trimmed)) {
            val before = store.fxCache.value
            val now = System.currentTimeMillis()
            if (before == null || OnlineCachePolicy.isFxStale(before, now)) {
                val fresh = onlineEngine.ensureFreshFxRates(force = false) ?: return emptyList()
                val match = ExpressionEngine.evaluateCurrency(trimmed, fresh) as? ExpressionMatch.Answer
                    ?: return emptyList()
                return listOf(
                    SearchResult.Calculation(
                        id = "calc_$trimmed",
                        query = trimmed,
                        formattedResult = match.value,
                        subtitle = match.detail
                    )
                )
            }
            return emptyList()
        }

        // 4. Automatic Google Search suggestions when >= 4 characters and Google is the ONLY result (0ms on cache hit)
        if (googleOnlyResult && trimmed.length >= AUTO_SUGGEST_MIN_CHARS) {
            val cached = onlineEngine.peekCachedGoogleSuggestions(trimmed)
            if (cached.isExactHit) return cached.suggestions
            val waitMs = (AUTO_SUGGEST_TOTAL_DEBOUNCE_MS - elapsedSinceKeystrokeMs).coerceAtLeast(0L)
            if (waitMs > 0L) delay(waitMs)
            return onlineEngine.fetchGoogleSuggestions(trimmed)
        }

        return emptyList()
    }

    companion object {
        const val AUTO_SUGGEST_MIN_CHARS = 4
        internal const val EXPLICIT_SUGGEST_TOTAL_DEBOUNCE_MS = 45L
        internal const val AUTO_SUGGEST_TOTAL_DEBOUNCE_MS = 85L
    }
}
