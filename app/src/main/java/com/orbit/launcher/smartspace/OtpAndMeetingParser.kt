package com.orbit.launcher.smartspace

data class MeetingLink(
    val url: String,
    val provider: String
)

object OtpAndMeetingParser {

    private val OTP_KEYWORD_REGEX = Regex(
        """(?i)\b(otp|code|passcode|verification|verify|pin|2fa|auth|login|security|one[- ]time)\b"""
    )

    private val OTP_CONTEXT_CODE_REGEX = Regex(
        """(?i)(?:otp|code|passcode|pin|verification(?:\s+code)?|security\s+code|login\s+code)\s*(?:is|:|=|-|\s)*\b([0-9]{4,8})\b"""
    )

    private val STANDALONE_DIGITS_REGEX = Regex("""\b([0-9]{4,8})\b""")
    private val CURRENCY_OR_DECIMAL_REGEX = Regex("""[$€£¥₹]\s*[0-9]|[0-9]\.[0-9]""")
    private val PHONE_LIKE_REGEX = Regex("""\b[0-9]{3}[-.\s][0-9]{3}[-.\s][0-9]{4}\b""")

    private val MEET_URL_REGEX = Regex("""https?://meet\.google\.com/[a-zA-Z0-9\-?=&]+""")
    private val ZOOM_URL_REGEX = Regex("""https?://(?:[a-z0-9\-]+\.)?zoom\.us/[jw]/[0-9A-Za-z?=&_-]+""")
    private val TEAMS_URL_REGEX = Regex("""https?://teams\.microsoft\.com/l/meetup-join/[^\s<>"]+""")
    private val WEBEX_URL_REGEX = Regex("""https?://(?:[a-z0-9\-]+\.)?webex\.com/(?:meet|join)/[^\s<>"]+""")

    fun extractOtp(title: String?, text: String?): String? {
        val combined = listOfNotNull(title, text)
            .joinToString(" ")
            .trim()
        if (combined.isEmpty()) return null
        if (!OTP_KEYWORD_REGEX.containsMatchIn(combined)) return null

        val cleaned = PHONE_LIKE_REGEX.replace(combined, " ")

        val direct = OTP_CONTEXT_CODE_REGEX.find(cleaned)?.groupValues?.getOrNull(1)
        if (direct != null && !isLikelyYear(direct)) return direct

        // Fallback: find a 4-8 digit token when OTP context keyword exists, excluding years & currency
        for (match in STANDALONE_DIGITS_REGEX.findAll(cleaned)) {
            val candidate = match.groupValues[1]
            if (isLikelyYear(candidate)) continue
            val start = (match.range.first - 2).coerceAtLeast(0)
            val prefix = cleaned.substring(start, match.range.first)
            if (CURRENCY_OR_DECIMAL_REGEX.containsMatchIn(prefix + candidate)) continue
            return candidate
        }
        return null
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
