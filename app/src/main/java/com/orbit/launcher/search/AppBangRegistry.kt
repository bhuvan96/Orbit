package com.orbit.launcher.search

import com.orbit.launcher.core.CustomAppBang
import com.orbit.launcher.core.TextSnippet
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

data class AppBangMatch(
    val bangId: String,
    val prefix: String,
    val appTitle: String,
    val query: String,
    val targetUri: String,
    val preferredPackage: String? = null
)

/**
 * Pure Kotlin zero-network Raycast-style app bangs (`yt `, `maps `, `gpt `, `amz `, `wa `, etc.),
 * user-defined custom bangs, and `;trigger` reusable text snippet matcher.
 */
object AppBangRegistry {

    const val MAX_CUSTOM_BANGS = 40
    const val MAX_BANG_URL_CHARS = 512

    private val safeSchemes = listOf("https://", "http://", "geo:", "mailto:", "tel:")

    fun isSafeBangUrlTemplate(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_BANG_URL_CHARS) return false
        if (trimmed.any { it.code < 32 }) return false
        val lower = trimmed.lowercase(Locale.US)
        return safeSchemes.any { lower.startsWith(it) }
    }

    private fun formatCustomUri(template: String, encoded: String): String {
        val trimmed = template.trim()
        return when {
            trimmed.contains("{q}") -> trimmed.replace("{q}", encoded)
            trimmed.contains("%s") -> trimmed.replace("%s", encoded)
            else -> trimmed + encoded
        }
    }

    private data class BangSpec(
        val id: String,
        val triggers: Set<String>,
        val bangOnlyTriggers: Set<String> = emptySet(),
        val appTitle: String,
        val preferredPackage: String?,
        val buildUri: (rawQuery: String, encoded: String) -> String
    )

    private val specs = listOf(
        BangSpec(
            id = "yt",
            triggers = setOf("yt", "youtube"),
            appTitle = "YouTube",
            preferredPackage = "com.google.android.youtube",
            buildUri = { _, enc -> "https://www.youtube.com/results?search_query=$enc" }
        ),
        BangSpec(
            id = "maps",
            triggers = setOf("maps"),
            bangOnlyTriggers = setOf("map"),
            appTitle = "Google Maps",
            preferredPackage = "com.google.android.apps.maps",
            buildUri = { _, enc -> "geo:0,0?q=$enc" }
        ),
        BangSpec(
            id = "gpt",
            triggers = setOf("gpt", "chatgpt"),
            bangOnlyTriggers = setOf("ai"),
            appTitle = "ChatGPT",
            preferredPackage = "com.openai.chatgpt",
            buildUri = { _, enc -> "https://chatgpt.com/?q=$enc" }
        ),
        BangSpec(
            id = "amz",
            triggers = setOf("amz", "amazon"),
            appTitle = "Amazon",
            preferredPackage = "com.amazon.mShop.android.shopping",
            buildUri = { _, enc -> "https://www.amazon.com/s?k=$enc" }
        ),
        BangSpec(
            id = "wa",
            triggers = setOf("wa", "whatsapp"),
            appTitle = "WhatsApp",
            preferredPackage = "com.whatsapp",
            buildUri = { raw, enc ->
                val digits = raw.filter { it.isDigit() }
                if (digits.length in 8..15 && raw.all { it.isDigit() || it == '+' || it == ' ' || it == '-' || it == '(' || it == ')' }) {
                    "https://wa.me/$digits"
                } else {
                    "https://api.whatsapp.com/send?text=$enc"
                }
            }
        ),
        BangSpec(
            id = "wiki",
            triggers = setOf("wiki", "wikipedia"),
            appTitle = "Wikipedia",
            preferredPackage = "org.wikipedia",
            buildUri = { _, enc -> "https://en.wikipedia.org/wiki/Special:Search?search=$enc" }
        ),
        BangSpec(
            id = "sp",
            triggers = setOf("sp", "spotify"),
            appTitle = "Spotify",
            preferredPackage = "com.spotify.music",
            buildUri = { _, enc -> "https://open.spotify.com/search/${enc.replace("+", "%20")}" }
        ),
        BangSpec(
            id = "reddit",
            triggers = setOf("r", "reddit"),
            appTitle = "Reddit",
            preferredPackage = "com.reddit.frontpage",
            buildUri = { _, enc -> "https://www.reddit.com/search/?q=$enc" }
        )
    )

    fun match(rawQuery: String, customBangs: List<CustomAppBang> = emptyList()): AppBangMatch? {
        val trimmed = rawQuery.trim()
        val firstSpace = trimmed.indexOf(' ')
        if (firstSpace <= 0) return null
        val rawPrefix = trimmed.substring(0, firstSpace)
        val hasBangPrefix = rawPrefix.startsWith("!")
        val prefix = rawPrefix.removePrefix("!").lowercase(Locale.US)
        val body = trimmed.substring(firstSpace + 1).trim()
        if (body.isEmpty() || prefix.isEmpty()) return null

        val custom = customBangs.firstOrNull {
            it.prefix.removePrefix("!").lowercase(Locale.US) == prefix &&
                isSafeBangUrlTemplate(it.urlTemplate)
        }
        if (custom != null) {
            val encoded = URLEncoder.encode(body, StandardCharsets.UTF_8.name())
            return AppBangMatch(
                bangId = "custom_${custom.id}",
                prefix = prefix,
                appTitle = custom.label.ifBlank { prefix },
                query = body,
                targetUri = formatCustomUri(custom.urlTemplate, encoded),
                preferredPackage = custom.preferredPackage?.trim()?.takeIf { it.isNotEmpty() }
            )
        }

        val spec = specs.firstOrNull {
            prefix in it.triggers || (hasBangPrefix && prefix in it.bangOnlyTriggers)
        } ?: return null
        val encoded = URLEncoder.encode(body, StandardCharsets.UTF_8.name())
        return AppBangMatch(
            bangId = spec.id,
            prefix = prefix,
            appTitle = spec.appTitle,
            query = body,
            targetUri = spec.buildUri(body, encoded),
            preferredPackage = spec.preferredPackage
        )
    }

    fun matchSnippets(rawQuery: String, snippets: List<TextSnippet>, limit: Int = 5): List<TextSnippet> {
        val trimmed = rawQuery.trim()
        if (!trimmed.startsWith(";")) return emptyList()
        if (snippets.isEmpty()) return emptyList()
        val needle = trimmed.removePrefix(";").trim().lowercase(Locale.US)
        if (needle.isEmpty()) return snippets.take(limit)

        val scored = ArrayList<Pair<Int, TextSnippet>>(snippets.size)
        for (snip in snippets) {
            val trig = snip.trigger.lowercase(Locale.US)
            val lbl = snip.label.lowercase(Locale.US)
            val score = when {
                trig == needle -> 200
                trig.startsWith(needle) -> 150
                lbl.startsWith(needle) -> 120
                trig.contains(needle) -> 90
                lbl.contains(needle) -> 70
                snip.body.lowercase(Locale.US).contains(needle) -> 40
                else -> 0
            }
            if (score > 0) scored += score to snip
        }
        return scored
            .sortedWith(compareByDescending<Pair<Int, TextSnippet>> { it.first }.thenBy { it.second.trigger })
            .take(limit)
            .map { it.second }
    }
}
