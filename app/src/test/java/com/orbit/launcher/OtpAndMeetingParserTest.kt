package com.orbit.launcher

import com.orbit.launcher.smartspace.OtpAndMeetingParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OtpAndMeetingParserTest {

    @Test
    fun extractsFourToEightDigitOtpsAndSuppressesFalsePositives() {
        assertEquals(
            "482910",
            OtpAndMeetingParser.extractOtp("Messages", "Your verification code is 482910. Valid for 5 minutes.")
        )
        assertEquals(
            "7392",
            OtpAndMeetingParser.extractOtp("Bank Alert", "OTP: 7392 for login")
        )
        assertEquals(
            "83920144",
            OtpAndMeetingParser.extractOtp("Security", "One-time passcode 83920144")
        )
        assertNull(
            OtpAndMeetingParser.extractOtp("Receipt", "Total charged $1234.50 in 2026 at 555-123-4567")
        )
        assertNull(
            OtpAndMeetingParser.extractOtp("Calendar", "Annual review 2026 verification meeting")
        )
        assertNull(
            OtpAndMeetingParser.extractOtp("Shipping", "Order 982341 has arrived today")
        )
    }

    @Test
    fun extractsSignInCodesFromEmailBodiesAndSpecialFormats() {
        // Gmail-style: 1-line subject has no code, full body (bigText) contains sign-in code on next line
        assertEquals(
            "482910",
            OtpAndMeetingParser.extractOtpFromParts(
                "Notion",
                "Sign in to Notion",
                "Sign in to Notion\nUse this temporary sign-in code to continue:\n\n482910\nExpires in 15 minutes."
            )
        )

        // Hyphenated and spaced 3-3 codes (including Unicode non-breaking space / en-dash)
        assertEquals(
            "482910",
            OtpAndMeetingParser.extractOtp("GitHub", "Your sign-in code is 482-910.")
        )
        assertEquals(
            "482910",
            OtpAndMeetingParser.extractOtp("Apple", "Use\u00A0482\u00A0910 to verify your sign\u2011in.")
        )

        // Google G-123456 format
        assertEquals(
            "651904",
            OtpAndMeetingParser.extractOtp("Google", "G-651904 is your Google verification code.")
        )

        // Code-before-label phrasing
        assertEquals(
            "918273",
            OtpAndMeetingParser.extractOtp("OpenAI", "918273 is your OpenAI verification code.")
        )

        // Explicit alphanumeric sign-in code
        assertEquals(
            "7K4M9P",
            OtpAndMeetingParser.extractOtp("Linear", "Sign-in code: 7K4M9P (valid for 10 minutes)")
        )

        // Earlier copyright year, URL digits, and email address must not shadow the real later code
        assertEquals(
            "550192",
            OtpAndMeetingParser.extractOtpFromParts(
                "Acme Corp",
                "Log in to Acme",
                "Sent to user1994@example.com — https://acme.example.com/verify/99887766\n© 2026 Acme Inc. Enter code: 550192"
            )
        )

        // Android smart action "Copy \"482910\"" fallback when text is redacted/truncated
        assertEquals(
            "482910",
            OtpAndMeetingParser.extractOtpFromCandidates(
                candidates = listOf("Gmail", "New email from Bank"),
                actionTitles = listOf("Mark as read", "Copy \"482910\"")
            )
        )

        // Duration / order number false positives remain suppressed
        assertNull(
            OtpAndMeetingParser.extractOtp("Security", "Your verification link expires in 1000 seconds.")
        )
        assertNull(
            OtpAndMeetingParser.extractOtp("Security", "Your login code is valid for 10MIN.")
        )
    }

    @Test
    fun extractsMeetingLinksAndIgnoresUnrelatedUrls() {
        val meet = OtpAndMeetingParser.extractMeetingUrl(
            "Design Sync",
            "Notes:\nJoin at https://meet.google.com/abc-defg-hij?authuser=0",
            null
        )
        assertEquals("Meet", meet?.provider)
        assertEquals("https://meet.google.com/abc-defg-hij?authuser=0", meet?.url)

        val zoom = OtpAndMeetingParser.extractMeetingUrl(
            "Standup",
            null,
            "https://us02web.zoom.us/j/123456789?pwd=xyz"
        )
        assertEquals("Zoom", zoom?.provider)

        val teams = OtpAndMeetingParser.extractMeetingUrl(
            "Planning",
            "https://teams.microsoft.com/l/meetup-join/19%3ameeting_abc",
            null
        )
        assertEquals("Teams", teams?.provider)

        val webex = OtpAndMeetingParser.extractMeetingUrl(
            "Vendor Call",
            "https://acme.webex.com/meet/room42",
            null
        )
        assertEquals("Webex", webex?.provider)

        assertNull(
            OtpAndMeetingParser.extractMeetingUrl("Lunch", "Menu at https://example.com/menu", "Downtown")
        )
    }
}
