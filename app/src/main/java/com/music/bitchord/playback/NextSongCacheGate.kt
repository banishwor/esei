package com.music.bitchord.playback

/**
 * Option 2 next-song caching, as a pure decision.
 *
 * The next song is *prepared* early — its stream resolved and pinned while
 * the current song is still playing — but its bytes are only downloaded once
 * the current song no longer needs the connection: it is a local/downloaded
 * file, already whole in the playback cache, whole in the Smart Track
 * Buffer copy, or buffered to its end by the player. Until then the current
 * song has the connection to itself; two whole-track downloads splitting one
 * connection is how the playing song stalls to feed a song that may be
 * skipped.
 *
 * Two fallbacks keep a current song that never settles — a long or lossless
 * track past the player's buffer cap, a smart copy that failed — from
 * starving the next song forever: once the transition is near, the next
 * song's head and body matter more than the current song's tail; and once
 * the player holds minutes of cushion (or sits idle), the connection is
 * effectively idle between bursts and the next song may use it.
 *
 * Scope, as decided: the whole next song, even on a metered connection;
 * Video-queue rows included (they reach read-ahead as ordinary queue rows);
 * one song only — [byteTarget] names the single track bytes may be spent
 * on, everything behind it is resolve-only, and [maxWholeBytes] bounds that
 * one track so an hour-long lossless file cannot evict the cache. Caching
 * is not listening: this gate and the fetch it permits touch neither the
 * listening recorder nor auto-save, which count actual playback only.
 */
internal object NextSongCacheGate {

    enum class Decision {
        /** Resolve/pin the next stream now; download no bytes yet. */
        PREPARE_ONLY,

        /** Current song is settled; download the whole next song. */
        FETCH_WHOLE,

        /** Next song is already whole on disk; nothing to do. */
        SKIP_ALREADY_WHOLE,
    }

    /**
     * What the player alone can see about the current song, sampled live.
     * The service collapses local / fully cached / smart-copy-complete /
     * buffered-to-end into [settled]; the rest feeds the fallbacks.
     */
    data class CurrentState(
        /** Current song no longer needs the connection for itself. */
        val settled: Boolean = false,
        /** Milliseconds until the current song ends; null when unknown. */
        val remainingMs: Long? = null,
        /** How far ahead of the playhead the player has buffered. */
        val bufferedAheadMs: Long = 0L,
        /** The player is idle or ended — not consuming the connection. */
        val idle: Boolean = false,
    )

    data class Inputs(
        /** Current song plays from a local, downloaded or share file. */
        val currentLocal: Boolean,
        /** Current song is whole in the playback cache. */
        val currentFullyCached: Boolean,
        /** Current song's Smart Track Buffer copy is complete. */
        val currentSmartCopyComplete: Boolean,
        /** The player has buffered the current song to its end. */
        val currentBufferedToEnd: Boolean,
        /** The Smart Track Buffer is still filling the current song's copy. */
        val currentSmartBufferHolding: Boolean,
        /** Milliseconds until the current song ends; null when unknown. */
        val currentRemainingMs: Long? = null,
        /** How far ahead of the playhead the player has buffered. */
        val currentBufferedAheadMs: Long = 0L,
        /** The player is idle or ended — not consuming the connection. */
        val currentIdle: Boolean = false,
        /** The next song is already whole in the playback cache. */
        val nextAlreadyWhole: Boolean,
        /**
         * Whether the connection is metered. Carried explicitly so the
         * decision is testable: it never changes the answer. The whole
         * next song is fetched on metered data too, by decision.
         */
        val metered: Boolean,
    ) {
        /** The current song no longer needs the connection for itself. */
        val currentSettled: Boolean
            get() = currentLocal || currentFullyCached ||
                currentSmartCopyComplete || currentBufferedToEnd

        /**
         * The transition is close enough that the next song takes priority
         * even over a smart copy still filling: that copy is racing the end
         * of its own song, while the next song has to start on time.
         */
        val nearTransition: Boolean
            get() = currentRemainingMs != null &&
                currentRemainingMs in 0..NEAR_TRANSITION_MS

        /**
         * The connection is effectively idle for the current song: the
         * player sits idle/ended, or holds a cushion of buffered audio so
         * large that sharing the connection cannot starve playback.
         */
        val connectionIdle: Boolean
            get() = currentIdle || currentBufferedAheadMs >= IDLE_BUFFER_AHEAD_MS
    }

    /**
     * The live [CurrentState] for one tick, composed from player properties
     * alone. [settled] arrives already decided — latched storage, a local
     * scheme, or [bufferedToEnd] — by [CurrentSettledCache]; everything
     * else here is arithmetic on duration/position/buffered/state, which
     * is why it can be recomposed every tick, paused or idle included,
     * with no storage access. Unknown duration (the player's unset value
     * included) leaves [CurrentState.remainingMs] null rather than
     * guessing a transition time.
     */
    fun currentState(
        settled: Boolean,
        durationMs: Long,
        positionMs: Long,
        bufferedPositionMs: Long,
        speed: Float,
        idle: Boolean,
    ): CurrentState = CurrentState(
        settled = settled,
        remainingMs = if (durationMs > 0L) {
            ((durationMs - positionMs) / speed.coerceAtLeast(MIN_SPEED))
                .toLong()
                .coerceAtLeast(0L)
        } else {
            null
        },
        bufferedAheadMs = (bufferedPositionMs - positionMs).coerceAtLeast(0L),
        idle = idle,
    )

    fun decide(inputs: Inputs): Decision = when {
        inputs.nextAlreadyWhole -> Decision.SKIP_ALREADY_WHOLE
        inputs.nearTransition -> Decision.FETCH_WHOLE
        // A smart copy still filling owns the connection even if the player
        // happens to be buffered to the end: that copy is what survives a
        // dropped connection for the song actually playing. The idle
        // fallback does not override it either — the copy is spending the
        // connection on purpose; only the near-transition flip above does.
        inputs.currentSmartBufferHolding && !inputs.currentSmartCopyComplete ->
            Decision.PREPARE_ONLY
        inputs.currentSettled -> Decision.FETCH_WHOLE
        inputs.connectionIdle -> Decision.FETCH_WHOLE
        else -> Decision.PREPARE_ONLY
    }

    /**
     * Whether the player has buffered to (within a second of) the end.
     * Unknown duration is never "to the end" — a live or unmeasured stream
     * keeps the gate shut rather than guessing.
     */
    fun bufferedToEnd(durationMs: Long, bufferedPositionMs: Long): Boolean =
        durationMs > 0L && bufferedPositionMs >= durationMs - END_SLACK_MS

    /** The one track bytes may be spent on: the immediate next, never more. */
    fun byteTarget(upcomingIds: List<String>): String? = upcomingIds.firstOrNull()

    /**
     * Whether read-ahead has a next track at all. Under repeat-one the
     * "next" index points back at the playing song, whose bytes are the
     * player's own — fetching them again would spend data writing nowhere
     * (the player holds that cache entry) and, worse, a stale target from
     * before the toggle would keep fetching a song that is no longer next.
     * Toggling repeat must therefore re-run read-ahead selection, and this
     * is the selection it must make.
     */
    fun hasNextTrack(currentIndex: Int, nextIndex: Int, repeatOne: Boolean): Boolean =
        !repeatOne && nextIndex >= 0 && nextIndex != currentIndex

    /**
     * The most bytes one next song may take: a quarter of the cache budget,
     * never more than [MAX_WHOLE_BYTES]. A normal song — even lossless —
     * fits whole; an hour-long file stops at the cap and the player streams
     * the rest, instead of one read-ahead evicting everything else cached.
     */
    fun maxWholeBytes(cacheLimitBytes: Long): Long =
        minOf(MAX_WHOLE_BYTES, (cacheLimitBytes / 4).coerceAtLeast(0L))

    private const val END_SLACK_MS = 1_000L

    /** Floor on playback speed when dividing out the time to the transition. */
    private const val MIN_SPEED = 0.25f

    /** Inside this of the end, the next song wins the connection. */
    const val NEAR_TRANSITION_MS = 45_000L

    /** Buffered cushion at which the connection counts as idle. */
    const val IDLE_BUFFER_AHEAD_MS = 120_000L

    /** Hard ceiling for one read-ahead track, whatever the cache budget. */
    const val MAX_WHOLE_BYTES = 128L * 1024 * 1024
}
