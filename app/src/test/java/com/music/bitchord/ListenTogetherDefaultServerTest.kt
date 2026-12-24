package com.music.bitchord

import com.music.bitchord.data.listentogether.ListenTogether
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression for the 2026-12-24 test APK crash on open: CI wrote
 * `LISTEN_TOGETHER_SERVER=` (present but empty, secret unset), which
 * bypassed the Gradle default and left the startup default server
 * unusable. Blank or invalid build-time values must fall back, never
 * error at startup.
 */
class ListenTogetherDefaultServerTest {

    @Test
    fun blankBuildValueFallsBack() {
        assertEquals(ListenTogether.FALLBACK_SERVER, ListenTogether.resolveDefaultServer(""))
        assertEquals(ListenTogether.FALLBACK_SERVER, ListenTogether.resolveDefaultServer("   "))
    }

    @Test
    fun invalidBuildValueFallsBack() {
        assertEquals(
            ListenTogether.FALLBACK_SERVER,
            ListenTogether.resolveDefaultServer("ftp://example.com"),
        )
    }

    @Test
    fun validBuildValueWins() {
        assertEquals(
            "https://party.example.com",
            ListenTogether.resolveDefaultServer("https://party.example.com/"),
        )
    }

    @Test
    fun shippedDefaultIsNeverBlank() {
        assertTrue(ListenTogether.defaultServer.isNotBlank())
    }
}
