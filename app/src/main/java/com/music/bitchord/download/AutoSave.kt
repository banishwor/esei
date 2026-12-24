package com.music.bitchord.download

import android.content.Context
import android.content.SharedPreferences
import androidx.media3.common.C
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.model.isVideoTabOrigin
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
 * step capped at [MAX_STEP_MS], position never consulted. A seek therefore
 * contributes nothing it didn't play through, a pause contributes nothing at
 * all, and a loop of the same track contributes no more than the track is
 * long before the cap in [commitSession] is applied.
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
 * [AUTO_SAVE_MAX_DURATION_MS], or with no end at all — a live stream —
 * never becomes a candidate either, though the listener can still download
 * it by hand. A third kind is out of reach by origin (Phase 1D): a play
 * started on the Video tab ([isVideoTabOrigin]) never auto-saves and
 * never banks listening toward a later save either — totals are keyed
 * by track alone, so banking Video listening would let 40% watched
 * there plus 20% heard from Search cross half and save a track the
 * Video rule says must not be saved by watching. The same upload
 * reached from Search or Home is an ordinary candidate, and the manual
 * download button is untouched everywhere. Downloads run on Wi-Fi and
 * mobile data alike, so a track is
 * saved on the connection it crossed the line on; the gate consulted in
 * [maybeSave] stays only as the download queue's own safety net.
 */
object AutoSave {

    private const val TAG = "BitChord"
    private const val PREFS_NAME = "esei_autosave"
    private const val KEY_TOTALS = "listened_totals"
    private const val KEY_DURATIONS = "listened_durations"

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), Long.serializer())

    private var prefs: SharedPreferences? = null

    /** Every track's banked listening, in milliseconds, across sittings. */
    private val totals = mutableMapOf<String, Long>()

    /** The length each track was last known to be, for the half of it. */
    private val durations = mutableMapOf<String, Long>()

    /** The playing track's road to its save, as the Downloads page draws it. */
    data class Progress(val song: Song, val heardMs: Long, val durationMs: Long)

    private val _progress = MutableStateFlow<Progress?>(null)

    /**
     * The currently playing track's banked-plus-this-sitting listening
     * against its length, published on every sampler tick and cleared when
     * playback stops. The Downloads page's one auto-save row is drawn from
     * this and nothing else reads it; it is a view, not a record — [totals]
     * are the record.
     */
    val progress: StateFlow<Progress?> = _progress.asStateFlow()

    private var currentId: String? = null
    private var currentSong: Song? = null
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

    /**
     * One tick of the player's sampler, on the track that is playing.
     *
     * [durationMs] is the player's figure when it has one; the row's stated
     * runtime stands in until it does.
     */
    @Synchronized
    fun onSample(context: Context, song: Song, durationMs: Long) {
        ensureLoaded(context)
        val now = System.currentTimeMillis()
        // Origin is part of the session's identity, not just the track:
        // the same upload replayed from Search straight after the Video
        // tab (or the reverse) is a new sitting for banking purposes,
        // even though the id never changed under the sampler.
        if (song.videoId != currentId ||
            song.isVideoTabOrigin != (currentSong?.isVideoTabOrigin == true)
        ) {
            commitSession()
            currentId = song.videoId
            currentSong = song
            sessionMs = 0L
            lastSampleAt = now
            currentDurationUnbounded = durationMs == C.TIME_UNSET
            currentDurationMs = durationMs.takeIf { it > 0 } ?: song.durationMillis()
            publishProgress()
            return
        }
        val step = (now - lastSampleAt).coerceIn(0L, MAX_STEP_MS)
        lastSampleAt = now
        if (durationMs == C.TIME_UNSET) {
            currentDurationUnbounded = true
        } else if (durationMs > 0) {
            currentDurationUnbounded = false
            currentDurationMs = durationMs
        }
        if (step <= 0L) return
        sessionMs += step
        publishProgress()
        maybeSave(context)
    }

    /** Playback stopped or paused: bank whatever this sitting amounted to. */
    @Synchronized
    fun onStopped() {
        commitSession()
        currentId = null
        currentSong = null
        currentDurationUnbounded = false
        sessionMs = 0L
        _progress.value = null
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
        if (song == null || id == null || song.localUri != null || song.isVideoTabOrigin) {
            _progress.value = null
            return
        }
        // No road-to-the-save row for a save that will never happen.
        if (lengthExcluded()) {
            _progress.value = null
            return
        }
        val length = currentDurationMs.takeIf { it > 0 } ?: durations[id] ?: 0L
        val heard = (totals[id] ?: 0L) + if (length > 0) min(sessionMs, length) else sessionMs
        _progress.value = Progress(song, heard, length)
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
        // Video-tab listening is not banked (see the class doc): the
        // sitting is discarded, totals and durations untouched.
        if (currentSong?.isVideoTabOrigin == true) return
        val length = currentDurationMs.takeIf { it > 0 } ?: durations[id] ?: 0L
        val contribution = if (length > 0) min(sessionMs, length) else sessionMs
        totals[id] = (totals[id] ?: 0L) + contribution
        if (length > 0) durations[id] = length
        persist()
    }

    /** Ask for the download, if this track has earned one and hasn't got one. */
    private fun maybeSave(context: Context) {
        val song = currentSong ?: return
        val id = song.videoId
        // The listener's own files are already saved in every sense that
        // matters here.
        if (song.localUri != null) return
        // Watched on the Video tab: never a candidate, however much of
        // it was heard there or banked from elsewhere before.
        if (song.isVideoTabOrigin) return
        // Too long, or no end at all: never a candidate. The download
        // button stays theirs to tap for it.
        if (lengthExcluded()) return
        val length = currentDurationMs.takeIf { it > 0 } ?: durations[id] ?: return
        if (length <= 0) return
        val heard = (totals[id] ?: 0L) + min(sessionMs, length)
        if (heard < length / 2) return
        if (id in Downloads.saved.value) return
        val state = Downloads.active.value[id]
        if (state is DownloadState.Queued || state is DownloadState.Running) return
        // Refused quietly rather than through [Downloads.enqueue], which
        // would leave a failed row in the manager for a download nobody
        // tapped for. The totals stand, so this is asked again on the next
        // tick of a later listen.
        if (!AppSettings.downloadsAllowedNow && !Downloads.servableFromCache(id)) return
        Log.d(TAG, "$id listened past halfway; saving it")
        Downloads.enqueue(context.applicationContext, song)
    }

    private fun ensureLoaded(context: Context) {
        if (prefs != null) return
        val loaded = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = loaded
        runCatching {
            json.decodeFromString(serializer, loaded.getString(KEY_TOTALS, null) ?: "{}")
        }.getOrDefault(emptyMap()).let { totals.putAll(it) }
        runCatching {
            json.decodeFromString(serializer, loaded.getString(KEY_DURATIONS, null) ?: "{}")
        }.getOrDefault(emptyMap()).let { durations.putAll(it) }
    }

    private fun persist() {
        val store = prefs ?: return
        store.edit()
            .putString(KEY_TOTALS, json.encodeToString(serializer, totals))
            .putString(KEY_DURATIONS, json.encodeToString(serializer, durations))
            .apply()
    }

    /** As [com.music.bitchord.data.stats.ListeningRecorder]'s cap, for the same reason. */
    private const val MAX_STEP_MS = 8_000L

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
    private const val AUTO_SAVE_MAX_DURATION_MS = 15 * 60 * 1_000L
}
