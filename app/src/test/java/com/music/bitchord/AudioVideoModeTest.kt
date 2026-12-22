package com.music.bitchord

import com.music.bitchord.data.settings.AudioVideoMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Audio|Video switch is the old `preferMusicOnly` setting read in new
 * words: Audio is music-only, a saved choice either way is kept, and a
 * phone that never chose starts in Audio.
 */
class AudioVideoModeTest {

    @Test
    fun `audio is music-only and video is not`() {
        assertTrue(AudioVideoMode.AUDIO.preferMusicOnly)
        assertFalse(AudioVideoMode.VIDEO.preferMusicOnly)
        assertEquals(AudioVideoMode.AUDIO, AudioVideoMode.fromPreferMusicOnly(true))
        assertEquals(AudioVideoMode.VIDEO, AudioVideoMode.fromPreferMusicOnly(false))
    }

    @Test
    fun `a saved choice is kept either way`() {
        assertEquals(AudioVideoMode.AUDIO, AudioVideoMode.resolve(stored = true))
        assertEquals(AudioVideoMode.VIDEO, AudioVideoMode.resolve(stored = false))
    }

    @Test
    fun `never chosen means audio, fresh installs included`() {
        assertEquals(AudioVideoMode.AUDIO, AudioVideoMode.resolve(stored = null))
        assertEquals(AudioVideoMode.AUDIO, AudioVideoMode.DEFAULT)
        assertTrue(AudioVideoMode.DEFAULT.preferMusicOnly)
    }
}
