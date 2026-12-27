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
        assertTrue(context.converted)
        // The next Up-next row must not turn the picture back on,
        // and stays converted to listening with the queue.
        context = context.onCurrent(isWatchRow = true)
        assertFalse(context.active)
        assertTrue(context.converted)
        // Tapping a video to watch again is the way back, and ends
        // the conversion with the latch.
        assertTrue(context.enter().active)
        assertFalse(context.enter().converted)
        // A non-watch track clears the latch.
        val cleared = WatchContext().enter().listenOnly().onCurrent(isWatchRow = false)
        assertTrue(cleared.onCurrent(isWatchRow = true).active)
    }

    @Test
    fun `watch video in the music place keeps the conversion`() {
        // Presentation follows place: converting back to video where
        // the queue was converted to listening is the old
        // music-player video style. The per-track picture choice
        // shows the picture; the conversion latch — and auto-save
        // with it — is untouched, and the next row is music style
        // again once the choice is spent.
        val context = WatchContext().enter().listenOnly()
        val overrides = PictureOverrides().hide("v").watch("v")
        assertTrue(overrides.showsPicture("v", musicOnlyActive = true))
        assertTrue(context.converted)
        assertFalse(context.active)
        // The choice is spent when playback moves on; the latch is
        // what keeps the next row music style (MusicOnlyPlayback
        // reads it over the mode).
        assertTrue(context.onCurrent(isWatchRow = true).converted)
    }

    @Test
    fun `browsing keeps counting, deliberate watch pauses, listen only resumes`() {
        // Bani's rule: browsing the Video tab alone pauses nothing —
        // there is no tab-entry transition, so a converted queue
        // stays converted (and counting) across Up-next rows while
        // the feed is browsed.
        val converted = WatchContext().enter().listenOnly()
        assertTrue(converted.onCurrent(isWatchRow = true).converted)
        // Deliberately opening a video to watch is the pause: watch
        // style again, conversion gone, so the sampler stops seeing
        // a converted play and banks the converted sitting.
        val watching = converted.enter()
        assertTrue(watching.active)
        assertFalse(watching.converted)
        // Up-next rows stay in the watch place after that entry.
        assertTrue(watching.onCurrent(isWatchRow = true).active)
        // Listen only again resumes the conversion.
        assertTrue(watching.listenOnly().converted)
    }

    @Test
    fun `closing the pip window resumes counting like listen only`() {
        // Bani's rule: PiP close resumes auto-save counting too, not
        // only Listen only — the queue converts to the music place,
        // latched across Up-next rows like a Listen only conversion.
        val closed = WatchContext().enter().closePip()
        assertFalse(closed.active)
        assertTrue(closed.converted)
        assertTrue(closed.onCurrent(isWatchRow = true).converted)
        // Deliberately tapping a video to watch again pauses again.
        assertTrue(closed.enter().active)
        assertFalse(closed.enter().converted)
    }

    @Test
    fun `clearing a picture choice lets the place decide`() {
        // Deliberately opening a video to watch drops that track's
        // choice either way, so a Listen only hide cannot leave the
        // watch page pictureless and a Watch video keep cannot
        // outlive the deliberate entry.
        val clearedHide = PictureOverrides().hide("v").clear("v")
        assertTrue(clearedHide.showsPicture("v", musicOnlyActive = false))
        val clearedWatch = PictureOverrides().watch("v").clear("v")
        assertFalse(clearedWatch.showsPicture("v", musicOnlyActive = true))
    }

    @Test
    fun `flipping the global mode wins over the watch context`() {
        val context = WatchContext().enter().modeChanged()
        assertFalse(context.active)
        assertFalse(context.onCurrent(isWatchRow = true).active)
    }

    @Test
    fun `listen only latch survives process death on the restored queue`() {
        // Kill/reboot after Listen only: the persisted latch
        // restores converted, and the restored watch rows must
        // not reactivate the watch context off their marker —
        // picture stays off, auto-save keeps applying.
        val restored = WatchContext.restored(
            WatchContext().enter().listenOnly().latch(),
        )
        val current = restored.onCurrent(isWatchRow = true)
        assertFalse(current.active)
        assertTrue(current.converted)
        // Up-next rows stay converted too.
        assertTrue(current.onCurrent(isWatchRow = true).converted)
        // Deliberately tapping a video to watch is still the way back.
        assertTrue(current.enter().active)
        assertFalse(current.enter().converted)
    }

    @Test
    fun `pip close latch restores converted like listen only`() {
        val restored = WatchContext.restored(WatchContext().enter().closePip().latch())
        val current = restored.onCurrent(isWatchRow = true)
        assertFalse(current.active)
        assertTrue(current.converted)
    }

    @Test
    fun `no latch restores the watch context and a stale latch clears off queue`() {
        // Killed while watching: no latch, restored watch rows
        // re-enter as before.
        assertTrue(
            WatchContext.restored(WatchLatch.NONE)
                .onCurrent(isWatchRow = true).active,
        )
        // A stale converted latch whose queue is gone: the first
        // non-watch row clears it, so ordinary listening is
        // never converted by leftovers.
        val cleared = WatchContext.restored(WatchLatch.CONVERTED)
            .onCurrent(isWatchRow = false)
        assertFalse(cleared.converted)
        assertEquals(WatchLatch.NONE, cleared.latch())
        // Mode-flip suppression persists without converting.
        val suppressed = WatchContext.restored(
            WatchContext().enter().modeChanged().latch(),
        ).onCurrent(isWatchRow = true)
        assertFalse(suppressed.active)
        assertFalse(suppressed.converted)
        // Unknown stored values restore as no latch.
        assertEquals(WatchLatch.NONE, WatchLatch.fromName("bogus"))
        assertEquals(WatchLatch.NONE, WatchLatch.fromName(null))
    }

    @Test
    fun `let go returns the track to the mode without hiding it`() {
        val letGo = PictureOverrides().watch("v").letGo("v")
        assertFalse(letGo.showsPicture("v", musicOnlyActive = true))
        assertTrue(letGo.showsPicture("v", musicOnlyActive = false))
    }
}
