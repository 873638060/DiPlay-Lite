package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionStageProgressTest {
    @Test fun mapsConnectionMessagesToFourProgressSteps() {
        assertEquals(0, ConnectionStageProgress.stepFor("Getting CarPlay ready"))
        assertEquals(0, ConnectionStageProgress.stepFor("Connecting Bluetooth RFCOMM"))
        assertEquals(1, ConnectionStageProgress.stepFor("Hotspot ready backend=Wi-Fi P2P"))
        assertEquals(2, ConnectionStageProgress.stepFor("Waiting for paired iPhone"))
        assertEquals(2, ConnectionStageProgress.stepFor("AirPlay session ended; reconnecting"))
        assertEquals(3, ConnectionStageProgress.stepFor("Opening CarPlay"))
        assertEquals(3, ConnectionStageProgress.stepFor("AirPlay session active"))
    }
}
