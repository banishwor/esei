package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The song menu's presentation rows: "Watch video" / "Listen only" toggle
 * the playing video's picture for this play of the track, beside — never
 * instead of — the counterpart version swap.
 */
class PresentationMenuTest {

    @Test
    fun `menu offers the opposite of what is on screen for a video row`() {
        assertEquals(
            PresentationAction.WATCH_VIDEO,
            presentationAction(isVideoRow = true, pictureShowing = false),
        )
        assertEquals(
            PresentationAction.LISTEN_ONLY,
            presentationAction(isVideoRow = true, pictureShowing = true),
        )
    }

    @Test
    fun `an audio row has no presentation row`() {
        assertNull(presentationAction(isVideoRow = false, pictureShowing = false))
        assertNull(presentationAction(isVideoRow = false, pictureShowing = true))
    }

    @Test
    fun `global mode decides until the listener chooses for the track`() {
        val none = PictureOverrides()
        // Audio mode: picture hidden. Video mode: picture showing.
        assertFalse(none.showsPicture("v", musicOnlyActive = true))
        assertTrue(none.showsPicture("v", musicOnlyActive = false))
    }

    @Test
    fun `watch shows the picture in audio mode and listen only hides it in video mode`() {
        assertTrue(PictureOverrides().watch("v").showsPicture("v", musicOnlyActive = true))
        assertFalse(PictureOverrides().hide("v").showsPicture("v", musicOnlyActive = false))
    }

    @Test
    fun `the two choices replace each other`() {
        val watched = PictureOverrides().hide("v").watch("v")
        assertTrue(watched.showsPicture("v", musicOnlyActive = true))
        val hidden = watched.hide("v")
        assertFalse(hidden.showsPicture("v", musicOnlyActive = false))
        assertFalse(hidden.showsPicture("v", musicOnlyActive = true))
    }

    @Test
    fun `a choice is per track and spent when playback moves on`() {
        val chosen = PictureOverrides().watch("a").hide("b")
        val movedOn = chosen.only("b")
        assertFalse(movedOn.showsPicture("a", musicOnlyActive = true))
        assertFalse(movedOn.showsPicture("b", musicOnlyActive = false))
        // Nothing current: every choice is spent, replays follow the mode.
        val cleared = chosen.only(null)
        assertFalse(cleared.showsPicture("a", musicOnlyActive = true))
        assertTrue(cleared.showsPicture("b", musicOnlyActive = false))
    }

    @Test
    fun `watch context follows the queue marker across up next rows`() {
        var context = WatchContext().enter()
        assertTrue(context.active)
        // Leaving the page changes nothing; the next watch row keeps it.
        context = context.onCurrent(isWatchRow = true)
        assertTrue(context.active)
        // A non-watch track ends it.
        context = context.onCurrent(isWatchRow = false)
        assertFalse(context.active)
        // A restored watch queue re-enters on its first row.
        assertTrue(context.onCurrent(isWatchRow = true).active)
    }

    @Test
    fun `listen only latches for the watch queue until a fresh watch tap`() {
        var context = WatchContext().enter().listenOnly()
        assertFalse(context.active)
        // The conversion latch itself: this is what lets the queue
        // count as listening for auto-save from here on.
        assertTrue(context.hidePicture)
        // The next Up-next row must not turn the picture back on,
        // and stays converted to listening with the queue.
        context = context.onCurrent(isWatchRow = true)
        assertFalse(context.active)
        assertTrue(context.hidePicture)
        // Tapping a video to watch again is the way back, and ends
        // the conversion with the latch.
        assertTrue(context.enter().active)
        assertFalse(context.enter().hidePicture)
        // A non-watch track clears the latch.
        val cleared = WatchContext().enter().listenOnly().onCurrent(isWatchRow = false)
        assertTrue(cleared.onCurrent(isWatchRow = true).active)
    }

    @Test
    fun `flipping the global mode wins over the watch context`() {
        val context = WatchContext().enter().modeChanged()
        assertFalse(context.active)
        assertFalse(context.onCurrent(isWatchRow = true).active)
    }

    @Test
    fun `let go returns the track to the mode without hiding it`() {
        val letGo = PictureOverrides().watch("v").letGo("v")
        assertFalse(letGo.showsPicture("v", musicOnlyActive = true))
        assertTrue(letGo.showsPicture("v", musicOnlyActive = false))
    }
}
