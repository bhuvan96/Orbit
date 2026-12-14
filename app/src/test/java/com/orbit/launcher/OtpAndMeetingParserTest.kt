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
