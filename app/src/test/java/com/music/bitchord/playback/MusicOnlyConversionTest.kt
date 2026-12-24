package com.music.bitchord.playback

import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.isVideoTabOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicOnlyConversionTest {

    private val video = Song(
        videoId = "video",
        title = "Song (Official Video)",
        artist = "Artist",
        thumbnailUrl = null,
        isVideo = true,
        queueTier = QueueTier.USER_QUEUE,
        queueEntryId = "entry",
        radioName = "Radio",
        playbackSource = "Playlist",
        playbackSourceType = PlaybackSourceType.BROWSE,
        playbackSourceId = "PL1",
    )
    private val audio = Song(videoId = "audio", title = "Song", artist = "Artist", thumbnailUrl = null)

    @Test
    fun convertedRowIsAnOrdinaryAudioRow() {
        val converted = audio.copy(isVideoOrigin = true).asMusicOnlyOf(video)

        // Both flags off is what lets Automix and the source upgrade take it.
        assertFalse(converted.isVideo)
        assertFalse(converted.isVideoOrigin)
        assertEquals("audio", converted.videoId)
        assertEquals("Song", converted.title)
    }

    @Test
    fun convertedRowKeepsTheVideosPlaceInTheQueue() {
        val converted = audio.asMusicOnlyOf(video)

        assertEquals(QueueTier.USER_QUEUE, converted.queueTier)
        assertEquals("entry", converted.queueEntryId)
        assertEquals("Radio", converted.radioName)
        assertEquals("Playlist", converted.playbackSource)
        assertEquals(PlaybackSourceType.BROWSE, converted.playbackSourceType)
        assertEquals("PL1", converted.playbackSourceId)
    }

    @Test
    fun convertedRowKeepsTheVideoTabOrigin() {
        // Phase 1D: converting a watched video to its catalogue audio
        // must not become an auto-save loophole — the origin marker
        // follows the converted row.
        val watched = video.copy(playbackSourceType = PlaybackSourceType.VIDEO)
        val converted = audio.asMusicOnlyOf(watched)

        assertEquals(PlaybackSourceType.VIDEO, converted.playbackSourceType)
        assertTrue(converted.isVideoTabOrigin)
    }

    /**
     * An addon row is often a bare title and artist. The queue still has to
     * keep the artwork, credits and playlist identity it was given, or the
     * replacement looks like a different entry and can no longer be removed
     * from the list it came from.
     */
    @Test
    fun convertedRowKeepsWhatTheAudioRowDoesNotCarry() {
        val richVideo = video.copy(
            thumbnailUrl = "video-art",
            durationText = "4:00",
            artistId = "artist-id",
            artists = listOf(ArtistRef("Artist", "artist-id")),
            albumId = "album-id",
            albumName = "Album",
            isExplicit = true,
            setVideoId = "set-video",
            feedbackToken = "feedback",
        )
        val converted = audio.asMusicOnlyOf(richVideo)

        assertEquals("video-art", converted.thumbnailUrl)
        assertEquals("4:00", converted.durationText)
        assertEquals("artist-id", converted.artistId)
        assertEquals(richVideo.artists, converted.artists)
        assertEquals("album-id", converted.albumId)
        assertEquals("Album", converted.albumName)
        assertEquals(true, converted.isExplicit)
        assertEquals("set-video", converted.setVideoId)
        assertEquals("feedback", converted.feedbackToken)
    }
}
