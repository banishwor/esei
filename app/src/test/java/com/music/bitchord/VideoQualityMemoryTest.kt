package com.music.bitchord

import com.music.bitchord.ui.player.VideoQualityMemory
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The remembered video quality is one pick per kind of connection: a height
 * held on Wi-Fi must not spend mobile data, and Auto on mobile data must not
 * forget the Wi-Fi pick.
 */
class VideoQualityMemoryTest {

    private fun cap(metered: Boolean, unmetered: Int?, meteredHeld: Int?, stepDown: Boolean = false) =
        VideoQualityMemory.cap(
            metered = metered,
            unmetered = unmetered,
            meteredHeld = meteredHeld,
            stepDown = stepDown,
            autoUnmetered = 1080,
            autoMetered = 480,
        )

    @Test
    fun `each connection reads its own pick`() {
        assertEquals(720, VideoQualityMemory.held(metered = false, unmetered = 720, meteredHeld = 360))
        assertEquals(360, VideoQualityMemory.held(metered = true, unmetered = 720, meteredHeld = 360))
        assertEquals(720, cap(metered = false, unmetered = 720, meteredHeld = 360))
        assertEquals(360, cap(metered = true, unmetered = 720, meteredHeld = 360))
    }

    @Test
    fun `auto on one side keeps the other side held`() {
        // Auto on mobile data: the metered Auto height, not the Wi-Fi pick.
        assertEquals(480, cap(metered = true, unmetered = 720, meteredHeld = null))
        // Auto on Wi-Fi: the unmetered Auto height, not the mobile pick.
        assertEquals(1080, cap(metered = false, unmetered = null, meteredHeld = 360))
    }

    @Test
    fun `a held height that would not decode steps down`() {
        assertEquals(1080, cap(metered = false, unmetered = 2160, meteredHeld = null, stepDown = true))
        assertEquals(720, cap(metered = true, unmetered = null, meteredHeld = 720, stepDown = true))
    }

    @Test
    fun `the old single pick migrates to both sides`() {
        assertEquals(
            720 to 720,
            VideoQualityMemory.migrated(
                legacy = 720,
                unmetered = null,
                metered = null,
                unmeteredStored = false,
                meteredStored = false,
            ),
        )
        assertEquals(
            null to null,
            VideoQualityMemory.migrated(
                legacy = null,
                unmetered = null,
                metered = null,
                unmeteredStored = false,
                meteredStored = false,
            ),
        )
    }

    @Test
    fun `a stored side wins over the legacy pick`() {
        // Explicit Auto stored on the metered side: legacy must not revive it.
        assertEquals(
            720 to null,
            VideoQualityMemory.migrated(
                legacy = 720,
                unmetered = null,
                metered = null,
                unmeteredStored = false,
                meteredStored = true,
            ),
        )
        assertEquals(
            1080 to 360,
            VideoQualityMemory.migrated(
                legacy = 720,
                unmetered = 1080,
                metered = 360,
                unmeteredStored = true,
                meteredStored = true,
            ),
        )
    }
}
