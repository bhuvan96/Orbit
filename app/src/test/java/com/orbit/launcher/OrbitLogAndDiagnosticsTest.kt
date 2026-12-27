package com.orbit.launcher

import com.orbit.launcher.core.OrbitLog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrbitLogAndDiagnosticsTest {

    @After
    fun tearDown() {
        OrbitLog.clear()
    }

    @Test
    fun sanitize_redactsEmailsDigitsAndUrlQueriesAndClipsLength() {
        val raw = "user@example.com code 482910 url https://example.com/path?token=secret123&a=1"
        val sanitized = OrbitLog.sanitize(raw)
        assertFalse(sanitized.contains("user@example.com"))
        assertFalse(sanitized.contains("482910"))
        assertFalse(sanitized.contains("secret123"))
        assertTrue(sanitized.contains("[email]"))
        assertTrue(sanitized.contains("[digits]"))
        assertTrue(sanitized.contains("?[redacted]"))

        val longText = "x".repeat(300)
        assertEquals(OrbitLog.MAX_MESSAGE_CHARS, OrbitLog.sanitize(longText).length)
    }

    @Test
    fun ringBuffer_capsAtMaxEntriesAndRecordsRunLoggedFailures() {
        OrbitLog.clear()
        repeat(OrbitLog.MAX_ENTRIES + 25) { idx ->
            OrbitLog.i("Tag", "msg $idx")
        }
        val items = OrbitLog.entries()
        assertEquals(OrbitLog.MAX_ENTRIES, items.size)
        assertEquals("msg 25", items.first().message)
        assertEquals("msg ${OrbitLog.MAX_ENTRIES + 24}", items.last().message)

        val result = OrbitLog.runLogged("Store", "readPrefs") {
            throw IllegalStateException("boom")
        }
        assertTrue(result.isFailure)
        val latest = OrbitLog.entries().last()
        assertEquals(OrbitLog.Level.WARN, latest.level)
        assertEquals("IllegalStateException", latest.errorType)

        val report = OrbitLog.exportReport()
        assertTrue(report.contains("Orbit Diagnostics Report"))
        assertTrue(report.contains("IllegalStateException"))
    }
}
