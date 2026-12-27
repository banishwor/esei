package com.music.bitchord.playback

/**
 * Whether the *current* song is settled in storage — downloaded, whole in
 * the playback cache, or whole in its Smart Track Buffer copy — cached per
 * media item so the check itself stays off the player's ticker.
 *
 * Answering that question touches storage: verifying a download stats the
 * file, the smart copy lookup takes a lock, and the playback-cache check
 * reads Media3 content metadata. The validation is strictly read-only —
 * it may be superseded mid-check, and cancellation cannot stop a
 * non-suspending write already running, so it must have none. None of
 * that belongs on the main thread, and none of
 * it needs asking twice a second: this cache is what the main-thread tick
 * consults instead, and it hands back a [Validation] token only when a
 * fresh off-main check is actually due. The service runs that check on IO
 * and reports the answer to [complete]; the next tick publishes it.
 *
 * The rules, all enforced here rather than at the call site so they can be
 * tested without a player:
 *
 * - One item at a time, keyed by media id *and* uri. A different item —
 *   queue replacement, a skip, a crossfade landing, the same song under a
 *   swapped rendition uri — starts unsettled with its own generation, and
 *   a validation still running for the previous item is superseded: its
 *   result can never publish, even if the queue later comes back to the
 *   same item (that return is a new generation, validated afresh).
 * - Settled latches. Once storage says the current item is whole, it is
 *   not asked again for that item — not on later ticks, not after a seek
 *   or a repeat-one loop, and not if the cache is cleared underneath a
 *   paused player. The player already holds what it is playing; un-settling
 *   it would only re-open storage checks to re-decide a song that is
 *   already sounding.
 * - Paused or idle asks nothing. While the player is not actively playing
 *   ([onTick]'s `active` is false) no validation is handed out at all; the
 *   last known answer for the same item stands. A local-scheme uri and
 *   buffered-to-end are not storage checks — they are read off the item
 *   and the player on the tick — so those still settle a paused player
 *   exactly as they did before this cache existed.
 * - Unsettled is re-asked at most once per [throttleMs], and never while
 *   a validation for the item is already in flight. A smart copy or cache
 *   fill that completes mid-song is therefore noticed within one throttle
 *   window, not one tick; the gate's near-transition fallback covers the
 *   end of the song regardless.
 *
 * Threading: every method is synchronised. [onTick] is called on the main
 * thread (the player is confined there); [complete] is called from the IO
 * validation. Nothing here writes the gate state the read-ahead poll
 * reads — the main tick composes and publishes that, so remaining/idle
 * always come from live player properties and never from a stale IO
 * result.
 */
internal class CurrentSettledCache(
    private val throttleMs: Long = VALIDATION_THROTTLE_MS,
) {

    /** The item an answer belongs to: same song, different uri, different key. */
    data class Key(val mediaId: String, val uri: String)

    /**
     * A due storage check, to be run off the main thread and reported to
     * [complete]. [generation] is what makes a late answer for a previous
     * item recognisable as stale.
     */
    data class Validation(val key: Key, val generation: Long)

    /**
     * What one main-thread tick should publish and do.
     *
     * [settled] is the answer for this tick: latched storage, a local
     * scheme, or buffered-to-end. [validation] is non-null only when an
     * off-main storage check is due now. [supersededPending] tells the
     * caller a validation it may still be running belongs to a previous
     * item and should be cancelled — its result would be dropped by
     * [complete] either way; cancelling merely saves the wasted work,
     * since the validation is read-only and a superseded check already
     * running can write nothing.
     */
    data class Tick(
        val settled: Boolean,
        val validation: Validation?,
        val supersededPending: Boolean,
    )

    private var currentKey: Key? = null
    private var generation = 0L
    private var settledLatched = false
    private var inFlight: Validation? = null
    private var lastValidationStartedMs: Long? = null

    /**
     * One ticker pass for [key] (null when nothing is current).
     *
     * [active] means the player is playing or trying to — play-when-ready
     * and neither idle nor ended. Paused, idle and ended all pass false.
     * [localScheme] is the uri-scheme check (file/content/smb), read off
     * the item with no storage access. [bufferedToEnd] is computed from
     * player properties on the tick; it settles this tick only and does
     * not latch, so a seek that discards the buffer un-settles it again —
     * and storage validation, skipped while it held, resumes then.
     */
    @Synchronized
    fun onTick(
        key: Key?,
        active: Boolean,
        localScheme: Boolean,
        bufferedToEnd: Boolean,
        nowMs: Long,
    ): Tick {
        var supersededPending = false
        if (key != currentKey) {
            // A new item (or none) owes nothing to the old one's answers:
            // unsettled, unthrottled, and any validation still running for
            // it is superseded rather than merely ignored on arrival.
            supersededPending = inFlight != null
            currentKey = key
            generation++
            settledLatched = false
            inFlight = null
            lastValidationStartedMs = null
        }
        if (key == null) {
            return Tick(settled = false, validation = null, supersededPending)
        }
        if (localScheme) settledLatched = true
        val settled = settledLatched || bufferedToEnd
        val validation = when {
            settled -> null
            !active -> null
            inFlight != null -> null
            lastValidationStartedMs?.let { nowMs - it < throttleMs } == true -> null
            else -> Validation(key, generation).also {
                inFlight = it
                lastValidationStartedMs = nowMs
            }
        }
        return Tick(settled, validation, supersededPending)
    }

    /**
     * The off-main answer for [validation]. Returns true when it was
     * accepted — still the current item, still the current generation,
     * still the validation this cache is waiting on. A stale answer is
     * dropped whole: it neither settles the new item nor clears the new
     * item's in-flight validation. A false answer is recorded only as an
     * attempt (the throttle runs from when it started), so a failing or
     * throwing check retries after the throttle, never in a spin.
     */
    @Synchronized
    fun complete(validation: Validation, settled: Boolean): Boolean {
        if (validation != inFlight) return false
        if (validation.key != currentKey || validation.generation != generation) {
            // Unreachable while a key change clears inFlight, but the
            // guard is the contract: never publish for a previous item.
            inFlight = null
            return false
        }
        inFlight = null
        if (settled) settledLatched = true
        return true
    }

    companion object {
        /**
         * How often an unsettled current song's storage may be re-checked.
         * The ticker runs every 500ms and the read-ahead gate polls every
         * second; five seconds is prompt enough for a copy completing
         * mid-song and keeps file stats and metadata reads off the hot
         * path entirely.
         */
        const val VALIDATION_THROTTLE_MS = 5_000L
    }
}
