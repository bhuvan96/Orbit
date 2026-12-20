package com.orbit.launcher.smartspace

data class MeetingLink(
    val url: String,
    val provider: String
)

object OtpAndMeetingParser {

    private val OTP_KEYWORD_REGEX = Regex(
        """(?i)\b(otp|code|passcode|verification|verify|pin|2fa|mfa|totp|auth(?:entication)?|log[- ]?in|sign[- ]?in|security|one[- ]time)\b"""
    )

    private val URL_REGEX = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val EMAIL_REGEX = Regex("""\b[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}\b""")
    private val PHONE_LIKE_REGEX = Regex("""(?:\+?\d{1,3}[-.\s])?\(?\d{3}\)?[-.\s]\d{3}[-.\s]\d{4}\b""")
    private val ISO_OR_SLASH_DATE_REGEX = Regex("""\b(?:\d{4}[-/]\d{1,2}[-/]\d{1,2}|\d{1,2}[-/]\d{1,2}[-/]\d{2,4})\b""")
    private val CLOCK_TIME_REGEX = Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b""")
    private val CURRENCY_OR_DECIMAL_REGEX = Regex("""[$€£¥₹]\s*[0-9]+(?:,[0-9]{3})*(?:\.[0-9]+)?|\b[0-9]+\.[0-9]+\b""")

    private val GOOGLE_PREFIX_CODE_REGEX = Regex("""\bG-([0-9]{6})\b""")

    private val OTP_LABEL_CORE =
        """(?:(?:sign[- ]?in|log[- ]?in|verification|security|one[- ]time|confirmation|auth(?:entication)?|2fa|mfa|otp|passcode)\s+code|otp|passcode|pin|verification|code)"""

    // Matches label -> short optional connector words/newlines -> numeric code (including 123-456 or 123 456)
    private val OTP_AFTER_LABEL_NUMERIC_REGEX = Regex(
        """(?i)\b$OTP_LABEL_CORE\b(?:\s+(?:is|to|for|below|here|continue|sign[- ]?in|log[- ]?in|verify|complete|access|your|account|request|this|device|email)){0,6}\s*[:=\-\n\r\s#]{0,8}(?<![A-Za-z0-9$])([0-9]{3}[-\s][0-9]{3}|[0-9]{4,8})(?![A-Za-z0-9])"""
    )

    // Matches numeric code -> short connector -> label ("482910 is your OpenAI verification code")
    private val OTP_BEFORE_LABEL_NUMERIC_REGEX = Regex(
        """(?i)(?<![A-Za-z0-9#$])([0-9]{3}[-\s][0-9]{3}|[0-9]{4,8})(?![A-Za-z0-9])\s+(?:is\s+)?(?:your\s+)?(?:[A-Za-z0-9'’._-]+\s+){0,4}$OTP_LABEL_CORE\b"""
    )

    // Matches explicit label -> uppercase/digit alphanumeric code (e.g. "Sign-in code: 7K4M9P")
    private val OTP_AFTER_LABEL_ALNUM_REGEX = Regex(
        """(?i:\b(?:(?:sign[- ]?in|log[- ]?in|verification|security|one[- ]time|confirmation|auth(?:entication)?|2fa|mfa|otp|passcode)\s+code|otp|passcode|code)\b)(?i:\s+(?:is|below|here)){0,2}\s*[:=\-\n\r\s]{1,6}(?<![A-Za-z0-9])([A-Z0-9]{5,8})(?![A-Za-z0-9])"""
    )

    private val STANDALONE_NUMERIC_REGEX = Regex(
        """(?<![A-Za-z0-9])([0-9]{3}[-\s][0-9]{3}|[0-9]{4,8})(?![A-Za-z0-9])"""
    )

    private val ACTION_COPY_CODE_REGEX = Regex(
        """(?i)\bcopy\b\s*(?:code|otp|pin|verification\s+code)?\s*[:=\-]?\s*["“']?([0-9]{3}[-\s][0-9]{3}|[0-9]{4,8})["”']?"""
    )

    private val NON_OTP_PREFIX_REGEX = Regex(
        """(?i)\b(?:order|invoice|receipt|flight|gate|port|ext|tel|call|street|ave|zip|suite|apt|box|no\.?|tracking|case|ticket|ref)\s*#?\s*$"""
    )

    private val NON_OTP_UNIT_SUFFIX_REGEX = Regex(
        """(?i)^\s*(?:s|sec|secs|second|seconds|m|min|mins|minute|minutes|h|hr|hrs|hour|hours|d|day|days|wk|week|weeks|kb|mb|gb|tb|px|dp|usd|eur|gbp|am|pm|%)\b"""
    )

    private val ALNUM_DURATION_OR_CURRENCY_REGEX = Regex(
        """^(?:[0-9]+(?:MIN|MINS|SEC|SECS|HR|HRS|DAY|DAYS|WK|WKS|USD|EUR|GBP|MB|GB|KB|AM|PM)|20[0-9]{2}Q[1-4])$"""
    )

    private val MEET_URL_REGEX = Regex("""https?://meet\.google\.com/[a-zA-Z0-9\-?=&]+""")
    private val ZOOM_URL_REGEX = Regex("""https?://(?:[a-z0-9\-]+\.)?zoom\.us/[jw]/[0-9A-Za-z?=&_-]+""")
    private val TEAMS_URL_REGEX = Regex("""https?://teams\.microsoft\.com/l/meetup-join/[^\s<>"]+""")
    private val WEBEX_URL_REGEX = Regex("""https?://(?:[a-z0-9\-]+\.)?webex\.com/(?:meet|join)/[^\s<>"]+""")

    fun extractOtp(title: String?, text: String?): String? =
        extractOtpFromParts(title, text)

    fun extractOtpFromParts(vararg parts: String?): String? =
        extractOtpFromCandidates(parts.asList())

    fun extractOtpFromCandidates(candidates: List<String?>, actionTitles: List<String> = emptyList()): String? {
        // Explicit "Copy 482910" / "Copy \"482910\"" smart action from Android / email client
        for (actionTitle in actionTitles) {
            val match = ACTION_COPY_CODE_REGEX.find(actionTitle)
            if (match != null) {
                val normalized = normalizeDigits(match.groupValues[1])
                if (normalized.length in 4..8 && !isLikelyYear(normalized)) {
                    return normalized
                }
            }
        }

        val combined = candidates
            .mapNotNull { it?.let(::normalizeUnicodeTypography)?.trim()?.takeIf { s -> s.isNotEmpty() } }
            .distinct()
            .joinToString("\n")
        if (combined.isEmpty()) return null
        if (!OTP_KEYWORD_REGEX.containsMatchIn(combined)) return null

        val cleaned = sanitizeForOtpScan(combined)

        // 1. Google-style G-123456 code
        GOOGLE_PREFIX_CODE_REGEX.find(cleaned)?.groupValues?.getOrNull(1)?.let { return it }

        // 2. Explicitly labeled numeric code (scanning all matches so earlier years/numbers never shadow a real code)
        for (match in OTP_AFTER_LABEL_NUMERIC_REGEX.findAll(cleaned)) {
            val raw = match.groupValues[1]
            val normalized = normalizeDigits(raw)
            if (isValidNumericCandidate(normalized, cleaned, match.range.last + 1)) {
                return normalized
            }
        }

        // 3. Code-before-label pattern ("482910 is your OpenAI verification code")
        for (match in OTP_BEFORE_LABEL_NUMERIC_REGEX.findAll(cleaned)) {
            val raw = match.groupValues[1]
            val normalized = normalizeDigits(raw)
            if (isValidNumericCandidate(normalized, cleaned, match.range.first + raw.length)) {
                return normalized
            }
        }

        // 4. Explicitly labeled uppercase+digit alphanumeric code ("Sign-in code: 7K4M9P")
        for (match in OTP_AFTER_LABEL_ALNUM_REGEX.findAll(cleaned)) {
            val token = match.groupValues[1]
            if (isValidAlphanumericOtp(token)) {
                return token
            }
        }

        // 5. Fallback standalone numeric token when OTP keyword exists, preferring 6-digit codes
        val fallbackCandidates = ArrayList<String>(4)
        for (match in STANDALONE_NUMERIC_REGEX.findAll(cleaned)) {
            val raw = match.groupValues[1]
            val normalized = normalizeDigits(raw)
            if (!isValidNumericCandidate(normalized, cleaned, match.range.last + 1)) continue
            val prefixStart = (match.range.first - 16).coerceAtLeast(0)
            val prefix = cleaned.substring(prefixStart, match.range.first)
            if (NON_OTP_PREFIX_REGEX.containsMatchIn(prefix)) continue
            fallbackCandidates += normalized
        }
        return fallbackCandidates.firstOrNull { it.length == 6 }
            ?: fallbackCandidates.firstOrNull { it.length in 5..8 }
            ?: fallbackCandidates.firstOrNull()
    }

    private fun normalizeUnicodeTypography(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                '\u00A0', '\u2007', '\u202F', '\u2009', '\u200A' -> sb.append(' ')
                '\u2010', '\u2011', '\u2012', '\u2013', '\u2014', '\u2212' -> sb.append('-')
                '\u200B', '\u200C', '\u200D', '\uFEFF', '\u00AD' -> Unit
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun sanitizeForOtpScan(input: String): String {
        var s = URL_REGEX.replace(input, " ")
        s = EMAIL_REGEX.replace(s, " ")
        s = PHONE_LIKE_REGEX.replace(s, " ")
        s = ISO_OR_SLASH_DATE_REGEX.replace(s, " ")
        s = CLOCK_TIME_REGEX.replace(s, " ")
        s = CURRENCY_OR_DECIMAL_REGEX.replace(s, " ")
        return s
    }

    private fun normalizeDigits(raw: String): String =
        raw.filter { it.isDigit() }

    private fun isValidNumericCandidate(normalized: String, cleaned: String, endExclusive: Int): Boolean {
        if (normalized.length !in 4..8) return false
        if (isLikelyYear(normalized)) return false
        val suffixEnd = (endExclusive + 14).coerceAtMost(cleaned.length)
        if (endExclusive in 0 until suffixEnd) {
            val suffix = cleaned.substring(endExclusive, suffixEnd)
            if (NON_OTP_UNIT_SUFFIX_REGEX.containsMatchIn(suffix)) return false
        }
        return true
    }

    private fun isValidAlphanumericOtp(token: String): Boolean {
        if (token.length !in 5..8) return false
        val hasDigit = token.any { it.isDigit() }
        val hasUpper = token.any { it in 'A'..'Z' }
        if (!hasDigit || !hasUpper) return false
        if (ALNUM_DURATION_OR_CURRENCY_REGEX.matches(token)) return false
        return true
    }

    private fun isLikelyYear(token: String): Boolean {
        if (token.length != 4) return false
        val num = token.toIntOrNull() ?: return false
        return num in 1900..2099
    }

    fun extractMeetingUrl(title: String?, description: String?, location: String?): MeetingLink? {
        val fields = listOfNotNull(location, description, title)
        for (field in fields) {
            MEET_URL_REGEX.find(field)?.let { return MeetingLink(it.value, "Meet") }
            ZOOM_URL_REGEX.find(field)?.let { return MeetingLink(it.value, "Zoom") }
            TEAMS_URL_REGEX.find(field)?.let { return MeetingLink(it.value, "Teams") }
            WEBEX_URL_REGEX.find(field)?.let { return MeetingLink(it.value, "Webex") }
        }
        return null
    }
}
