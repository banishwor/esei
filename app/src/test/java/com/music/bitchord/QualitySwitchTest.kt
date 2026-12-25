package com.music.bitchord

import com.music.bitchord.ui.player.QualitySwitch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A quality switch keeps the picture it has and lands on the audio's
 * moment: no blank while the new stream resolves, no jump when it lands.
 */
class QualitySwitchTest {

    @Test
    fun `a switch on the shown video keeps its picture`() {
        assertTrue(
            QualitySwitch.keepsPicture(
                asked = true,
                sameVideo = true,
                frameShown = true,
                playerActive = true,
            ),
        )
    }

    @Test
    fun `anything but a switch on the shown video loads the old way`() {
        // A plain load never keeps, even of the same video.
        assertFalse(QualitySwitch.keepsPicture(false, sameVideo = true, frameShown = true, playerActive = true))
        // A track change drops the old picture.
        assertFalse(QualitySwitch.keepsPicture(true, sameVideo = false, frameShown = true, playerActive = true))
        // No frame on screen yet: nothing to keep.
        assertFalse(QualitySwitch.keepsPicture(true, sameVideo = true, frameShown = false, playerActive = true))
        // An idle or ended player has no living stream to keep.
        assertFalse(QualitySwitch.keepsPicture(true, sameVideo = true, frameShown = true, playerActive = false))
    }

    @Test
    fun `playing, the new stream lands a seek lead ahead of the audio`() {
        assertEquals(
            61_250L,
            QualitySwitch.landingPositionMs(audioPositionMs = 61_000, seekLeadMs = 250, playing = true),
        )
    }

    @Test
    fun `paused, the new stream lands exactly on the audio`() {
        assertEquals(
            61_000L,
            QualitySwitch.landingPositionMs(audioPositionMs = 61_000, seekLeadMs = 250, playing = false),
        )
    }

    @Test
    fun `landing never goes before the start`() {
        assertEquals(
            0L,
            QualitySwitch.landingPositionMs(audioPositionMs = -500, seekLeadMs = -250, playing = true),
        )
        assertEquals(
            0L,
            QualitySwitch.landingPositionMs(audioPositionMs = -500, seekLeadMs = 250, playing = false),
        )
    }
}
