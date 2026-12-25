package com.music.bitchord

import com.music.bitchord.ui.player.StallTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stall timing for the debug log: the wait split into resolve and
 * stream-open, drift at first frame, and buffering episodes long enough
 * to be stalls. Timings only — nothing here can carry a title or query.
 */
class StallTimingTest {

    @Test
    fun `first frame splits resolve from stream-open and reports drift`() {
        val timing = StallTiming()
        timing.begin(nowMs = 1_000, cap = 720)
        timing.streamOpened(nowMs = 1_400)
        val frame = timing.firstFrame(nowMs = 2_100, audioPositionMs = 30_000, picturePositionMs = 30_120)
        assertEquals(720, frame?.cap)
        assertEquals(400L, frame?.resolveMs)
        assertEquals(700L, frame?.openToFrameMs)
        assertEquals(1_100L, frame?.totalMs)
        assertEquals(120L, frame?.driftMs)
    }

    @Test
    fun `a quality reload at the same position drifts near zero`() {
        val timing = StallTiming()
        timing.begin(nowMs = 5_000, cap = 1080)
        timing.streamOpened(nowMs = 5_050)
        val frame = timing.firstFrame(nowMs = 5_600, audioPositionMs = 61_000, picturePositionMs = 60_980)
        assertEquals(-20L, frame?.driftMs)
    }

    @Test
    fun `repaints and frameless loads log no second first frame`() {
        val timing = StallTiming()
        assertNull(timing.firstFrame(nowMs = 0, audioPositionMs = 0, picturePositionMs = 0))
        timing.begin(nowMs = 0, cap = 480)
        timing.streamOpened(nowMs = 10)
        assertTrue(timing.firstFrame(nowMs = 100, audioPositionMs = 0, picturePositionMs = 0) != null)
        assertNull(timing.firstFrame(nowMs = 200, audioPositionMs = 0, picturePositionMs = 0))
    }

    @Test
    fun `buffering before first frame is initial, after it is a stall`() {
        val timing = StallTiming()
        timing.begin(nowMs = 0, cap = 720)
        timing.bufferingStarted(nowMs = 100, atPositionMs = 0)
        val opening = timing.bufferingEnded(nowMs = 900)
        assertEquals(800L, opening?.durationMs)
        assertTrue(opening?.initial == true)

        timing.streamOpened(nowMs = 950)
        timing.firstFrame(nowMs = 1_000, audioPositionMs = 0, picturePositionMs = 0)
        timing.bufferingStarted(nowMs = 20_000, atPositionMs = 19_500)
        val stall = timing.bufferingEnded(nowMs = 23_500)
        assertEquals(3_500L, stall?.durationMs)
        assertEquals(19_500L, stall?.atPositionMs)
        assertFalse(stall?.initial == true)
    }

    @Test
    fun `short buffering and repeated starts log nothing extra`() {
        val timing = StallTiming()
        timing.begin(nowMs = 0, cap = 720)
        timing.bufferingStarted(nowMs = 1_000, atPositionMs = 500)
        timing.bufferingStarted(nowMs = 1_100, atPositionMs = 600)
        // 200ms from the first start: a seek landing, under the floor.
        assertNull(timing.bufferingEnded(nowMs = 1_200))
        assertNull(timing.bufferingEnded(nowMs = 5_000))
    }

    @Test
    fun `reset drops an unfinished load and episode`() {
        val timing = StallTiming()
        timing.begin(nowMs = 0, cap = 720)
        timing.bufferingStarted(nowMs = 0, atPositionMs = 0)
        timing.reset()
        assertNull(timing.bufferingEnded(nowMs = 10_000))
        assertNull(timing.firstFrame(nowMs = 10_000, audioPositionMs = 0, picturePositionMs = 0))
    }

    @Test
    fun `a new load supersedes the old one`() {
        val timing = StallTiming()
        timing.begin(nowMs = 0, cap = 1080)
        timing.begin(nowMs = 2_000, cap = 360)
        timing.streamOpened(nowMs = 2_100)
        val frame = timing.firstFrame(nowMs = 2_300, audioPositionMs = 0, picturePositionMs = 0)
        assertEquals(360, frame?.cap)
        assertEquals(300L, frame?.totalMs)
    }
}
