package com.music.bitchord.download

import android.content.Context
import androidx.media3.common.C
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.model.isVideoTabOrigin
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlin.math.min

/**
 * Half a song, honestly listened to, is a download.
 *
 * Fed from the same sampler as
 * [com.music.bitchord.data.stats.ListeningRecorder] — the one loop in the
 * player that ticks only while audio is actually coming out — and it counts
 * the way that recorder counts, because the two are answering the same
 * question and should never disagree: wall-clock time between ticks, each
 * step capped at [AutoSaveSession.MAX_STEP_MS], position never consulted.
 * A seek therefore contributes nothing it didn't play through, a pause
 * contributes nothing at all, and a loop of the same track contributes no
 * more than the track is long before the cap in the session's commit is
 * applied.
 *
 * Totals are kept per track and written down, so half a song heard across
 * three sittings is still half a song. When a track's total crosses half its
 * length it is put through the ordinary download door — [Downloads.enqueue] —
 * with everything that comes with that: it shows in the download manager
 * while it fetches, with the queue's own progress, and lands in Downloads
 * like any tapped-for download, encrypted the same way. Nothing here keeps a
 * second list of what it has saved; [Downloads] is the only record, and a
 * track already there, queued or running is left alone.
 *
 * One kind of track is never a candidate: one already on the device as the
 * listener's own file (it has a `localUri`; saving it again would only copy
 * it). Length rules out a second kind: a track known to run past
 * [AutoSaveSession.AUTO_SAVE_MAX_DURATION_MS], or with no end at all — a
 * live stream — never becomes a candidate either, though the listener can
 * still download it by hand. A third kind is out of reach by origin
 * (Phase 1D): a play started on the Video tab ([isVideoTabOrigin]) never
 * auto-saves and never banks listening toward a later save either — totals
 * are keyed by track alone, so banking Video listening would let 40%
 * watched there plus 20% heard from Search cross half and save a track the
 * Video rule says must not be saved by watching. The one way out is the
 * listener's own: "Listen only" — watch page or song menu, one
 * action — or closing the in-app PiP window, converts the watch
 * queue to listening (see [onSample]'s `listenOnlyConverted`),
 * and from that conversion the ordinary rule applies to the
 * queue — watched time
 * already spent on the playing track counts toward its half, so a track
 * converted past halfway is saved at conversion, while watching alone,
 * without converting, still never saves or banks anything.
 * Presentation follows place from there: "Watch video" back in the
 * music place is the old music-player video style and the rule keeps
 * applying — browsing the Video tab included, which pauses
 * nothing — while deliberately opening a video to watch there
 * pauses the rule: the converted sitting banks, watched time
 * after that is held as pending credit, and "Listen only" again
 * — or closing the PiP window — resumes and redeems it. With the
 * Video tab switched off the pause logic does nothing at all and
 * the classic rule applies everywhere. The same
 * upload reached from Search or Home is an ordinary candidate, and the
 * manual download button is untouched everywhere. Downloads run on Wi-Fi and mobile data
 * alike, so a track is saved on the connection it crossed the line on; the
 * gate consulted before enqueue stays only as the download queue's own
 * safety net.
 *
 * The listener's own no outranks the rule. Cancelling a download or
 * deleting a save declines the track ([onDeclined]): the refusal is
 * written down, its banked total is cleared, and nothing banks, shows a
 * road-to-the-save row or asks again for it — however often it is
 * replayed — until the listener asks for the download by hand, which
 * clears the refusal ([onManualAsk]). A save the storage cap removed is
 * not a refusal ([onEvicted]): only the banked total is discounted, so
 * the track must earn a fresh honest half before it is saved again
 * rather than fighting the cap on the first replay tick. And a save
 * that failed is not retried on the next tick, or the one after the
 * failure row is dismissed: the failure is remembered for that track
 * until playback moves to another one, so a dead connection costs one
 * attempt per track, not one every sampler tick.
 *
 * The accounting itself lives in [AutoSaveSession], with the clock, the
 * persisted totals and the enqueue decision passed in, so the session
 * rules — banking, the Video refusal, same-track origin switches — are
 * testable without a player, media or network.
 */
object AutoSave {

    private const val TAG = "BitChord"
    private const val PREFS_NAME = "esei_autosave"
    private const val KEY_TOTALS = "listened_totals"
    private const val KEY_DURATIONS = "listened_durations"
    private const val KEY_DECLINED = "declined_tracks"

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), Long.serializer())
    private val declinedSerializer = ListSerializer(String.serializer())

    private var session: AutoSaveSession? = null

    /**
     * A save that failed before the session was ever loaded (no sampler
     * tick yet this process). Held here and handed to the session when
     * it loads, so noting a failure never depends on a tick having
     * happened first — or on the failure row still being there for a
     * later tick to see.
     */
    private var pendingFailedId: String? = null

    /** The playing track's road to its save, as the Downloads page draws it. */
    data class Progress(val song: Song, val heardMs: Long, val durationMs: Long)

    private val _progress = MutableStateFlow<Progress?>(null)

    /**
     * The currently playing track's banked-plus-this-sitting listening
     * against its length, published on every sampler tick and cleared when
     * playback stops. The Downloads page's one auto-save row is drawn from
     * this and nothing else reads it; it is a view, not a record — the
     * session's totals are the record.
     */
    val progress: StateFlow<Progress?> = _progress.asStateFlow()

    /**
     * Which saves the player may be reading, and whether that is known.
     *
     * [certain] is false only before the service has published the
     * actually-restored queue: a launch seed from LastPlayed is a guess
     * (party stash and bounded context restore different queues), so it
     * never makes identity certain and never overwrites an authoritative
     * publish that raced ahead of it. While uncertain the storage cap
     * defers eviction entirely rather than protect a stale guess.
     * A transition protects both readers until it settles.
     */
    data class CurrentMediaIdentity(
        val protectedIds: Set<String> = emptySet(),
        val certain: Boolean = false,
    ) {
        /** Provisional launch seed: ignored once identity is authoritative. */
        fun seeded(videoId: String?): CurrentMediaIdentity =
            if (certain) this
            else copy(protectedIds = videoId?.let(::setOf) ?: emptySet())

        /** The actual current track (restore, transition, settled); null = known empty. */
        fun authoritative(videoId: String?): CurrentMediaIdentity =
            CurrentMediaIdentity(videoId?.let(::setOf) ?: emptySet(), certain = true)

        /** Both sides of a crossfade/version-swap read until it settles. */
        fun transition(outgoingId: String?, incomingId: String?): CurrentMediaIdentity =
            CurrentMediaIdentity(setOfNotNull(outgoingId, incomingId), certain = true)

        /**
         * A sampler tick proves this reader, but must not drop the other
         * side of a blend in flight, so it only ever adds.
         */
        fun playing(videoId: String): CurrentMediaIdentity =
            copy(protectedIds = protectedIds + videoId, certain = true)
    }

    private val _currentIdentity = MutableStateFlow(CurrentMediaIdentity())

    /**
     * The track(s) in the player now, playing or paused, whatever their
     * auto-save eligibility: [progress] is null for a >15-minute,
     * Video-origin, local or paused track, but the storage cap must
     * still never delete the save under the listener (see StorageCap).
     * A pause deliberately does not clear it.
     */
    val currentIdentity: StateFlow<CurrentMediaIdentity> = _currentIdentity.asStateFlow()

    /** Authoritative current track from restore/transition/settled handoff. */
    fun noteCurrentMedia(videoId: String?) {
        _currentIdentity.update { it.authoritative(videoId) }
    }

    /** Both readers of a transition, from arming until it settles. */
    fun noteTransitionMedia(outgoingId: String?, incomingId: String?) {
        _currentIdentity.update { it.transition(outgoingId, incomingId) }
    }

    /** Provisional launch seed; cannot overwrite or certify identity. */
    fun seedCurrentMedia(videoId: String?) {
        _currentIdentity.update { it.seeded(videoId) }
    }

    /** Sampler/conversion tick: add this reader, keep any blend partner. */
    fun notePlayingMedia(videoId: String) {
        _currentIdentity.update { it.playing(videoId) }
    }

    /**
     * One tick of the player's sampler, on the track that is playing.
     *
     * [durationMs] is the player's figure when it has one; the row's stated
     * runtime stands in until it does.
     */
    @Synchronized
    fun onSample(
        context: Context,
        song: Song,
        durationMs: Long,
        listenOnlyConverted: Boolean = false,
    ) {
        notePlayingMedia(song.videoId)
        val current = ensureLoaded(context)
        val candidate = current.onSample(
            song = song,
            durationMs = durationMs,
            unbounded = durationMs == C.TIME_UNSET,
            nowMs = System.currentTimeMillis(),
            listenOnlyConverted = listenOnlyConverted,
        )
        _progress.value = current.progress
        if (candidate != null) maybeSave(context, current, candidate)
    }

    /**
     * "Listen only" was just tapped for [song] — watch page or song
     * menu — or its PiP window was just closed: the
     * conversion itself is the trigger, so a track already past
     * halfway — watched time counting — is asked for now, playing or
     * paused, rather than on some later sampler tick.
     */
    @Synchronized
    fun onListenOnlyConversion(context: Context, song: Song, durationMs: Long) {
        notePlayingMedia(song.videoId)
        val current = ensureLoaded(context)
        val candidate = current.convertNow(
            song = song,
            durationMs = durationMs,
            unbounded = durationMs == C.TIME_UNSET,
            nowMs = System.currentTimeMillis(),
        )
        _progress.value = current.progress
        if (candidate != null) maybeSave(context, current, candidate)
    }

    /** Playback stopped or paused: bank whatever this sitting amounted to. */
    @Synchronized
    fun onStopped() {
        session?.onStopped()
        _progress.value = null
    }

    /**
     * The listener called this track's download off, or deleted its
     * save: auto-save takes the no. Persisted, so a replay tomorrow is
     * refused the same as a replay on the next tick; only asking for
     * the download by hand ([onManualAsk]) lifts it.
     */
    @Synchronized
    fun onDeclined(context: Context, videoId: String) {
        val current = ensureLoaded(context)
        current.decline(videoId)
        _progress.value = current.progress
    }

    /**
     * The storage cap removed this track's save. That is the cap's
     * doing, not the listener's refusal, so nothing is declined — the
     * banked total is discounted and the track earns its next save
     * with a fresh honest half instead of re-downloading on the first
     * replay tick and fighting the cap.
     */
    @Synchronized
    fun onEvicted(context: Context, videoId: String) {
        val current = ensureLoaded(context)
        current.discount(videoId)
        _progress.value = current.progress
    }

    /**
     * The listener asked for this download by hand: any earlier
     * refusal of it, and any remembered failure, is theirs to lift.
     */
    @Synchronized
    fun onManualAsk(context: Context, videoId: String) {
        if (pendingFailedId == videoId) pendingFailedId = null
        val current = ensureLoaded(context)
        current.forgive(videoId)
        _progress.value = current.progress
    }

    /**
     * The save of [videoId] just failed, or its failure row is being
     * dismissed. Noted here, at fail/dismiss time — not left for a
     * sampler tick to spot the Failed row, because the row can be
     * dismissed (menu dispose) before any tick sees it, and the next
     * tick would then re-enqueue against whatever just refused.
     */
    @Synchronized
    fun onSaveFailed(videoId: String) {
        val current = session
        if (current != null) {
            current.noteSaveFailed(videoId)
        } else {
            pendingFailedId = videoId
        }
    }

    /** Ask for the download, if this track has earned one and hasn't got one. */
    private fun maybeSave(context: Context, session: AutoSaveSession, song: Song) {
        val id = song.videoId
        if (id in Downloads.saved.value) return
        // A failed save is remembered by the session: asking again on
        // this tick would loop against whatever just refused, and
        // dismissing the failure row must not re-arm the loop either.
        val state = Downloads.active.value[id]
        if (state is DownloadState.Failed) {
            session.noteSaveFailed(id)
            return
        }
        if (state is DownloadState.Queued || state is DownloadState.Running) return
        // Refused quietly rather than through [Downloads.enqueue], which
        // would leave a failed row in the manager for a download nobody
        // tapped for. The totals stand, so this is asked again on the next
        // tick of a later listen.
        if (!AppSettings.downloadsAllowedNow && !Downloads.servableFromCache(id)) return
        Log.d(TAG, "$id listened past halfway; saving it")
        Downloads.enqueue(context.applicationContext, song, askedByAutoSave = true)
    }

    private fun ensureLoaded(context: Context): AutoSaveSession {
        session?.let { return it }
        val loaded = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val totals = runCatching {
            json.decodeFromString(serializer, loaded.getString(KEY_TOTALS, null) ?: "{}")
        }.getOrDefault(emptyMap())
        val durations = runCatching {
            json.decodeFromString(serializer, loaded.getString(KEY_DURATIONS, null) ?: "{}")
        }.getOrDefault(emptyMap())
        val declined = runCatching {
            json.decodeFromString(declinedSerializer, loaded.getString(KEY_DECLINED, null) ?: "[]")
        }.getOrDefault(emptyList())
        lateinit var created: AutoSaveSession
        created = AutoSaveSession(
            totals = totals.toMutableMap(),
            durations = durations.toMutableMap(),
            declined = declined.toMutableSet(),
            persist = {
                loaded.edit()
                    .putString(KEY_TOTALS, json.encodeToString(serializer, created.totals))
                    .putString(KEY_DURATIONS, json.encodeToString(serializer, created.durations))
                    .putString(
                        KEY_DECLINED,
                        json.encodeToString(declinedSerializer, created.declined.toList()),
                    )
                    .apply()
            },
        )
        pendingFailedId?.let { created.noteSaveFailed(it) }
        pendingFailedId = null
        session = created
        return created
    }
}

/**
 * AutoSave's accounting, apart from Android: the sampler ticks, the
 * banked totals and the save decision, with time and persistence
 * supplied by the caller. [onSample] returns the song that has earned
 * a save on this tick, or null; whether the download door is open
 * (already saved, queued, downloads allowed) stays the caller's check.
 */
internal class AutoSaveSession(
    /** Every track's banked listening, in milliseconds, across sittings. */
    val totals: MutableMap<String, Long> = mutableMapOf(),
    /** The length each track was last known to be, for the half of it. */
    val durations: MutableMap<String, Long> = mutableMapOf(),
    /**
     * Tracks the listener refused: a cancelled download or a deleted
     * save. A declined track banks nothing, shows no progress and is
     * never a save candidate until the listener asks by hand.
     */
    val declined: MutableSet<String> = mutableSetOf(),
    private val persist: () -> Unit = {},
) {
    /** What the Downloads page should draw now, or null for no row. */
    var progress: AutoSave.Progress? = null
        private set

    private var currentId: String? = null
    private var currentSong: Song? = null

    /**
     * The sitting under the sampler is a Video-tab play the listener has
     * converted to listening with "Listen only": eligible like any other
     * listening, watched time included. Only ever true beside a
     * Video-origin [currentSong].
     */
    private var currentConverted = false

    /**
     * Watched time on one Video-tab track, held only against its
     * conversion to listening. A pause ends the sitting under the
     * sampler, so without this the watched half of a watch-pause-
     * convert would be discarded with the Video sitting and Bani's
     * "watched counts" would hold only for an unpaused conversion.
     * It is not banked listening: it never enters [totals], a Search
     * or Home play of the same track cannot redeem it, and it expires
     * when playback moves to another track. Only conversion redeems
     * it, into the converted sitting.
     */
    private var pendingWatchedId: String? = null
    private var pendingWatchedMs = 0L

    /**
     * The track whose last save attempt failed, remembered so the
     * next tick — and every tick after the failure row is dismissed —
     * does not ask again. Cleared when playback moves to another
     * track or the listener asks for the download by hand; a pause
     * and resume of the same track does not clear it. Not persisted:
     * a fresh process may try once more.
     */
    private var failedId: String? = null

    /** The save asked for [videoId] came back failed; do not loop on it. */
    fun noteSaveFailed(videoId: String) {
        failedId = videoId
    }
    private var currentDurationMs = 0L

    /**
     * The player says the playing track has no end — a live stream. Kept
     * apart from [currentDurationMs] because "no length known yet" (a
     * figure may still arrive, and the track stays a candidate meanwhile)
     * and "no length exists" (none ever will) must not be read as the same
     * thing. Cleared the moment a real length is reported.
     */
    private var currentDurationUnbounded = false
    private var sessionMs = 0L
    private var lastSampleAt = 0L

    fun onSample(
        song: Song,
        durationMs: Long,
        unbounded: Boolean,
        nowMs: Long,
        listenOnlyConverted: Boolean = false,
    ): Song? {
        // Playback has moved on from the track whose save failed: a
        // later return to it may try once more.
        if (failedId != null && failedId != song.videoId) failedId = null
        // Conversion is a property of a Video-tab play, not of the track:
        // a Search/Home play is already ordinary listening.
        val converted = listenOnlyConverted && song.isVideoTabOrigin
        // Origin is part of the session's identity, not just the track:
        // the same upload replayed from Search straight after the Video
        // tab (or the reverse) is a new sitting for banking purposes,
        // even though the id never changed under the sampler.
        if (song.videoId != currentId ||
            song.isVideoTabOrigin != (currentSong?.isVideoTabOrigin == true) ||
            converted != currentConverted
        ) {
            if (song.videoId == currentId && converted && !currentConverted) {
                // "Listen only" converted this very play to listening.
                // The watched time already spent counts toward the half,
                // so the sitting carries over whole rather than being
                // discarded like a Video sitting normally is — and a
                // track already past halfway earns its save on this
                // tick, at conversion, not half a track later.
                // A declined track accrues nothing, conversion included:
                // its listening is just listening until asked by hand.
                if (song.videoId !in declined) {
                    sessionMs += (nowMs - lastSampleAt).coerceIn(0L, MAX_STEP_MS)
                    sessionMs += takePendingWatched(song.videoId)
                }
                lastSampleAt = nowMs
                currentSong = song
                currentConverted = true
                if (unbounded) {
                    currentDurationUnbounded = true
                } else if (durationMs > 0) {
                    currentDurationUnbounded = false
                    currentDurationMs = durationMs
                }
                publishProgress()
                return saveCandidate()
            }
            // Every other identity change banks or discards the old
            // sitting on its own terms: a converted sitting banks like
            // listening (it was, watched time included), an unconverted
            // Video sitting is discarded, and deliberately opening a
            // video to watch pauses the rule from there.
            commitSession()
            currentId = song.videoId
            currentSong = song
            currentConverted = converted
            // A converted sitting redeems the watched credit held for
            // this track (the watch-pause-convert path); any other
            // sitting either keeps it against a later conversion of
            // the same track or lets it expire — playback moving to
            // another track, or this track arriving from Search/Home,
            // where watched time must never bank toward a save.
            val redeemed = if (converted && song.videoId !in declined) {
                takePendingWatched(song.videoId)
            } else {
                0L
            }
            if (!converted && (!song.isVideoTabOrigin || song.videoId != pendingWatchedId)) {
                pendingWatchedId = null
                pendingWatchedMs = 0L
            }
            sessionMs = redeemed
            lastSampleAt = nowMs
            currentDurationUnbounded = unbounded
            currentDurationMs = durationMs.takeIf { it > 0 } ?: song.durationMillis()
            publishProgress()
            // Redeemed watched time can already be past halfway: that
            // save is conversion's, on this first tick back. A plain
            // converted Up-next row has spent nothing yet.
            return if (redeemed > 0L) saveCandidate() else null
        }
        val step = (nowMs - lastSampleAt).coerceIn(0L, MAX_STEP_MS)
        lastSampleAt = nowMs
        if (unbounded) {
            currentDurationUnbounded = true
        } else if (durationMs > 0) {
            currentDurationUnbounded = false
            currentDurationMs = durationMs
        }
        if (step <= 0L) return null
        // While declined the sitting does not accrue: otherwise a
        // manual ask mid-sitting would inherit the declined period's
        // listening toward progress and the next candidate.
        if (song.videoId !in declined) sessionMs += step
        publishProgress()
        return saveCandidate()
    }

    /**
     * The listener just converted [song] to listening — "Listen
     * only" tapped, or the PiP window closed. Returns the
     * song if conversion itself earns the save — already past halfway
     * with watched time counting, within the length rule — whether
     * the track is playing under the sampler or paused with its
     * watched time held as pending credit. A paused conversion does
     * not consume the credit: the resumed sitting redeems it as
     * usual, and the download door deduplicates the second ask.
     */
    fun convertNow(song: Song, durationMs: Long, unbounded: Boolean, nowMs: Long): Song? {
        if (failedId != null && failedId != song.videoId) failedId = null
        if (!song.isVideoTabOrigin || song.localUri != null) return null
        // Conversion is still auto-save asking, and a declined track
        // has already been refused by the listener. A track whose
        // save just failed is not asked again here either.
        if (song.videoId in declined || song.videoId == failedId) return null
        if (currentId == song.videoId) {
            if (currentConverted) return saveCandidate()
            if (currentSong?.isVideoTabOrigin != true) return null
            // Playing: convert the sitting in place. No step is added
            // for the tap itself; the next sampler tick measures from
            // here, so no phantom listening is invented.
            currentSong = song
            currentConverted = true
            sessionMs += takePendingWatched(song.videoId)
            lastSampleAt = nowMs
            if (unbounded) {
                currentDurationUnbounded = true
            } else if (durationMs > 0) {
                currentDurationUnbounded = false
                currentDurationMs = durationMs
            }
            publishProgress()
            return saveCandidate()
        }
        if (currentId != null) return null
        // Paused or stopped: judge totals plus the pending watched
        // credit, without spending either.
        if (unbounded) return null
        val length = durationMs.takeIf { it > 0 }
            ?: song.durationMillis().takeIf { it > 0 }
            ?: durations[song.videoId]
            ?: return null
        if (length <= 0 || length > AUTO_SAVE_MAX_DURATION_MS) return null
        val pending = if (pendingWatchedId == song.videoId) pendingWatchedMs else 0L
        val heard = (totals[song.videoId] ?: 0L) + min(pending, length)
        return if (heard >= length / 2) song else null
    }

    /** The watched credit held for [videoId], spent. */
    private fun takePendingWatched(videoId: String): Long {
        if (pendingWatchedId != videoId) return 0L
        val held = pendingWatchedMs
        pendingWatchedId = null
        pendingWatchedMs = 0L
        return held
    }

    /** Playback stopped or paused: bank whatever this sitting amounted to. */
    fun onStopped() {
        commitSession()
        currentId = null
        currentSong = null
        currentConverted = false
        currentDurationUnbounded = false
        sessionMs = 0L
        progress = null
    }

    /**
     * The listener refused [videoId] — cancelled its download or
     * deleted its save. The refusal stands until they ask by hand:
     * the banked total and any held watched credit go, the sitting
     * under the sampler restarts from nothing, and nothing banks
     * toward the track while it is declined.
     */
    fun decline(videoId: String) {
        declined += videoId
        totals.remove(videoId)
        if (pendingWatchedId == videoId) {
            pendingWatchedId = null
            pendingWatchedMs = 0L
        }
        if (currentId == videoId) {
            sessionMs = 0L
            publishProgress()
        }
        persist()
    }

    /**
     * The listener asked for [videoId] by hand: the refusal is
     * lifted, and a remembered failure with it. The sitting under
     * the sampler restarts from nothing, so listening from the
     * declined period never counts toward progress or the next
     * candidate if that manual ask is itself refused.
     */
    fun forgive(videoId: String) {
        if (failedId == videoId) failedId = null
        if (!declined.remove(videoId)) return
        if (currentId == videoId) {
            sessionMs = 0L
            publishProgress()
        }
        persist()
    }

    /**
     * The storage cap removed [videoId]'s save — not a refusal, so
     * the track is not declined. Its banked total (and the sitting
     * under the sampler, if it is the one playing) is discounted to
     * nothing, so the next save is earned by a fresh honest half
     * rather than triggered instantly by listening banked before the
     * eviction.
     */
    fun discount(videoId: String) {
        totals.remove(videoId)
        if (pendingWatchedId == videoId) {
            pendingWatchedId = null
            pendingWatchedMs = 0L
        }
        if (currentId == videoId) {
            sessionMs = 0L
            publishProgress()
        }
        persist()
    }

    /**
     * Whether the track under the sampler is out of auto-save's reach on
     * length alone: it has no end, or its best-known length — the player's
     * figure, the row's stated runtime, a previous sitting's, whichever
     * [currentDurationMs] and [durations] amount to — runs past
     * [AUTO_SAVE_MAX_DURATION_MS]. No length known at all is *not*
     * exclusion: a track isn't refused its save over missing paperwork.
     */
    private fun lengthExcluded(): Boolean {
        if (currentDurationUnbounded) return true
        val id = currentId ?: return false
        val length = currentDurationMs.takeIf { it > 0 } ?: durations[id] ?: 0L
        return length > AUTO_SAVE_MAX_DURATION_MS
    }

    /** What [progress] should say about the track under the sampler now. */
    private fun publishProgress() {
        val song = currentSong
        val id = currentId
        if (song == null || id == null || song.localUri != null ||
            (song.isVideoTabOrigin && !currentConverted) || id in declined
        ) {
            progress = null
            return
        }
        // No road-to-the-save row for a save that will never happen.
        if (lengthExcluded()) {
            progress = null
            return
        }
        val length = currentDurationMs.takeIf { it > 0 } ?: durations[id] ?: 0L
        val heard = (totals[id] ?: 0L) + if (length > 0) min(sessionMs, length) else sessionMs
        progress = AutoSave.Progress(song, heard, length)
    }

    /**
     * Bank the sitting under the track it belongs to.
     *
     * One sitting can contribute no more than the track is long: repeat-one
     * left running all night is one track's worth of listening toward saving
     * it, not forty.
     */
    private fun commitSession() {
        val id = currentId ?: return
        if (sessionMs <= 0L) return
        // A declined track banks nothing — not totals, and not watched
        // credit against a conversion either. Listening to it is just
        // listening until the listener asks for it by hand.
        if (id in declined) return
        val length = currentDurationMs.takeIf { it > 0 } ?: durations[id] ?: 0L
        // Video-tab watching is not banked (see [AutoSave]): totals
        // and durations stay untouched, and the sitting is held only
        // as pending credit against this track's conversion to
        // listening — a pause must not spend the watched time Bani
        // said counts. A sitting converted to listening banks whole,
        // watched time included, exactly as it counted toward the half.
        if (currentSong?.isVideoTabOrigin == true && !currentConverted) {
            val watched = if (length > 0) min(sessionMs, length) else sessionMs
            val held = if (pendingWatchedId == id) pendingWatchedMs else 0L
            pendingWatchedId = id
            pendingWatchedMs = if (length > 0) min(held + watched, length) else held + watched
            return
        }
        val contribution = if (length > 0) min(sessionMs, length) else sessionMs
        totals[id] = (totals[id] ?: 0L) + contribution
        if (length > 0) durations[id] = length
        persist()
    }

    /** The song that has earned a save on this tick, or null. */
    private fun saveCandidate(): Song? {
        val song = currentSong ?: return null
        val id = song.videoId
        // The listener's own files are already saved in every sense that
        // matters here.
        if (song.localUri != null) return null
        // Refused by the listener — cancelled or deleted. No tick,
        // replay or conversion asks again until they do.
        if (id in declined) return null
        // The last save of this track failed: remembered until
        // playback moves on, so the sampler does not re-enqueue it
        // every tick against whatever refused.
        if (id == failedId) return null
        // Watched on the Video tab and never converted: not a
        // candidate, however much of it was heard there or banked from
        // elsewhere before. Converted to listening, it is ordinary.
        if (song.isVideoTabOrigin && !currentConverted) return null
        // Too long, or no end at all: never a candidate. The download
        // button stays theirs to tap for it.
        if (lengthExcluded()) return null
        val length = currentDurationMs.takeIf { it > 0 } ?: durations[id] ?: return null
        if (length <= 0) return null
        val heard = (totals[id] ?: 0L) + min(sessionMs, length)
        if (heard < length / 2) return null
        return song
    }

    companion object {
        /** As [com.music.bitchord.data.stats.ListeningRecorder]'s cap, for the same reason. */
        const val MAX_STEP_MS = 8_000L

        /**
         * The longest track auto-save will touch, in milliseconds: fifteen
         * minutes.
         *
         * Past that, a "song" is usually something else wearing a song's
         * clothes — a whole album uploaded as one video, a concert, a mix —
         * and half of it is a file of a hundred megabytes or more, spending a
         * real share of the storage cap on something nobody asked to keep.
         * This gates only the automatic save; the manual download button is
         * untouched, and a track whose length is simply unknown stays a
         * candidate.
         */
        const val AUTO_SAVE_MAX_DURATION_MS = 15 * 60 * 1_000L
    }
}
