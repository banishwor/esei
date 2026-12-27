package com.music.bitchord.data

/**
 * One-time guide to the Video tab (Bani, 26 Dec 2026).
 *
 * The tab is off by default — fresh installs and updates alike —
 * until the user turns the real Settings switch on. The guide is
 * offered once: update users on first open, fresh installs after
 * some listening, always at a natural moment and never mid-song.
 * Skipping, or touching the switch manually before the guide,
 * cancels it permanently.
 */
enum class VideoGuideState {
    /** Fresh install: wait for some listening first. */
    PENDING_FRESH,

    /** Existing install meeting the tab for the first time. */
    PENDING_UPDATE,

    /** Shown and answered, skipped, or made moot by a manual toggle. */
    DONE,
}

/** Steps of the focus walkthrough after "Show me". */
enum class VideoGuideStep {
    HOME_PROFILE,
    ACCOUNT_SETTINGS,
    SETTINGS_APPEARANCE,
    SETTINGS_VIDEO,
    COMPLETE,
}

object VideoGuide {

    /** Fresh installs: about three songs finished… */
    const val FRESH_PLAYS = 3

    /** …or about ten minutes listened, offline included. */
    const val FRESH_LISTENED_MS = 10L * 60L * 1000L

    /**
     * The state a launch starts in. A stored state stands. With
     * none stored, anyone who has ever touched the toggle has
     * already decided — the guide never asks. Otherwise an
     * install that finished onboarding before this build existed
     * is an update; one that has not is fresh.
     */
    fun initial(
        stored: String?,
        toggleEverTouched: Boolean,
        onboardingComplete: Boolean,
    ): VideoGuideState {
        VideoGuideState.entries.firstOrNull { it.name == stored }?.let { return it }
        if (toggleEverTouched) return VideoGuideState.DONE
        return if (onboardingComplete) {
            VideoGuideState.PENDING_UPDATE
        } else {
            VideoGuideState.PENDING_FRESH
        }
    }

    /** Whether the listening threshold for a fresh install is met. */
    fun freshThresholdMet(totalPlays: Int, totalListenedMs: Long): Boolean =
        totalPlays >= FRESH_PLAYS || totalListenedMs >= FRESH_LISTENED_MS

    /**
     * Whether the guide may appear right now. The caller supplies
     * the moment — Home, no page pushed over it, nothing playing —
     * and, for a fresh install, the listening totals; an update
     * needs no totals. An overlay already up (account selector,
     * sign-in WebView, a sheet/menu) also holds the prompt: it
     * waits for a clear screen rather than popping over the
     * selector, where Show me would start the walkthrough
     * underneath it (audit A2, 27 Dec 2026).
     */
    fun shouldShow(
        state: VideoGuideState,
        onboardingComplete: Boolean,
        atNaturalMoment: Boolean,
        totalPlays: Int = 0,
        totalListenedMs: Long = 0L,
        overlayOpen: Boolean = false,
    ): Boolean {
        if (!onboardingComplete || !atNaturalMoment || overlayOpen) return false
        return when (state) {
            VideoGuideState.PENDING_UPDATE -> true
            VideoGuideState.PENDING_FRESH ->
                freshThresholdMet(totalPlays, totalListenedMs)
            VideoGuideState.DONE -> false
        }
    }

    // ---- Focus walkthrough (Bani final design, 26 Dec 2026) ----
    // Show me starts on Home, not in Settings: spotlight the
    // profile icon, then the Settings row (account sheet when
    // signed in; signed out the profile tap lands in Settings
    // directly), then Appearance, then the Video tab switch.
    // Everything else is greyed/disabled, a hand tap animates on
    // the one live target, and there is no Back or Skip once
    // inside — Skip lives only on the prompt before Show me.
    // One toggle of the real switch completes it, including a
    // replay that started already-on (any one toggle counts,
    // final state is the user's); then the grey lifts and the
    // switch is free immediately.

    /** The step after the Home profile tap. */
    fun afterProfileTap(signedIn: Boolean): VideoGuideStep =
        if (signedIn) VideoGuideStep.ACCOUNT_SETTINGS else VideoGuideStep.SETTINGS_APPEARANCE

    /** The step after a target tap, or the same step if that
     *  target is not the live one (taps elsewhere do nothing). */
    fun afterTargetTap(step: VideoGuideStep, signedIn: Boolean): VideoGuideStep = when (step) {
        VideoGuideStep.HOME_PROFILE -> afterProfileTap(signedIn)
        VideoGuideStep.ACCOUNT_SETTINGS -> VideoGuideStep.SETTINGS_APPEARANCE
        VideoGuideStep.SETTINGS_APPEARANCE -> VideoGuideStep.SETTINGS_VIDEO
        VideoGuideStep.SETTINGS_VIDEO -> step // only the toggle completes
        VideoGuideStep.COMPLETE -> step
    }

    /** One toggle on the Video step completes, either direction. */
    fun afterToggle(step: VideoGuideStep): VideoGuideStep =
        if (step == VideoGuideStep.SETTINGS_VIDEO) VideoGuideStep.COMPLETE else step

    /** Back inside the walkthrough neither completes nor skips. */
    fun afterBack(step: VideoGuideStep): VideoGuideStep = step

    /**
     * Whether the walkthrough has been left without answering it:
     * Back from the Appearance page (to the Settings list, or out
     * of Settings altogether), any other page taking its place, or
     * a restart that restores the walkthrough flag without the
     * page. Leaving is a deliberate skip — the caller persists
     * [VideoGuideState.DONE] so a later Settings visit neither
     * spotlights the row nor jumps to the tab on a manual toggle.
     */
    fun walkthroughLeft(walkthrough: Boolean, onAppearancePage: Boolean): Boolean =
        walkthrough && !onAppearancePage

    /**
     * The user asked to see the guide again (Settings replay row):
     * re-arm it as an update offer, so it appears at the next
     * natural moment whatever state it had reached. The Video tab
     * switch itself is untouched.
     */
    fun replayed(): VideoGuideState = VideoGuideState.PENDING_UPDATE

    /**
     * Whether the walkthrough ends by landing on the Video tab:
     * only a genuine off-to-on tap during it. A replay that
     * started with the tab already on ([startedEnabled]) must
     * not jump away before the spotlight is seen — it ends with
     * the banner's Done, Skip, or Back instead.
     */
    fun walkthroughCompletes(
        walkthrough: Boolean,
        tabEnabled: Boolean,
        startedEnabled: Boolean,
    ): Boolean = walkthrough && tabEnabled && !startedEnabled

    /**
     * The started-enabled flag after the switch moves during the
     * walkthrough. Turning the tab off mid-walkthrough re-arms
     * completion, so turning it back on is a genuine off-to-on
     * tap that ends the walkthrough — without this, an
     * already-on replay that toggles off and on again is stuck
     * in the spotlight until Skip or Back.
     */
    fun startedEnabledAfter(
        walkthrough: Boolean,
        tabEnabled: Boolean,
        startedEnabled: Boolean,
    ): Boolean = if (walkthrough && !tabEnabled) false else startedEnabled
}
