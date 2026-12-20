package com.orbit.launcher.edge

data class CleanLinkResult(
    val original: String,
    val cleaned: String,
    val removedCount: Int
) {
    val isDirty: Boolean get() = removedCount > 0 && cleaned != original
}

/**
 * Pure Kotlin local tracking-parameter & referral stripper for copied links.
 * Preserves functional parameters (e.g. YouTube `v`/`t`, search `q`) while stripping
 * tracking params across universal ad networks and major social/shopping hosts.
 */
object LinkCleaner {

    private val TRACKING_PREFIXES = arrayOf(
        "utm_",
        "pd_rd_",
        "pf_rd_",
        "hsa_",
        "_hs",
        "mc_",
        "oly_",
        "pk_",
        "mtm_",
        "yclid"
    )

    private val UNIVERSAL_TRACKING_KEYS = hashSetOf(
        "fbclid",
        "gclid",
        "gbraid",
        "wbraid",
        "dclid",
        "msclkid",
        "twclid",
        "ttclid",
        "sccid",
        "s_cid",
        "cmpid",
        "icid",
        "mkt_tok",
        "vero_id",
        "wickedid",
        "ref_src",
        "ref_url",
        "share_url",
        "share_id",
        "igshid",
        "igsh",
        "mibextid",
        "rdid",
        "rdt",
        "sender_device",
        "is_from_webapp",
        "is_copy_url"
    )

    private val YOUTUBE_TRACKING_KEYS = hashSetOf("si", "pp", "feature")
    private val SPOTIFY_TRACKING_KEYS = hashSetOf("si", "context", "pt")
    private val X_TRACKING_KEYS = hashSetOf("s", "t")
    private val AMAZON_TRACKING_KEYS = hashSetOf(
        "ref",
        "ref_",
        "tag",
        "linkcode",
        "camp",
        "creative",
        "creativeasin",
        "psc",
        "qid",
        "sr",
        "keywords",
        "sprefix",
        "crid",
        "dib",
        "dib_tag",
        "content-id",
        "th"
    )

    private val AMAZON_PATH_REF_REGEX = Regex("/ref=[^/?#]*", RegexOption.IGNORE_CASE)

    fun clean(rawUrl: String): CleanLinkResult {
        val original = rawUrl.trim()
        if (original.isEmpty()) return CleanLinkResult(original, original, 0)

        val lowerStart = original.lowercase()
        val hasHttpScheme = lowerStart.startsWith("http://") || lowerStart.startsWith("https://")
        val hasWwwPrefix = lowerStart.startsWith("www.")
        if (!hasHttpScheme && !hasWwwPrefix) {
            return CleanLinkResult(original, original, 0)
        }

        // Split off #fragment first
        val hashIdx = original.indexOf('#')
        val withoutFragment = if (hashIdx >= 0) original.substring(0, hashIdx) else original
        val fragment = if (hashIdx >= 0) original.substring(hashIdx) else ""

        // Split off ?query
        val queryIdx = withoutFragment.indexOf('?')
        val basePart = if (queryIdx >= 0) withoutFragment.substring(0, queryIdx) else withoutFragment
        val queryPart = if (queryIdx >= 0) withoutFragment.substring(queryIdx + 1) else ""

        val schemeEnd = if (hasHttpScheme) basePart.indexOf("://") + 3 else 0
        val pathStartRel = basePart.indexOf('/', schemeEnd)
        val authorityAndPrefix = if (pathStartRel >= 0) basePart.substring(0, pathStartRel) else basePart
        val rawPath = if (pathStartRel >= 0) basePart.substring(pathStartRel) else ""
        val host = authorityAndPrefix.substring(schemeEnd)
            .substringAfter('@')
            .substringBefore(':')
            .lowercase()

        if (host.isEmpty()) {
            return CleanLinkResult(original, original, 0)
        }

        var removedCount = 0
        var cleanedPath = rawPath

        val isAmazon = host.contains("amazon.") || host.startsWith("amzn.")
        if (isAmazon && cleanedPath.isNotEmpty() && AMAZON_PATH_REF_REGEX.containsMatchIn(cleanedPath)) {
            val stripped = AMAZON_PATH_REF_REGEX.replace(cleanedPath, "")
            cleanedPath = if (stripped.isEmpty()) "/" else stripped
            removedCount++
        }

        val keptParams = ArrayList<String>()
        if (queryPart.isNotEmpty()) {
            val pairs = queryPart.split('&')
            for (pair in pairs) {
                if (pair.isEmpty()) continue
                val key = pair.substringBefore('=').lowercase()
                if (shouldStripParam(host, isAmazon, key)) {
                    removedCount++
                } else {
                    keptParams += pair
                }
            }
        }

        if (removedCount == 0) {
            return CleanLinkResult(original, original, 0)
        }

        val rebuilt = buildString(original.length) {
            append(authorityAndPrefix)
            append(cleanedPath)
            if (keptParams.isNotEmpty()) {
                append('?')
                append(keptParams.joinToString("&"))
            }
            append(fragment)
        }

        return CleanLinkResult(
            original = original,
            cleaned = rebuilt,
            removedCount = removedCount
        )
    }

    private fun shouldStripParam(host: String, isAmazon: Boolean, key: String): Boolean {
        if (key.isEmpty()) return false
        for (prefix in TRACKING_PREFIXES) {
            if (key.startsWith(prefix)) return true
        }
        if (key in UNIVERSAL_TRACKING_KEYS) return true
        if (isYouTubeHost(host) && key in YOUTUBE_TRACKING_KEYS) return true
        if (isSpotifyHost(host) && key in SPOTIFY_TRACKING_KEYS) return true
        if (isXHost(host) && key in X_TRACKING_KEYS) return true
        if (isAmazon && key in AMAZON_TRACKING_KEYS) return true
        return false
    }

    private fun isYouTubeHost(host: String): Boolean =
        host == "youtu.be" || host == "youtube.com" || host.endsWith(".youtube.com")

    private fun isSpotifyHost(host: String): Boolean =
        host == "open.spotify.com" || host == "spotify.link"

    private fun isXHost(host: String): Boolean =
        host == "x.com" || host.endsWith(".x.com") || host == "twitter.com" || host.endsWith(".twitter.com")
}
