package com.music.bitchord.download

import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 1D session accounting, deterministically: a fake clock, fake
 * persisted totals and a fake enqueue list, no media or network.
 * A 10s track crosses half at 5s of sampled listening; each tick
 * below advances the clock 1s, inside the sampler's step cap.
 */
class AutoSaveSessionTest {

    private var nowMs = 0L
    private val persisted = mutableListOf<Map<String, Long>>()
    private val enqueued = mutableListOf<String>()
    private lateinit var session: AutoSaveSession

    private fun newSession() {
        nowMs = 0L
        persisted.clear()
        enqueued.clear()
        lateinit var created: AutoSaveSession
        created = AutoSaveSession(persist = { persisted += created.totals.toMap() })
        session = created
    }

    private fun song(id: String, source: PlaybackSourceType) = Song(
        videoId = id,
        title = "Title $id",
        artist = "Artist",
        thumbnailUrl = null,
        durationText = "0:10",
        isVideo = true,
        playbackSourceType = source,
    )

    /** Start [song] under the sampler, then tick [seconds] of listening. */
    private fun play(song: Song, seconds: Int) {
        tick(song)
        repeat(seconds) {
            nowMs += 1_000L
            tick(song)
        }
    }

    private fun tick(song: Song) {
        session.onSample(song, durationMs = 10_000L, unbounded = false, nowMs = nowMs)
            ?.let { enqueued += it.videoId }
    }

    @Test
    fun videoOriginPastHalfSavesNothingBanksNothingShowsNoProgress() {
        newSession()
        val watched = song("v", PlaybackSourceType.VIDEO)

        play(watched, seconds = 8)
        assertNull(session.progress)
        session.onStopped()

        assertTrue(enqueued.isEmpty())
        assertTrue(session.totals.isEmpty())
        assertTrue(session.durations.isEmpty())
        assertTrue(persisted.isEmpty())
    }

    @Test
    fun searchOriginPastHalfStillSaves() {
        newSession()
        val heard = song("v", PlaybackSourceType.SEARCH)

        play(heard, seconds = 4)
        assertTrue(enqueued.isEmpty())
        assertEquals(4_000L, session.progress?.heardMs)

        nowMs += 1_000L
        tick(heard)
        assertEquals(listOf("v"), enqueued)
    }

    @Test
    fun sameIdVideoThenSearchWithoutPauseBanksNoVideoListening() {
        newSession()
        play(song("v", PlaybackSourceType.VIDEO), seconds = 8)
        assertTrue(enqueued.isEmpty())

        // Same id, new origin, no stop in between: the Search sitting
        // starts from zero heard, so it must cross half on its own.
        val heard = song("v", PlaybackSourceType.SEARCH)
        play(heard, seconds = 4)
        assertTrue(enqueued.isEmpty())
        assertEquals(4_000L, session.progress?.heardMs)

        nowMs += 1_000L
        tick(heard)
        assertEquals(listOf("v"), enqueued)
    }

    @Test
    fun sameIdSearchThenVideoKeepsOnlyTheSearchBanking() {
        newSession()
        play(song("v", PlaybackSourceType.SEARCH), seconds = 3)

        // Switch origin without a pause: 3s banked, then Video
        // listening past half adds nothing and saves nothing.
        play(song("v", PlaybackSourceType.VIDEO), seconds = 8)
        assertNull(session.progress)
        session.onStopped()

        assertTrue(enqueued.isEmpty())
        assertEquals(mapOf("v" to 3_000L), session.totals)
        assertEquals(listOf(mapOf("v" to 3_000L)), persisted)

        // Reopened from Search, the banked 3s is where it resumes.
        val heard = song("v", PlaybackSourceType.SEARCH)
        play(heard, seconds = 1)
        assertEquals(4_000L, session.progress?.heardMs)
        assertTrue(enqueued.isEmpty())

        nowMs += 1_000L
        tick(heard)
        assertEquals(listOf("v"), enqueued)
    }
}
