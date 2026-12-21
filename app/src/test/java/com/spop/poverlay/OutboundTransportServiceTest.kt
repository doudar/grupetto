package com.spop.poverlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutboundTransportServiceTest {

    @Test
    fun shouldRun_trueWhenAnyOutboundTransportEnabledWithoutOverlay() {
        assertTrue(
            OutboundTransportService.shouldRun(
                bleActive = true,
                dirConEnabled = false,
                antActive = false,
                overlayRunning = false,
                isEmulated = false,
            )
        )
        assertTrue(
            OutboundTransportService.shouldRun(
                bleActive = false,
                dirConEnabled = true,
                antActive = false,
                overlayRunning = false,
                isEmulated = false,
            )
        )
        assertTrue(
            OutboundTransportService.shouldRun(
                bleActive = false,
                dirConEnabled = false,
                antActive = true,
                overlayRunning = false,
                isEmulated = false,
            )
        )
    }

    @Test
    fun shouldRun_falseWhenOverlayOwnsForeground() {
        assertFalse(
            OutboundTransportService.shouldRun(
                bleActive = true,
                dirConEnabled = true,
                antActive = true,
                overlayRunning = true,
                isEmulated = false,
            )
        )
    }

    @Test
    fun shouldRun_falseWhenAllTransportsOffOrEmulated() {
        assertFalse(
            OutboundTransportService.shouldRun(
                bleActive = false,
                dirConEnabled = false,
                antActive = false,
                overlayRunning = false,
                isEmulated = false,
            )
        )
        assertFalse(
            OutboundTransportService.shouldRun(
                bleActive = true,
                dirConEnabled = true,
                antActive = false,
                overlayRunning = false,
                isEmulated = true,
            )
        )
        assertFalse(
            OutboundTransportService.shouldRun(
                bleActive = true,
                dirConEnabled = true,
                antActive = true,
                overlayRunning = false,
                isEmulated = false,
                isQuitting = true,
            )
        )
    }

    @Test
    fun notificationText_listsActiveTransports() {
        assertEquals(
            "BLE · DirCon active · Tap to open",
            OutboundTransportService.notificationText(
                bleActive = true,
                dirConEnabled = true,
                antActive = false,
            )
        )
        assertEquals(
            "ANT+ active · Tap to open",
            OutboundTransportService.notificationText(
                bleActive = false,
                dirConEnabled = false,
                antActive = true,
            )
        )
        assertEquals(
            "Broadcasting bike sensors · Tap to open",
            OutboundTransportService.notificationText(
                bleActive = false,
                dirConEnabled = false,
                antActive = false,
            )
        )
    }
}
