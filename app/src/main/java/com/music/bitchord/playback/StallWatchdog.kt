package com.music.bitchord.playback

/**
 * The decision half of the playback stall watchdog, kept pure so it can be
 * tested without a player.
 *
 * Streamed playback can go silent mid-song with the screen off — the
 * network path dies under a buffered track, the loader's retries and
 * [PlaybackService]'s recovery rounds each take minutes, and if they run
 * out mid-song the player parks in IDLE with nothing left to re-arm it.
 * The watchdog watches for exactly that shape: the player should be
 * playing, is buffering or idle, and the playhead has not moved. Then the
 * service re-resolves and re-prepares the same track at the same position
 * — never a skip, which mid-song is deliberately not done.
 *
 * Attempts back off (30s, 60s, 120s, then 240s of continued stall) and are
 * capped per track, so a genuinely dead network cannot be turned into a
 * retry storm. Sustained audible progress resets the count; that reset is
 * the caller's, on [RESET_AFTER_PROGRESS_MS] of it.
 */
object StallWatchdog {

    /** No playhead movement for this long, first time, is a stall. */
    const val STALL_THRESHOLD_MS = 30_000L

    /** Watchdog re-arms allowed on one track before it leaves the track alone. */
    const val MAX_ATTEMPTS_PER_TRACK = 6

    /** Audible progress that earns a fresh attempt count. */
    const val RESET_AFTER_PROGRESS_MS = 60_000L

    /** How long the stall must last before attempt number [attemptsSoFar] + 1. */
    fun requiredStallMs(attemptsSoFar: Int): Long = when {
        attemptsSoFar <= 0 -> STALL_THRESHOLD_MS
        attemptsSoFar == 1 -> 60_000L
        attemptsSoFar == 2 -> 120_000L
        else -> 240_000L
    }

    enum class Decision { ACT, WAIT }

    /**
     * @param playWhenReady the player should be sounding.
     * @param bufferingOrIdle playback state is BUFFERING, or IDLE with
     *   playWhenReady still set (the parked-after-failure shape).
     * @param msSinceProgress wall time since the playhead last moved.
     * @param recoveryInFlight a [PlaybackService] recovery round is running;
     *   the watchdog never fights it.
     * @param attemptsThisTrack watchdog re-arms already spent on this track.
     * @param sleepTimerFired playback was paused by the sleep timer.
     * @param atQueueEnd nothing current, or the queue has ended naturally.
     * @param streamed the current item is a stream, not a download or a
     *   device file (those do not stall on a network, and re-resolving one
     *   is meaningless).
     * @param versionSwitchInFlight a deliberate version switch/alignment is
     *   holding the playhead on purpose.
     */
    fun decide(
        playWhenReady: Boolean,
        bufferingOrIdle: Boolean,
        msSinceProgress: Long,
        recoveryInFlight: Boolean,
        attemptsThisTrack: Int,
        sleepTimerFired: Boolean,
        atQueueEnd: Boolean,
        streamed: Boolean,
        versionSwitchInFlight: Boolean,
    ): Decision {
        if (!playWhenReady || !bufferingOrIdle) return Decision.WAIT
        if (recoveryInFlight || sleepTimerFired || atQueueEnd || !streamed) return Decision.WAIT
        if (versionSwitchInFlight) return Decision.WAIT
        if (attemptsThisTrack >= MAX_ATTEMPTS_PER_TRACK) return Decision.WAIT
        return if (msSinceProgress >= requiredStallMs(attemptsThisTrack)) {
            Decision.ACT
        } else {
            Decision.WAIT
        }
    }
}
