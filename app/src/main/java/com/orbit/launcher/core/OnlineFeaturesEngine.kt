package com.orbit.launcher.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.content.ContextCompat
import com.orbit.launcher.search.AsyncSearchProvider
import com.orbit.launcher.search.ExpressionEngine
import com.orbit.launcher.search.ExpressionMatch
import com.orbit.launcher.search.SearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure Kotlin TTL, backoff, and coordinate privacy policy for Phase 9 opt-in online features.
 * Tested directly in JVM unit tests.
 */
object OnlineCachePolicy {
    const val WEATHER_TTL_MS: Long = 45L * 60L * 1000L // 45 minutes
    const val FX_TTL_MS: Long = 6L * 60L * 60L * 1000L // 6 hours
    const val FAILURE_BACKOFF_MS: Long = 10L * 60L * 1000L // 10 minutes
    const val SUGGEST_FAILURE_BACKOFF_MS: Long = 45L * 1000L // 45 seconds after consecutive failures
    const val SUGGEST_FAILURE_THRESHOLD: Int = 2
    const val PASSIVE_LOCATION_MAX_AGE_MS: Long = 6L * 60L * 60L * 1000L // 6 hours

    /** Rounds latitude/longitude to 2 decimals (~1.1 km neighborhood grid) before leaving device. */
    fun roundCoarseCoordinate(value: Double): Double = (value * 100.0).roundToInt() / 100.0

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
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isNetworkAvailable(): Boolean {
        return runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }.getOrDefault(false)
    }

    /**
     * Resolves coordinates strictly passively (last-known passive/network fix only — zero GPS wake),
     * falling back cleanly to the user's saved manual city coordinates.
     */
    @SuppressLint("MissingPermission")
    private fun resolveCoordinates(prefs: OrbitPrefs): Triple<Double, Double, String>? {
        if (prefs.passiveLocationEnabled && hasCoarseLocationPermission()) {
            val lm = context.getSystemService(LocationManager::class.java)
            if (lm != null) {
                val now = System.currentTimeMillis()
                val candidates = listOf(LocationManager.PASSIVE_PROVIDER, LocationManager.NETWORK_PROVIDER)
                    .mapNotNull { provider ->
                        runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
                    }
                    .filter { loc -> loc.time > 0L && (now - loc.time) <= OnlineCachePolicy.PASSIVE_LOCATION_MAX_AGE_MS }
                    .sortedByDescending { it.time }

                val best: Location? = candidates.firstOrNull()
                if (best != null) {
                    val lat = OnlineCachePolicy.roundCoarseCoordinate(best.latitude)
                    val lon = OnlineCachePolicy.roundCoarseCoordinate(best.longitude)
                    val savedLat = prefs.manualWeatherLat
                    val savedLon = prefs.manualWeatherLon
                    val nearSavedCity = savedLat != null && savedLon != null &&
                        abs(lat - savedLat) <= 0.25 && abs(lon - savedLon) <= 0.25
                    val label = if (nearSavedCity && prefs.manualWeatherCity.isNotBlank()) {
                        prefs.manualWeatherCity
                    } else {
                        "Nearby"
                    }
                    return Triple(lat, lon, label)
                }
            }
        }
        val manualLat = prefs.manualWeatherLat
        val manualLon = prefs.manualWeatherLon
        if (manualLat != null && manualLon != null) {
            return Triple(
                OnlineCachePolicy.roundCoarseCoordinate(manualLat),
                OnlineCachePolicy.roundCoarseCoordinate(manualLon),
                prefs.manualWeatherCity.ifBlank { "Saved City" }
            )
        }
        return null
    }

    /**
     * Refreshes weather snapshot if opt-in weather is enabled and cache is stale (or [force] is true).
     * Returns true if a fresh snapshot was saved.
     */
    suspend fun refreshWeatherIfNeeded(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val prefs = store.prefs.value
        val now = System.currentTimeMillis()
        if (!OnlineCachePolicy.canPerformNetworkCall(prefs, isNetworkAvailable(), prefs.onlineWeatherEnabled)) {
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
            val coords = resolveCoordinates(store.prefs.value) ?: return@withLock false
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

                // Best-effort AQI lookup (optional, never blocks weather card)
                val aqiUrl = String.format(
                    Locale.US,
                    "https://air-quality-api.open-meteo.com/v1/air-quality?latitude=%.2f&longitude=%.2f&current=us_aqi",
                    lat,
                    lon
                )
                val usAqi = httpGet(aqiUrl)?.let { aqiBody ->
                    runCatching {
                        json.parseToJsonElement(aqiBody).jsonObject["current"]
                            ?.jsonObject?.get("us_aqi")?.jsonPrimitive?.intOrNull
                    }.getOrNull()
                }

                CachedWeatherSnapshot(
                    locationLabel = locationLabel,
                    temperatureC = tempC,
                    apparentTempC = feelsC,
                    weatherCode = code,
                    precipitationProbPct = maxRainPct.coerceIn(0, 100),
                    usAqi = usAqi,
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

        val cacheKey = clean.lowercase(Locale.US)
        val now = System.currentTimeMillis()
        synchronized(suggestCacheLock) {
            val cached = suggestCache[cacheKey]
            if (cached != null && (now - cached.first) < SUGGEST_CACHE_TTL_MS) {
                return@withContext cached.second.take(limit)
            }
        }
        if (OnlineCachePolicy.isSuggestInBackoff(consecutiveSuggestFailures, lastSuggestFailureMs, now)) {
            return@withContext emptyList()
        }

        val lang = Locale.getDefault().language.takeIf { it.isNotBlank() } ?: "en"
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
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "OrbitLauncher/1.0 (Android; privacy-first)")
                setRequestProperty("Accept", "application/json, text/javascript, */*;q=0.8")
            }
            if (conn.responseCode !in 200..299) return null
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
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    companion object {
        private const val TIMEOUT_MS = 3_500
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
