package com.radarix.app

import org.junit.Assert.*
import org.junit.Test

class DirectoryTest {
    @Test
    fun searchCombinesFilters() {
        assertEquals(1, directory.count { it.matches("  cairns ", "Australia", "Aviation") })
        assertFalse(directory.any { it.matches("Cairns", "USA", "All") })
        assertFalse(directory.any { it.matches("Victoria", "Australia · NSW", "All") })
        assertTrue(directory.any { it.matches("Pittsburgh", "USA", "Ambulance") })
    }

    @Test
    fun providerPagesStayExternal() {
        assertEquals(directory.size, directory.distinctBy { it.url }.size)
        assertTrue(directory.all { it.hosted && !validStream(it.url) })
        assertEquals(
            setOf(
                "Police",
                "Fire",
                "Rescue",
                "Ambulance",
                "Aviation",
                "Marine",
                "Amateur",
                "Weather",
                "Rail",
                "Emergency services",
            ),
            directory.flatMap { it.categories }.toSet(),
        )
    }

    @Test
    fun validateDirectAudio() {
        assertTrue(validStream("https://radio.example:8443/live.m3u8?a=1"))
        for (url in
            listOf(
                "http://radio.example",
                "file:///test",
                "https:///x",
                "https://a:b@radio.example",
                "https://bad host",
                "https://radio.example:65536",
            )) {
            assertFalse(url, validStream(url))
        }
    }
}
