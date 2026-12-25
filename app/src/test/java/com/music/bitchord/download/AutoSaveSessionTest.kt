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
    private fun play(
        song: Song,
        seconds: Int,
        converted: Boolean = false,
        durationMs: Long = 10_000L,
    ) {
        tick(song, converted, durationMs)
        repeat(seconds) {
            nowMs += 1_000L
            tick(song, converted, durationMs)
        }
    }

    private fun tick(song: Song, converted: Boolean = false, durationMs: Long = 10_000L) {
        session.onSample(
            song,
            durationMs = durationMs,
            unbounded = false,
            nowMs = nowMs,
            listenOnlyConverted = converted,
        )?.let { enqueued += it.videoId }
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

    @Test
    fun watchedTimeCountsOnceConvertedToListening() {
        newSession()
        val watched = song("v", PlaybackSourceType.VIDEO)

        // 3s watched: nothing saved, nothing banked, no progress row.
        play(watched, seconds = 3)
        assertTrue(enqueued.isEmpty())
        assertNull(session.progress)

        // "Listen only": the watched 3s counts, so one more second of
        // listening is 4s of the 10s track — still short of half.
        nowMs += 1_000L
        tick(watched, converted = true)
        assertEquals(4_000L, session.progress?.heardMs)
        assertTrue(enqueued.isEmpty())

        nowMs += 1_000L
        tick(watched, converted = true)
        assertEquals(listOf("v"), enqueued)
    }

    @Test
    fun convertingPastHalfSavesAtConversion() {
        newSession()
        val watched = song("v", PlaybackSourceType.VIDEO)

        // 8s of a 10s track watched alone saves nothing...
        play(watched, seconds = 8)
        assertTrue(enqueued.isEmpty())

        // ...but converting then triggers the save on that very tick,
        // without waiting for half the track to be heard again.
        nowMs += 1_000L
        tick(watched, converted = true)
        assertEquals(listOf("v"), enqueued)
    }

    @Test
    fun convertedTrackPastFifteenMinutesStillNeverSaves() {
        newSession()
        val watched = song("v", PlaybackSourceType.VIDEO)
        val twentyMinutes = 20 * 60 * 1_000L

        // Watched past halfway (80 ticks at the sampler's 8s step cap
        // is 640s of the 1200s track), then converted: the length
        // rule still rules it out, and no road-to-the-save row shows.
        tick(watched, durationMs = twentyMinutes)
        repeat(80) {
            nowMs += 8_000L
            tick(watched, durationMs = twentyMinutes)
        }
        nowMs += 1_000L
        tick(watched, converted = true, durationMs = twentyMinutes)
        assertTrue(enqueued.isEmpty())
        assertNull(session.progress)
    }

    @Test
    fun convertedUpNextRowCountsFromItsOwnStart() {
        newSession()

        // The queue was converted on the previous track; this Up-next
        // row is Video-origin but heard as listening from its start.
        val upNext = song("u", PlaybackSourceType.VIDEO)
        play(upNext, seconds = 4, converted = true)
        assertEquals(4_000L, session.progress?.heardMs)
        assertTrue(enqueued.isEmpty())

        nowMs += 1_000L
        tick(upNext, converted = true)
        assertEquals(listOf("u"), enqueued)
    }

    @Test
    fun goingBackToWatchingBanksTheConvertedSittingAndStopsThere() {
        newSession()
        val watched = song("v", PlaybackSourceType.VIDEO)

        // 2s watched, converted, 1s more heard: 3s counted in all.
        play(watched, seconds = 2)
        nowMs += 1_000L
        tick(watched, converted = true)
        assertEquals(3_000L, session.progress?.heardMs)

        // Back to watching the same track: the converted sitting banks
        // its 3s, and the watching that follows adds and saves nothing.
        play(watched, seconds = 8)
        assertNull(session.progress)
        session.onStopped()
        assertTrue(enqueued.isEmpty())
        assertEquals(mapOf("v" to 3_000L), session.totals)
    }

    @Test
    fun watchedTimeSurvivesAPauseBeforeConversion() {
        newSession()
        val watched = song("v", PlaybackSourceType.VIDEO)

        // 3s watched, then paused: the sitting ends, but the watched
        // time is held against conversion, not discarded.
        play(watched, seconds = 3)
        session.onStopped()
        assertTrue(session.totals.isEmpty())

        // Converting while paused is not past half yet; resuming as
        // listening redeems the 3s, so two more seconds cross half.
        assertNull(
            session.convertNow(watched, durationMs = 10_000L, unbounded = false, nowMs = nowMs),
        )
        tick(watched, converted = true)
        assertEquals(3_000L, session.progress?.heardMs)
        nowMs += 1_000L
        tick(watched, converted = true)
        assertTrue(enqueued.isEmpty())
        nowMs += 1_000L
        tick(watched, converted = true)
        assertEquals(listOf("v"), enqueued)
    }

    @Test
    fun convertingWhilePausedPastHalfTriggersAtTheTap() {
        newSession()
        val watched = song("v", PlaybackSourceType.VIDEO)

        play(watched, seconds = 8)
        session.onStopped()

        // The tap itself earns the save; no resume needed. (The
        // resumed sitting asks again and the download door dedupes.)
        assertEquals(
            "v",
            session.convertNow(watched, durationMs = 10_000L, unbounded = false, nowMs = nowMs)
                ?.videoId,
        )
    }

    @Test
    fun pendingWatchedCreditCannotBeRedeemedFromSearch() {
        newSession()
        val watched = song("v", PlaybackSourceType.VIDEO)

        // 8s watched, paused, then the same upload played from Search:
        // watching must not bank toward that save, credit or no credit.
        play(watched, seconds = 8)
        session.onStopped()
        val heard = song("v", PlaybackSourceType.SEARCH)
        play(heard, seconds = 4)
        assertEquals(4_000L, session.progress?.heardMs)
        assertTrue(enqueued.isEmpty())
    }

    @Test
    fun pendingWatchedCreditExpiresWhenPlaybackMovesOn() {
        newSession()
        val watched = song("v", PlaybackSourceType.VIDEO)
        val next = song("u", PlaybackSourceType.VIDEO)

        // 8s of "v" watched, then playback moves to "u" and converts
        // there: "v" is not saved by a conversion it never had.
        play(watched, seconds = 8)
        play(next, seconds = 1)
        nowMs += 1_000L
        tick(next, converted = true)
        assertTrue(enqueued.isEmpty())
        assertEquals(2_000L, session.progress?.heardMs)
    }
}
