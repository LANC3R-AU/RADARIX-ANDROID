package com.radarix.app

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PlatformTest {
    @Test
    fun releaseOrdering() {
        val tags = listOf("0.9.9", "1.0.0-alpha", "1.0.0-rc.2", "1.0.0-rc.10", "1.0.0", "1.1.0")
        assertEquals(tags.map(Version::parse), tags.reversed().map(Version::parse).sorted())
        for (value in listOf("../update", "v1.0", "1.0.0-01", "1.2.3/other", "01.0.0")) assertTrue(
            runCatching { Version.parse(value) }.isFailure
        )
    }

    @Test
    fun rejectModifiedApkAndAmbiguousSums() {
        val file = File.createTempFile("update", ".apk")
        try {
            file.writeText("abc")
            val manifest =
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad  test.apk"
            assertTrue(checksum(file, manifest, "test.apk"))
            assertFalse(checksum(file, manifest + "\n" + manifest, "test.apk"))
            assertFalse(checksum(file, manifest, "other.apk"))
            file.appendText("x")
            assertFalse(checksum(file, manifest, "test.apk"))
        } finally {
            file.delete()
        }
    }

    @Test
    fun coverageIntersectsAndDoesNotInferFromCities() {
        val sydney = places.getValue("41370")
        val c = Coverage(sydney, 10.0, "https://example.org")
        assertTrue(c.intersects(sydney, 5))
        assertFalse(c.intersects(places.getValue("6352"), 250))
        assertTrue(directory.none { it.coverage != null })
    }

    @Test
    fun operatorOrigins() {
        assertTrue(trustedOrigin("https://operator.example:8443"))
        for (v in
            listOf(
                "http://operator.example",
                "https://user:pass@operator.example",
                "https://server.example/token",
                "https://server.example?key=foo",
            )) assertFalse(trustedOrigin(v))
    }
}
