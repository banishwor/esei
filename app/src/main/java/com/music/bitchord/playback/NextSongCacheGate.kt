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
 * Scope, as decided: the whole next song, even on a metered connection;
 * Video-queue rows included (they reach read-ahead as ordinary queue rows);
 * one song only — [byteTarget] names the single track bytes may be spent
 * on, everything behind it is resolve-only. Caching is not listening: this
 * gate and the fetch it permits touch neither the listening recorder nor
 * auto-save, which count actual playback only.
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
    }

    fun decide(inputs: Inputs): Decision = when {
        inputs.nextAlreadyWhole -> Decision.SKIP_ALREADY_WHOLE
        // A smart copy still filling owns the connection even if the player
        // happens to be buffered to the end: that copy is what survives a
        // dropped connection for the song actually playing.
        inputs.currentSmartBufferHolding && !inputs.currentSmartCopyComplete ->
            Decision.PREPARE_ONLY
        inputs.currentSettled -> Decision.FETCH_WHOLE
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

    private const val END_SLACK_MS = 1_000L
}
