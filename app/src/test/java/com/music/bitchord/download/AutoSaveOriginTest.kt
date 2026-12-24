package com.music.bitchord.download

import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.isVideoTabOrigin
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 1D: the marker AutoSave's gate keys on. Only a play started
 * on the Video tab is refused — the same video upload reached from
 * Search or Home stays an ordinary auto-save candidate, which is why
 * the gate reads the origin and never [Song.isVideo] itself.
 */
class AutoSaveOriginTest {

    private fun song(sourceType: PlaybackSourceType?) = Song(
        videoId = "v",
        title = "Song (Official Video)",
        artist = "Artist",
        thumbnailUrl = null,
        isVideo = true,
        playbackSourceType = sourceType,
    )

    @Test
    fun videoTabOriginIsTheOnlyRefusedOrigin() {
        assertTrue(song(PlaybackSourceType.VIDEO).isVideoTabOrigin)
        assertFalse(song(PlaybackSourceType.SEARCH).isVideoTabOrigin)
        assertFalse(song(PlaybackSourceType.HOME).isVideoTabOrigin)
        assertFalse(song(PlaybackSourceType.BROWSE).isVideoTabOrigin)
        assertFalse(song(null).isVideoTabOrigin)
    }
}
