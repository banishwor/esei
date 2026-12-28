package com.music.bitchord.download

import android.content.Context
import android.net.Uri
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.LikeState
import com.music.bitchord.data.OfflinePlaylists
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.stats.ListeningStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The ceiling on Downloads, and what gives when it is reached.
 *
 * The listener picks the ceiling in Settings —
 * [AppSettings.downloadStorageCapGb] — and this is run after every download
 * lands (from [Downloads.run], the one door every save comes through) and
 * once at launch (from the application), because a library can be over the
 * line before any new save arrives: the cap was lowered, or a build without
 * the cap left more behind than the cap allows.
 *
 * While the encrypted saves total more than the ceiling, saves are removed
 * — file and record together, through [Downloads.delete] — starting with
 * the ones listened to least. Listening is [ListeningStats]' all-time total
 * per track, the same numbers Replay is drawn from; a save with no listening
 * record counts as none at all, which puts a bulk download nobody has played
 * since ahead of anything in rotation. Between saves heard equally little,
 * the older goes first.
 *
 * Four kinds of save are never removed here, whatever the total says:
 *
 *  - **Liked.** A save in the device's Liked playlist (its uri is in
 *    [OfflinePlaylists.liked] — the heart a downloaded track is given from
 *    its own page) or rated LIKE on the account this session
 *    ([LikeState.overrides]).
 *  - **Young.** A save that landed less than a week ago. This is also what
 *    keeps the save that has *just* landed — the one whose arrival set this
 *    running — out of its own reach, however large it is: a single track
 *    bigger than the ceiling is kept, and Downloads simply sits over the
 *    line until it ages.
 *  - **Playing.** The track(s) in the player now, playing or paused —
 *    [AutoSave.currentIdentity], published authoritatively by the
 *    actual restore, transitions and handoffs (both readers during a
 *    blend). Not [AutoSave.progress]: that is null for a >15-minute,
 *    Video-origin, local or paused track, and the save under the
 *    listener is protected whatever its eligibility. While identity
 *    is uncertain (launch, before the restored queue is published)
 *    eviction defers entirely: a LastPlayed guess can name the wrong
 *    track. Re-checked at delete time, not only in the snapshot.
 *  - **In flight.** A save whose track is queued or running again — a
 *    re-download of a track already saved, replacing its file.
 *
 * Liked and in-flight are re-read at delete time, per candidate, like
 * Playing: a save liked, or queued for re-download, while earlier
 * deletions were running is protected now, whatever the snapshot said.
 *
 * The snapshot also ages in identity, not only in protection: a
 * candidate replaced while earlier deletions ran is a different
 * save from the one judged eligible, however the guards read. So
 * eviction claims the exact records observed — uri, metadata and
 * the file's size and modified time — atomically through
 * [Downloads.deleteObserved], and a changed candidate is deferred
 * untouched for a later run to judge afresh. Bytes are counted
 * freed only when the claim actually deleted them: a refused or
 * failed delete, and an alias whose file another id still records,
 * free nothing and are never logged as removed.
 *
 * If only protected saves remain and the total is still over the ceiling,
 * this stops. The overage is the listener's to resolve by hand; removing a
 * save the listener has marked, or one still warm from landing, to satisfy
 * a number they set is the one outcome worse than being over it.
 *
 * Removal is quiet by design: no notification, no dialog. The Downloads
 * page's own total is drawn from the same records this edits, so the figure
 * there is simply right afterwards — and a save that has gone is one the
 * listener had not played, liked or recently asked for.
 */
object StorageCap {

    private const val TAG = "BitChord"

    /** A gigabyte as the phone counts storage: 1024 to the third. */
    private const val BYTES_PER_GB = 1024L * 1024L * 1024L

    /** A save younger than this, in seconds, is never removed. */
    private const val GRACE_SECONDS = 7L * 24L * 60L * 60L

    /**
     * One run at a time. Downloads land in parallel, and two runs reading
     * the same records and deleting against the same total would each count
     * the other's removals as still to come.
     */
    private val gate = Mutex()

    /** One file on disk: the exact records observed for it, and its facts. */
    private class Save(
        val uri: String,
        val records: Map<String, ObservedSave>,
        val bytes: Long,
        /** The file's last-modified when observed; part of its identity. */
        val modifiedMillis: Long,
        val listenedMs: Long,
        /** When the save landed, epoch seconds; null when nothing can date it. */
        val addedSeconds: Long?,
        val protected: Boolean,
    )

    suspend fun enforce(context: Context) = gate.withLock {
        withContext(Dispatchers.IO) { enforceLocked(context.applicationContext) }
    }

    private suspend fun enforceLocked(context: Context) {
        val capBytes = AppSettings.downloadStorageCapGb.value * BYTES_PER_GB
        var total = Downloads.savedStorageBytes()
        if (total <= capBytes) return
        // Identity uncertain: the restored queue has not been published
        // yet, so any guess could protect the wrong save and delete the
        // paused restored one. Defer; the service re-runs enforce after
        // publishing, and every later download enforces again.
        if (!AutoSave.currentIdentity.value.certain) {
            Log.d(TAG, "downloads are over the storage cap but current track is not known yet; deferring")
            return
        }

        val saves = snapshot(context)
        // Nothing removable, or nothing at all: the protected remainder is
        // the listener's to resolve, and saying so once in the log is the
        // whole of the ceremony.
        val candidates = saves.filter { !it.protected && it.bytes > 0 }
            .sortedWith(compareBy<Save> { it.listenedMs }.thenBy { it.addedSeconds ?: Long.MAX_VALUE })
        if (candidates.isEmpty()) {
            Log.d(TAG, "downloads are over the storage cap but every save is protected; leaving them")
            return
        }
        for (save in candidates) {
            if (total <= capBytes) break
            // The snapshot ages while deletions run: a track that became
            // current, was liked, or was queued for re-download since it
            // was taken is protected now, whatever the snapshot said.
            // Re-read all three per candidate, at delete time.
            // Over-protection only delays the cap.
            val identity = AutoSave.currentIdentity.value
            val protectedUris = identity.protectedIds
                .mapNotNull { Downloads.saved.value[it] }.toSet()
            if (!shouldEvict(
                    save.records.keys.toList(), save.uri, identity, protectedUris,
                    likedUris = OfflinePlaylists.liked.value,
                    likedIds = likedIdsNow(),
                    inFlightIds = inFlightIdsNow(),
                )
            ) continue
            // Claim the exact records the snapshot judged, all of
            // them at once: if any was replaced while earlier
            // deletions ran, or the file itself changed, or another
            // id now records the file so removing these would free
            // no bytes, the claim refuses untouched and this save
            // is deferred to a later run's fresh judgement.
            // Eviction is the cap's doing, not the listener's
            // refusal: auto-save discounts the banked total instead
            // of declining the track (see Downloads.deleteObserved).
            val claim = Downloads.deleteObserved(
                context, save.records, userInitiated = false, onlyIfLastReference = true,
            ) {
                val file = Uri.parse(save.uri).path?.let(::File)
                file != null && file.length() == save.bytes &&
                    file.lastModified() == save.modifiedMillis
            }
            val freed = freedBytes(save.bytes, claim)
            if (freed > 0) {
                total -= freed
                Log.d(TAG, "removed a save over the storage cap: ${save.uri} ($freed bytes)")
            } else {
                // Truthful status: nothing was freed, whatever the
                // snapshot promised. The total stands, later
                // candidates still get their turn, and the next run
                // re-judges this save from a fresh snapshot.
                Log.d(
                    TAG,
                    when {
                        claim == null ->
                            "kept a save over the storage cap: its record changed " +
                                "or another id records it: ${save.uri}"
                        !claim.completed ->
                            "kept a save over the storage cap: delete failed, " +
                                "record restored: ${save.uri}"
                        else ->
                            "kept a save over the storage cap: bytes not freed: ${save.uri}"
                    },
                )
            }
        }
    }

    /** Every encrypted save on disk, with the facts the order and guards are read from. */
    private suspend fun snapshot(context: Context): List<Save> {
        // Uri and metadata as one observation, so the records handed
        // back at delete time are the records judged here.
        val recorded = Downloads.savedRecordsSnapshot()
        val added = Downloads.savedAddedSeconds()
        val listening = listeningTotals()
        val likedUris = OfflinePlaylists.liked.value
        val likedIds = likedIdsNow()
        val inFlight = inFlightIdsNow()
        // The playing track under the id the queue knows it by, and the save
        // it resolves to: a music video and the catalogue track it was saved
        // as are two ids for one file, and either can be the one playing.
        val identity = AutoSave.currentIdentity.value
        // Read-only record lookup: alias uris, without the pruning
        // side effect a verified lookup would carry into a passive check.
        val protectedUris = identity.protectedIds
            .mapNotNull { Downloads.saved.value[it] }.toSet()
        val nowSeconds = System.currentTimeMillis() / 1_000

        return recorded.entries
            .filter { (_, record) -> isEncryptedSave(record.uri) }
            .groupBy({ it.value.uri }, { it.key to it.value })
            .mapNotNull { (uriString, entries) ->
                val ids = entries.map { it.first }
                val file = Uri.parse(uriString).path?.let(::File) ?: return@mapNotNull null
                // The youngest date any of the file's ids claims: the aliases
                // were written together and agree, and where they somehow
                // don't, the generous reading is the safe one.
                val addedSeconds = ids.mapNotNull { added[it] }.maxOrNull()
                Save(
                    uri = uriString,
                    records = entries.toMap(),
                    bytes = file.length(),
                    modifiedMillis = file.lastModified(),
                    listenedMs = ids.sumOf { listening[it] ?: 0L },
                    addedSeconds = addedSeconds,
                    protected =
                        uriString in likedUris ||
                            ids.any { it in likedIds } ||
                            ids.any { it in inFlight } ||
                            !identity.certain ||
                            ids.any { it in identity.protectedIds } ||
                            uriString in protectedUris ||
                            // Undated counts as protected rather than as
                            // ancient: nothing dates it, so nothing may
                            // pronounce it a week old.
                            addedSeconds == null ||
                            nowSeconds - addedSeconds < GRACE_SECONDS,
                )
            }
    }

    /** All-time listening per track id, across every month [ListeningStats] keeps. */
    private suspend fun listeningTotals(): Map<String, Long> {
        val buckets = runCatching { ListeningStats.exportAll() }.getOrDefault(emptyList())
        val totals = HashMap<String, Long>()
        buckets.forEach { bucket ->
            bucket.tracks.forEach { track -> totals[track.id] = (totals[track.id] ?: 0L) + track.ms }
        }
        return totals
    }

    /** Ids rated LIKE on the account this session, read fresh. */
    private fun likedIdsNow(): Set<String> = LikeState.overrides.value
        .filterValues { it == LikeStatus.LIKE }.keys

    /** Ids queued or running again (a re-download replacing the file), read fresh. */
    private fun inFlightIdsNow(): Set<String> = Downloads.active.value
        .filterValues { it is DownloadState.Queued || it is DownloadState.Running }.keys

    /**
     * May this save be evicted, given the facts *now*? Never while
     * identity is uncertain. The save is a current reader's when any id
     * matches — a music video and the catalogue track it was saved as
     * are two ids for one file, hence [protectedUris] beside the ids.
     * Liked (by uri or by id) and in-flight are judged on the values
     * passed in, which the delete loop re-reads per candidate: a save
     * liked or queued after the snapshot is spared.
     */
    internal fun shouldEvict(
        ids: List<String>,
        uri: String,
        identity: AutoSave.CurrentMediaIdentity,
        protectedUris: Set<String>,
        likedUris: Set<String> = emptySet(),
        likedIds: Set<String> = emptySet(),
        inFlightIds: Set<String> = emptySet(),
    ): Boolean = identity.certain &&
        ids.none { it in identity.protectedIds } &&
        uri !in protectedUris &&
        uri !in likedUris &&
        ids.none { it in likedIds } &&
        ids.none { it in inFlightIds }

    /**
     * Bytes an eviction claim actually freed: [bytes] only when the
     * claim completed as the file's last reference and the bytes
     * went with it. A refused claim (record changed, surviving
     * alias), a failed delete restored visible, and an alias-only
     * removal all free nothing, however large the snapshot said
     * the save was — the running total and the log must say so.
     */
    internal fun freedBytes(bytes: Long, claim: DeleteClaim?): Long =
        if (claim != null && claim.completed && claim.lastReference && claim.bytesDeleted) {
            bytes
        } else {
            0L
        }

    private fun isEncryptedSave(uriString: String): Boolean =
        EncryptedStore.isStorePath(runCatching { Uri.parse(uriString).path }.getOrNull())
}
