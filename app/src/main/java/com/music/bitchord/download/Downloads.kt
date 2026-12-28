package com.music.bitchord.download

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import com.music.bitchord.data.DebugLog as Log
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.DownloadQuality
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.playback.AudioCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.OutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Where a track is between "not on this device" and "on it". */
sealed interface DownloadState {

    /** Accepted, waiting for the one in front of it. */
    data object Queued : DownloadState

    /** [fraction] is 0f until the length is known, which is the first thing asked for. */
    data class Running(val fraction: Float) : DownloadState

    data class Failed(val reason: String) : DownloadState
}

/**
 * The download queue, and the record of what came out of it.
 *
 * Split deliberately into two pieces of state that look similar and behave
 * nothing alike:
 *
 *  - [active] is what is happening now — queued, running, just failed. It lives
 *    in memory, is driven by [DownloadService], and is empty on a cold start
 *    because a download interrupted by the process dying did not happen.
 *  - [saved] is what exists on disk, keyed by videoId and remembered across
 *    launches. It is the only way the app can answer "do I already have this?"
 *    without a media-store query per row, and the only way it knows *which*
 *    file a track corresponds to when asked to delete it.
 *
 * [saved] is a claim about the encrypted store (see [EncryptedStore]). An
 * entry can still outlive the file it names — a store wiped from under the
 * app, a key lost with the app's data — which is why every read of it goes
 * through [savedUri], and why that verifies before it answers. Records left
 * by builds from before the store existed name plain files in the shared
 * Music folder or content uris; those are pruned wherever they are read,
 * because Downloads is the encrypted saves and only them. The files
 * themselves are not touched: they are the listener's, sitting in a public
 * folder, and Local Music lists them with everything else there.
 */
object Downloads {

    private const val TAG = "BitChord"

    /**
     * Shown when a finished file's record would not persist: the
     * download is failed rather than reported done, because a record
     * that never reached disk orphans the file on process death. The
     * in-memory record still names it, so a retry adopts the same
     * file and tries the persist again.
     */
    private const val RECORD_NOT_SAVED = "Couldn't save the download record — try again"
    private const val KEY_SAVED_METADATA = "downloaded_tracks_metadata"
    private const val KEY_SAVED_COLLECTIONS = "downloaded_collections"
    private const val KEY_PENDING_JOBS = "pending_download_jobs_v1"
    private const val RECOVERY_WORK = "download-recovery"
    private const val RECOVERY_PERIODIC_WORK = "download-recovery-periodic"

    private lateinit var prefs: SharedPreferences
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), String.serializer())
    private val metadataSerializer = MapSerializer(String.serializer(), SavedSongMetadata.serializer())
    private val collectionSerializer = MapSerializer(String.serializer(), SavedCollection.serializer())

    private val _active = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val active: StateFlow<Map<String, DownloadState>> = _active.asStateFlow()

    /**
     * Ids asked for as part of a release's own download tap, by the browseId
     * that was tapped.
     *
     * [active] is one flat map for the whole app — a track queued from one
     * release is still the same row if it happens to sit in another release
     * too, and correctly so. But that means a release page can't tell "one of
     * my tracks is queued" apart from "one of my tracks is queued *because I
     * was asked for*" just by scanning [active] for its own ids: two releases
     * that happen to share a track would both read as downloading the moment
     * either one is. This is what lets a release's header ask the narrower
     * question instead — never pruned explicitly, since a stale id here is
     * harmless once it drops out of [active].
     */
    private val _requested = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val requested: StateFlow<Map<String, Set<String>>> = _requested.asStateFlow()

    /** Record that [videoIds] were asked for as [browseId]'s own release. */
    fun markRequested(browseId: String, videoIds: Collection<String>) {
        if (videoIds.isEmpty()) return
        _requested.update { it + (browseId to (it[browseId].orEmpty() + videoIds)) }
    }

    private val _saved = MutableStateFlow<Map<String, String>>(emptyMap())

    /** videoId to the uri of the file saved for it. */
    val saved: StateFlow<Map<String, String>> = _saved.asStateFlow()

    private val _savedMetadata = MutableStateFlow<Map<String, SavedSongMetadata>>(emptyMap())

    private val _collections = MutableStateFlow<Map<String, SavedCollection>>(emptyMap())

    /**
     * The releases that were downloaded *as* releases, by the id they were asked
     * for under.
     *
     * Read by the Downloads page so a batch download reads back as the thing
     * that was tapped. Exposed rather than kept private because the page is a
     * snapshot and has to be retaken when this changes — see
     * [collectionsAmong], which is what turns it into something drawable.
     */
    val collections: StateFlow<Map<String, SavedCollection>> = _collections.asStateFlow()

    /** Waiting, in the order asked for. Guarded by [lock]. */
    private val pending = LinkedHashMap<String, Song>()

    /**
     * The durable mirror of the queue: [pending] plus the tracks taken off it
     * and still running. Persisted on every change (see [persistPendingLocked])
     * and restored in [init], so a process death resumes the queue instead of
     * silently dropping it. It holds metadata only — a restored track goes
     * through the ordinary [run] path and lands in the encrypted store exactly
     * as if the process had never died. Guarded by [lock].
     */
    private val pendingJobs = LinkedHashMap<String, PendingDownload>()

    private val lock = Any()

    /**
     * The tracks taken off the queue and not yet finished, to the job fetching
     * each — null in the gap between a worker claiming a track and its job
     * existing.
     *
     * A map rather than the single slot this used to be, because several
     * downloads run at once now. That plurality is the only reason it is here:
     * [cancel] has to find *this* track's job among several, and a worker
     * claiming the next track must not be able to step on another worker's.
     * Guarded by [lock].
     */
    private val running = LinkedHashMap<String, Job?>()

    fun init(context: Context) {
        appContext = context.applicationContext
        prefs = context.getSharedPreferences("bitchord_settings", Context.MODE_PRIVATE)
        _saved.value = runCatching {
            json.decodeFromString(serializer, prefs.getString(KEY_SAVED, null) ?: "{}")
        }.getOrDefault(emptyMap())
        _savedMetadata.value = runCatching {
            json.decodeFromString(metadataSerializer, prefs.getString(KEY_SAVED_METADATA, null) ?: "{}")
        }.getOrDefault(emptyMap())
        _collections.value = runCatching {
            json.decodeFromString(collectionSerializer, prefs.getString(KEY_SAVED_COLLECTIONS, null) ?: "{}")
        }.getOrDefault(emptyMap())

        val restored = DownloadJobCodec.decode(prefs.getString(KEY_PENDING_JOBS, null))
        if (restored.isNotEmpty()) {
            synchronized(lock) {
                pendingJobs.clear()
                pending.clear()
                restored.forEach { job ->
                    pendingJobs[job.videoId] = job
                    pending[job.videoId] = job.toSong()
                }
            }
            _active.update { active -> active + restored.associate { it.videoId to DownloadState.Queued } }
            restored.forEach { DownloadSession.queued(it.toSong(), it.from) }
            scheduleRecovery(context.applicationContext)
            Log.d(TAG, "restored ${restored.size} pending download job(s)")
        }
    }

    internal fun hasPersistedJobs(): Boolean = synchronized(lock) { pendingJobs.isNotEmpty() }

    /** Set by [DownloadService] for its lifetime. */
    @Volatile
    internal var serviceAlive = false

    /** When this process last asked for the service; 0 when that ask failed. */
    @Volatile
    private var serviceStartRequestedAtMs = 0L

    /**
     * Whether this process is already draining the queue, or has just asked to.
     *
     * The recovery worker exists for a queue that outlived its process. Every
     * enqueue also schedules it (so a death right after a tap is recoverable),
     * and without this it would promote itself with its own notification and
     * start the service a second time on every ordinary download.
     */
    internal fun serviceDrainingHere(now: Long = SystemClock.elapsedRealtime()): Boolean =
        shouldSkipRecovery(serviceAlive, serviceStartRequestedAtMs, now)

    /** The service is going away: nothing in this process drains the queue now. */
    internal fun onServiceGone() {
        serviceAlive = false
        serviceStartRequestedAtMs = 0L
    }

    private var appContext: Context? = null

    private fun persistPendingLocked() {
        if (!::prefs.isInitialized) return
        prefs.edit()
            .putString(KEY_PENDING_JOBS, DownloadJobCodec.encode(pendingJobs.values))
            .commit()
        // Nothing left to recover: stop the 15-minute safety net, or it would
        // wake the app for the rest of the install after the first download.
        if (pendingJobs.isEmpty()) {
            appContext?.let { context ->
                runCatching { WorkManager.getInstance(context).cancelUniqueWork(RECOVERY_PERIODIC_WORK) }
            }
        }
    }

    private fun scheduleRecovery(context: Context) {
        runCatching {
            val work = WorkManager.getInstance(context)
            work.enqueueUniqueWork(
                RECOVERY_WORK,
                // REPLACE resets a stale backoff left by a previous process.
                // KEEP would let a background start that Android refused keep
                // the work delayed after the app is visible and able to start
                // the download service again.
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<DownloadRecoveryWorker>()
                    // Recovery starts a foreground service. Expedited work is
                    // allowed to do that on Android 12+; ordinary background
                    // work is not. If the expedited quota is exhausted, the
                    // OS falls back rather than dropping the job.
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                    .build(),
            )
            work.enqueueUniquePeriodicWork(
                RECOVERY_PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<DownloadRecoveryWorker>(15, TimeUnit.MINUTES).build(),
            )
        }.onFailure { Log.w(TAG, "could not schedule download recovery: ${it.message}") }
    }

    // ---- Asking -------------------------------------------------------------

    /**
     * Queue [song], and make sure something is draining the queue.
     *
     * A track already saved, queued or running is left alone rather than
     * doubled — the menu row shows which of those it is, but a second tap
     * before the sheet updates should still be a no-op.
     *
     * The Wi-Fi-only check is here rather than only at the tap because this is
     * the one door into the queue, and a setting that can be bypassed by a
     * caller that forgot about it is not a setting. Callers that can say
     * something better than a failed row — a single toast for a whole album, say
     * — check [AppSettings.downloadsAllowedNow] themselves first; this is what
     * catches the rest.
     *
     * @param from what release this track was asked for as part of, when it was
     *   one of many. Carried no further than [DownloadSession], which is the
     *   only thing that has to say *why* forty tracks are in the queue.
     * @param askedByAutoSave true only for [AutoSave]'s own ask. Every
     *   other caller is the listener asking by hand, which lifts any
     *   earlier refusal of the track (see [AutoSave.onManualAsk]) —
     *   auto-save's ask must never lift its own refusal.
     */
    fun enqueue(
        context: Context,
        song: Song,
        from: String? = null,
        askedByAutoSave: Boolean = false,
    ) {
        val id = song.videoId
        if (!askedByAutoSave) AutoSave.onManualAsk(context, id)
        // A copy straight out of the song cache spends no data, so the Wi-Fi
        // rule has nothing to say about it.
        if (!AppSettings.downloadsAllowedNow && !servableFromCache(id)) {
            // Distinct from the duplicate-tap no-op below: nothing is in flight
            // here to leave alone, and a refusal nobody is told about reads as a
            // dead button. A download already queued or running started on a
            // connection that allowed it and is none of this check's business.
            val inFlight = _active.value[id]
            if (inFlight !is DownloadState.Queued && inFlight !is DownloadState.Running) {
                DownloadSession.queued(song, from)
                fail(id, WIFI_ONLY_REFUSAL)
            }
            return
        }
        synchronized(lock) {
            if (id in pending || id in running) return
            pending[id] = song
            // Persist before scheduling. A process death between these two
            // operations leaves recoverable work, never an invisible queued row.
            pendingJobs[id] = PendingDownload.from(song, from)
            persistPendingLocked()
        }
        _active.update { it + (id to DownloadState.Queued) }
        DownloadSession.queued(song, from)

        val app = context.applicationContext
        // Marked before the recovery work is enqueued, so the worker it starts
        // sees this process already starting the service (see
        // [serviceDrainingHere]) instead of racing onCreate with a second,
        // "Resuming downloads" foreground notification on every tap.
        serviceStartRequestedAtMs = SystemClock.elapsedRealtime()
        scheduleRecovery(app)
        runCatching {
            ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java))
        }.onFailure {
            // Refused only when the app has no window and no exemption, which
            // means the queue has nothing to drain it and would sit there
            // looking accepted forever.
            serviceStartRequestedAtMs = 0L
            Log.w(TAG, "could not start the download service: ${it.message}")
            synchronized(lock) {
                pending.remove(id)
                pendingJobs.remove(id)
                persistPendingLocked()
            }
            fail(id, "Downloads can't start right now")
        }
    }

    /**
     * Tracks asked for from the Cached songs folder, which are saved from the
     * cache's own complete copy when it holds one — see [AudioCache.completeCopyOf].
     *
     * Kept apart from every other download on purpose. Anywhere else the
     * listener is asking for the Download quality setting, which can be a
     * lossless file a source holds; from the folder they are asking for the
     * song they already have, and taking that copy is instant and works
     * offline. Any download still falls back to the cache when the network
     * route fails — see [prepare].
     */
    private val fromCache = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Marks [videoIds] as wanted from the song cache; see [fromCache]. Call before [enqueue]. */
    fun preferCachedCopy(videoIds: Collection<String>) {
        fromCache += videoIds
    }

    /**
     * Whether [videoId] was asked for from the cache and the cache can serve
     * it whole — a download that needs no network at all. Reads the cache's
     * index and the first bytes of one file.
     */
    fun servableFromCache(videoId: String): Boolean =
        videoId in fromCache && AudioCache.completeCopyOf(videoId)?.let(::cachedRoute) != null

    /**
     * Drop [videoId] from the queue, or stop it if it is one of the ones
     * running.
     *
     * Dropping it from [running] is what makes this safe in the gap between a
     * track being dequeued and its job existing: a cancel landing in that
     * window finds no job to stop, but [onRunning] then finds the id it was
     * told to run is no longer wanted, and stops it on arrival.
     *
     * A cancel is the listener refusing the track, so auto-save is told
     * ([AutoSave.onDeclined]): without that, a track cancelled while it
     * plays past halfway is re-enqueued on the very next sampler tick.
     *
     * Only a track with work to stop can be refused this way. A settled
     * row — an earlier failure still sitting in [active] — is not being
     * cancelled by a Cancel-all aimed at what is in flight, so it must
     * not be declined, cleared or forgotten here: doing so would erase
     * its banked listening and mark it permanently refused for a tap
     * that was never about it.
     */
    fun cancel(context: Context, videoId: String) {
        val (hadWork, job) = synchronized(lock) {
            val queued = pending.remove(videoId) != null
            // In [running] with a null job is still work: the gap between
            // a worker claiming the track and its job existing.
            val claimed = videoId in running
            val runningJob = if (claimed) running.remove(videoId) else null
            (queued || claimed) to runningJob
        }
        if (!hadWork) return
        // Declined before the row leaves [active]: while it still reads
        // Queued/Running no sampler tick can re-enqueue it, and once it
        // goes the refusal is already recorded.
        AutoSave.onDeclined(context, videoId)
        job?.cancel()
        clear(videoId)
        // A download the user called off is not something they need reminding to
        // check on, so it leaves the manager rather than sitting in it as a
        // permanent "cancelled" row.
        DownloadSession.forget(videoId)
    }

    /**
     * Fetch [songs] here and now, for a caller with no window to start
     * [DownloadService] from: Android refuses a background job that, so
     * [PlaylistSync] does the work inside the job itself instead.
     *
     * Claims the tracks in [running] rather than queueing them in [pending], so
     * the service can't pick up a track only to have it die with this job. They
     * still show in the manager, and [cancel] still stops them.
     *
     * Holds its caller until every track has settled, and cancelling the caller
     * abandons what is unfinished without trace.
     *
     * @return the ids nobody needs to come back to: saved, called off by the
     *   listener, or already in flight from a tap. A track that failed, or was
     *   never reached, is not among them.
     */
    internal suspend fun downloadNow(context: Context, songs: List<Song>, from: String?): Set<String> {
        val handled = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val claimed = synchronized(lock) {
            songs.filter { song ->
                val id = song.videoId
                if (id in pending || id in running) {
                    handled += id
                    false
                } else {
                    running[id] = null
                    true
                }
            }
        }
        claimed.forEach { song ->
            _active.update { it + (song.videoId to DownloadState.Queued) }
            DownloadSession.queued(song, from)
        }
        val slots = Semaphore(BATCH_WORKERS)
        try {
            coroutineScope {
                claimed.forEach { song ->
                    launch {
                        slots.withPermit {
                            val id = song.videoId
                            if (synchronized(lock) { id !in running }) {
                                handled += id
                                return@withPermit
                            }
                            if (!AppSettings.downloadsAllowedNow) return@withPermit
                            val job = launch { run(context, song) }
                            onRunning(id, job)
                            job.join()
                            val calledOff = synchronized(lock) { id !in running }
                            if (calledOff || id in _saved.value) handled += id
                        }
                    }
                }
            }
        } finally {
            claimed.forEach { song ->
                val id = song.videoId
                onIdle(id)
                // A failure stays up to be read; a track this batch never got
                // to the end of has nothing to report.
                val state = _active.value[id]
                if (state is DownloadState.Queued || state is DownloadState.Running) {
                    clear(id)
                    DownloadSession.forget(id)
                }
            }
        }
        return handled
    }

    // ---- The record ---------------------------------------------------------

    /** Whether [uriString] names a file in the encrypted store. */
    private fun isEncryptedSave(uriString: String): Boolean =
        EncryptedStore.isStorePath(runCatching { uriString.toUri().path }.getOrNull())

    /**
     * The file saved for [videoId], or null — pruning the record if the file
     * has been deleted from under it, or if the record predates the encrypted
     * store and names a plain file instead (see the note on [saved]).
     *
     * Touches the filesystem, so call it off the main thread.
     */
    suspend fun savedUri(context: Context, videoId: String): Uri? = withContext(Dispatchers.IO) {
        val recorded = _saved.value[videoId] ?: return@withContext null
        val observedMeta = _savedMetadata.value[videoId]
        if (!isEncryptedSave(recorded)) {
            forgetObserved(videoId, recorded, observedMeta) { !isEncryptedSave(recorded) }
            return@withContext null
        }
        val uri = recorded.toUri()
        if (DownloadStore.exists(context, uri)) return@withContext uri
        Log.d(TAG, "$videoId was downloaded but the file is gone; forgetting it")
        forgetObserved(videoId, recorded, observedMeta) { !DownloadStore.exists(context, uri) }
        null
    }

    /** The bytes the encrypted saves take up, for the Downloads page to say. */
    suspend fun savedStorageBytes(): Long = withContext(Dispatchers.IO) {
        _saved.value.values.distinct().sumOf { recorded ->
            val uri = recorded.toUri()
            if (uri.scheme == "file" && isEncryptedSave(recorded)) {
                uri.path?.let(::File)?.length() ?: 0L
            } else {
                0L
            }
        }
    }

    /**
     * When each encrypted save landed, epoch seconds by videoId — for
     * [StorageCap]'s week of grace.
     *
     * The record's own date where it has one, the file's last-modified where
     * it doesn't, resolved the same way [getDownloadedSongs] resolves them —
     * the two readers should never disagree about how old a save is. A save
     * neither source can date is left out rather than guessed at, and the
     * cap treats an undated save as one it may not remove.
     */
    internal fun savedAddedSeconds(): Map<String, Long> {
        val meta = _savedMetadata.value
        return _saved.value.mapNotNull { (id, recorded) ->
            if (!isEncryptedSave(recorded)) return@mapNotNull null
            val fileModifiedMillis = recorded.toUri().path
                ?.let(::File)?.lastModified()?.takeIf { it > 0 }
            val (added, _) = resolvedDownloadDates(meta[id]?.dateAddedSeconds, fileModifiedMillis)
            added?.let { id to it }
        }.toMap()
    }

    /**
     * True when [uriString] names a `file://` path that is not there.
     *
     * Deliberately answers only for `file://`, and deliberately cheaply: this is
     * called from [Song.toMediaItem], which runs on the main thread once per
     * item for a whole queue. A `stat` is a few microseconds and safe at that
     * rate; the `openFileDescriptor` a `content://` uri would need is a binder
     * round trip, and three hundred of those while building a queue is a frame
     * budget gone. Stale `content://` records are left to
     * [PlaybackService.recoverFrom], which catches every scheme at the moment a
     * read actually fails and costs nothing until then.
     *
     * False for anything unparseable, which keeps "I could not tell" out of the
     * "the file is missing" answer — the caller drops a uri on a true here.
     */
    fun isMissingLocalFile(uriString: String): Boolean {
        if (!uriString.startsWith("file://")) return false
        val path = runCatching { uriString.toUri().path }.getOrNull() ?: return false
        return !File(path).exists()
    }

    /**
     * As [savedUri], but synchronous and without a [Context] parameter — for
     * [Song.toMediaItem], which builds a [MediaItem] on whatever thread that
     * happens to run on and has neither a suspend context nor a [Context] in
     * hand to reach [DownloadStore.exists] with.
     *
     * Without this, a record surviving the file it names — deleted by a file
     * manager, or a folder wiped out from under the app — sent the player a
     * `file://` uri to a path that is simply not there. Nothing downstream
     * checks that either: [AudioCache.playbackFactory] hands `file://` and
     * `content://` uris straight to [androidx.media3.datasource.FileDataSource],
     * which fails with `ERROR_CODE_IO_FILE_NOT_FOUND` — retried a handful of
     * times and then given up on, so the track just refuses to play, with
     * nothing to say why.
     *
     * Prunes the record on the way past, the same as [savedUri]: a claim that
     * has just been shown to be false is not worth keeping to be shown false
     * again on the next play.
     */
    fun verifiedSavedUri(videoId: String): String? {
        val recorded = _saved.value[videoId] ?: return null
        val observedMeta = _savedMetadata.value[videoId]
        if (!isEncryptedSave(recorded)) {
            forgetObserved(videoId, recorded, observedMeta) { !isEncryptedSave(recorded) }
            return null
        }
        if (!isMissingLocalFile(recorded)) return recorded
        Log.d(TAG, "$videoId was downloaded but the file is gone; forgetting it")
        forgetObserved(videoId, recorded, observedMeta) { isMissingLocalFile(recorded) }
        return null
    }

    /**
     * Whether [videoId] has a verified save, answering without touching
     * the record — the read-only counterpart to [verifiedSavedUri], for
     * passive validation that runs speculatively and may be superseded
     * mid-check (the next-song gate's settled check).
     *
     * That distinction is a data-integrity one, not tidiness. A check
     * that prunes as a side effect cannot be made safe by cancelling
     * its job: cancellation is cooperative, and a non-suspending call
     * already inside the check still runs its writes to completion. If
     * the record it read has meanwhile been replaced by a fresh save
     * for the same id, an unconditional forget-by-id would delete the
     * replacement and its metadata. So this peek never writes, however
     * it is interrupted; a stale record it reports as absent is left
     * for an explicit path — [savedUri], [verifiedSavedUri],
     * [forgetMissing] — to reconcile when something actually tries to
     * use it.
     */
    fun hasVerifiedSave(videoId: String): Boolean {
        val recorded = _saved.value[videoId] ?: return false
        return isEncryptedSave(recorded) && !isMissingLocalFile(recorded)
    }

    /**
     * Delete the file saved for [videoId] and forget it.
     *
     * [userInitiated] separates the listener deleting a save — a
     * refusal auto-save must honour ([AutoSave.onDeclined]), or the
     * banked listening re-downloads it on the next replay — from the
     * storage cap removing one, which only discounts the banked total
     * ([AutoSave.onEvicted]) so a fresh honest half can earn it back.
     */
    suspend fun delete(
        context: Context,
        videoId: String,
        userInitiated: Boolean = true,
    ): Boolean {
        val observed = savedRecordsSnapshot()[videoId] ?: return false
        return deleteObserved(context, mapOf(videoId to observed), userInitiated)?.completed == true
    }

    /**
     * Every saved record as one consistent observation — uri and
     * metadata together, read under [recordLock] so the pair can
     * never straddle a remember. A caller that decides on this
     * snapshot (the storage cap) hands the exact records back to
     * [deleteObserved], which refuses if any has since changed.
     */
    internal fun savedRecordsSnapshot(): Map<String, ObservedSave> = synchronized(recordLock) {
        _saved.value.mapValues { (id, uri) -> ObservedSave(uri, _savedMetadata.value[id]) }
    }

    /**
     * Delete exactly the records [observed] names — all of them, one
     * file — and nothing that has replaced them since they were
     * observed. Null means refused untouched: a record changed, the
     * file itself changed ([stillObserved], judged inside the claim
     * lock), or [onlyIfLastReference] and another id still records
     * the file, so removing these would free no bytes. An
     * uncompleted claim means the bytes or the removal persist
     * failed and the exact records were restored visible and
     * retryable. Refusal and eviction are recorded only on a
     * completed claim: neither is this delete's to record against a
     * replacement save, or against one that is still there.
     */
    internal suspend fun deleteObserved(
        context: Context,
        observed: Map<String, ObservedSave>,
        userInitiated: Boolean,
        onlyIfLastReference: Boolean = false,
        stillObserved: () -> Boolean = { true },
    ): DeleteClaim? = withContext(Dispatchers.IO) {
        // Claim first, atomically: the observed records are removed
        // only if they are still exactly those records, and whether
        // they were the last ones naming their file is decided on
        // the map that removal leaves — all under recordLock, bytes
        // included, so a parallel alias delete cannot orphan the
        // file and a fresh remember cannot be forgotten or have its
        // bytes taken by this delete. One file can still answer to
        // two ids — a music video and its catalogue track
        // deliberately share one, and a pre-identity-fix same-name
        // adoption could alias two recordings onto one file — so
        // only the last referencing claim deletes the bytes.
        val claim = claimRecordsForDelete(
            recordLock, _saved, _savedMetadata,
            observed.mapValues { (_, record) -> record.uri to record.meta },
            persist = { savedMap, metaMap -> persistRecordLocked(savedMap, metaMap) },
            deleteBytes = { uri -> DownloadStore.delete(context, uri.toUri()) },
            onlyIfLastReference = onlyIfLastReference,
            stillObserved = stillObserved,
        ) ?: return@withContext null
        if (claim.completed) {
            observed.keys.forEach { videoId ->
                if (userInitiated) AutoSave.onDeclined(context, videoId)
                else AutoSave.onEvicted(context, videoId)
            }
        }
        claim
    }

    private fun forget(videoId: String) {
        record(saved = { it - videoId }, meta = { it - videoId })
    }

    /**
     * [forget], but only for the exact record the caller observed and
     * found wanting — and only while it is still wanting.
     *
     * URI equality alone is not record identity: download names are
     * deterministic, so a fresh save for the same song commits to the
     * same path the stale check just found missing. Metadata equality
     * alone is not identity either: a re-download reuses the original
     * date-added, so the replacement's metadata can be identical. So
     * removal requires all three, judged at removal instant under
     * [recordLock] (which [record] holds for its whole update, so no
     * replacement can land between the judgement and the removal):
     * the uri is unchanged, the metadata is unchanged, and
     * [stillInvalid] — the file still missing, or still not an
     * encrypted save — still holds. A fresh file at the same path
     * therefore blocks removal however identical the record looks,
     * and a replacement at a different path blocks it by uri.
     */
    private fun forgetObserved(
        videoId: String,
        recorded: String,
        observedMeta: SavedSongMetadata?,
        stillInvalid: () -> Boolean,
    ) {
        synchronized(recordLock) {
            if (shouldPruneObservedRecord(
                    observedUri = recorded,
                    observedMeta = observedMeta,
                    currentUri = _saved.value[videoId],
                    currentMeta = _savedMetadata.value[videoId],
                    stillInvalid = stillInvalid(),
                )
            ) {
                forget(videoId)
            }
        }
    }

    /**
     * Drop the record for [videoId] because a read of the file it names has
     * just failed.
     *
     * The public counterpart to [forget], for [PlaybackService.recoverFrom] —
     * the one caller that does not need to check anything first, because the
     * player has already done better than a check: it opened the file and got
     * `ENOENT`. That covers the `content://` records [isMissingLocalFile]
     * deliberately declines to answer for, which is the whole reason this is
     * reachable from outside.
     *
     * Named for what it asserts rather than what it does, so a caller that has
     * *not* established the file is missing has no business calling it.
     */
    fun forgetMissing(videoId: String) {
        if (videoId !in _saved.value) return
        Log.d(TAG, "$videoId could not be opened; forgetting the download")
        forget(videoId)
    }

    // ---- Releases -----------------------------------------------------------

    /**
     * Remember that [songs] were asked for as one release rather than one at a
     * time.
     *
     * The reason this exists at all: a batch download used to be indistinguishable
     * from forty separate ones the moment it finished. What reached the Downloads
     * page was forty rows, and the only thing that could group them back up was
     * whatever album tag each row happened to carry — which an album page's rows
     * don't carry at all (the release is billed once, in the header) and a
     * playlist's rows *never* can, because a playlist is not an album and its
     * tracks are off forty different ones. So the thing the user tapped was the
     * one thing not written down anywhere.
     *
     * Recorded at the tap rather than on completion, and keyed by the id that
     * was tapped, so re-downloading the same release updates one entry instead
     * of accumulating near-duplicates. The order is the running order the page
     * had, which is what makes the entry read back as the release rather than as
     * a bag of tracks.
     *
     * Nothing here asserts the files exist. That is deliberate and matches
     * [saved]: this is a record of what was *asked* for, and which of those
     * tracks is actually on disk is answered where it is read — see
     * [collectionsAmong].
     */
    fun rememberCollection(target: DownloadTarget, songs: List<Song>) {
        if (songs.isEmpty()) return
        val ids = songs.map { it.videoId }.distinct()
        recordCollections { current ->
            val existing = current[target.id]
            val record = SavedCollection(
                id = target.id,
                title = target.title,
                subtitle = target.subtitle,
                // Once the remote cover has been cached, do not replace it with
                // the YouTube URL when the same collection is downloaded again.
                thumbnailUrl = existing?.thumbnailUrl?.takeIf(::isLocalArtwork)
                    ?: target.thumbnailUrl
                    ?: existing?.thumbnailUrl,
                playlist = target.playlist,
                // A release fetched in pages can be downloaded twice from two
                // different depths of the same page, so the two asks are merged
                // rather than the second replacing the first — but the new order
                // leads, since it is the one just seen on screen.
                videoIds = (ids + (existing?.videoIds ?: emptyList())).distinct(),
            )
            current + (target.id to record)
        }
    }

    /** Replace a collection's remote artwork URL with its durable local copy. */
    fun rememberCollectionArtwork(id: String, thumbnailUrl: String) {
        recordCollections { current ->
            val existing = current[id] ?: return@recordCollections current
            if (existing.thumbnailUrl == thumbnailUrl) current
            else current + (id to existing.copy(thumbnailUrl = thumbnailUrl))
        }
    }

    private fun isLocalArtwork(url: String): Boolean =
        url.startsWith("file:") || url.startsWith("content:")

    /** Drop a release from the record without touching the files under it. */
    fun forgetCollection(id: String) {
        if (id !in _collections.value) return
        recordCollections { it - id }
    }

    /**
     * Delete every file downloaded for release [id] and drop the record of it.
     *
     * The counterpart to [forgetCollection]: that one is for a record whose
     * files are already gone, this one is what actually takes them off the
     * device — the "delete download" a whole album or playlist card offers,
     * where a single track only ever offers [delete].
     *
     * A file another downloaded release also lists stays, since deleting it
     * would take it out of that release as well.
     */
    suspend fun deleteCollection(context: Context, id: String): Boolean {
        // Deleting the liked songs while they are kept downloaded would have
        // the next check fetch every one of them again. Taking them off the
        // device says the listener no longer wants that, so it ends here.
        if (id == com.music.bitchord.data.YtMusicRepository.LIKED_MUSIC) AppSettings.setDownloadLikedSongs(false)
        var any = false
        tracksOnlyIn(id, _collections.value, _saved.value)
            .forEach { videoId -> if (delete(context, videoId)) any = true }
        forgetCollection(id)
        return any
    }

    /**
     * The tracks of release [id] whose file no other release lists.
     *
     * Compared by file as well as by id, because one file answers to two ids
     * when a music video was swapped for its catalogue track — see [remember].
     */
    internal fun tracksOnlyIn(
        id: String,
        collections: Map<String, SavedCollection>,
        saved: Map<String, String>,
    ): List<String> {
        val record = collections[id] ?: return emptyList()
        val others = collections.values.filter { it.id != id }.flatMapTo(HashSet()) { it.videoIds }
        val otherFiles = others.mapNotNullTo(HashSet()) { saved[it] }
        return record.videoIds.filter { it !in others && saved[it] !in otherFiles }
    }

    /**
     * How one downloaded playlist is addressed as a page of its own.
     *
     * Under `local:` deliberately: that prefix is how the rest of the app asks
     * "is this already on the device?", and it is what keeps the download button
     * off such a page's header and out of its menu. What it must not be taken
     * for is one of the two device *folders* — `local:downloads` and `local:all`
     * open the tabbed Songs / Artists / Albums view, and this opens a plain
     * track listing — so it gets a segment of its own rather than an id in the
     * same namespace.
     *
     * Built for playlists, which is why the word is in the prefix: a playlist's
     * tracks are off forty different releases and no tag on any of them names
     * it, so it is the one that needs a page. A downloaded album opens through
     * it as well, from its card on the Library's On Device shelf — the record
     * is the same either way — though the Albums tab still groups one up on
     * its own.
     */
    const val PLAYLIST_PREFIX = "local:playlist:"

    /** The page id for the release recorded under [id]. */
    fun pageIdFor(id: String): String = PLAYLIST_PREFIX + id

    /** The release [pageIdFor] built [browseId] from, or null if it didn't. */
    fun recordIdOf(browseId: String): String? =
        browseId.removePrefix(PLAYLIST_PREFIX).takeIf { it != browseId && it.isNotEmpty() && !it.startsWith("sp_local_") }

    /**
     * The playlists and albums downloaded whole, in name order, without their
     * tracks.
     *
     * What the Library page's On Device shelf draws a card from. Unlike
     * [collectionsAmong] there is no track list here to prune against — that
     * page never reads the folder — so this prunes against [onDisk] instead,
     * which drops a playlist once the last file recorded for it has been deleted
     * *through this app* and keeps the rest. That is the same claim [saved] makes
     * everywhere else, and opening the card is what settles it either way.
     *
     * It is also what keeps a playlist off the shelf between the tap that queues
     * it and the first track landing: [rememberCollection] writes the record at
     * the tap, and a playlist with nothing downloaded yet is not on the device.
     *
     * [onDisk] is a parameter for the same reason [collectionsAmong] takes its
     * songs: the rule is worth stating on a known folder rather than only on
     * whatever this process happens to have recorded.
     */
    fun savedReleases(onDisk: Map<String, String> = _saved.value): List<SavedCollection> {
        if (_collections.value.isEmpty()) return emptyList()
        return _collections.value.values
            .filter { record -> record.videoIds.any { it in onDisk } }
            .sortedBy { it.title.lowercase(Locale.ROOT) }
    }

    /**
     * The releases at least one of [songs] belongs to, each with its own tracks
     * picked out of that list.
     *
     * Given the page's own songs rather than reading the disk itself, because
     * the page has already done that work — every row in it is a file that was
     * there when it was taken — and a release is only worth drawing for the
     * tracks that survived. A release whose files have all been deleted from a
     * file manager therefore disappears from the page without anything having to
     * notice it went.
     *
     * The lookup goes through [saved] as well as by id because one file answers
     * to two of them: a music video is swapped for its catalogue track on the
     * way down (see [remember]) and the page keeps whichever of the pair it
     * listed first, which is not necessarily the id the release named.
     */
    fun collectionsAmong(songs: List<Song>): List<DownloadedCollection> {
        if (songs.isEmpty() || _collections.value.isEmpty()) return emptyList()
        val byId = songs.associateBy { it.videoId }
        val byUri = songs.mapNotNull { song -> song.localUri?.let { it to song } }.toMap()
        val uris = _saved.value
        return _collections.value.values
            .mapNotNull { record ->
                val tracks = record.videoIds
                    .mapNotNull { id -> byId[id] ?: uris[id]?.let(byUri::get) }
                    .distinctBy { it.localUri ?: it.videoId }
                if (tracks.isEmpty()) {
                    null
                } else {
                    DownloadedCollection(
                        id = record.id,
                        title = record.title,
                        subtitle = record.subtitle,
                        thumbnailUrl = record.thumbnailUrl ?: tracks.firstNotNullOfOrNull { it.thumbnailUrl },
                        playlist = record.playlist,
                        songs = tracks,
                    )
                }
            }
            .sortedBy { it.title.lowercase(Locale.ROOT) }
    }

    private fun recordCollections(update: (Map<String, SavedCollection>) -> Map<String, SavedCollection>) {
        synchronized(collectionLock) {
            val map = update(_collections.value)
            _collections.value = map
            if (::prefs.isInitialized) {
                prefs.edit()
                    .putString(KEY_SAVED_COLLECTIONS, json.encodeToString(collectionSerializer, map))
                    .apply()
            }
        }
    }

    private val collectionLock = Any()

    /**
     * Record one file under every id it could be asked about.
     *
     * [asked] is the row the user tapped and [fetched] is what was actually
     * downloaded, and for a music video those are two different tracks. Filing
     * it under both is what lets the same song, found later through search,
     * still know it is already on the device. A stale id costs nothing: the
     * verification in [savedUri] prunes whichever one stops resolving.
     *
     * @return false when the record could not be persisted durably.
     */
    private fun remember(
        asked: Song,
        fetched: Song,
        uri: Uri,
        downloadFormat: String? = null,
        artworkUri: String? = null,
    ): Boolean {
        val ids = setOf(asked.videoId, fetched.videoId)
        // MediaStore supplies this for exported downloads, but app-private and
        // legacy file:// downloads never pass through that index. Keep the
        // creation time in our own record so "Date added" remains stable if a
        // file is subsequently retagged or otherwise modified. An adopted file
        // predating this field falls back to its last-modified time.
        val fileModifiedMillis = uri.takeIf { it.scheme == "file" }
            ?.path
            ?.let(::File)
            ?.lastModified()
            ?.takeIf { it > 0 }
        val existingAdded = ids.firstNotNullOfOrNull { _savedMetadata.value[it]?.dateAddedSeconds }
        val dateAddedSeconds = resolvedDownloadDates(existingAdded, fileModifiedMillis).first
            ?: System.currentTimeMillis() / 1_000
        // HLS packages cannot carry MP4 tags. Point the app's own metadata at
        // the cover saved beside their playlist so Downloads remains fully
        // offline even though another player cannot open that package.
        val savedArtwork = uri.takeIf { it.scheme == "file" && it.lastPathSegment == "playlist.m3u8" }
            ?.path?.let(::File)?.parentFile
            ?.listFiles()?.firstOrNull { it.nameWithoutExtension == "cover" }
            ?.let(Uri::fromFile)?.toString()
        // Either row may be the one that knew the release: a music video is
        // swapped for the catalogue track before this, and it is the catalogue
        // row that usually carries the album — but a search hit tapped directly
        // is both, and an album page's rows are neither.
        val album = fetched.albumName?.takeIf { it.isNotBlank() }
            ?: asked.albumName?.takeIf { it.isNotBlank() }
        val metaAsked = SavedSongMetadata(
            videoId = asked.videoId,
            title = asked.title,
            artist = asked.artist,
            thumbnailUrl = savedArtwork ?: artworkUri ?: asked.thumbnailUrl,
            durationText = asked.durationText,
            albumName = album,
            uri = uri.toString(),
            downloadFormat = downloadFormat,
            dateAddedSeconds = dateAddedSeconds,
        )
        val metaFetched = SavedSongMetadata(
            videoId = fetched.videoId,
            title = fetched.title,
            artist = fetched.artist,
            thumbnailUrl = savedArtwork ?: artworkUri ?: fetched.thumbnailUrl,
            durationText = fetched.durationText,
            albumName = album,
            uri = uri.toString(),
            downloadFormat = downloadFormat,
            dateAddedSeconds = dateAddedSeconds,
        )
        return record(
            saved = { it + ids.associateWith { id -> uri.toString() } },
            meta = {
                it + mapOf(asked.videoId to metaAsked, fetched.videoId to metaFetched)
            },
        )
    }

    /**
     * Apply [saved] and [meta] to the two records and write the result down.
     *
     * Takes transforms rather than finished maps because several downloads
     * finish at once now, and "read the map, add my track, store it back" run
     * from two threads loses one of the two tracks — silently, and permanently,
     * since this is the only record that a file was written. Both flows are
     * updated compare-and-set, and the persist is serialised so the copy that
     * reaches disk is never older than one already written.
     *
     * @return false when the persist did not reach disk (see [persistRecordLocked]).
     */
    private fun record(
        saved: (Map<String, String>) -> Map<String, String>,
        meta: (Map<String, SavedSongMetadata>) -> Map<String, SavedSongMetadata>,
    ): Boolean {
        // The lock covers the update as well as the persist: a
        // conditional removal (forgetObserved) compares the live
        // record and removes it under the same lock, and that is only
        // atomic if a replacement cannot slip between the two map
        // updates here either. Capture, mutate and persist are one
        // step, so parallel finishes can neither overwrite each
        // other's record in memory nor reach disk out of order.
        return applyRecordUpdate(recordLock, _saved, _savedMetadata, saved, meta) { savedMap, metaMap ->
            persistRecordLocked(savedMap, metaMap)
        }
    }

    /**
     * Write the two record maps down. Caller must hold [recordLock].
     *
     * commit(), not apply(): this record is the only proof a finished
     * file belongs to its track. An async apply() still queued when
     * the process dies loses the newest finish — the file is orphaned
     * and uncounted — while a synchronous commit under the lock means
     * a returned remember() is durable. Finishes are infrequent and
     * the maps are small, so the disk write costs nothing that
     * matters next to the download that preceded it.
     *
     * A failed commit is retried once, then reported: false here
     * means the in-memory record is ahead of disk, and a caller that
     * reports a download done on that word would be lying about its
     * durability.
     */
    private fun persistRecordLocked(
        savedMap: Map<String, String>,
        metaMap: Map<String, SavedSongMetadata>,
    ): Boolean {
        if (!::prefs.isInitialized) return true
        val savedJson = json.encodeToString(serializer, savedMap)
        val metaJson = json.encodeToString(metadataSerializer, metaMap)
        val committed = persistWithRetry {
            prefs.edit()
                .putString(KEY_SAVED, savedJson)
                .putString(KEY_SAVED_METADATA, metaJson)
                .commit()
        }
        if (!committed) Log.w(TAG, "could not persist the download record")
        return committed
    }

    private val recordLock = Any()

    /** Returns all downloaded songs whose files still exist on disk. */
    suspend fun getDownloadedSongs(context: Context): List<Song> = withContext(Dispatchers.IO) {
        val metaMap = _savedMetadata.value
        val result = mutableListOf<Song>()
        val seenUris = mutableSetOf<String>()
        val migratedAddedByUri = mutableMapOf<String, Long>()
        val migratedFormatByUri = mutableMapOf<String, String>()

        for ((_, meta) in metaMap) {
            // A downloaded music video and the catalogue track it resolved to
            // are deliberately recorded as two ids for one file. Verify and
            // materialise that file once, not once per alias.
            if (!seenUris.add(meta.uri)) continue
            val uri = meta.uri.toUri()
            if (!isEncryptedSave(meta.uri)) {
                // A record from before the encrypted store. Its file is a
                // plain one in the shared Music folder — the listener's to
                // keep, and Local Music's to list — but Downloads is the
                // encrypted saves only, so the record goes.
                metaMap.filterValues { it.uri == meta.uri }.keys.forEach(::forget)
                continue
            }
            if (DownloadStore.exists(context, uri)) {
                val fileModifiedMillis = uri.takeIf { it.scheme == "file" }
                    ?.path
                    ?.let(::File)
                    ?.lastModified()
                    ?.takeIf { it > 0 }
                val (dateAddedSeconds, dateModifiedSeconds) = resolvedDownloadDates(
                    persistedAddedSeconds = meta.dateAddedSeconds,
                    fileModifiedMillis = fileModifiedMillis,
                )
                if (meta.dateAddedSeconds == null && dateAddedSeconds != null) {
                    migratedAddedByUri[meta.uri] = dateAddedSeconds
                }
                val downloadFormat = meta.downloadFormat
                    ?: legacyYoutubeDownloadBadge(context, uri)?.also {
                        migratedFormatByUri[meta.uri] = it
                    }
                result.add(
                    Song(
                        videoId = meta.videoId,
                        title = meta.title,
                        artist = meta.artist,
                        thumbnailUrl = meta.thumbnailUrl,
                        durationText = meta.durationText,
                        albumName = meta.albumName,
                        localUri = meta.uri,
                        downloadFormat = downloadFormat,
                        localDateAddedSeconds = dateAddedSeconds,
                        localDateModifiedSeconds = dateModifiedSeconds,
                    )
                )
            } else {
                // Clear every id for the shared file. Leaving its second alias
                // behind would make a later menu claim the missing download
                // still exists.
                metaMap.filterValues { it.uri == meta.uri }.keys.forEach(::forget)
            }
        }
        if (migratedAddedByUri.isNotEmpty() || migratedFormatByUri.isNotEmpty()) {
            record(
                saved = { it },
                meta = { current ->
                    current.mapValues { (_, saved) ->
                        saved.copy(
                            dateAddedSeconds = saved.dateAddedSeconds
                                ?: migratedAddedByUri[saved.uri],
                            downloadFormat = saved.downloadFormat
                                ?: migratedFormatByUri[saved.uri],
                        )
                    }
                },
            )
        }
        result
    }

    /**
     * Returns the available files for one downloaded collection, in its saved
     * running order.
     *
     * Opening one downloaded playlist used to call [getDownloadedSongs] and
     * then build every saved collection merely to discard all but this one.
     * That makes the cost of opening a ten-track playlist proportional to the
     * listener's entire Downloads folder, including a ContentResolver open for
     * every recorded id.  The collection record already says exactly which
     * files can belong here, so only those files need to be verified.
     */
    suspend fun getCollectionSongs(context: Context, collectionId: String): List<Song> =
        withContext(Dispatchers.IO) {
            val record = _collections.value[collectionId] ?: return@withContext emptyList()
            val metadata = _savedMetadata.value
            val saved = _saved.value
            val metadataByUri = metadata.values.associateBy { it.uri }
            val seenUris = HashSet<String>()

            record.videoIds.mapNotNull { videoId ->
                val uriString = saved[videoId] ?: metadata[videoId]?.uri ?: return@mapNotNull null
                if (!seenUris.add(uriString)) return@mapNotNull null
                val uri = uriString.toUri()
                if (!isEncryptedSave(uriString) || !DownloadStore.exists(context, uri)) {
                    // Both a video id and its catalogue replacement can name
                    // this file. Prune every alias now that the one disk check
                    // has established that the shared file is gone.
                    saved.filterValues { it == uriString }.keys.forEach(::forget)
                    return@mapNotNull null
                }

                val meta = metadata[videoId] ?: metadataByUri[uriString] ?: return@mapNotNull null
                val fileModifiedMillis = uri.takeIf { it.scheme == "file" }
                    ?.path
                    ?.let(::File)
                    ?.lastModified()
                    ?.takeIf { it > 0 }
                val (dateAddedSeconds, dateModifiedSeconds) = resolvedDownloadDates(
                    persistedAddedSeconds = meta.dateAddedSeconds,
                    fileModifiedMillis = fileModifiedMillis,
                )
                Song(
                    videoId = videoId,
                    title = meta.title,
                    artist = meta.artist,
                    thumbnailUrl = meta.thumbnailUrl,
                    durationText = meta.durationText,
                    albumName = meta.albumName,
                    localUri = uriString,
                    downloadFormat = meta.downloadFormat ?: legacyYoutubeDownloadBadge(context, uri),
                    localDateAddedSeconds = dateAddedSeconds,
                    localDateModifiedSeconds = dateModifiedSeconds,
                )
            }
        }

    private fun String.toUri(): Uri = Uri.parse(this)

    // ---- Driven by DownloadService -----------------------------------------

    /**
     * The next track to fetch, or null when the queue is empty.
     *
     * Claims it as running under the same lock that removed it, so there is no
     * instant where a track is in neither the queue nor the running slot and a
     * [cancel] for it would quietly do nothing.
     */
    internal fun takeNext(): Song? = synchronized(lock) {
        val entry = pending.entries.firstOrNull() ?: return null
        pending.remove(entry.key)
        running[entry.key] = null
        entry.value
    }

    /** Attach the job fetching [videoId], unless it has been cancelled meanwhile. */
    internal fun onRunning(videoId: String, job: Job) {
        val cancelled = synchronized(lock) {
            if (videoId !in running) return@synchronized true
            running[videoId] = job
            false
        }
        if (cancelled) job.cancel()
    }

    /** [videoId] is finished, one way or another, and no longer holds a worker. */
    internal fun onIdle(videoId: String) {
        synchronized(lock) { running.remove(videoId) }
    }

    /** Whether anything is still queued or in flight — see [DownloadService]'s workers. */
    internal fun busy(): Boolean = synchronized(lock) { pending.isNotEmpty() || running.isNotEmpty() }

    /**
     * The service is gone, so nothing is running any more.
     *
     * Distinct from [onIdle], which is one worker reporting one finished track.
     * This is the whole drain going away at once — every claim in [running] is
     * void, and leaving one behind would have [enqueue] refuse that track
     * forever as already in flight.
     */
    /**
     * The service is gone, so nothing is running any more.
     *
     * Distinct from [onIdle], which is one worker reporting one finished track.
     * This is the whole drain going away at once — every claim in [running] is
     * void, and leaving one behind would have [enqueue] refuse that track
     * forever as already in flight.
     *
     * A track with a durable job is put back in the queue rather than declared
     * failed: a service can be destroyed by the system while the process stays
     * alive, and until the platform takes the process too the next start must
     * be able to drain that work. Its row stays queued and recovery is
     * scheduled; discarding the journal here would make a normal shutdown
     * indistinguishable from a completed download. Work without a durable job
     * (see [downloadNow]) has nowhere to be restored from and is reported as
     * interrupted as before.
     */
    internal fun onStopped(context: Context) {
        val (recoverable, abandoned) = synchronized(lock) {
            val ids = LinkedHashSet(pending.keys)
            ids += running.keys
            pending.clear()
            running.clear()
            // Restore the queue in the journal's order. pendingJobs is a
            // LinkedHashMap and survives both this call and process death, so
            // the restarted drain picks up where this one stopped rather than
            // in whatever order the old workers happened to be holding.
            val durable = recoverableDownloads(ids, pendingJobs)
            durable.forEach { job -> pending[job.videoId] = job.toSong() }
            durable to (ids - durable.map { it.videoId }.toSet())
        }
        if (recoverable.isNotEmpty()) {
            recoverable.forEach { job ->
                _active.update { it + (job.videoId to DownloadState.Queued) }
                DownloadSession.queued(job.toSong(), job.from)
            }
            scheduleRecovery(context.applicationContext)
            Log.d(TAG, "kept ${recoverable.size} interrupted download(s) for recovery")
        }
        abandoned.forEach { fail(it, "Download stopped — tap to retry") }
    }

    /**
     * Fetch one track, start to finish.
     *
     * Two halves, and the split is what lets a queue go at any speed: [prepare]
     * decides where the bytes come from and [transfer] moves them. Everything
     * that can go wrong past the point of reserving a destination has to
     * unreserve it — a cancelled or failed download must not leave a partial
     * file behind pretending to be a whole one, which is what
     * [DownloadStore.Pending] exists to make hard to get wrong.
     *
     * Pinned to [Dispatchers.IO] here rather than trusted to arrive on it.
     * Resolving a stream blocks on HTTP and runs YouTube's player JavaScript
     * through Rhino, and [DownloadService] drives this from a main-thread scope
     * so its notification work stays where it belongs — inheriting that would
     * put every network call in the resolve on the main thread, where they
     * don't fail loudly so much as fail *uniformly*: `NetworkOnMainThreadException`
     * is caught by the same per-client `runCatching` that exists to tolerate a
     * client being turned away, so every client appears to be refused and the
     * whole thing reads as a network outage.
     *
     * Several of these run at once — see [DownloadService]. Nothing in here is
     * shared between them but the two state flows, and both are written through
     * atomic updates for exactly that reason.
     */
    internal suspend fun run(context: Context, song: Song) = withContext(Dispatchers.IO) {
        val id = song.videoId
        // Set before the lookup, not after it. Resolving where a lossless track
        // comes from is the long part of a download, and leaving the row on
        // "Queued" for all of it reads as a queue that has stopped rather than
        // one that is working.
        _active.update { it + (id to DownloadState.Running(0f)) }
        DownloadSession.running(id, 0f)

        try {
            val plan = prepare(context, song)
            // The manager is showing the row that was tapped, which for a music
            // video is the wrong title and the wrong cover for the file actually
            // being written. Corrected here rather than left to disagree with
            // the notification and with the Downloads page afterwards.
            DownloadSession.retitle(id, plan.track)
            transfer(context, song, plan)
            // The save that just landed counts towards the storage cap like
            // the rest of Downloads, so the cap is checked while the landing
            // is the news — see [StorageCap]. A failure to check is not a
            // failure to download: the save is good either way, and the next
            // landing, or the next launch, checks again.
            try {
                StorageCap.enforce(context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "storage cap check failed: ${e.message}")
            }
        } catch (e: CancellationException) {
            clear(id)
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "download failed for $id: ${e.message}", e)
            fail(id, e.friendly())
        }
    }

    /**
     * Everything that has to be known before a byte can be asked for, and
     * nothing that touches the destination.
     *
     * Split out of [run] so it *can* be done ahead of time. Nothing does yet —
     * [DownloadService] still calls it inline, and the overlap that used to be
     * the point of the split is bought by running four workers instead. Kept
     * apart anyway, because the split is what makes the expensive half
     * separately measurable and separately cancellable.
     *
     * On a lossless queue this is the expensive half by a wide margin: a module
     * search fans out across a whole index and then a stream endpoint is
     * opened, tens of seconds against the few the transfer itself takes on a
     * fast connection. Run between transfers, as it used to be, that time was
     * simply the connection standing idle once per track, which is what a long
     * queue spent most of its life doing.
     *
     * Nothing here writes to [_active] or to [DownloadSession]. It may be
     * running for a track that is still queued — or for one that gets cancelled
     * before its turn — and a preparation is not a download.
     */
    internal suspend fun prepare(context: Context, song: Song): Prepared = withContext(Dispatchers.IO) {
        // Downloads preserve the exact item the listener picked. Catalogue
        // matching is a manual playback action and must not silently change a
        // download or its filename.
        val track = song
        // Read once, here, for the whole of this track. Both routes below
        // and the re-resolve inside [Downloader.fetch] have to agree on
        // which rung they are fetching, and re-reading the setting per call
        // would let a change made mid-download splice two renditions into
        // one file.
        val quality = AppSettings.downloadQuality.value

        // Asked before the lookup rather than after it, unlike the check on the
        // route's own filename below. A file already sitting in Music under a
        // lossless extension is the answer to the whole question, and spending
        // a twenty-second module search to arrive at a name we could have
        // guessed is the difference between re-running a 300-track queue in
        // seconds and re-running it in hours. Only the extensions that can only
        // be lossless are worth guessing at: an `.m4a` may be this app's ALAC
        // or its AAC, and adopting the wrong one would quietly answer a request
        // for lossless with a transcode.
        //
        // Asked on every rung, not just Lossless: High keeps an addon's FLAC
        // when nothing lossy beats YouTube (see [SourceResolver.forDownload]),
        // and a FLAC already on disk is the song whatever the setting.
        // Adopted only where identity is proven: the record already
        // names this file for this id. A same artist/title file with no
        // such record is a different recording until proven otherwise —
        // adopting it by filename alone would hand this track another
        // track's audio and alias both records onto one file. An
        // unowned file is left alone and the transfer allocates a
        // suffixed name beside it (see DownloadStore.reserveAndBegin).
        LOSSLESS_EXTENSIONS.firstNotNullOfOrNull { extension ->
            DownloadStore.existing(context, DownloadStore.fileNameFor(track, extension))
                ?.takeIf { uri -> isOwnedDownload(song.videoId, uri.toString(), _saved.value) }
        }?.let { uri ->
            return@withContext Prepared(song.videoId, track, route = null, alreadyAt = uri)
        }

        // Asked for from the Cached songs folder: the copy already on disk is
        // the answer, if it is whole. See [fromCache].
        if (fromCache.remove(song.videoId)) {
            AudioCache.completeCopyOf(song.videoId)?.let(::cachedRoute)?.let { route ->
                Log.d(TAG, "downloading ${song.videoId} from the song cache as .${route.extension}")
                return@withContext Prepared(song.videoId, track, route = route, alreadyAt = null)
            }
        }
        val route = try {
            routeFor(context, track, quality)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // No connection, or nothing would resolve. A complete copy in the
            // song cache is still the song, and better saved than refused.
            AudioCache.completeCopyOf(song.videoId)?.let(::cachedRoute)
                ?.also { Log.w(TAG, "${song.videoId} could not be fetched (${e.message}); saving the cached copy") }
                ?: throw e
        }
        Log.d(TAG, "downloading ${song.videoId} as .${route.extension} (${route.describe}, ${quality.label})")
        Prepared(song.videoId, track, route = route, alreadyAt = null)
    }

    /**
     * What [prepare] worked out, ready for a transfer to be run against it.
     *
     * [videoId] rides along so a look-ahead can be checked against the track
     * actually taken off the queue: the two diverge whenever something is
     * cancelled while its route is being resolved, and a plan applied to the
     * wrong track would write one song's bytes under another's name.
     */
    internal class Prepared(
        val videoId: String,
        /** The catalogue track behind the row, which may not be the row. */
        val track: Song,
        /** Null when [alreadyAt] answered the question instead. */
        val route: Route?,
        /** A file already in Music that is this download, if there is one. */
        val alreadyAt: Uri?,
    )

    /**
     * Fetch the bytes [plan] points at and publish them.
     *
     * Owns the destination from end to end: every exit out of here either
     * commits or aborts, so a caller is free to call it a second time with a
     * freshly resolved plan without the first attempt leaving anything behind.
     */
    private suspend fun transfer(context: Context, song: Song, plan: Prepared) {
        val id = song.videoId
        val track = plan.track

        // Already there from a previous run the record lost track of — adopt it
        // rather than writing a second copy beside it.
        plan.alreadyAt?.let { uri ->
            check(remember(song, track, uri)) { RECORD_NOT_SAVED }
            DownloadSession.done(id)
            clear(id)
            return
        }
        val route = plan.route ?: error("Nothing to download")

        var pending: DownloadStore.Pending? = null
        var artwork: Deferred<MediaTagger.Artwork?>? = null
        try {
            coroutineScope {
                // Started before the transfer rather than after it, so the
                // cover is being fetched while the bytes are already moving.
                // Only the cover is fetched now: it is kept beside the record
                // (see [MediaTagger.persistArtwork]) so Downloads can show it
                // offline. Lyrics and the rest of the tag used to be fetched
                // here too, to be embedded into the finished file — an
                // encrypted file has no container to embed into, so that work
                // and its wait are simply gone.
                if (route.taggable) {
                    artwork = async { MediaTagger.artworkFor(context, track) }
                }

                val name = DownloadStore.fileNameFor(track, route.extension)
                val alreadyThere = DownloadStore.existing(context, name)
                if (alreadyThere != null && isOwnedDownload(id, alreadyThere.toString(), _saved.value)) {
                    // Only this track's own recorded file may be adopted.
                    // A same-name file recorded for another id — or for
                    // none — is not this recording; reserveAndBegin below
                    // allocates a suffixed name beside it instead.
                    Log.d(TAG, "$name is already saved for $id; adopting it")
                    check(remember(song, track, alreadyThere)) { RECORD_NOT_SAVED }
                    DownloadSession.done(id)
                    clear(id)
                    return@coroutineScope
                }

                // Every download goes through this one door: a destination in
                // the encrypted store, whose stream encrypts on the way in.
                // There is deliberately no second path beside it — the offline
                // HLS/DASH package route that used to branch off here wrote its
                // segments as plain files, and a store that is encrypted except
                // for the tracks that arrived as manifests is not encrypted.
                // A manifest that can't be assembled into one file is refused
                // upstream of here instead (see [keepable]), and falls back to
                // a route that can.
                check(route.offlineHls == null) { "Manifest downloads are saved as files, not packages" }
                // Name claimed atomically with allocation: a parallel
                // same-name download, or a finished same-name file
                // belonging to another recording, pushes this one to a
                // suffixed name with its own `.part` — never a shared
                // destination one commit overwrites.
                val destination = DownloadStore.reserveAndBegin(context, name, route.mimeType)
                pending = destination
                destination.openStream().use { sink ->
                    route.write(sink) { written, total ->
                        val fraction = written.toFloat() / total
                        _active.update { it + (id to DownloadState.Running(fraction)) }
                        DownloadSession.running(id, fraction)
                    }
                }
                val cover = artwork?.await()
                val artworkUri = MediaTagger.persistArtwork(context, track.thumbnailUrl, cover)
                val savedUri = destination.commit()
                pending = null
                check(remember(song, track, savedUri, route.downloadFormat, artworkUri)) { RECORD_NOT_SAVED }
                DownloadSession.done(id)
                clear(id)
                Log.d(TAG, "saved $name")
            }
        } catch (e: Throwable) {
            pending?.abort()
            throw e
        } finally {
            // Every exit needs this, not just the failing ones: the adopt-it
            // path above returns with the lookup still in flight, and
            // [coroutineScope] does not return while a child of it is running —
            // so an unwaited job would hold the whole queue up for the length of
            // a cover fetch per already-downloaded track.
            artwork?.cancel()
        }
    }

    /**
     * One resolved download: what to call the file, what to tell the store it
     * is, and how to fill it.
     *
     * Exists so [run] has one linear body rather than two nearly-identical
     * ones. Everything after the bytes are chosen — the duplicate check, the
     * pending row, the commit, the abort on failure — is the same
     * work whichever server the audio came from, and the two routes differ only
     * in these four answers.
     */
    internal class Route(
        val extension: String,
        val mimeType: String,
        /** For the log line, so a download's provenance is on the record. */
        val describe: String,
        /** Short premium-rendition badge shown only in BitChord's Downloads list. */
        val downloadFormat: String? = null,
        val taggable: Boolean = true,
        val offlineHls: Manifest? = null,
        val write: suspend (OutputStream, (written: Long, total: Long) -> Unit) -> Unit,
    )

    /**
     * A stream that arrived as an index rather than as audio, and which of the
     * two index formats it is. Both are saved into the same offline package —
     * see [OfflineDash] — so [dash] only decides who does the parsing.
     */
    internal class Manifest(
        val url: String,
        val headers: Map<String, String>,
        val dash: Boolean = false,
    )

    /**
     * Where this download's bytes are coming from.
     *
     * A row picked from a source — the Addons search, or anything queued from
     * one — is fetched from that source first, as the row it is. Everything
     * else, and a row whose source has nothing, is matched by title across the
     * configured sources, and YouTube is what happens when none of them can
     * serve it — see [SourceResolver.forDownload] for what "can" means, which
     * is narrower here than it is for playback.
     *
     * Never YouTube for a source row, though. Its id is not a video id, so the
     * resolve could only fail — and before this, that failure was what saved
     * the playback cache's copy in its place, whatever that happened to be.
     *
     * @param quality read once by the caller and passed down, so that a setting
     *   changed while this track is in the queue applies to the next one rather
     *   than to the middle of this one. [Downloader.fetch] resolves again after
     *   a mid-download refusal and has to ask for the same rung it started on.
     */
    private suspend fun routeFor(context: Context, track: Song, quality: DownloadQuality): Route {
        DownloadTestRoute.routeFor(context, track)?.let { return it }
        val row = SourceRegistry.parseTrackKey(track.videoId)
        row?.let { (configId, trackId) ->
            fromRow(track, configId, trackId, quality)?.let { kept ->
                sourceRoute(context, track, kept)?.let { return it }
            }
        }
        fromSources(track, quality)?.let { kept ->
            sourceRoute(context, track, kept)?.let { return it }
        }
        if (row != null) {
            val name = SourceRegistry.config(row.first)?.displayName ?: "its source"
            error("Couldn't download this song from $name — check that it's still connected")
        }
        // MediaStore.Audio refuses audio/webm on affected Android versions,
        // which used to pin exported downloads to AAC-in-MP4. Downloads are
        // encrypted private files now and never meet the media store, so Opus
        // is kept as it comes, here and on any mid-transfer retry.
        val requireM4a = false
        val stream = StreamResolver.resolveForDownload(track.videoId, quality.maxKbps, requireM4a)
        return Route(
            extension = stream.downloadExtension,
            mimeType = stream.downloadMimeType,
            describe = "${stream.kbps}kbps ${stream.mimeType}",
            downloadFormat = youtubeDownloadBadge(stream.downloadExtension, stream.kbps),
            write = { sink, onProgress ->
                Downloader.fetch(track.videoId, stream, quality.maxKbps, requireM4a, sink, onProgress)
            },
        )
    }

    /**
     * A source's stream, with what [Downloader.probe] found at the end of it.
     *
     * The two travel together because the probe is what names the file. Read
     * off the source's own label instead, a manifest was written into
     * something called `.flac` — which is what a `.mpd` did until [OfflineDash]
     * existed, and what the reference addon's extensionless HLS still did.
     */
    private class Kept(val stream: SourceStream, val probe: Downloader.Probe)

    /** How to write [kept], or null when it can't be filed where downloads go. */
    private fun sourceRoute(context: Context, track: Song, kept: Kept): Route? {
        val stream = kept.stream
        return when (val probe = kept.probe) {
            is Downloader.Probe.File -> Route(
                extension = probe.container.extension,
                mimeType = probe.container.mimeType,
                describe = stream.format.summary,
                downloadFormat = stream.format.downloadBadge(),
                write = { sink, onProgress ->
                    Downloader.fetchDirect(stream.url, stream.headers, sink, onProgress)
                },
            )
            is Downloader.Probe.Manifest -> {
                val dash = probe.dash
                val assembled = DownloadStore.storable(stream.format.codec)
                    ?.takeIf { it.extension in ManifestFile.EXTENSIONS }
                when {
                    // A manifest's segments are joined back into one ordinary
                    // file — see [ManifestFile] — so a lossless download is a
                    // `.flac` wherever it lands. Tidal serves every lossless
                    // tier as a manifest, so declining manifests here would
                    // mean hearing FLAC and saving 131kbps AAC from YouTube.
                    assembled != null -> Route(
                        extension = assembled.extension,
                        mimeType = assembled.mimeType,
                        describe = "${stream.format.summary} (assembled from ${if (dash) "DASH" else "HLS"})",
                        downloadFormat = stream.format.downloadBadge(),
                        write = { sink, onProgress ->
                            ManifestFile.write(
                                context.cacheDir, stream.url, stream.headers, dash,
                                assembled.extension, sink, onProgress,
                            )
                        },
                    )
                    // Only a codec the assembler can't file gets this far, and
                    // [keepable] has already kept it out. What it used to do —
                    // land as an offline HLS package of plain segment files —
                    // is the one shape an encrypted store cannot take, so the
                    // download falls back to a route that arrives as a file.
                    else -> {
                        Log.d(TAG, "can't file a ${stream.format.summary} manifest for ${track.videoId}")
                        null
                    }
                }
            }
        }
    }

    /**
     * A route that copies [copy] out of the song cache instead of fetching
     * anything. Every container the cache holds can be filed where downloads
     * go now — the WebM refusal that used to gate this was the media store's,
     * and downloads never meet it any more (see [routeFor]).
     */
    private fun cachedRoute(copy: AudioCache.CompleteCopy): Route? {
        return Route(
            extension = copy.extension,
            mimeType = copy.mimeType,
            describe = "song cache, ${copy.length} bytes",
            downloadFormat = if (copy.extension == "flac") "FLAC" else null,
            write = { sink, onProgress -> AudioCache.copyOut(copy, sink, onProgress) },
        )
    }

    /**
     * The stream to keep for [track] from a configured source, with how to file
     * it — or null, which is not a failure, just YouTube's turn.
     *
     * Usually a bit-exact one; not always. [SourceResolver.forDownload] falls
     * back to the best lossy copy any enabled source holds when nothing has the
     * recording losslessly, and only gives up on the sources entirely when what
     * they offer would not beat YouTube's own AAC. Which of those happened is
     * the resolver's business — from here it is a URL and a codec either way.
     *
     * Bounded, because a module search waits on every backend it has (see
     * `ModuleSource.SEARCH_PATIENT_MS`) and does that once per query the matcher
     * offers. The bound is handed *to* the resolver rather than wrapped round
     * it: wrapped, running out of time threw away every answer already in hand
     * along with the slow one, and a JioSaavn 320 found in the first second
     * went to YouTube's Opus because an addon was still thinking.
     *
     * Whether a candidate can become a file at all is [keepable]'s question,
     * and the resolver asks it of every candidate before one may win — see
     * [SourceResolver.forDownload]'s `keep`.
     *
     * @param quality pinned by [run] for the whole of this track. Passed on to
     *   the resolver rather than left to it, so that the twenty seconds this may
     *   spend searching cannot be a window in which the setting changes and the
     *   two halves of one decision disagree.
     */
    private suspend fun fromSources(track: Song, quality: DownloadQuality): Kept? {
        val target = TrackMatcher.targetOf(track)
        val probes = java.util.concurrent.ConcurrentHashMap<String, Downloader.Probe>()
        // The resolver keeps to [SOURCE_LOOKUP_MS] on its own. This outer bound
        // is only the backstop for a request that ignores cancellation, and
        // landing on it is worth a line in the log, because it means the
        // inner one didn't hold.
        var timedOut = true
        val stream = withTimeoutOrNull(SOURCE_LOOKUP_MS + LOOKUP_BACKSTOP_MS) {
            try {
                SourceResolver.forDownload(
                    target,
                    SourceResolver.requestForDownload(quality),
                    keep = { candidate ->
                        keepable(candidate, target.durationSec)
                            ?.also { probes[it.stream.url] = it.probe }
                            ?.stream
                    },
                    budgetMs = SOURCE_LOOKUP_MS,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "source lookup failed for ${track.videoId}: ${e.message}")
                null
            }.also { timedOut = false }
        }
        if (timedOut) {
            Log.w(TAG, "source lookup for ${track.videoId} overran its own budget; downloading it from YouTube")
        }
        stream ?: return null
        return probes[stream.url]?.let { Kept(stream, it) }
    }

    /**
     * [track] from the source it is a row of, as itself — see
     * [SourceResolver.forDownloadOfRow] — or null to match it elsewhere.
     */
    private suspend fun fromRow(track: Song, configId: String, trackId: String, quality: DownloadQuality): Kept? {
        val stream = try {
            SourceResolver.forDownloadOfRow(
                configId,
                trackId,
                track.sourceQuality,
                SourceResolver.requestForDownload(quality),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "row lookup failed for ${track.videoId}: ${e.message}")
            null
        }
        if (stream == null) {
            Log.d(TAG, "${track.videoId}: its own source has nothing to download; matching it elsewhere")
            return null
        }
        return keepable(stream, TrackMatcher.targetOf(track).durationSec)
    }

    /**
     * [stream] as something a download can keep, described by its bytes — or
     * null when it can't be kept.
     *
     * Three things come out of the probe that the source's label couldn't be
     * trusted with:
     *
     *  - **The container.** An addon's `aac` or `mp3` used to have no file
     *    type to land in at all, so it went to YouTube — while JioSaavn, which
     *    always says `mp4`, never did. That asymmetry was the whole of "with an
     *    addon connected it still downloads JioSaavn or Opus".
     *  - **Whether it is a manifest.** Labels lie about this one in particular;
     *    see [Downloader.probe].
     *  - **A codec and bitrate where the source stated neither.** Playback
     *    accepts an undescribed stream and lets the decoder work it out. A
     *    download has to name the file and judge it against YouTube first, so
     *    the codec comes from the bytes and the bitrate from the file's length
     *    over the track's — marked inferred, as an addon's tier-derived 320 is.
     */
    private suspend fun keepable(stream: SourceStream, durationSec: Int?): Kept? {
        val probe = Downloader.probe(stream.url, stream.headers, stream.format.codec)
        if (probe == null) {
            Log.d(TAG, "${stream.format.summary}: not a file a download can keep; passing")
            return null
        }
        return when (probe) {
            is Downloader.Probe.Manifest -> {
                val assembles = DownloadStore.storable(stream.format.codec)?.extension in ManifestFile.EXTENSIONS
                if (!assembles) {
                    // A manifest that can't be assembled into one file can't
                    // be encrypted into one either — its only other shape was
                    // a package of plain segment files. Passing here lets the
                    // track fall back to a route that arrives as a file.
                    Log.d(TAG, "${stream.format.summary}: a manifest that can't be filed; passing")
                    return null
                }
                Kept(stream, probe)
            }
            is Downloader.Probe.File -> {
                val container = probe.container
                val described = stream.format.copy(
                    codec = container.codec ?: stream.format.codec ?: container.extension,
                )
                val measured = estimatedKbps(probe.totalBytes, stream.durationSec ?: durationSec)
                    ?.takeIf { described.kbps == null && described.isLossless != true }
                val format = if (measured != null) {
                    described.copy(kbps = measured, kbpsInferred = true)
                } else {
                    described
                }
                Kept(stream.copy(format = format), probe)
            }
        }
    }

    /** A file's average bitrate from its size and running time, when both are known. */
    internal fun estimatedKbps(totalBytes: Long?, durationSec: Int?): Int? {
        if (totalBytes == null || durationSec == null || durationSec <= 0) return null
        return (totalBytes * 8 / 1000 / durationSec).toInt().takeIf { it > 0 }
    }

    /** Back to "not downloaded" — used for success, where [saved] takes over, and for cancellation. */
    private fun clear(videoId: String) {
        synchronized(lock) {
            pendingJobs.remove(videoId)
            persistPendingLocked()
        }
        _active.update { it - videoId }
    }

    private fun fail(videoId: String, reason: String) {
        synchronized(lock) {
            pendingJobs.remove(videoId)
            persistPendingLocked()
        }
        // Noted at fail time, before the row exists to be dismissed:
        // auto-save must not re-enqueue this track on its next tick
        // just because the failure row was cleared before a tick
        // ever saw it.
        AutoSave.onSaveFailed(videoId)
        _active.update { it + (videoId to DownloadState.Failed(reason)) }
        DownloadSession.failed(videoId, reason)
    }

    /**
     * A failure a user can read. The message on an [error] raised in this
     * package is already written for them; anything else is a network fault
     * with a class name for a message.
     *
     * [IllegalArgumentException] is in here because of one that wasn't: the
     * media store throws it for a MIME type it won't accept, and for a while
     * every download on this device failed that way and reported itself as a
     * connection problem. The message it carries is not written for a user, but
     * `Unsupported MIME type audio/webm` at least sends someone looking in the
     * right direction.
     */
    private fun Exception.friendly(): String = storageFailureMessage(this) ?: when {
        (this is IllegalStateException || this is IllegalArgumentException) &&
            !message.isNullOrBlank() -> message!!
        else -> "Download failed — check your connection"
    }

    /**
     * How long the source lookup may hold a download up before it goes to
     * YouTube regardless.
     *
     * **This has to clear `ModuleSource.SEARCH_PATIENT_MS`, and for a long time
     * it didn't.** It was 20s against a patient window of 25s, which made the
     * arithmetic decide the outcome: [SourceResolver.forDownload] asks every
     * source with `waitForAll = true`, that flag buys each module the full 25s
     * patient window, and this timeout fired five seconds before the window it
     * was waiting on could even close. Every track whose modules were not
     * unusually quick came back null — not "no source has it", but "nobody was
     * asked for long enough" — and null here means YouTube. So a Lossless
     * setting reliably produced YouTube's AAC, and it looked like a bulk-only
     * fault because it *was* one: a single download runs with the engines to
     * itself and lands inside 20s, while four workers sharing three interpreter
     * engines per module (`QuickJsExecutor.ENGINES_PER_MODULE`) do not.
     *
     * Sized off what it actually bounds, therefore, rather than off the playback
     * timeout it used to be matched to. One patient search is 25s, the matcher
     * offers up to three queries (`TrackMatcher.queries` — the third only for a
     * kana title, in the other script), and [streamBest] may then open up to
     * `STREAM_ATTEMPTS` stream endpoints on the winner. Eighty-five seconds
     * covers a slow-but-working index; it is still finite, because the
     * alternative is the queue stalled per track on modules that simply do not
     * have the recording.
     *
     * The comparison with playback is no longer the right one and is worth
     * stating plainly: `PlaybackService.SUBSTITUTE_TIMEOUT_MS` is short because
     * a listener is staring at a paused player. Nothing is waiting here, the
     * answer becomes a permanent file, and re-fetching it later costs the whole
     * download again.
     *
     * It bounds the lossy half of that lookup too, which is why
     * [SourceResolver.forDownload] runs both halves at once rather than in
     * turn: a fast source queued behind a slow one would spend this budget
     * waiting for a module and never be asked.
     *
     * The resolver keeps to it itself (`budgetMs`), deciding on whatever has
     * answered when it runs out — see [fromSources] for why that matters.
     */
    private const val SOURCE_LOOKUP_MS = 85_000L

    /** How far past [SOURCE_LOOKUP_MS] the outer backstop in [fromSources] waits. */
    private const val LOOKUP_BACKSTOP_MS = 15_000L

    /**
     * The extensions a file in Music can carry that say, on their own, that a
     * lossless request has already been answered.
     *
     * `m4a` is deliberately absent even though an ALAC download is filed as
     * one: an `.m4a` in this folder is just as likely to be the AAC a
     * download at the High rung wrote, and there is nothing in the name to
     * separate them. Guessing wrong there would answer a request for lossless
     * with a transcode and never fetch the real thing.
     */
    private val LOSSLESS_EXTENSIONS = listOf("flac", "wav")

    /**
     * Why a download didn't start, when the reason is a setting rather than a
     * fault.
     *
     * Names the switch, because a refusal that only says no leaves the user
     * looking for a network problem that isn't there. Shared with the callers
     * that show it as a toast so the two cannot drift apart.
     */
    internal const val WIFI_ONLY_REFUSAL = "Downloads are set to Wi-Fi only"

    /** As `DownloadService.WORKERS`, whose reasoning is the same here. */
    /**
     * The offline package directories the records point at.
     *
     * A saved uri for an HLS or DASH download is `…/offline-hls/<name>/playlist.m3u8`,
     * and its `<name>` is what must survive reclamation. Extracted from the
     * record rather than from the manifests, because the record is the only
     * thing that says a package is still wanted.
     */
    internal fun referencedPackageNames(saved: Map<String, String> = _saved.value): Set<String> {
        val names = HashSet<String>()
        for (uri in saved.values) {
            if (!uri.endsWith("/playlist.m3u8")) continue
            val name = uri.substringBeforeLast('/').substringAfterLast('/')
            if (name.isNotEmpty()) names += name
        }
        return names
    }

    /**
     * Delete packages nothing points at; see [DownloadStore.orphanedPackages].
     *
     * Touches the filesystem, so it is called from a background thread at
     * startup rather than from [init], which runs on the main thread.
     */
    internal suspend fun reclaimOrphanedPackages(context: Context) = withContext(Dispatchers.IO) {
        runCatching { DownloadStore.reclaimOrphanedPackages(context, referencedPackageNames()) }
            .onFailure { Log.w(TAG, "could not reclaim orphaned download packages: ${it.message}") }
        Unit
    }

    /** Artwork sidecars the track and collection records still name. */
    internal fun referencedArtworkNames(
        metadata: Map<String, SavedSongMetadata> = _savedMetadata.value,
        collections: Map<String, SavedCollection> = _collections.value,
    ): Set<String> = (metadata.values.mapNotNull { it.thumbnailUrl } +
        collections.values.mapNotNull { it.thumbnailUrl })
        .asSequence()
        .filter { it.startsWith("file:") }
        .map { it.substringAfterLast('/') }
        .filter { it.isNotBlank() }
        .toSet()

    internal suspend fun reclaimOrphanedArtwork(context: Context) = withContext(Dispatchers.IO) {
        runCatching { MediaTagger.reclaimOrphanedArtwork(context, referencedArtworkNames()) }
            .onFailure { Log.w(TAG, "could not reclaim orphaned artwork: ${it.message}") }
        Unit
    }

    private const val BATCH_WORKERS = 4

    /** Dropped when the sheet is reopened; a failure is worth showing once. */
    fun dismissFailure(videoId: String) {
        if (_active.value[videoId] is DownloadState.Failed) {
            // Dismissing the row must not re-arm auto-save's loop:
            // the failure is noted before the row goes, whether or
            // not a sampler tick ever saw it.
            AutoSave.onSaveFailed(videoId)
            clear(videoId)
        }
    }

    private const val KEY_SAVED = "downloaded_tracks"
}

@kotlinx.serialization.Serializable
internal data class SavedSongMetadata(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String? = null,
    val durationText: String? = null,
    /**
     * What release this track is off, when the row it was downloaded from knew.
     *
     * Added after the fact and defaulted, so a record written before it existed
     * still decodes — those entries come back with a null album and are filled
     * in from the file's own tags instead, see LocalMediaRepository.
     */
    val albumName: String? = null,
    val uri: String,
    val downloadFormat: String? = null,
    /** Stable creation time for downloads that MediaStore does not index. */
    val dateAddedSeconds: Long? = null,
)

/**
 * Dates for a downloaded file-backed row.
 *
 * Old metadata has no persisted creation time, so the file timestamp is the
 * only honest migration value. From then on the persisted value stays fixed,
 * while modified time continues to follow the file on disk.
 */
internal fun resolvedDownloadDates(
    persistedAddedSeconds: Long?,
    fileModifiedMillis: Long?,
): Pair<Long?, Long?> {
    val modifiedSeconds = fileModifiedMillis?.takeIf { it > 0 }?.div(1_000)
    return (persistedAddedSeconds ?: modifiedSeconds) to modifiedSeconds
}

/** Premium source labels used in BitChord's Downloads list. */
private fun StreamFormat.downloadBadge(): String? = when {
    isDolbyAtmos -> "DOLBY"
    codec.equals("flac", ignoreCase = true) || codec.equals("x-flac", ignoreCase = true) -> "FLAC"
    else -> null
}

/**
 * YouTube does not expose a named quality tier once the resolved file has been
 * saved, so retain the concrete codec/container choice and bitrate alongside
 * the download. This is display metadata only: the bytes are still the exact
 * WebM/Opus or MP4/AAC rendition returned by YouTube.
 */
internal fun youtubeDownloadBadge(extension: String, kbps: Int): String? {
    if (kbps <= 0) return null
    val codec = if (extension.equals("m4a", ignoreCase = true)) "AAC" else "OPUS"
    return "$codec · $kbps kbps"
}

/** Recover display metadata for private YouTube downloads made before it was persisted. */
private fun legacyYoutubeDownloadBadge(context: Context, uri: Uri): String? {
    if (!uri.lastPathSegment.orEmpty().substringBefore('?').endsWith(".webm", ignoreCase = true)) {
        return null
    }
    val bitsPerSecond = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
        } finally {
            retriever.release()
        }
    }.getOrNull() ?: return null
    val kbps = ((bitsPerSecond + 500L) / 1_000L).toInt()
    return youtubeDownloadBadge("webm", kbps)
}

/**
 * What a batch download was asked for as a whole.
 *
 * Built by whichever surface the tap came from — a release page's own download
 * button, a shelf card's menu — because that surface is the only thing that
 * knows the answer, and by the time the tracks reach the queue they are forty
 * unrelated rows. Null everywhere a single track is downloaded on its own,
 * which is the honest answer there: one song off an album is not the album.
 */
data class DownloadTarget(
    /**
     * What this release is filed under: its browse id where it has one, so the
     * same album downloaded twice is one entry rather than two.
     */
    val id: String,
    val title: String,
    val subtitle: String = "",
    val thumbnailUrl: String? = null,
    /** Playlists and albums are grouped alike but not billed alike. */
    val playlist: Boolean = false,
)

/**
 * A release the record says was downloaded whole, as it is written down.
 *
 * Only the tracks' ids, not the tracks: a [Song] is a wide row full of things
 * that go stale — like state, autoplay provenance, a resolved local path — and
 * a second copy of one per release is a second copy to keep in step. The songs
 * are looked up out of what the Downloads page already read off disk instead;
 * see [Downloads.collectionsAmong].
 */
@kotlinx.serialization.Serializable
data class SavedCollection(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val thumbnailUrl: String? = null,
    val playlist: Boolean = false,
    /** In the order the page listed them, which is the order to play them in. */
    val videoIds: List<String> = emptyList(),
)

/** A [SavedCollection] with its surviving tracks attached, ready to draw. */
data class DownloadedCollection(
    val id: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val playlist: Boolean,
    val songs: List<Song>,
)

internal const val SERVICE_START_GRACE_MS = 15_000L

/**
 * Whether a recovery run should stand down: the service is alive in this
 * process, or this process asked for it within [SERVICE_START_GRACE_MS] (its
 * onCreate may simply not have run yet). A failed ask clears the timestamp,
 * so a refused start never suppresses recovery.
 */
internal fun shouldSkipRecovery(serviceAlive: Boolean, requestedAtMs: Long, nowMs: Long): Boolean =
    serviceAlive || (requestedAtMs > 0L && nowMs - requestedAtMs in 0 until SERVICE_START_GRACE_MS)

/**
 * The ids a Cancel-all may act on: only what is still going. A settled
 * row (a failure) is not being cancelled, and cancelling it would
 * decline it in auto-save and erase its banked listening — the in-app
 * Cancel all already excludes settled rows for the same reason.
 */
internal fun cancellableDownloadIds(active: Map<String, DownloadState>): List<String> =
    active.entries
        .filter { it.value is DownloadState.Queued || it.value is DownloadState.Running }
        .map { it.key }

/**
 * The badge of the stored offline package, not of the manifest it was fetched as.
 *
 * DASH is rewritten into the same `playlist.m3u8` + fMP4 package as HLS (see
 * [OfflineDash]), so calling that row "DASH" describes the origin rather than
 * the bytes on disk and contradicts what the app can actually open.
 */
internal fun offlinePackageBadge(dash: Boolean): String {
    @Suppress("UNUSED_PARAMETER")
    val sourceWasDash = dash
    return "HLS"
}

/** True when the id has a saved record whose file still exists. */
internal fun alreadyDownloaded(saved: Map<String, String>, id: String, exists: (String) -> Boolean): Boolean =
    saved[id]?.let(exists) == true

/**
 * Whether an explicit cleanup may remove the record it observed: the
 * uri and the full metadata are both still the observed ones, and the
 * file is still invalid at removal instant. Neither equality alone is
 * record identity — deterministic download names reuse the same path
 * for a fresh save, and a re-download reuses the original date-added
 * so its metadata can be identical — but a fresh file at that path
 * makes [stillInvalid] false, and a replacement elsewhere changes
 * the uri. See Downloads.forgetObserved.
 */
internal fun shouldPruneObservedRecord(
    observedUri: String,
    observedMeta: SavedSongMetadata?,
    currentUri: String?,
    currentMeta: SavedSongMetadata?,
    stillInvalid: Boolean,
): Boolean = stillInvalid && currentUri == observedUri && currentMeta == observedMeta

/**
 * True only when [uri] is the file already recorded for [videoId]. A file with
 * the same sanitised artist/title but no record for this id belongs to a
 * different recording until proven otherwise.
 */
internal fun isOwnedDownload(videoId: String, uri: String, saved: Map<String, String>): Boolean =
    saved[videoId] == uri

/**
 * True when some id other than [videoId] also records [uri] — deleting
 * [videoId]'s save must then keep the file for that other id. Covers
 * the deliberate music-video/catalogue alias and any same-name alias a
 * build from before download identity was enforced left behind.
 */
internal fun fileStillReferenced(videoId: String, uri: String, saved: Map<String, String>): Boolean =
    saved.any { (id, recorded) -> id != videoId && recorded == uri }

/**
 * Capture, mutate and persist the two download-record maps as one
 * atomic step under [lock].
 *
 * The transforms are applied to the live maps inside the lock and
 * [persist] is handed exactly the maps that resulted, still inside
 * the lock — so two finishes racing on different threads serialise
 * whole: neither transform reads a map the other is about to replace,
 * and no older snapshot can be persisted after a newer one. Split
 * out from [Downloads.record] so that guarantee is testable without
 * Android preferences.
 */
internal fun <S, M> applyRecordUpdate(
    lock: Any,
    saved: MutableStateFlow<Map<String, S>>,
    meta: MutableStateFlow<Map<String, M>>,
    savedUpdate: (Map<String, S>) -> Map<String, S>,
    metaUpdate: (Map<String, M>) -> Map<String, M>,
    persist: (Map<String, S>, Map<String, M>) -> Boolean,
): Boolean = synchronized(lock) {
    val savedMap = saved.updateAndGet(savedUpdate)
    val metaMap = meta.updateAndGet(metaUpdate)
    persist(savedMap, metaMap)
}

/**
 * One retry for a persist that reports failure: a transient disk
 * error should not orphan a finished file, and a second failure is
 * the caller's to surface rather than swallow.
 */
internal fun persistWithRetry(attempt: () -> Boolean): Boolean =
    attempt() || attempt()

/** One saved record exactly as observed: its uri and its metadata. */
internal data class ObservedSave(
    val uri: String,
    val meta: SavedSongMetadata?,
)

/** The outcome of a delete that claimed its record; see [claimRecordForDelete]. */
internal data class DeleteClaim(
    val uri: String,
    /** True when no other id still records [uri] after this claim. */
    val lastReference: Boolean,
    /** Meaningful only when [lastReference]: whether the bytes went. */
    val bytesDeleted: Boolean,
    /** Whether the final record state reached disk. */
    val persisted: Boolean,
    /**
     * True only when the record is gone (and, for a last reference,
     * the bytes with it). False means the exact record was restored
     * visible and retryable — the caller must not record a refusal
     * or eviction against a save that is still there.
     */
    val completed: Boolean,
)

/**
 * Claim the observed records for deletion, atomically under [lock].
 * Every entry of [observed] — id to (uri, metadata), all naming one
 * file — must still be exactly the live record, and [stillObserved]
 * (the file itself unchanged, for callers whose snapshot ages) must
 * still hold, judged inside the lock: a replacement remembered
 * since the caller looked is never forgotten, and its bytes are
 * never touched — the caller gets null, everything untouched, and
 * the new save stands. Uri+metadata equality alone is not identity
 * (deterministic names reuse the path, a re-download reuses the
 * date-added), which is what [stillObserved] is for.
 *
 * On a claim, removal of every observed id, persist and the
 * last-reference decision happen as one step, so parallel deletes
 * of aliases onto one file serialise: the first keeps the bytes
 * for the other, the second is last and deletes them — never both
 * keeping (orphan) and never both deleting. A new alias remembered
 * before the claim is in the map, so its file is kept too; with
 * [onlyIfLastReference] such a claim is refused whole instead,
 * for a caller (the storage cap) that gains nothing from removing
 * records whose bytes stay.
 *
 * [deleteBytes] runs inside the lock, only for a last-reference
 * claim: a remember racing the delete therefore cannot re-record
 * the claimed file between the claim and the unlink and then have
 * its bytes taken.
 *
 * Failure stays visible and retryable, never an invisible orphan:
 * if the removal will not persist, the bytes are not touched and
 * the exact records are restored; if the byte delete itself
 * fails, the exact records and metadata are restored under the
 * same lock and persisted again. Either way the claim reports
 * [DeleteClaim.completed] false and a retry delete can succeed.
 * Split out from [Downloads.deleteObserved] so the race outcomes
 * are testable without Android preferences or files.
 */
internal fun <M> claimRecordsForDelete(
    lock: Any,
    saved: MutableStateFlow<Map<String, String>>,
    meta: MutableStateFlow<Map<String, M>>,
    observed: Map<String, Pair<String, M?>>,
    persist: (Map<String, String>, Map<String, M>) -> Boolean,
    deleteBytes: (String) -> Boolean,
    onlyIfLastReference: Boolean = false,
    stillObserved: () -> Boolean = { true },
): DeleteClaim? = synchronized(lock) {
    if (observed.isEmpty()) return@synchronized null
    val uri = observed.values.first().first
    if (observed.values.any { it.first != uri }) return@synchronized null
    if (!stillObserved()) return@synchronized null
    if (observed.any { (id, record) ->
            saved.value[id] != record.first || meta.value[id] != record.second
        }
    ) {
        return@synchronized null
    }
    // Decided on the map removal would leave, before anything is
    // removed, so an only-if-last claim can refuse untouched.
    val lastReference = (saved.value - observed.keys).values.none { it == uri }
    if (onlyIfLastReference && !lastReference) return@synchronized null

    val savedMap = saved.updateAndGet { it - observed.keys }
    val metaMap = meta.updateAndGet { it - observed.keys }

    fun restore(): Boolean {
        val restoredSaved = saved.updateAndGet {
            it + observed.mapValues { (_, record) -> record.first }
        }
        val restoredMeta = meta.updateAndGet {
            (it - observed.keys) + observed.mapNotNull { (id, record) ->
                record.second?.let { observedMeta -> id to observedMeta }
            }
        }
        return persist(restoredSaved, restoredMeta)
    }

    if (!persist(savedMap, metaMap)) {
        // Removal ahead of disk with the bytes about to go would
        // resurrect a record naming a deleted file — or, read the
        // other way, lose the only visible handle on bytes that
        // stay. Restore and let the caller retry the whole delete.
        return@synchronized DeleteClaim(
            uri = uri,
            lastReference = lastReference,
            bytesDeleted = false,
            persisted = restore(),
            completed = false,
        )
    }
    if (!lastReference) {
        return@synchronized DeleteClaim(
            uri = uri,
            lastReference = false,
            bytesDeleted = false,
            persisted = true,
            completed = true,
        )
    }
    val bytesDeleted = deleteBytes(uri)
    if (bytesDeleted) {
        DeleteClaim(
            uri = uri,
            lastReference = true,
            bytesDeleted = true,
            persisted = true,
            completed = true,
        )
    } else {
        DeleteClaim(
            uri = uri,
            lastReference = true,
            bytesDeleted = false,
            persisted = restore(),
            completed = false,
        )
    }
}

/** [claimRecordsForDelete] for the one record [videoId] names. */
internal fun <M> claimRecordForDelete(
    lock: Any,
    saved: MutableStateFlow<Map<String, String>>,
    meta: MutableStateFlow<Map<String, M>>,
    videoId: String,
    observedUri: String,
    observedMeta: M?,
    persist: (Map<String, String>, Map<String, M>) -> Boolean,
    deleteBytes: (String) -> Boolean,
    onlyIfLastReference: Boolean = false,
    stillObserved: () -> Boolean = { true },
): DeleteClaim? = claimRecordsForDelete(
    lock, saved, meta,
    mapOf(videoId to (observedUri to observedMeta)),
    persist, deleteBytes, onlyIfLastReference, stillObserved,
)

internal fun Throwable.isOutOfSpace(): Boolean {
    var cause: Throwable? = this
    val seen = HashSet<Throwable>()
    while (cause != null && seen.add(cause)) {
        val message = cause.message?.lowercase(Locale.ROOT).orEmpty()
        if (message.contains("enospc") ||
            message.contains("no space left") ||
            message.contains("not enough space")
        ) {
            return true
        }
        cause = cause.cause
    }
    return false
}

/** What to tell the listener about [failure], or null when it is not a storage fault. */
internal fun storageFailureMessage(failure: Throwable): String? =
    if (failure.isOutOfSpace()) "Not enough free storage to finish this download" else null
