package com.radarix.app

import org.junit.Assert.*
import org.junit.Test

class EngineTest {
    @Test
    fun reconnectIsBounded() {
        assertEquals(listOf(1, 2, 4, 8, 16, 30, null), (0..6).map(::retrySeconds))
        assertNull(retrySeconds(-1))
    }

    @Test
    fun retryNetworkFailuresOnly() {
        assertTrue(recoverable(2001))
        assertTrue(recoverable(2002))
        assertTrue(recoverable(2004, 503))
        assertFalse(recoverable(2004, 401))
        assertFalse(recoverable(2004, 429))
        assertFalse(recoverable(3001))
        assertFalse(recoverable(2007))
        assertFalse(recoverable(4003))
    }

    @Test
    fun controlsReflectLifecycle() {
        assertEquals("Play", Health().action())
        assertEquals("Pause", Health(requested = true, status = "Buffering").action())
        assertEquals("Pause", Health(requested = true, retry = "pending").action())
        assertEquals("Play", Health(requested = true, status = "Ended").action())
        assertEquals("Play", Health(requested = false, status = "Paused").action())
    }

    @Test
    fun geographyIsTiedToRealDirectoryIds() {
        assertTrue(directory.map { it.id }.containsAll(places.keys))
        val sydney = places.getValue("41370")
        assertEquals(0, sydney.km(sydney))
        assertTrue(sydney.km(places.getValue("6352")) in 1900..2050)
        assertEquals(8, regions.count { it.startsWith("Australia ·") })
    }

    @Test
    fun urlsAreNotMediaIdentifiers() {
        val c = Channel("Unit test", "https://example.org/stream?id=private")
        assertTrue(c.id.matches(Regex("[a-f0-9]{64}")))
        assertEquals(c.id, c.copy(name = "Other").id)
        assertFalse(validStream("https://broadcastify.com./listen/feed/29429"))
        assertFalse(validStream("https://example.org/" + "a".repeat(2048)))
    }
}
