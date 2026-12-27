package com.orbit.launcher.smartspace

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import androidx.core.content.ContextCompat
import com.orbit.launcher.core.InstantPlaceCard
import com.orbit.launcher.core.PlaceBranchPin
import com.orbit.launcher.core.PlaceCardActionType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class PassiveLocationFix(
    val latitude: Double,
    val longitude: Double,
    val timestampMs: Long
)

enum class PlaceMatchReason {
    NEARBY,
    NAVIGATED_TO,
    CALENDAR_EVENT,
    ANY_BRANCH_NEARBY
}

data class ActivePlaceMatch(
    val card: InstantPlaceCard,
    val reason: PlaceMatchReason,
    val distanceMeters: Int? = null,
    val matchedEventTitle: String? = null,
    val matchedBranchLabel: String? = null
)

data class NearbyBrandHit(
    val cardId: String,
    val matchedPoiName: String,
    val distanceMeters: Int,
    val checkedAtMs: Long,
    val checkedLat: Double,
    val checkedLon: Double
)

data class ParsedPlaceLocation(
    val latitude: Double,
    val longitude: Double,
    val label: String? = null
)

/**
 * Zero-battery unlock-time place matcher.
 *
 * Uses ONLY:
 * 1) OS-cached passive/network location read once on Home resume (zero GPS activation,
 *    zero background location updates, zero polling).
 * 2) Upcoming/active Calendar events as a zero-GPS fallback when an event title or location
 *    matches a configured Instant Place Card.
 */
object InstantPlaceCardEngine {

    const val MAX_LOCATION_AGE_MS = 20L * 60L * 1000L
    const val CALENDAR_LEAD_MS = 30L * 60L * 1000L
    const val NAV_MEMORY_TTL_MS = 45L * 60L * 1000L
    const val BRAND_CHECK_MIN_MOVE_METERS = 400.0
    const val BRAND_CHECK_TTL_MS = 30L * 60L * 1000L
    private const val EARTH_RADIUS_METERS = 6_371_000.0
    private val json = Json { ignoreUnknownKeys = true }

    private fun matchesKeywordsOrName(haystackLower: String, card: InstantPlaceCard): Boolean {
        val keywords = card.calendarKeywords
            .map { it.trim().lowercase(Locale.US) }
            .filter { it.isNotEmpty() }
        return if (keywords.isNotEmpty()) {
            keywords.any { kw -> haystackLower.contains(kw) }
        } else {
            val cardName = card.name.trim().lowercase(Locale.US)
            cardName.length >= 4 && haystackLower.contains(cardName)
        }
    }

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val radLat1 = Math.toRadians(lat1)
        val radLat2 = Math.toRadians(lat2)
        val a = sin(dLat / 2.0).pow(2) +
            cos(radLat1) * cos(radLat2) * sin(dLon / 2.0).pow(2)
        val c = 2.0 * asin(sqrt(a.coerceIn(0.0, 1.0)))
        return EARTH_RADIUS_METERS * c
    }

    fun evaluate(
        cards: List<InstantPlaceCard>,
        location: PassiveLocationFix?,
        calendarEvents: List<CalendarEventItem>,
        nowMs: Long,
        dismissedCardIds: Set<String> = emptySet(),
        navMemory: NavigationDestinationMemory? = null,
        nearbyBrandHit: NearbyBrandHit? = null
    ): ActivePlaceMatch? {
        if (cards.isEmpty()) return null
        val eligible = cards.filter { it.enabled && it.id !in dismissedCardIds && it.name.isNotBlank() }
        if (eligible.isEmpty()) return null

        val freshLocation = location?.takeIf {
            it.latitude.isFinite() &&
                it.longitude.isFinite() &&
                (nowMs - it.timestampMs) in 0L..MAX_LOCATION_AGE_MS
        }

        // Layer 1: Saved Branches (primary pin + extraPins)
        if (freshLocation != null) {
            var bestCard: InstantPlaceCard? = null
            var bestDist = Double.MAX_VALUE
            var bestBranchLabel: String? = null

            fun considerPin(card: InstantPlaceCard, pLat: Double?, pLon: Double?, branchLabel: String?) {
                if (pLat == null || pLon == null || !pLat.isFinite() || !pLon.isFinite()) return
                val dist = haversineMeters(freshLocation.latitude, freshLocation.longitude, pLat, pLon)
                if (dist <= card.radiusMeters.toDouble() && dist < bestDist) {
                    bestDist = dist
                    bestCard = card
                    bestBranchLabel = branchLabel?.trim()?.takeIf { it.isNotEmpty() }
                }
            }

            for (card in eligible) {
                considerPin(card, card.latitude, card.longitude, null)
                for (pin in card.extraPins) {
                    considerPin(card, pin.latitude, pin.longitude, pin.label)
                }
            }
            if (bestCard != null) {
                return ActivePlaceMatch(
                    card = bestCard!!,
                    reason = PlaceMatchReason.NEARBY,
                    distanceMeters = bestDist.roundToInt().coerceAtLeast(0),
                    matchedBranchLabel = bestBranchLabel
                )
            }
        }

        // Layer 2: Navigation-Destination Memory (Google Maps / Waze, 45m TTL)
        if (navMemory != null && (nowMs - navMemory.capturedAtMs) in 0L..NAV_MEMORY_TTL_MS) {
            val navHay = navMemory.text.lowercase(Locale.US)
            for (card in eligible) {
                if (matchesKeywordsOrName(navHay, card)) {
                    return ActivePlaceMatch(
                        card = card,
                        reason = PlaceMatchReason.NAVIGATED_TO
                    )
                }
            }
        }

        // Layer 3: Upcoming / Active Calendar Event (30m lead)
        if (calendarEvents.isNotEmpty()) {
            val activeEvents = calendarEvents.filter { ev ->
                nowMs in (ev.startMs - CALENDAR_LEAD_MS)..ev.endMs
            }
            for (ev in activeEvents) {
                val hay = "${ev.title} ${ev.location.orEmpty()}".lowercase(Locale.US)
                for (card in eligible) {
                    if (matchesKeywordsOrName(hay, card)) {
                        return ActivePlaceMatch(
                            card = card,
                            reason = PlaceMatchReason.CALENDAR_EVENT,
                            matchedEventTitle = ev.title
                        )
                    }
                }
            }
        }

        // Layer 4: On-Unlock OpenStreetMap "Any Branch" hit
        if (nearbyBrandHit != null && (nowMs - nearbyBrandHit.checkedAtMs) in 0L..MAX_LOCATION_AGE_MS) {
            val brandCard = eligible.firstOrNull {
                it.matchAnyBranchOnline && it.id == nearbyBrandHit.cardId
            }
            if (brandCard != null) {
                return ActivePlaceMatch(
                    card = brandCard,
                    reason = PlaceMatchReason.ANY_BRANCH_NEARBY,
                    distanceMeters = nearbyBrandHit.distanceMeters,
                    matchedBranchLabel = nearbyBrandHit.matchedPoiName
                )
            }
        }

        return null
    }

    fun hasFineLocationPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

    fun shouldRunOnlineBrandCheck(
        lastCheckedFix: PassiveLocationFix?,
        currentFix: PassiveLocationFix,
        nowMs: Long
    ): Boolean {
        if (lastCheckedFix == null) return true
        val ageMs = nowMs - lastCheckedFix.timestampMs
        if (ageMs < 0L || ageMs >= BRAND_CHECK_TTL_MS) return true
        val moved = haversineMeters(
            lastCheckedFix.latitude,
            lastCheckedFix.longitude,
            currentFix.latitude,
            currentFix.longitude
        )
        return moved >= BRAND_CHECK_MIN_MOVE_METERS
    }

    fun parseOverpassBrandMatch(
        responseJson: String,
        cards: List<InstantPlaceCard>,
        originLat: Double,
        originLon: Double,
        nowMs: Long
    ): NearbyBrandHit? {
        if (responseJson.isBlank()) return null
        val eligible = cards.filter { it.enabled && it.matchAnyBranchOnline && it.name.isNotBlank() }
        if (eligible.isEmpty()) return null
        return runCatching {
            val root = json.parseToJsonElement(responseJson).jsonObject
            val elements = root["elements"]?.jsonArray ?: return@runCatching null
            var bestHit: NearbyBrandHit? = null
            var bestDist = Double.MAX_VALUE

            for (el in elements) {
                val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
                val tags = obj["tags"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: continue
                val poiName = tags["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (poiName.isEmpty()) continue

                val center = obj["center"]?.let { runCatching { it.jsonObject }.getOrNull() }
                val lat = obj["lat"]?.jsonPrimitive?.doubleOrNull
                    ?: center?.get("lat")?.jsonPrimitive?.doubleOrNull
                val lon = obj["lon"]?.jsonPrimitive?.doubleOrNull
                    ?: center?.get("lon")?.jsonPrimitive?.doubleOrNull
                val coords = validLatLon(lat, lon) ?: continue

                val dist = haversineMeters(originLat, originLon, coords.first, coords.second)
                val lowerPoi = poiName.lowercase(Locale.US)
                for (card in eligible) {
                    if (matchesKeywordsOrName(lowerPoi, card) && dist < bestDist) {
                        bestDist = dist
                        bestHit = NearbyBrandHit(
                            cardId = card.id,
                            matchedPoiName = poiName,
                            distanceMeters = dist.roundToInt().coerceAtLeast(0),
                            checkedAtMs = nowMs,
                            checkedLat = originLat,
                            checkedLon = originLon
                        )
                    }
                }
            }
            bestHit
        }.getOrNull()
    }

    suspend fun queryAnyBranchNearby(
        context: Context,
        cards: List<InstantPlaceCard>,
        location: PassiveLocationFix,
        nowMs: Long = System.currentTimeMillis()
    ): NearbyBrandHit? {
        val onlineCards = cards.filter { it.enabled && it.matchAnyBranchOnline && it.name.isNotBlank() }
        if (onlineCards.isEmpty()) return null
        val radius = if (hasFineLocationPermission(context)) 350 else 1200
        val lat = String.format(Locale.US, "%.5f", location.latitude)
        val lon = String.format(Locale.US, "%.5f", location.longitude)
        val overpassQuery = "[out:json][timeout:5];nwr[\"name\"](around:$radius,$lat,$lon);out center 50;"

        val body = withContext(Dispatchers.IO) {
            runCatching {
                val url = URL("https://overpass-api.de/api/interpreter")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5_000
                    readTimeout = 5_000
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                    setRequestProperty("User-Agent", "OrbitLauncher/1.0")
                }
                try {
                    val encoded = "data=" + URLEncoder.encode(overpassQuery, "UTF-8")
                    conn.outputStream.use { it.write(encoded.toByteArray(Charsets.UTF_8)) }
                    if (conn.responseCode !in 200..299) return@runCatching null
                    BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                        val sb = StringBuilder(4096)
                        val buf = CharArray(2048)
                        var total = 0
                        while (total < 262_144) {
                            val n = reader.read(buf)
                            if (n <= 0) break
                            sb.append(buf, 0, n)
                            total += n
                        }
                        sb.toString()
                    }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
        } ?: return null

        return parseOverpassBrandMatch(
            responseJson = body,
            cards = onlineCards,
            originLat = location.latitude,
            originLon = location.longitude,
            nowMs = nowMs
        )
    }

    fun hasCoarseLocationPermission(context: Context): Boolean {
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

    private val PIN_3D_4D_REGEX = Regex("""!3d(-?\d+\.\d+)!4d(-?\d+\.\d+)""")
    private val AT_COORDS_REGEX = Regex("""@(-?\d+\.\d+),(-?\d+\.\d+)""")
    private val QUERY_OR_GEO_REGEX = Regex("""(?:[?&](?:q|ll|query)=|geo:)(-?\d+\.\d+),(-?\d+\.\d+)""")
    private val PLAIN_COORDS_REGEX = Regex("""^\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*$""")
    private val SHORT_MAPS_URL_REGEX = Regex(
        """https?://(?:maps\.app\.goo\.gl|goo\.gl/maps)/\S+""",
        RegexOption.IGNORE_CASE
    )
    private val MAPS_PLACE_NAME_REGEX = Regex("""/maps/place/([^/?#]+)""")

    private fun validLatLon(lat: Double?, lon: Double?): Pair<Double, Double>? {
        if (lat == null || lon == null) return null
        if (!lat.isFinite() || !lon.isFinite()) return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return lat to lon
    }

    fun isShortMapsUrl(input: String): Boolean =
        SHORT_MAPS_URL_REGEX.containsMatchIn(input)

    fun extractPlaceNameFromMapsUrl(url: String): String? {
        val raw = MAPS_PLACE_NAME_REGEX.find(url)?.groupValues?.getOrNull(1) ?: return null
        return runCatching {
            URLDecoder.decode(raw, "UTF-8").replace('+', ' ').trim().takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    fun parseCoordinatesOrMapsUrl(input: String): ParsedPlaceLocation? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        val extractedLabel = extractPlaceNameFromMapsUrl(trimmed)

        fun tryRegex(regex: Regex): ParsedPlaceLocation? {
            val match = regex.find(trimmed) ?: return null
            val lat = match.groupValues[1].toDoubleOrNull()
            val lon = match.groupValues[2].toDoubleOrNull()
            val (safeLat, safeLon) = validLatLon(lat, lon) ?: return null
            return ParsedPlaceLocation(safeLat, safeLon, extractedLabel)
        }

        return tryRegex(PIN_3D_4D_REGEX)
            ?: tryRegex(AT_COORDS_REGEX)
            ?: tryRegex(QUERY_OR_GEO_REGEX)
            ?: tryRegex(PLAIN_COORDS_REGEX)
    }

    suspend fun resolveLocationInput(context: Context, rawInput: String): ParsedPlaceLocation? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        parseCoordinatesOrMapsUrl(trimmed)?.let { return it }

        var geocodeQuery = trimmed
        val shortUrlMatch = SHORT_MAPS_URL_REGEX.find(trimmed)?.value
        if (shortUrlMatch != null) {
            val resolvedUrl = withContext(Dispatchers.IO) { followRedirects(shortUrlMatch) }
            if (!resolvedUrl.isNullOrBlank()) {
                parseCoordinatesOrMapsUrl(resolvedUrl)?.let { parsed ->
                    return parsed
                }
                extractPlaceNameFromMapsUrl(resolvedUrl)?.let { placeName ->
                    geocodeQuery = placeName
                }
            }
        }

        return geocodePlaceQuery(context, geocodeQuery)
    }

    private fun followRedirects(initialUrl: String): String? {
        var current = initialUrl
        repeat(4) {
            val next = runCatching {
                val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 5_000
                    readTimeout = 5_000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "OrbitLauncher/1.0")
                }
                try {
                    val code = conn.responseCode
                    if (code in 300..399) {
                        val loc = conn.getHeaderField("Location")
                        if (!loc.isNullOrBlank()) URL(URL(current), loc).toString() else null
                    } else {
                        null
                    }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull() ?: return current
            if (next == current) return current
            current = next
        }
        return current
    }

    private suspend fun geocodePlaceQuery(context: Context, query: String): ParsedPlaceLocation? {
        val appContext = context.applicationContext
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(appContext, Locale.getDefault())
        return withTimeoutOrNull(6_000L) {
            suspendCancellableCoroutine { cont ->
                runCatching {
                    geocoder.getFromLocationName(
                        query,
                        1,
                        object : Geocoder.GeocodeListener {
                            override fun onGeocode(addresses: MutableList<Address>) {
                                val first = addresses.firstOrNull()
                                val coords = validLatLon(first?.latitude, first?.longitude)
                                if (coords != null && first != null) {
                                    val label = first.featureName?.takeIf { it.isNotBlank() }
                                        ?: first.thoroughfare?.takeIf { it.isNotBlank() }
                                        ?: first.locality?.takeIf { it.isNotBlank() }
                                    cont.resume(ParsedPlaceLocation(coords.first, coords.second, label))
                                } else {
                                    cont.resume(null)
                                }
                            }

                            override fun onError(errorMessage: String?) {
                                cont.resume(null)
                            }
                        }
                    )
                }.onFailure {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun readPassiveLocation(context: Context): PassiveLocationFix? {
        if (!hasCoarseLocationPermission(context)) return null
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        val candidates = listOf(
            LocationManager.FUSED_PROVIDER,
            LocationManager.PASSIVE_PROVIDER,
            LocationManager.NETWORK_PROVIDER
        )
        var best: Location? = null
        for (provider in candidates) {
            val loc = runCatching { lm.getLastKnownLocation(provider) }.getOrNull() ?: continue
            if (!loc.latitude.isFinite() || !loc.longitude.isFinite()) continue
            if (best == null || loc.time > best.time) {
                best = loc
            }
        }
        val fix = best ?: return null
        return PassiveLocationFix(
            latitude = fix.latitude,
            longitude = fix.longitude,
            timestampMs = fix.time
        )
    }

    fun findExistingCardForQuickSave(
        cards: List<InstantPlaceCard>,
        targetPackage: String,
        placeName: String
    ): InstantPlaceCard? {
        val cleanPkg = targetPackage.trim()
        if (cleanPkg.isNotEmpty()) {
            cards.firstOrNull {
                it.targetPackage.trim().equals(cleanPkg, ignoreCase = true)
            }?.let { return it }
        }
        val cleanName = placeName.trim()
        if (cleanName.isNotEmpty()) {
            return cards.firstOrNull {
                it.name.trim().equals(cleanName, ignoreCase = true)
            }
        }
        return null
    }

    fun buildQuickSaveCard(
        id: String = UUID.randomUUID().toString(),
        name: String,
        location: PassiveLocationFix?,
        hasFineLocation: Boolean,
        actionType: PlaceCardActionType,
        targetPackage: String = "",
        targetShortcutId: String = "",
        targetShortcutLabel: String = "",
        passImageFileName: String? = null,
        matchAnyBranchOnline: Boolean = false
    ): InstantPlaceCard {
        val coords = location?.let { validLatLon(it.latitude, it.longitude) }
        val cleanName = name.trim().take(60)
        return InstantPlaceCard(
            id = id.trim().ifEmpty { UUID.randomUUID().toString() },
            name = cleanName,
            latitude = coords?.first,
            longitude = coords?.second,
            radiusMeters = if (hasFineLocation) 350 else 1500,
            actionType = actionType,
            targetPackage = targetPackage.trim(),
            targetShortcutId = targetShortcutId.trim().take(128),
            targetShortcutLabel = targetShortcutLabel.trim().take(60),
            passImageFileName = passImageFileName?.trim()?.takeIf { it.isNotEmpty() },
            enabled = true,
            matchAnyBranchOnline = matchAnyBranchOnline
        )
    }

    fun appendBranchPinIfDistinct(
        existing: InstantPlaceCard,
        lat: Double,
        lon: Double,
        label: String = "",
        minSeparationMeters: Double = 100.0
    ): InstantPlaceCard {
        val coords = validLatLon(lat, lon) ?: return existing
        if (existing.extraPins.size >= 10) return existing
        val cleanLabel = label.trim().take(60)
        val primary = validLatLon(existing.latitude, existing.longitude)
        if (primary == null) {
            return existing.copy(
                latitude = coords.first,
                longitude = coords.second,
                subtitle = if (existing.subtitle.isBlank() && cleanLabel.isNotBlank()) cleanLabel else existing.subtitle
            )
        }
        if (haversineMeters(primary.first, primary.second, coords.first, coords.second) < minSeparationMeters) {
            return existing
        }
        val nearExistingExtra = existing.extraPins.any { pin ->
            haversineMeters(pin.latitude, pin.longitude, coords.first, coords.second) < minSeparationMeters
        }
        if (nearExistingExtra) return existing

        return existing.copy(
            extraPins = existing.extraPins + PlaceBranchPin(
                latitude = coords.first,
                longitude = coords.second,
                label = cleanLabel
            )
        )
    }
}
