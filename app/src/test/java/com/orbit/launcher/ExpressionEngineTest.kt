package com.orbit.launcher

import com.orbit.launcher.search.ExpressionEngine
import com.orbit.launcher.search.ExpressionMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class ExpressionEngineTest {

    @Test
    fun arithmeticPrecedenceNestedParenthesesAndModulo() {
        val res = ExpressionEngine.evaluate("(145 + 32) * 2 - (4 / 2)") as ExpressionMatch.Answer
        assertEquals("352", res.value)

        val nested = ExpressionEngine.evaluate("((2 + 3) * (4 + 1)) % 7") as ExpressionMatch.Answer
        assertEquals("4", nested.value)
    }

    @Test
    fun negativeAndRightAssociativePower() {
        val res = ExpressionEngine.evaluate("-3 + 2^4") as ExpressionMatch.Answer
        assertEquals("13", res.value)

        val rightAssoc = ExpressionEngine.evaluate("2^3^2") as ExpressionMatch.Answer
        assertEquals("512", rightAssoc.value)
    }

    @Test
    fun invalidOrPlainExpressionsReturnNull() {
        assertNull(ExpressionEngine.evaluate(""))
        assertNull(ExpressionEngine.evaluate("2026"))
        assertNull(ExpressionEngine.evaluate("hello"))
        assertNull(ExpressionEngine.evaluate("10 / 0"))
        assertNull(ExpressionEngine.evaluate("(2 + 3"))
        assertNull(ExpressionEngine.evaluate("2 + * 3"))
    }

    @Test
    fun allUnitFamiliesAndRejections() {
        val tempF2C = ExpressionEngine.evaluate("72 f to c") as ExpressionMatch.Answer
        assertTrue(tempF2C.value.startsWith("22.22"))
        val tempC2K = ExpressionEngine.evaluate("0 c to k") as ExpressionMatch.Answer
        assertEquals("273.15 K", tempC2K.value)

        val dist = ExpressionEngine.evaluate("10 km to mi") as ExpressionMatch.Answer
        assertTrue(dist.value.startsWith("6.21"))
        val feet = ExpressionEngine.evaluate("180 cm to ft") as ExpressionMatch.Answer
        assertTrue(feet.value.startsWith("5.9"))

        val mass = ExpressionEngine.evaluate("10 kg to lb") as ExpressionMatch.Answer
        assertTrue(mass.value.startsWith("22.04"))
        val oz = ExpressionEngine.evaluate("1 lb to oz") as ExpressionMatch.Answer
        assertEquals("16 oz", oz.value)

        val vol = ExpressionEngine.evaluate("1 gal to l") as ExpressionMatch.Answer
        assertTrue(vol.value.startsWith("3.785"))

        val data = ExpressionEngine.evaluate("2 gb to mb") as ExpressionMatch.Answer
        assertEquals("2,048 mb", data.value)

        // Same-unit and incompatible-family conversions rejected
        assertNull(ExpressionEngine.evaluate("10 km to km"))
        assertNull(ExpressionEngine.evaluate("10 km to kg"))
        assertNull(ExpressionEngine.evaluate("10 foo to bar"))
    }

    @Test
    fun timezoneConversionAndInvalidZones() {
        val fixedNow = Instant.parse("2026-12-08T15:00:00Z")
        val city = ExpressionEngine.evaluate("time tokyo", fixedNow, ZoneId.of("America/New_York"))
            as ExpressionMatch.Answer
        assertTrue(city.value.contains("12:00"))

        val conv = ExpressionEngine.evaluate("3pm utc", fixedNow, ZoneId.of("America/New_York"))
            as ExpressionMatch.Answer
        assertEquals("10:00 AM local", conv.value)

        assertNull(ExpressionEngine.evaluate("time atlantis", fixedNow, ZoneId.of("UTC")))
        assertNull(ExpressionEngine.evaluate("25:00 utc", fixedNow, ZoneId.of("UTC")))
    }

    @Test
    fun timerAndAlarmEdgeCases() {
        val timer = ExpressionEngine.evaluate("timer 1h 2m 3s") as ExpressionMatch.TimerIntent
        assertEquals(3723, timer.seconds)

        val plainTimer = ExpressionEngine.evaluate("timer 10") as ExpressionMatch.TimerIntent
        assertEquals(600, plainTimer.seconds)

        assertNull(ExpressionEngine.evaluate("timer 0m"))

        val alarmPm = ExpressionEngine.evaluate("alarm 6:45pm") as ExpressionMatch.AlarmIntent
        assertEquals(18, alarmPm.hour24)
        assertEquals(45, alarmPm.minute)

        val midnight = ExpressionEngine.evaluate("alarm 12am") as ExpressionMatch.AlarmIntent
        assertEquals(0, midnight.hour24)
        assertEquals(0, midnight.minute)

        val noon = ExpressionEngine.evaluate("alarm 12:30pm") as ExpressionMatch.AlarmIntent
        assertEquals(12, noon.hour24)
        assertEquals(30, noon.minute)

        assertNull(ExpressionEngine.evaluate("alarm 25:00"))
        assertNull(ExpressionEngine.evaluate("alarm 7:65"))
    }
}
