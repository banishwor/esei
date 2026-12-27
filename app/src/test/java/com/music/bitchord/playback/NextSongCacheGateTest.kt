package com.music.bitchord.playback

import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.Song
import com.music.bitchord.download.AutoSaveSession
import com.music.bitchord.playback.NextSongCacheGate.Decision
import com.music.bitchord.playback.NextSongCacheGate.Inputs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NextSongCacheGateTest {

    private fun inputs(
        currentLocal: Boolean = false,
        currentFullyCached: Boolean = false,
        currentSmartCopyComplete: Boolean = false,
        currentBufferedToEnd: Boolean = false,
        currentSmartBufferHolding: Boolean = false,
        currentRemainingMs: Long? = null,
        currentBufferedAheadMs: Long = 0L,
        currentIdle: Boolean = false,
        nextAlreadyWhole: Boolean = false,
        metered: Boolean = false,
    ) = Inputs(
        currentLocal = currentLocal,
        currentFullyCached = currentFullyCached,
        currentSmartCopyComplete = currentSmartCopyComplete,
        currentBufferedToEnd = currentBufferedToEnd,
        currentSmartBufferHolding = currentSmartBufferHolding,
        currentRemainingMs = currentRemainingMs,
        currentBufferedAheadMs = currentBufferedAheadMs,
        currentIdle = currentIdle,
        nextAlreadyWhole = nextAlreadyWhole,
        metered = metered,
    )

    @Test
    fun `bytes wait while current song still needs the connection`() {
        assertEquals(Decision.PREPARE_ONLY, NextSongCacheGate.decide(inputs()))
    }

    @Test
    fun `each settled current state releases the whole next song`() {
        assertEquals(
            Decision.FETCH_WHOLE,
            NextSongCacheGate.decide(inputs(currentLocal = true)),
        )
        assertEquals(
            Decision.FETCH_WHOLE,
            NextSongCacheGate.decide(inputs(currentFullyCached = true)),
        )
        assertEquals(
            Decision.FETCH_WHOLE,
            NextSongCacheGate.decide(inputs(currentSmartCopyComplete = true)),
        )
        assertEquals(
            Decision.FETCH_WHOLE,
            NextSongCacheGate.decide(inputs(currentBufferedToEnd = true)),
        )
    }

    @Test
    fun `smart copy still filling holds bytes even when player buffered to end`() {
        assertEquals(
            Decision.PREPARE_ONLY,
            NextSongCacheGate.decide(
                inputs(currentBufferedToEnd = true, currentSmartBufferHolding = true),
            ),
        )
    }

    @Test
    fun `completed smart copy releases bytes`() {
        assertEquals(
            Decision.FETCH_WHOLE,
            NextSongCacheGate.decide(
                inputs(currentSmartCopyComplete = true, currentSmartBufferHolding = true),
            ),
        )
    }

    @Test
    fun `metered connection still fetches the whole next song`() {
        assertEquals(
            Decision.FETCH_WHOLE,
            NextSongCacheGate.decide(inputs(currentLocal = true, metered = true)),
        )
        // Metered alone neither opens nor closes the gate.
        assertEquals(
            Decision.PREPARE_ONLY,
            NextSongCacheGate.decide(inputs(metered = true)),
        )
    }

    @Test
    fun `already whole next song is skipped`() {
        assertEquals(
            Decision.SKIP_ALREADY_WHOLE,
            NextSongCacheGate.decide(inputs(currentLocal = true, nextAlreadyWhole = true)),
        )
    }

    @Test
    fun `one song cap - only the immediate next is a byte target`() {
        assertEquals("next", NextSongCacheGate.byteTarget(listOf("next", "after", "later")))
        assertNull(NextSongCacheGate.byteTarget(emptyList()))
    }

    @Test
    fun `buffered to end needs a known duration`() {
        assertTrue(NextSongCacheGate.bufferedToEnd(240_000L, 240_000L))
        assertTrue(NextSongCacheGate.bufferedToEnd(240_000L, 239_500L))
        assertFalse(NextSongCacheGate.bufferedToEnd(240_000L, 120_000L))
        assertFalse(NextSongCacheGate.bufferedToEnd(0L, 0L))
        assertFalse(NextSongCacheGate.bufferedToEnd(-9_223_372_036_854_775_807L, 240_000L))
    }

    @Test
    fun `near transition releases bytes even when current never settles`() {
        // Long/lossless current past the player cap, smart copy still
        // filling: inside the fallback window the next song wins.
        assertEquals(
            Decision.FETCH_WHOLE,
            NextSongCacheGate.decide(
                inputs(
                    currentSmartBufferHolding = true,
                    currentRemainingMs = NextSongCacheGate.NEAR_TRANSITION_MS,
                ),
            ),
        )
        assertEquals(
            Decision.PREPARE_ONLY,
            NextSongCacheGate.decide(
                inputs(
                    currentSmartBufferHolding = true,
                    currentRemainingMs = NextSongCacheGate.NEAR_TRANSITION_MS + 1,
                ),
            ),
        )
        // Unknown remaining time never triggers the fallback.
        assertEquals(
            Decision.PREPARE_ONLY,
            NextSongCacheGate.decide(inputs(currentRemainingMs = null)),
        )
    }

    @Test
    fun `idle connection releases bytes but smart copy still owns it`() {
        assertEquals(
            Decision.FETCH_WHOLE,
            NextSongCacheGate.decide(
                inputs(currentBufferedAheadMs = NextSongCacheGate.IDLE_BUFFER_AHEAD_MS),
            ),
        )
        assertEquals(
            Decision.FETCH_WHOLE,
            NextSongCacheGate.decide(inputs(currentIdle = true)),
        )
        assertEquals(
            Decision.PREPARE_ONLY,
            NextSongCacheGate.decide(
                inputs(
                    currentBufferedAheadMs = NextSongCacheGate.IDLE_BUFFER_AHEAD_MS - 1,
                ),
            ),
        )
        // A smart copy still filling is spending the connection on purpose;
        // the idle fallback does not override it, only near-transition does.
        assertEquals(
            Decision.PREPARE_ONLY,
            NextSongCacheGate.decide(
                inputs(currentIdle = true, currentSmartBufferHolding = true),
            ),
        )
    }

    @Test
    fun `repeat one has no next track to read ahead for`() {
        assertTrue(NextSongCacheGate.hasNextTrack(2, 3, repeatOne = false))
        // Repeat-one points "next" back at the playing song.
        assertFalse(NextSongCacheGate.hasNextTrack(2, 2, repeatOne = true))
        assertFalse(NextSongCacheGate.hasNextTrack(2, 3, repeatOne = true))
        // End of queue, and a stale same-index answer without repeat.
        assertFalse(NextSongCacheGate.hasNextTrack(2, -1, repeatOne = false))
        assertFalse(NextSongCacheGate.hasNextTrack(2, 2, repeatOne = false))
    }

    @Test
    fun `per-track byte cap is a quarter of the cache budget, bounded`() {
        val mb = 1024L * 1024
        assertEquals(128 * mb, NextSongCacheGate.maxWholeBytes(512 * mb))
        assertEquals(128 * mb, NextSongCacheGate.maxWholeBytes(2_048 * mb))
        assertEquals(64 * mb, NextSongCacheGate.maxWholeBytes(256 * mb))
        assertEquals(0L, NextSongCacheGate.maxWholeBytes(0L))
    }

    @Test
    fun `caching the next song banks no listening and earns no auto-save`() {
        // The gate permitting a whole-next fetch, repeatedly, while only the
        // current song is ever sampled as playing: the next song must accrue
        // nothing. Banking keys on sampled playback alone — read-ahead has
        // no path into it — so a fully cached next song still needs its own
        // actual half listened before auto-save can claim it.
        val session = AutoSaveSession()
        val current = Song(
            videoId = "current",
            title = "Current",
            artist = "Artist",
            thumbnailUrl = null,
            playbackSourceType = PlaybackSourceType.HOME,
        )
        var nowMs = 0L
        repeat(30) {
            assertEquals(
                Decision.FETCH_WHOLE,
                NextSongCacheGate.decide(inputs(currentLocal = true)),
            )
            val candidate = session.onSample(
                current,
                durationMs = 240_000L,
                unbounded = false,
                nowMs = nowMs,
            )
            assertNull(candidate)
            nowMs += 1_000L
        }
        assertFalse(session.totals.containsKey("next"))
        assertEquals("current", session.progress?.song?.videoId)
    }
}
