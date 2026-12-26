package com.music.bitchord

import com.music.bitchord.data.VideoGuide
import com.music.bitchord.data.VideoGuideState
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
}
