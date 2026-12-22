package com.music.bitchord

import com.music.bitchord.playback.StallWatchdog
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The stall watchdog's decision: re-arm a streamed track that should be
 * playing but whose playhead has stopped, with backoff and a cap — and
 * never when a person, the sleep timer, the queue's end, a recovery round
 * or a version switch explains the stillness.
 */
class StallWatchdogTest {

    private fun decide(
        playWhenReady: Boolean = true,
        bufferingOrIdle: Boolean = true,
        msSinceProgress: Long = 31_000L,
        recoveryInFlight: Boolean = false,
        attemptsThisTrack: Int = 0,
        sleepTimerFired: Boolean = false,
        atQueueEnd: Boolean = false,
        streamed: Boolean = true,
        versionSwitchInFlight: Boolean = false,
    ) = StallWatchdog.decide(
        playWhenReady = playWhenReady,
        bufferingOrIdle = bufferingOrIdle,
        msSinceProgress = msSinceProgress,
        recoveryInFlight = recoveryInFlight,
        attemptsThisTrack = attemptsThisTrack,
        sleepTimerFired = sleepTimerFired,
        atQueueEnd = atQueueEnd,
        streamed = streamed,
        versionSwitchInFlight = versionSwitchInFlight,
    )

    @Test
    fun `a thirty second stall while buffering acts`() {
        assertEquals(StallWatchdog.Decision.ACT, decide(msSinceProgress = 30_000L))
        assertEquals(StallWatchdog.Decision.WAIT, decide(msSinceProgress = 29_999L))
    }

    @Test
    fun `paused or playing normally never acts`() {
        assertEquals(StallWatchdog.Decision.WAIT, decide(playWhenReady = false, msSinceProgress = 600_000L))
        assertEquals(StallWatchdog.Decision.WAIT, decide(bufferingOrIdle = false, msSinceProgress = 600_000L))
    }

    @Test
    fun `gates each hold the watchdog off`() {
        val longStall = 600_000L
        assertEquals(StallWatchdog.Decision.WAIT, decide(msSinceProgress = longStall, recoveryInFlight = true))
        assertEquals(StallWatchdog.Decision.WAIT, decide(msSinceProgress = longStall, sleepTimerFired = true))
        assertEquals(StallWatchdog.Decision.WAIT, decide(msSinceProgress = longStall, atQueueEnd = true))
        assertEquals(StallWatchdog.Decision.WAIT, decide(msSinceProgress = longStall, streamed = false))
        assertEquals(StallWatchdog.Decision.WAIT, decide(msSinceProgress = longStall, versionSwitchInFlight = true))
    }

    @Test
    fun `backoff lengthens then caps`() {
        assertEquals(30_000L, StallWatchdog.requiredStallMs(0))
        assertEquals(60_000L, StallWatchdog.requiredStallMs(1))
        assertEquals(120_000L, StallWatchdog.requiredStallMs(2))
        assertEquals(240_000L, StallWatchdog.requiredStallMs(3))
        assertEquals(240_000L, StallWatchdog.requiredStallMs(5))

        // Second attempt needs a full further minute of stall.
        assertEquals(StallWatchdog.Decision.WAIT, decide(attemptsThisTrack = 1, msSinceProgress = 45_000L))
        assertEquals(StallWatchdog.Decision.ACT, decide(attemptsThisTrack = 1, msSinceProgress = 60_000L))
    }

    @Test
    fun `attempts are capped per track`() {
        assertEquals(
            StallWatchdog.Decision.WAIT,
            decide(
                attemptsThisTrack = StallWatchdog.MAX_ATTEMPTS_PER_TRACK,
                msSinceProgress = 3_600_000L,
            ),
        )
        assertEquals(
            StallWatchdog.Decision.ACT,
            decide(
                attemptsThisTrack = StallWatchdog.MAX_ATTEMPTS_PER_TRACK - 1,
                msSinceProgress = 240_000L,
            ),
        )
    }
}
