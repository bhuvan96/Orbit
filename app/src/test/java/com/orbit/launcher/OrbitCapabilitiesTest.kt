package com.orbit.launcher

import com.orbit.launcher.core.OrbitCapabilities
import com.orbit.launcher.search.SystemCommands
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrbitCapabilitiesTest {

    @After
    fun tearDown() {
        OrbitCapabilities.resetForTests()
    }

    @Test
    fun fullEdition_enablesAllSideloadAndPlayCapabilities() {
        OrbitCapabilities.overrideForTests(sideloadEnabled = true)

        assertTrue(OrbitCapabilities.isSideloadEdition)
        assertFalse(OrbitCapabilities.isPlayEdition)
        assertEquals("full", OrbitCapabilities.edition)

        assertTrue(OrbitCapabilities.canUseAccessibility)
        assertTrue(OrbitCapabilities.canUseScreenshotStorage)
        assertTrue(OrbitCapabilities.canUseKeepActive)

        assertTrue(OrbitCapabilities.canUseEdgeFlick)
        assertTrue(OrbitCapabilities.canUseFineLocation)
        assertTrue(OrbitCapabilities.canUseDirectCall)
        assertEquals(7, SettingsSystemHelper.totalPermissionCount(OrbitCapabilities.isSideloadEdition))
        assertTrue(SystemCommands.match("lock").any { it.commandId == "lock" })
        assertTrue(SystemCommands.match("screenshot").any { it.commandId == "screenshot" })
    }

    @Test
    fun playEdition_stripsOnlyHighRejectionSideloadCapabilities() {
        OrbitCapabilities.overrideForTests(sideloadEnabled = false)

        assertFalse(OrbitCapabilities.isSideloadEdition)
        assertTrue(OrbitCapabilities.isPlayEdition)
        assertEquals("play", OrbitCapabilities.edition)

        // Stripped in Play Edition
        assertFalse(OrbitCapabilities.canUseAccessibility)
        assertFalse(OrbitCapabilities.canUseScreenshotStorage)
        assertFalse(OrbitCapabilities.canUseKeepActive)

        // Preserved in Play Edition
        assertTrue(OrbitCapabilities.canUseEdgeFlick)
        assertTrue(OrbitCapabilities.canUseFineLocation)
        assertTrue(OrbitCapabilities.canUseDirectCall)
        assertEquals(5, SettingsSystemHelper.totalPermissionCount(OrbitCapabilities.isSideloadEdition))
        assertFalse(SystemCommands.match("lock").any { it.commandId == "lock" })
        assertFalse(SystemCommands.match("screenshot").any { it.commandId == "screenshot" })
        assertTrue(SystemCommands.match("wifi").any { it.commandId == "wifi" })
    }
}
