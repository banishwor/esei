package com.music.bitchord

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import com.music.bitchord.data.VideoGuide
import com.music.bitchord.data.VideoGuideState
import com.music.bitchord.data.VideoGuideStep
import com.music.bitchord.ui.components.guideCaptionY
import com.music.bitchord.ui.components.guideTargetReachable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bani's guide rules: off by default, once, never nagging. */
class VideoGuideTest {

    @Test
    fun initialStateFreshUpdateAndManualToggle() {
        // Fresh install: onboarding not done, toggle untouched.
        assertEquals(
            VideoGuideState.PENDING_FRESH,
            VideoGuide.initial(null, toggleEverTouched = false, onboardingComplete = false),
        )
        // Update: onboarding done in an earlier build.
        assertEquals(
            VideoGuideState.PENDING_UPDATE,
            VideoGuide.initial(null, toggleEverTouched = false, onboardingComplete = true),
        )
        // Enabled manually before the guide (or enabled then
        // disabled): cancelled permanently, either install kind.
        assertEquals(
            VideoGuideState.DONE,
            VideoGuide.initial(null, toggleEverTouched = true, onboardingComplete = false),
        )
        assertEquals(
            VideoGuideState.DONE,
            VideoGuide.initial(null, toggleEverTouched = true, onboardingComplete = true),
        )
        // A stored state stands; a corrupt one re-derives.
        assertEquals(
            VideoGuideState.DONE,
            VideoGuide.initial("DONE", toggleEverTouched = false, onboardingComplete = true),
        )
        assertEquals(
            VideoGuideState.PENDING_UPDATE,
            VideoGuide.initial("junk", toggleEverTouched = false, onboardingComplete = true),
        )
    }

    @Test
    fun freshThresholdThreeSongsOrTenMinutes() {
        assertFalse(VideoGuide.freshThresholdMet(2, 9L * 60_000L))
        assertTrue(VideoGuide.freshThresholdMet(3, 0L))
        assertTrue(VideoGuide.freshThresholdMet(0, 10L * 60_000L))
    }

    @Test
    fun shouldShowOnlyAtNaturalMoment() {
        // Update: first natural moment after onboarding.
        assertTrue(
            VideoGuide.shouldShow(
                VideoGuideState.PENDING_UPDATE,
                onboardingComplete = true,
                atNaturalMoment = true,
            ),
        )
        // Never mid-song / off Home: caller says so.
        assertFalse(
            VideoGuide.shouldShow(
                VideoGuideState.PENDING_UPDATE,
                onboardingComplete = true,
                atNaturalMoment = false,
            ),
        )
        // Never over the welcome pages.
        assertFalse(
            VideoGuide.shouldShow(
                VideoGuideState.PENDING_UPDATE,
                onboardingComplete = false,
                atNaturalMoment = true,
            ),
        )
        // Fresh: listening first.
        assertFalse(
            VideoGuide.shouldShow(
                VideoGuideState.PENDING_FRESH,
                onboardingComplete = true,
                atNaturalMoment = true,
                totalPlays = 1,
                totalListenedMs = 60_000L,
            ),
        )
        assertTrue(
            VideoGuide.shouldShow(
                VideoGuideState.PENDING_FRESH,
                onboardingComplete = true,
                atNaturalMoment = true,
                totalPlays = 3,
            ),
        )
        // Done is done: skip never nags again.
        assertFalse(
            VideoGuide.shouldShow(
                VideoGuideState.DONE,
                onboardingComplete = true,
                atNaturalMoment = true,
                totalPlays = 99,
                totalListenedMs = Long.MAX_VALUE / 2,
            ),
        )
    }

    @Test
    fun shouldShowWaitsWhileOverlayOpen() {
        // Account selector / sign-in / sheet up: the prompt waits
        // for a clear screen, either pending kind (audit A2).
        assertFalse(
            VideoGuide.shouldShow(
                VideoGuideState.PENDING_UPDATE,
                onboardingComplete = true,
                atNaturalMoment = true,
                overlayOpen = true,
            ),
        )
        assertFalse(
            VideoGuide.shouldShow(
                VideoGuideState.PENDING_FRESH,
                onboardingComplete = true,
                atNaturalMoment = true,
                totalPlays = 99,
                overlayOpen = true,
            ),
        )
        // Overlay closed, same moment: offered as before — waiting
        // is not skipping, nothing is consumed.
        assertTrue(
            VideoGuide.shouldShow(
                VideoGuideState.PENDING_UPDATE,
                onboardingComplete = true,
                atNaturalMoment = true,
                overlayOpen = false,
            ),
        )
    }

    @Test
    fun focusTargetUnderChromeBarsStillReachableInFullWindowOverlay() {
        // Split-screen: the row centre sits where the tab/mini
        // bars draw. The Settings-step overlay is hoisted above
        // that chrome in MainActivity, so its window is the full
        // screen and the centre is reachable — the tap lands on
        // the overlay, not the bars (audit A1). A centre truly
        // offscreen still falls back to recovery.
        val overlay = IntSize(1080, 1200)
        assertTrue(guideTargetReachable(Rect(40f, 1040f, 1040f, 1160f), overlay))
        assertFalse(guideTargetReachable(Rect(40f, 1300f, 1040f, 1420f), overlay))
    }

    @Test
    fun updateUserGuideShowsAutomaticallyOnFirstOpen() {
        // No Replay row (removed 29 Dec 2026, test-only): the
        // automatic offer is the only path. An update install
        // derives PENDING_UPDATE and shows at the first natural
        // moment on first open — no listening threshold.
        val state = VideoGuide.initial(
            null, toggleEverTouched = false, onboardingComplete = true,
        )
        assertEquals(VideoGuideState.PENDING_UPDATE, state)
        assertTrue(
            VideoGuide.shouldShow(
                state, onboardingComplete = true, atNaturalMoment = true,
            ),
        )
        // Still never mid-song / off Home, and never over welcome.
        assertFalse(
            VideoGuide.shouldShow(
                state, onboardingComplete = true, atNaturalMoment = false,
            ),
        )
        assertFalse(
            VideoGuide.shouldShow(
                state, onboardingComplete = false, atNaturalMoment = true,
            ),
        )
    }

    @Test
    fun newUserGuideShowsAutomaticallyAfterSomeListening() {
        // Fresh install derives PENDING_FRESH; the offer waits
        // for ~3 songs or ~10 minutes, then shows automatically
        // at a natural moment. Either threshold alone is enough.
        val state = VideoGuide.initial(
            null, toggleEverTouched = false, onboardingComplete = false,
        )
        assertEquals(VideoGuideState.PENDING_FRESH, state)
        assertFalse(
            VideoGuide.shouldShow(
                state, onboardingComplete = true, atNaturalMoment = true,
                totalPlays = 2, totalListenedMs = 9L * 60_000L,
            ),
        )
        assertTrue(
            VideoGuide.shouldShow(
                state, onboardingComplete = true, atNaturalMoment = true,
                totalPlays = 3, totalListenedMs = 0L,
            ),
        )
        assertTrue(
            VideoGuide.shouldShow(
                state, onboardingComplete = true, atNaturalMoment = true,
                totalPlays = 0, totalListenedMs = 10L * 60_000L,
            ),
        )
        // Threshold met but mid-song: still waits.
        assertFalse(
            VideoGuide.shouldShow(
                state, onboardingComplete = true, atNaturalMoment = false,
                totalPlays = 99, totalListenedMs = Long.MAX_VALUE / 2,
            ),
        )
    }

    @Test
    fun alreadyOnWalkthroughCompletesOnlyOnGenuineOffToOn() {
        // Started off, tapped on: the original walkthrough end.
        assertTrue(
            VideoGuide.walkthroughCompletes(
                walkthrough = true, tabEnabled = true, startedEnabled = false,
            ),
        )
        // Started already on: no jump before the spotlight
        // is seen; Done/Skip/Back ends it instead.
        assertFalse(
            VideoGuide.walkthroughCompletes(
                walkthrough = true, tabEnabled = true, startedEnabled = true,
            ),
        )
        // Toggling off mid-walkthrough re-arms completion…
        val rearmed = VideoGuide.startedEnabledAfter(
            walkthrough = true, tabEnabled = false, startedEnabled = true,
        )
        assertFalse(rearmed)
        // …so turning it back on completes and lands on the tab,
        // instead of leaving the spotlight stuck.
        assertTrue(
            VideoGuide.walkthroughCompletes(
                walkthrough = true, tabEnabled = true, startedEnabled = rearmed,
            ),
        )
        // Outside a walkthrough nothing completes and the flag
        // is left alone for the next Show me to set fresh.
        assertFalse(
            VideoGuide.walkthroughCompletes(
                walkthrough = false, tabEnabled = true, startedEnabled = false,
            ),
        )
        assertTrue(
            VideoGuide.startedEnabledAfter(
                walkthrough = false, tabEnabled = false, startedEnabled = true,
            ),
        )
    }

    @Test
    fun focusWalkthroughSignedInPath() {
        var step = VideoGuideStep.HOME_PROFILE
        step = VideoGuide.afterTargetTap(step, signedIn = true)
        assertEquals(VideoGuideStep.ACCOUNT_SETTINGS, step)
        step = VideoGuide.afterTargetTap(step, signedIn = true)
        assertEquals(VideoGuideStep.SETTINGS_APPEARANCE, step)
        step = VideoGuide.afterTargetTap(step, signedIn = true)
        assertEquals(VideoGuideStep.SETTINGS_VIDEO, step)
        // Tapping the row area alone does not complete: the
        // compulsory toggle does, either direction.
        assertEquals(step, VideoGuide.afterTargetTap(step, signedIn = true))
        assertEquals(VideoGuideStep.COMPLETE, VideoGuide.afterToggle(step))
    }

    @Test
    fun focusWalkthroughSignedOutPath() {
        var step = VideoGuideStep.HOME_PROFILE
        // Signed out, the profile tap lands in Settings directly.
        step = VideoGuide.afterTargetTap(step, signedIn = false)
        assertEquals(VideoGuideStep.SETTINGS_APPEARANCE, step)
        step = VideoGuide.afterTargetTap(step, signedIn = false)
        assertEquals(VideoGuideStep.SETTINGS_VIDEO, step)
        assertEquals(VideoGuideStep.COMPLETE, VideoGuide.afterToggle(step))
    }

    @Test
    fun focusWalkthroughBackNeverSkipsOrCompletes() {
        for (step in VideoGuideStep.entries) {
            assertEquals(step, VideoGuide.afterBack(step))
        }
        // A toggle before the Video step completes nothing.
        assertEquals(
            VideoGuideStep.HOME_PROFILE,
            VideoGuide.afterToggle(VideoGuideStep.HOME_PROFILE),
        )
    }

    @Test
    fun focusTargetReachableOnlyWithCentreOnScreen() {
        val overlay = IntSize(1080, 800) // short/landscape viewport
        // Row scrolled into view: reachable, spotlight stands.
        assertTrue(guideTargetReachable(Rect(40f, 300f, 1040f, 420f), overlay))
        // Non-null but below the fold (auto-scroll stranded it):
        // unreachable, so overlay recovery must take over instead
        // of swallowing every tap with Back blocked.
        assertFalse(guideTargetReachable(Rect(40f, 900f, 1040f, 1020f), overlay))
        // Stranded above the viewport, and no bounds at all.
        assertFalse(guideTargetReachable(Rect(40f, -300f, 1040f, -180f), overlay))
        assertFalse(guideTargetReachable(null, overlay))
        // Overlay not measured yet: never claim reachable.
        assertFalse(guideTargetReachable(Rect(40f, 300f, 1040f, 420f), IntSize.Zero))
    }

    @Test
    fun captionStaysVisibleInShortSplitScreenAndFont130() {
        // Lucy's case (#65): 800px-high split-screen overlay,
        // target y=640-745 — the old fixed midpoint put the
        // caption at y=801, offscreen. Caption must sit fully
        // inside the window (above the target here).
        val target = Rect(40f, 640f, 1040f, 745f)
        for (captionH in listOf(120, 190, 260)) { // 260 ~ font130
            val y = guideCaptionY(target, overlayHeightPx = 800, captionHeightPx = captionH)
            assertTrue("y=$y h=$captionH", y >= 24f)
            assertTrue("y=$y h=$captionH", y + captionH <= 800f - 24f)
        }
        // Landscape-short window, target mid-screen: neither side
        // fully fits a tall caption — still clamped visible.
        val mid = Rect(40f, 220f, 1040f, 320f)
        val yMid = guideCaptionY(mid, overlayHeightPx = 540, captionHeightPx = 260)
        assertTrue(yMid >= 24f && yMid + 260 <= 540f - 24f)
        // Roomy window: below a top target, above a bottom one.
        val top = Rect(40f, 100f, 1040f, 220f)
        assertEquals(276f, guideCaptionY(top, 2400, 190), 0.01f)
        val bottom = Rect(40f, 2100f, 1040f, 2220f)
        assertEquals(1854f, guideCaptionY(bottom, 2400, 190), 0.01f)
        // Caption taller than the window pins to the top margin,
        // never offscreen; unmeasured window falls back safely.
        assertEquals(24f, guideCaptionY(mid, 300, 400), 0.01f)
        assertEquals(24f, guideCaptionY(mid, 0, 190), 0.01f)
    }

    @Test
    fun leavingWalkthroughIsSkip() {
        // On the Appearance page the walkthrough is still live:
        // the spotlight stands until the switch or Skip answers.
        assertFalse(VideoGuide.walkthroughLeft(walkthrough = true, onAppearancePage = true))
        // Back to the Settings list, Back out of Settings, another
        // page taking its place, or a restart restoring the flag
        // without the page — all reach the caller as "not on the
        // Appearance page" and count as a deliberate skip, so DONE
        // is persisted and a later manual toggle cannot jump.
        assertTrue(VideoGuide.walkthroughLeft(walkthrough = true, onAppearancePage = false))
        // No walkthrough, nothing to leave — ordinary Settings
        // visits and manual toggles are untouched.
        assertFalse(VideoGuide.walkthroughLeft(walkthrough = false, onAppearancePage = true))
        assertFalse(VideoGuide.walkthroughLeft(walkthrough = false, onAppearancePage = false))
    }
}
