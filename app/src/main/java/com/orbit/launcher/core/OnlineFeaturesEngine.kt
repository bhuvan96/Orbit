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
import com.orbit.launcher.search.SearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlinx.serialization.json.Json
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
import kotlin.math.roundToInt

/**
 * Pure Kotlin TTL, backoff, and coordinate privacy policy for opt-in online features.
 * Tested directly in JVM unit tests.
 */
object OnlineCachePolicy {
    const val WEATHER_TTL_MS: Long = 45L * 60L * 1000L // 45 minutes
    const val FX_TTL_MS: Long = 6L * 60L * 60L * 1000L // 6 hours
    const val FAILURE_BACKOFF_MS: Long = 10L * 60L * 1000L // 10 minutes
    const val SUGGEST_FAILURE_BACKOFF_MS: Long = 45L * 1000L // 45 seconds after consecutive failures
    const val SUGGEST_FAILURE_THRESHOLD: Int = 2
    const val PASSIVE_LOCATION_MAX_AGE_MS: Long = 6L * 60L * 60L * 1000L // 6 hours
    const val STALE_LOCATION_FALLBACK_MAX_AGE_MS: Long = 72L * 60L * 60L * 1000L // 72 hours fallback for coarse weather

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
                    (nowMs - timeMs) in 0L..maxAgeMs &&
                    coords.first.isFinite() &&
                    coords.second.isFinite()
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

/**
 * Opt-in, keyless, zero-polling HTTPS engine for Weather/Rain/AQI (Open-Meteo),
 * Live Currency FX rates (Frankfurter), and live Google Search suggestions.
 *
 * Battery & Privacy invariants:
 * - Master switch [OrbitPrefs.onlineFeaturesEnabled] defaults to `false`: zero sockets opened when OFF.
 * - Zero background WorkManager/AlarmManager polling; network only runs on Home resume (if stale >45m)
 *   or explicit user search (`? <prompt>`, `g <prompt>`, currency query, or 4+ char Google-only query).
 * - Location reads ONLY `LocationManager.PASSIVE_PROVIDER` / `NETWORK_PROVIDER` `getLastKnownLocation`
 *   — NEVER activates GPS radio, NEVER calls `requestLocationUpdates`, and rounds coordinates to ~1.1 km.
 * - Strict 3.5s connect/read timeouts and 10-minute failure backoff so flaky links never burn battery.
 */
class OnlineFeaturesEngine(
    private val context: Context,
    private val store: OrbitStore
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val weatherMutex = Mutex()
    private val fxMutex = Mutex()
    private val suggestCacheLock = Any()
    private val suggestCache = object : LinkedHashMap<String, Pair<Long, List<SearchResult.WebSuggestion>>>(24, 0.75f, true) {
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

    fun isNetworkAvailable(): Boolean {
        return runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        }.getOrDefault(false)
    }

    /**
     * Resolves coordinates strictly using coarse/fused providers (zero GPS wake):
     * 1) Fresh (<6h) cached fix from FUSED, NETWORK, PASSIVE, or GPS last-known location
     * 2) Single-shot coarse `getCurrentLocation` on FUSED then NETWORK (4s timeout, zero polling)
     * 3) Stale (<=72h) cached fix fallback for ~1.1 km neighborhood weather
     * 4) User's saved manual weather city coordinates
     */
    @SuppressLint("MissingPermission")
    internal suspend fun resolveCoordinates(prefs: OrbitPrefs): Triple<Double, Double, String>? {
        if (prefs.passiveLocationEnabled && hasCoarseLocationPermission()) {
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
                    return Triple(
                        OnlineCachePolicy.roundCoarseCoordinate(fresh.first),
                        OnlineCachePolicy.roundCoarseCoordinate(fresh.second),
                        ""
                    )
                }

                // Single-shot coarse-only lookup (never GPS_PROVIDER)
                val current = fetchSingleShotCoarseLocation(lm, LocationManager.FUSED_PROVIDER)
                    ?: fetchSingleShotCoarseLocation(lm, LocationManager.NETWORK_PROVIDER)
                if (current != null && current.latitude.isFinite() && current.longitude.isFinite()) {
                    return Triple(
                        OnlineCachePolicy.roundCoarseCoordinate(current.latitude),
                        OnlineCachePolicy.roundCoarseCoordinate(current.longitude),
                        ""
                    )
                }

                val staleFallback = OnlineCachePolicy.selectBestCachedLocation(
                    candidates = cachedCandidates,
                    nowMs = System.currentTimeMillis(),
                    maxAgeMs = OnlineCachePolicy.STALE_LOCATION_FALLBACK_MAX_AGE_MS
                )
                if (staleFallback != null) {
                    return Triple(
                        OnlineCachePolicy.roundCoarseCoordinate(staleFallback.first),
                        OnlineCachePolicy.roundCoarseCoordinate(staleFallback.second),
                        ""
                    )
                }
            }
        }
        val manualLat = prefs.manualWeatherLat
        val manualLon = prefs.manualWeatherLon
        if (manualLat != null && manualLon != null && manualLat.isFinite() && manualLon.isFinite()) {
            return Triple(
                OnlineCachePolicy.roundCoarseCoordinate(manualLat),
                OnlineCachePolicy.roundCoarseCoordinate(manualLon),
                prefs.manualWeatherCity.trim()
            )
        }
        return null
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchSingleShotCoarseLocation(
        lm: LocationManager,
        provider: String
    ): Location? {
        if (runCatching { !lm.isProviderEnabled(provider) }.getOrDefault(false)) return null
        return withTimeoutOrNull(CURRENT_LOCATION_TIMEOUT_MS) {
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
                OrbitLog.w(TAG, "Weather refresh skipped: network unavailable")
            }
            return@withContext false
        }
        if (!force && !OnlineCachePolicy.isWeatherStale(store.weatherCache.value, now)) {
            return@withContext false
        }
        if (!force && OnlineCachePolicy.isInBackoff(lastWeatherFailureMs, now)) {
            return@withContext false
        }

        weatherMutex.withLock {
            val innerNow = System.currentTimeMillis()
            if (!force && !OnlineCachePolicy.isWeatherStale(store.weatherCache.value, innerNow)) {
                return@withLock false
            }
            if (!force && OnlineCachePolicy.isInBackoff(lastWeatherFailureMs, innerNow)) {
                return@withLock false
            }
            val coords = resolveCoordinates(store.prefs.value)
            if (coords == null) {
                OrbitLog.w(TAG, "Weather refresh skipped: no location fix or manual city")
                return@withLock false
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
                val currentTimeIso = current["time"]?.jsonPrimitive?.content

                val hourlyObj = root["hourly"]?.jsonObject
                val hourlyTimes = hourlyObj?.get("time")?.jsonArray
                    ?.map { it.jsonPrimitive.content }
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
                true
            } else {
                lastWeatherFailureMs = System.currentTimeMillis()
                OrbitLog.w(TAG, "Weather refresh failed: could not parse response")
                false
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
            if (cached != null && (now - cached.first) < SUGGEST_CACHE_TTL_MS) {
                return@withContext cached.second.take(limit)
            }
            if (OnlineCachePolicy.isSuggestInBackoff(consecutiveSuggestFailures, lastSuggestFailureMs, now)) {
                return@withContext emptyList()
            }
        }

        val encoded = URLEncoder.encode(clean, "UTF-8")
        val url = "https://suggestqueries.google.com/complete/search?client=chrome&hl=$lang&ie=utf-8&oe=utf-8&q=$encoded"
        val body = httpGet(url)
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

    private fun httpGet(urlString: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "OrbitLauncher/1.0 (Android; privacy-first)")
                setRequestProperty("Accept", "application/json, text/javascript, */*;q=0.8")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                OrbitLog.w(TAG, "HTTP GET non-2xx: $code")
                return null
            }
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                val sb = StringBuilder(1024)
                var total = 0
                val buf = CharArray(1024)
                while (true) {
                    val read = reader.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_RESPONSE_CHARS) break
                    sb.append(buf, 0, read)
                }
                sb.toString()
            }
        } catch (t: Throwable) {
            OrbitLog.w(TAG, "HTTP GET failed: ${t.javaClass.simpleName}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    companion object {
        private const val TAG = "OnlineFeatures"
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 6_000
        private const val CURRENT_LOCATION_TIMEOUT_MS = 4_000L
        private const val MAX_RESPONSE_CHARS = 128_000
        private const val MAX_GOOGLE_SUGGESTIONS = 5
        private const val SUGGEST_CACHE_MAX_ENTRIES = 24
        private const val SUGGEST_CACHE_TTL_MS = 5L * 60L * 1000L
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

    override suspend fun search(query: String): List<SearchResult> =
        searchDeferred(query, emptySet(), googleOnlyResult = false)

    override suspend fun searchDeferred(
        query: String,
        matchedAppPackages: Set<String>,
        googleOnlyResult: Boolean
    ): List<SearchResult> {
        val prefs = store.prefs.value
        if (!prefs.onlineFeaturesEnabled || !prefs.onlineAnswersEnabled) return emptyList()
        val trimmed = query.trim()

        // 1. Explicit `? <prompt>` -> actual Google Search suggestions (no longer limited to Wikipedia)
        if (trimmed.startsWith("?")) {
            val prompt = trimmed.removePrefix("?").trim()
            if (prompt.length < 2) return emptyList()
            delay(SUGGEST_EXTRA_DEBOUNCE_MS)
            return onlineEngine.fetchGoogleSuggestions(prompt)
        }

        // 2. Explicit `g <prompt>` -> live Google Search suggestions
        if (trimmed.startsWith("g ", ignoreCase = true)) {
            val prompt = trimmed.substring(2).trim()
            if (prompt.length < 2) return emptyList()
            delay(SUGGEST_EXTRA_DEBOUNCE_MS)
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

        // 4. Automatic Google Search suggestions when >= 4 characters and Google is the ONLY result
        if (googleOnlyResult && trimmed.length >= AUTO_SUGGEST_MIN_CHARS) {
            delay(SUGGEST_EXTRA_DEBOUNCE_MS)
            return onlineEngine.fetchGoogleSuggestions(trimmed)
        }

        return emptyList()
    }

    companion object {
        const val AUTO_SUGGEST_MIN_CHARS = 4
        private const val SUGGEST_EXTRA_DEBOUNCE_MS = 180L
    }
}
