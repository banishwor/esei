package com.music.bitchord.download

import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S3: auto-save respects cancel/delete (audit B1+B2), deterministically
 * like [AutoSaveSessionTest]. A 10s track crosses half at 5s of sampled
 * listening; each tick advances the clock 1s.
 */
class AutoSaveDeclinedTest {

    private var nowMs = 0L
    private val persistedDeclined = mutableListOf<Set<String>>()
    private val persistedTotals = mutableListOf<Map<String, Long>>()
    private val enqueued = mutableListOf<String>()
    private lateinit var session: AutoSaveSession

    private fun newSession(
        totals: MutableMap<String, Long> = mutableMapOf(),
        declined: MutableSet<String> = mutableSetOf(),
    ) {
        nowMs = 0L
        persistedDeclined.clear()
        persistedTotals.clear()
        enqueued.clear()
        lateinit var created: AutoSaveSession
        created = AutoSaveSession(
            totals = totals,
            durations = mutableMapOf("v" to 10_000L),
            declined = declined,
            persist = {
                persistedDeclined += created.declined.toSet()
                persistedTotals += created.totals.toMap()
            },
        )
        session = created
    }

    private fun song(id: String, source: PlaybackSourceType = PlaybackSourceType.SEARCH) = Song(
        videoId = id,
        title = "Title $id",
        artist = "Artist",
        thumbnailUrl = null,
        durationText = "0:10",
        isVideo = true,
        playbackSourceType = source,
    )

    private fun tick(song: Song, converted: Boolean = false) {
        session.onSample(
            song,
            durationMs = 10_000L,
            unbounded = false,
            nowMs = nowMs,
            listenOnlyConverted = converted,
        )?.let { enqueued += it.videoId }
    }

    /** Start [song] under the sampler, then tick [seconds] of listening. */
    private fun play(song: Song, seconds: Int, converted: Boolean = false) {
        tick(song, converted)
        repeat(seconds) {
            nowMs += 1_000L
            tick(song, converted)
        }
    }

    @Test
    fun cancelWhilePlayingPastHalfNeverReEnqueuesAcrossTicks() {
        newSession()
        val heard = song("v")

        play(heard, seconds = 5)
        assertEquals(listOf("v"), enqueued)

        // The listener cancels in the manager. Every later tick of
        // this sitting — and the banked total — must stay quiet.
        session.decline("v")
        assertNull(session.progress)
        play(heard, seconds = 5)
        session.onStopped()
        assertEquals(listOf("v"), enqueued)
        assertTrue(session.totals.isEmpty())
        assertEquals(setOf("v"), persistedDeclined.last())
    }

    @Test
    fun deleteUndoneByReplayNoLongerHappens() {
        // Banked listening past half is what used to re-download a
        // deleted save on the first replay tick.
        newSession(totals = mutableMapOf("v" to 8_000L))
        session.decline("v")
        assertTrue(session.totals.isEmpty())

        play(song("v"), seconds = 9)
        session.onStopped()
        assertTrue(enqueued.isEmpty())
        assertNull(session.progress)
        assertTrue(session.totals.isEmpty())
    }

    @Test
    fun declinedSurvivesAsPersistedStateAndBlocksConversion() {
        newSession(declined = mutableSetOf("v"))
        val watched = song("v", PlaybackSourceType.VIDEO)

        play(watched, seconds = 8)
        assertNull(
            session.convertNow(watched, durationMs = 10_000L, unbounded = false, nowMs = nowMs),
        )
        nowMs += 1_000L
        tick(watched, converted = true)
        assertTrue(enqueued.isEmpty())
        assertNull(session.progress)
    }

    @Test
    fun manualAskLiftsTheRefusalAndAFreshHalfSavesAgain() {
        newSession()
        val heard = song("v")

        session.decline("v")
        play(heard, seconds = 8)
        session.onStopped()
        assertTrue(enqueued.isEmpty())
        // Listening while declined banked nothing.
        assertTrue(session.totals.isEmpty())

        session.forgive("v")
        play(heard, seconds = 4)
        assertTrue(enqueued.isEmpty())
        nowMs += 1_000L
        tick(heard)
        assertEquals(listOf("v"), enqueued)
    }

    @Test
    fun evictionDiscountsBankedTotalsWithoutDeclining() {
        newSession(totals = mutableMapOf("v" to 8_000L))
        session.discount("v")
        assertTrue(session.declined.isEmpty())
        assertTrue(session.totals.isEmpty())

        // No instant fight on replay: a fresh honest half is needed,
        // and then the ordinary rule saves it again.
        val heard = song("v")
        play(heard, seconds = 4)
        assertTrue(enqueued.isEmpty())
        nowMs += 1_000L
        tick(heard)
        assertEquals(listOf("v"), enqueued)
    }

    @Test
    fun evictionWhilePlayingRestartsTheSitting() {
        newSession()
        val heard = song("v")

        play(heard, seconds = 4)
        session.discount("v")
        assertEquals(0L, session.progress?.heardMs)
        play(heard, seconds = 4)
        assertTrue(enqueued.isEmpty())
        nowMs += 1_000L
        tick(heard)
        assertEquals(listOf("v"), enqueued)
    }

    @Test
    fun failedSaveIsNotReEnqueuedEveryTick() {
        newSession()
        val heard = song("v")

        play(heard, seconds = 5)
        assertEquals(listOf("v"), enqueued)

        // The download failed; dismissing its row changes nothing in
        // the session, and no later tick of this sitting asks again.
        session.noteSaveFailed("v")
        play(heard, seconds = 5)
        session.onStopped()
        // A pause/resume of the same track does not retry either.
        play(heard, seconds = 5)
        assertEquals(listOf("v"), enqueued)

        // Playback moving to another track clears the memory: coming
        // back to "v" past halfway may try once more.
        play(song("u"), seconds = 1)
        play(heard, seconds = 1)
        assertEquals(listOf("v", "v"), enqueued)
    }

    @Test
    fun failureDismissedBeforeAnyTickSeesItStillDoesNotReEnqueue() {
        newSession()
        val heard = song("v")

        play(heard, seconds = 5)
        assertEquals(listOf("v"), enqueued)

        // Ordering under test: the save fails and its row is dismissed
        // (menu dispose) with NO sampler tick in between — the tick
        // that used to be the only place the failure was noted never
        // sees a Failed row. Noting at fail/dismiss time is what
        // stands between this and the re-enqueue loop.
        session.noteSaveFailed("v")
        // Dismissal itself touches nothing in the session.
        repeat(5) {
            nowMs += 1_000L
            tick(heard)
        }
        assertEquals(listOf("v"), enqueued)
        session.onStopped()
        play(heard, seconds = 5)
        assertEquals(listOf("v"), enqueued)
    }

    @Test
    fun manualAskMidSittingDoesNotInheritDeclinedListening() {
        newSession()
        val heard = song("v")

        // Declined, then listened to well past half in one sitting.
        session.decline("v")
        play(heard, seconds = 8)
        assertTrue(enqueued.isEmpty())

        // The listener asks by hand mid-sitting and that ask is
        // refused (say Wi-Fi-only): the declined period's listening
        // must not count toward progress or the next candidate, so
        // a fresh honest half is still owed from here.
        session.forgive("v")
        assertEquals(0L, session.progress?.heardMs)
        play(heard, seconds = 4)
        assertTrue(enqueued.isEmpty())
        nowMs += 1_000L
        tick(heard)
        assertEquals(listOf("v"), enqueued)
    }

    @Test
    fun notificationCancelLeavesSettledFailureUntouchedAcrossReload() {
        // Synthetic ids, no media: A failed earlier and is settled,
        // B is running, C is queued. The notification Cancel is aimed
        // at B/C only; A must not be declined or lose its banked total.
        newSession(
            totals = mutableMapOf("a-failed" to 4_000L, "b-running" to 6_000L, "c-queued" to 6_000L),
        )
        val active = mapOf(
            "a-failed" to DownloadState.Failed("connection lost"),
            "b-running" to DownloadState.Running(0.5f),
            "c-queued" to DownloadState.Queued,
        )

        val cancelled = cancellableDownloadIds(active)
        assertEquals(listOf("b-running", "c-queued"), cancelled)
        // What Downloads.cancel does for each id with work to stop.
        cancelled.forEach { session.decline(it) }

        // Reload preferences: a fresh session over only what persist
        // last wrote, as a restart would read it.
        val reloaded = AutoSaveSession(
            totals = persistedTotals.last().toMutableMap(),
            declined = persistedDeclined.last().toMutableSet(),
        )
        assertEquals(4_000L, reloaded.totals["a-failed"])
        assertTrue("a-failed" !in reloaded.declined)
        assertEquals(setOf("b-running", "c-queued"), reloaded.declined)
        assertTrue("b-running" !in reloaded.totals)
        assertTrue("c-queued" !in reloaded.totals)
    }

    @Test
    fun decliningOneTrackLeavesOthersSavingNormally() {
        newSession()
        session.decline("v")

        play(song("u"), seconds = 5)
        assertEquals(listOf("u"), enqueued)
    }
}
