package com.music.bitchord

import com.music.bitchord.ui.components.PlaybackSpeeds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The speed picker's arithmetic: what the rows offer, which one is ticked,
 * and how a rate is written. The engine side — applying the rate to the
 * audio player and holding the picture to it — already existed; these pin
 * the choices the new control puts in front of it.
 */
class PlaybackSpeedsTest {

    @Test
    fun `presets run slowest to fastest through normal`() {
        assertEquals(
            listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f),
            PlaybackSpeeds.PRESETS,
        )
        assertTrue(PlaybackSpeeds.NORMAL in PlaybackSpeeds.PRESETS)
    }

    @Test
    fun `format drops trailing zeros`() {
        assertEquals("1x", PlaybackSpeeds.format(1f))
        assertEquals("0.5x", PlaybackSpeeds.format(0.5f))
        assertEquals("0.75x", PlaybackSpeeds.format(0.75f))
        assertEquals("1.25x", PlaybackSpeeds.format(1.25f))
        assertEquals("1.5x", PlaybackSpeeds.format(1.5f))
        assertEquals("2x", PlaybackSpeeds.format(2f))
    }

    @Test
    fun `a stored rate outside the bounds is pulled back`() {
        assertEquals(PlaybackSpeeds.MIN, PlaybackSpeeds.clamp(0f))
        assertEquals(PlaybackSpeeds.MIN, PlaybackSpeeds.clamp(-1f))
        assertEquals(PlaybackSpeeds.MAX, PlaybackSpeeds.clamp(10f))
        assertEquals(PlaybackSpeeds.NORMAL, PlaybackSpeeds.clamp(Float.NaN))
        assertEquals("3x", PlaybackSpeeds.format(10f))
    }

    @Test
    fun `selection tolerates float wobble but not a neighbouring preset`() {
        assertTrue(PlaybackSpeeds.isSelected(1.2500001f, 1.25f))
        assertTrue(PlaybackSpeeds.isSelected(1f, 1f))
        assertFalse(PlaybackSpeeds.isSelected(1.25f, 1.5f))
        assertFalse(PlaybackSpeeds.isSelected(0.75f, 1f))
    }

    @Test
    fun `normal is only normal`() {
        assertTrue(PlaybackSpeeds.isNormal(1f))
        assertFalse(PlaybackSpeeds.isNormal(0.75f))
        assertFalse(PlaybackSpeeds.isNormal(1.25f))
    }
}
