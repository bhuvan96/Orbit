package com.orbit.launcher.edge

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.orbit.launcher.core.CachedFxRates
import com.orbit.launcher.search.ClipKind
import com.orbit.launcher.search.ClipboardItem
import com.orbit.launcher.search.ExpressionEngine
import com.orbit.launcher.search.ExpressionMatch
import java.text.DecimalFormat
import java.util.Locale

sealed interface ClipboardIntentAction {
    data class CleanAndShare(
        val originalUrl: String,
        val cleanedUrl: String,
        val removedCount: Int
    ) : ClipboardIntentAction

    data class InstantAnswer(
        val expression: String,
        val answer: String,
        val detail: String
    ) : ClipboardIntentAction

    data class NavigateAddress(
        val address: String
    ) : ClipboardIntentAction

    data class PinCode(
        val code: String,
        val label: String
    ) : ClipboardIntentAction

    data class ShowQr(
        val content: String,
        val isWifi: Boolean
    ) : ClipboardIntentAction
}

data class ClipboardIntentResult(
    val item: ClipboardItem,
    val action: ClipboardIntentAction,
    val title: String,
    val subtitle: String,
    val chipLabel: String
)

/**
 * Classifies the latest clipboard item into a 1-tap contextual superpower
 * fusing LinkCleaner, ExpressionEngine, Maps geo intents, FloatingPinCardOverlay, and QrCodeEncoder.
 */
object ClipboardIntentResolver {

    private val STANDALONE_TEMP_REGEX = Regex(
        """^\s*(-?\d+(?:\.\d+)?)\s*°?\s*([fFcC])\s*$"""
    )

    private val STREET_ADDRESS_REGEX = Regex(
        """^\s*\d{1,6}(?:\s+[A-Za-z0-9.'#-]+)+\s+(?:St|Street|Ave|Avenue|Rd|Road|Blvd|Boulevard|Dr|Drive|Ln|Lane|Ct|Court|Way|Pl|Place|Pkwy|Parkway|Cir|Circle|Ter|Terrace|Hwy|Highway)\b\.?(?:[,\s]+[A-Za-z0-9.\s,#-]+)?$""",
        RegexOption.IGNORE_CASE
    )

    private val ISO_DATE_REGEX = Regex("""^\d{4}-\d{1,2}-\d{1,2}$""")
    private val MULTI_HYPHEN_DIGITS_REGEX = Regex("""^\d+(?:-\d+)+$""")
    private val CONFIRMATION_CODE_REGEX = Regex("""^[A-Za-z0-9-]{5,24}$""")

    private val TEMP_FORMAT_TL = ThreadLocal.withInitial { DecimalFormat("#,##0.#") }

    fun resolve(
        item: ClipboardItem,
        fxRates: CachedFxRates? = null
    ): ClipboardIntentResult? {
        val raw = item.text.trim()
        if (raw.isEmpty()) return null

        // 1. Wi-Fi QR credentials string
        if (isWifiQrString(raw)) {
            val ssid = extractWifiSsid(raw)
            return ClipboardIntentResult(
                item = item,
                action = ClipboardIntentAction.ShowQr(content = raw, isWifi = true),
                title = if (!ssid.isNullOrBlank()) "Wi-Fi • $ssid" else "Wi-Fi QR",
                subtitle = "Show scannable Wi-Fi QR code",
                chipLabel = "Wi-Fi QR"
            )
        }

        // 2. Dirty URL with tracking parameters
        val cleanResult = LinkCleaner.clean(raw)
        if (cleanResult.isDirty) {
            val host = extractHost(cleanResult.cleaned)
            val title = if (host.isNotBlank()) "Clean URL • $host" else "Tracking Link Detected"
            val n = cleanResult.removedCount
            return ClipboardIntentResult(
                item = item,
                action = ClipboardIntentAction.CleanAndShare(
                    originalUrl = cleanResult.original,
                    cleanedUrl = cleanResult.cleaned,
                    removedCount = n
                ),
                title = title,
                subtitle = "Strips $n tracker${if (n == 1) "" else "s"} before sharing",
                chipLabel = "Clean & Share"
            )
        }

        // 3. Standalone temperature (e.g. 72F, 22C) or ExpressionEngine answer (math/unit/tip/date/FX)
        resolveTemperatureShortcut(raw)?.let { answer ->
            return ClipboardIntentResult(
                item = item,
                action = answer,
                title = answer.answer,
                subtitle = answer.detail,
                chipLabel = "Copy ${answer.answer}"
            )
        }

        if (item.kind != ClipKind.CODE &&
            item.kind != ClipKind.PHONE &&
            !ISO_DATE_REGEX.matches(raw) &&
            !MULTI_HYPHEN_DIGITS_REGEX.matches(raw)
        ) {
            val exprMatch = ExpressionEngine.evaluate(raw, fxRates = fxRates)
            if (exprMatch is ExpressionMatch.Answer && exprMatch.value != raw) {
                return ClipboardIntentResult(
                    item = item,
                    action = ClipboardIntentAction.InstantAnswer(
                        expression = raw,
                        answer = exprMatch.value,
                        detail = exprMatch.detail
                    ),
                    title = exprMatch.value,
                    subtitle = exprMatch.detail,
                    chipLabel = "Copy ${exprMatch.value}"
                )
            }
        }

        // 4. Physical street address
        if (item.kind != ClipKind.LINK &&
            item.kind != ClipKind.PHONE &&
            !raw.contains('@')
        ) {
            val singleLine = raw.replace(Regex("\\s+"), " ").trim()
            if (singleLine.length in 10..160 && STREET_ADDRESS_REGEX.matches(singleLine)) {
                return ClipboardIntentResult(
                    item = item,
                    action = ClipboardIntentAction.NavigateAddress(singleLine),
                    title = singleLine,
                    subtitle = "Open directions in Maps",
                    chipLabel = "Navigate"
                )
            }
        }

        // 5. Numeric OTP or Alphanumeric Confirmation / Order Code
        if (isPinCodeCandidate(raw, item.kind)) {
            val label = if (item.kind == ClipKind.CODE && raw.all { it.isDigit() }) {
                "Copied Code"
            } else {
                "Confirmation #"
            }
            return ClipboardIntentResult(
                item = item,
                action = ClipboardIntentAction.PinCode(code = raw, label = label),
                title = raw,
                subtitle = "Float over any app for quick entry",
                chipLabel = "Pin Card"
            )
        }

        // 6. Clean URL -> Show QR Code
        if (item.kind == ClipKind.LINK) {
            val host = extractHost(raw)
            return ClipboardIntentResult(
                item = item,
                action = ClipboardIntentAction.ShowQr(content = raw, isWifi = false),
                title = if (host.isNotBlank()) "QR • $host" else "Link QR Code",
                subtitle = "Share scannable QR 100% offline",
                chipLabel = "Show QR"
            )
        }

        return null
    }

    fun buildMapsNavigationIntent(address: String): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(address)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun launchAddressNavigation(context: Context, address: String): Boolean {
        val geoIntent = buildMapsNavigationIntent(address)
        val launchedGeo = runCatching {
            context.startActivity(geoIntent)
            true
        }.getOrDefault(false)
        if (launchedGeo) return true

        val webIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/maps/search/?api=1&query=${Uri.encode(address)}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(webIntent)
            true
        }.getOrDefault(false)
    }

    private fun isWifiQrString(raw: String): Boolean =
        raw.startsWith("WIFI:", ignoreCase = true) &&
            (raw.endsWith(";;") || raw.contains("S:", ignoreCase = true))

    private fun extractWifiSsid(raw: String): String? {
        val start = raw.indexOf("S:", ignoreCase = true)
        if (start < 0) return null
        val rest = raw.substring(start + 2)
        val sb = StringBuilder()
        var i = 0
        while (i < rest.length) {
            val c = rest[i]
            if (c == '\\' && i + 1 < rest.length) {
                sb.append(rest[i + 1])
                i += 2
            } else if (c == ';') {
                break
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString().trim().takeIf { it.isNotEmpty() }
    }

    private fun resolveTemperatureShortcut(raw: String): ClipboardIntentAction.InstantAnswer? {
        val m = STANDALONE_TEMP_REGEX.matchEntire(raw) ?: return null
        val value = m.groupValues[1].toDoubleOrNull() ?: return null
        val unit = m.groupValues[2].lowercase(Locale.US)
        val (converted, targetUnit, srcUnit) = if (unit == "f") {
            Triple((value - 32.0) * 5.0 / 9.0, "°C", "°F")
        } else {
            Triple(value * 9.0 / 5.0 + 32.0, "°F", "°C")
        }
        if (!converted.isFinite()) return null
        val formattedSrc = "${TEMP_FORMAT_TL.get()!!.format(value)}$srcUnit"
        val formattedOut = "${TEMP_FORMAT_TL.get()!!.format(converted)}$targetUnit"
        return ClipboardIntentAction.InstantAnswer(
            expression = raw,
            answer = formattedOut,
            detail = "$formattedSrc → $formattedOut"
        )
    }

    private fun isPinCodeCandidate(raw: String, kind: ClipKind): Boolean {
        if (kind == ClipKind.CODE) return true
        if (kind == ClipKind.PHONE || kind == ClipKind.LINK) return false
        if (ISO_DATE_REGEX.matches(raw)) return false
        if (!CONFIRMATION_CODE_REGEX.matches(raw)) return false
        val hasDigit = raw.any { it.isDigit() }
        val hasLetter = raw.any { it.isLetter() }
        val hasHyphen = raw.contains('-')
        return hasDigit && (hasLetter || hasHyphen)
    }

    private fun extractHost(url: String): String {
        val trimmed = url.trim()
        val afterScheme = if (trimmed.contains("://")) trimmed.substringAfter("://") else trimmed
        return afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            .removePrefix("www.")
    }
}
