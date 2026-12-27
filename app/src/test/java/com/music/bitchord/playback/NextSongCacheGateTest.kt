package com.music.bitchord.playback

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
        nextAlreadyWhole: Boolean = false,
        metered: Boolean = false,
    ) = Inputs(
        currentLocal = currentLocal,
        currentFullyCached = currentFullyCached,
        currentSmartCopyComplete = currentSmartCopyComplete,
        currentBufferedToEnd = currentBufferedToEnd,
        currentSmartBufferHolding = currentSmartBufferHolding,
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
}
