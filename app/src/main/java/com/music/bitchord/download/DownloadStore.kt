package com.music.bitchord.download

import android.content.Context
import android.net.Uri
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.model.Song
import android.os.StatFs
import java.io.File
import java.io.OutputStream
import java.util.Locale

/**
 * Where a downloaded track goes, and how it gets there.
 *
 * The destination is [EncryptedStore]: a directory inside the app's own
 * private storage, and every byte written through here is encrypted on its
 * way in. Nothing lands in the shared Music folder and nothing is registered
 * with the media store, so a download is playable only inside this app — the
 * setting that used to offer the Music folder ("export compatible
 * downloads") is gone, and with it the whole scoped-storage crossing this
 * class used to exist to make.
 *
 * The write itself keeps the discipline the shared folder imposed: bytes go
 * to a `.part` sibling beside the final name and are renamed on completion,
 * so a cancelled download is never a half-file something can find and play.
 *
 * Nothing writes tags into a download any more, either — an encrypted file
 * has no container for a tagger to rewrite. The record in
 * [Downloads] is where a download's title, artist and cover live, and it was
 * already the better source for all three.
 */
object DownloadStore {

    private const val TAG = "BitChord"

    /**
     * The subfolder of Music downloads *used* to land in, before they moved
     * to [EncryptedStore]. Nothing is written there any more; the name is
     * kept because the local library still looks in it — what an older build
     * left there is the listener's own files now, listed with the rest of
     * Local Music.
     */
    const val FOLDER = "BitChord"

    /**
     * Whether saving needs `WRITE_EXTERNAL_STORAGE` asked for at runtime.
     *
     * It did, once, below API 29, when a download could land in the shared
     * Music folder. Downloads are written to the app's own private storage
     * now (see [EncryptedStore]), which no Android version asks a permission
     * for. Kept, answering no, because callers still ask the question in
     * places where the honest answer used to be conditional.
     */
    fun needsLegacyPermission(): Boolean = false

    // ---- Naming -------------------------------------------------------------

    /**
     * What the file is called: `Artist - Title.ext`.
     *
     * Artist first because a Music folder is sorted by name and nothing
     * else — no tags to group by — so leading with the artist is the only thing
     * that puts an album back together in the listing.
     */
    fun fileNameFor(song: Song, extension: String): String {
        val artist = sanitise(song.artist)
        val title = sanitise(song.title)
        val stem = when {
            artist.isEmpty() -> title
            title.isEmpty() -> artist
            else -> "$artist - $title"
        }.ifEmpty { song.videoId }
        return "${stem.take(MAX_STEM_CHARS).trimEnd()}.$extension"
    }

    /**
     * Everything a FAT32 volume, the media store or a shell would each object
     * to for its own reasons, plus the whitespace that survives them.
     */
    private fun sanitise(raw: String): String = raw
        .replace(ILLEGAL, " ")
        .replace(WHITESPACE, " ")
        .trim()
        .trim('.')

    private val ILLEGAL = Regex("""[\\/:*?"<>|\x00-\x1F]""")
    private val WHITESPACE = Regex("""\s+""")

    /** Long enough for anything real, short of the 255-byte filename ceiling. */
    private const val MAX_STEM_CHARS = 120

    /** What a file of some codec is called and what the store is told it is. */
    class Storable(val extension: String, val mimeType: String)

    /**
     * How to file a track of [codec], or null if it can't be filed.
     *
     * Only asked of manifests now, whose segments [ManifestFile] joins into one
     * of these — the closed list of containers the assembler can produce. A
     * plain file is named for what its opening bytes are — see
     * [Downloader.Container] — because a codec label alone can't tell raw ADTS
     * from AAC-in-MP4, and this table used to send every addon `aac` and `mp3`
     * to YouTube for want of an entry.
     *
     * Kept as a table rather than derived from the codec string because two of
     * these are not the identity mapping they look like. WAV's registered type
     * is `audio/x-wav` on Android, and ALAC ships inside an MP4 container, so an
     * ALAC file is an `.m4a` as far as both the store and [Mp4Tagger] are
     * concerned — the tagger works on the box tree and never asks what the
     * samples inside are.
     */
    fun storable(codec: String?): Storable? = when (codec?.lowercase(Locale.ROOT)?.trim()) {
        "flac", "x-flac" -> Storable("flac", "audio/flac")
        "wav", "x-wav", "wave" -> Storable("wav", "audio/x-wav")
        "alac", "m4a", "mp4", "eac3-joc", "ec3-joc", "dolby-atmos" -> Storable("m4a", "audio/mp4")
        else -> null
    }

    // ---- Lookup -------------------------------------------------------------

    /**
     * The uri of a file already saved under this name, or null.
     *
     * Worth asking before every download: a user who taps download twice
     * should be told they already have the track, not handed a second copy.
     */
    fun existing(context: Context, name: String): Uri? =
        privateFile(context, name).takeIf { it.exists() }?.let(Uri::fromFile)

    /**
     * Whether [uri] still names a file that is there.
     *
     * The record of what has been downloaded is kept by this app, but the files
     * are not this app's to keep: they sit in a folder built for the user to
     * manage, and one deleted from a file manager leaves the record behind
     * claiming a download that no longer exists. Cheap to ask, and the answer
     * is what stops the menu offering to delete nothing.
     */
    fun exists(context: Context, uri: Uri): Boolean = runCatching {
        if (uri.scheme == "file") return uri.path?.let { File(it).exists() } == true
        context.contentResolver.openFileDescriptor(uri, "r")?.use { true } == true
    }.getOrDefault(false)

    fun delete(context: Context, uri: Uri): Boolean = runCatching {
        if (uri.scheme == "file") {
            uri.path?.let { path ->
                val file = File(path)
                if (file.name == "playlist.m3u8" && file.parentFile?.parentFile?.name == "offline-hls") {
                    file.parentFile?.deleteRecursively() == true
                } else file.delete()
            } == true
        } else {
            context.contentResolver.delete(uri, null, null) > 0
        }
    }.onFailure { Log.w(TAG, "could not delete $uri: ${it.message}") }.getOrDefault(false)

    // ---- Writing ------------------------------------------------------------

    /**
     * A destination that exists but is not yet a finished file.
     *
     * Every path out of here is either [commit] or [abort]; there is no third
     * option, because the thing being protected against is a partial file
     * surviving a failure and looking like a whole one.
     */
    class Pending internal constructor(
        val uri: Uri,
        val name: String,
        /** The `.part` file being written, beside its final name. */
        private val part: File,
        /** What [part] is renamed to by [commit]. */
        private val target: File,
    ) {
        /**
         * The stream the download's bytes are written to — which is
         * [EncryptedStore]'s, so what reaches the disk is ciphertext from the
         * first byte on (see the store for the format). Closing it seals the
         * last chunk and writes the true length into the header; a stream
         * abandoned unclosed leaves a file that reads as empty.
         */
        fun openStream(): OutputStream = EncryptedStore.encryptingStream(part)

        /**
         * Set by [reserveAndBegin]: frees this destination's name claim.
         * Released exactly once, by whichever of [commit]/[abort] ends the
         * download — after commit the finished file itself keeps the name
         * taken, and after abort the name is honestly free again.
         */
        internal var releaseReservation: (() -> Unit)? = null
        private var reservationReleased = false

        private fun releaseOnce() {
            if (reservationReleased) return
            reservationReleased = true
            releaseReservation?.invoke()
            releaseReservation = null
        }

        /** @return the uri the finished file can be reached at. */
        fun commit(): Uri {
            try {
                if (!part.renameTo(target)) error("Could not finish writing $name")
                // No media scan, deliberately: the file is in private storage and
                // encrypted. Nothing outside this app may index it, list it or
                // play it — that is the point of where it lives.
                return Uri.fromFile(target)
            } finally {
                releaseOnce()
            }
        }

        fun abort() {
            try {
                part.delete()
            } finally {
                releaseOnce()
            }
        }
    }

    /**
     * Reserve [name] in the encrypted store and return somewhere to write it.
     *
     * @throws IllegalStateException if the folder can't be made — a failure
     *   worth surfacing, since it means the download cannot start rather than
     *   that it might not finish.
     */
    fun begin(context: Context, name: String, mimeType: String): Pending {
        requireFreeSpace(StatFs(freeSpacePath(context)).availableBytes, MIN_FREE_BYTES)
        val target = privateFile(context, name)
        val folder = target.parentFile ?: error("No download folder")
        if (!folder.exists() && !folder.mkdirs()) error("Could not create ${folder.path}")
        // A `.part` unique to this download, never a shared sibling two
        // same-name downloads both write (and the second one's begin()
        // deletes out from under the first). The token makes the partial
        // file private to this transfer even if name allocation is ever
        // bypassed; commit renames it onto the reserved final name.
        val part = File(folder, partFileName(name, java.util.UUID.randomUUID().toString()))
        return Pending(Uri.fromFile(target), name, part = part, target = target)
    }

    /** Destination names claimed by downloads still in flight. */
    private val nameReservations = DownloadNameReservations()

    /**
     * Claim a destination for [baseName] and begin writing it, atomically.
     *
     * A file name is artist/title only, so two different recordings can
     * sanitise to the same one. The first claim gets the plain name; a
     * same-name download that arrives while that file exists — or while
     * it is still being written — gets `Name (2).ext`, `(3)`, and so on,
     * never the other recording's file and never its `.part`. Choosing
     * and reserving happen under one lock, so parallel workers cannot
     * both see "free" and pick the same name. The claim is released by
     * [Pending.commit]/[Pending.abort].
     */
    fun reserveAndBegin(context: Context, baseName: String, mimeType: String): Pending {
        val candidate = nameReservations.reserve(baseName) { existing(context, it) != null }
        return try {
            begin(context, candidate, mimeType).also { pending ->
                pending.releaseReservation = { nameReservations.release(candidate) }
            }
        } catch (t: Throwable) {
            nameReservations.release(candidate)
            throw t
        }
    }

    private fun privateFile(context: Context, name: String) =
        EncryptedStore.fileFor(context, name)

    /** Name allocation that never overwrites an unrelated recording. */
    internal fun nextAvailableName(name: String, taken: (String) -> Boolean): String {
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        var suffix = 2
        while (true) {
            val candidate = "$stem ($suffix)$extension"
            if (!taken(candidate)) return candidate
            suffix++
        }
    }

    /** Free space required before starting a new download. */
    private const val MIN_FREE_BYTES = 64L * 1024 * 1024

    class InsufficientSpaceException(message: String) : IllegalStateException(message)

    /** Distinct from a network failure: a full device must say so. */
    internal fun requireFreeSpace(availableBytes: Long, minimumBytes: Long) {
        if (availableBytes < minimumBytes) {
            throw InsufficientSpaceException(
                "Not enough free storage — ${minimumBytes / (1024 * 1024)} MB is required before downloading",
            )
        }
    }

    /**
     * Extra room a transfer must leave beside the bytes it still has to write.
     *
     * Tagging rewrites the finished file with the cover and lyrics embedded, so
     * the last thing a download does needs somewhere to put a second copy of
     * itself. Eight megabytes covers a full-size cover and a long lyric sheet;
     * anything larger would start refusing downloads that would in fact have
     * finished.
     */
    internal const val TRANSFER_HEADROOM_BYTES = 8L * 1024 * 1024

    /**
     * Whether a transfer with [remainingBytes] still to write fits in
     * [availableBytes].
     *
     * A null or negative remainder means the length is not known — a chunked
     * response, or a manifest being fetched segment by segment — and only the
     * headroom is required. That is deliberately the conservative choice in the
     * other direction: refusing a download because of a guess is worse than
     * letting it run and failing at ENOSPC, which [Downloads] now reports as a
     * storage fault rather than a network one.
     */
    internal fun transferFits(availableBytes: Long, remainingBytes: Long?): Boolean {
        val remaining = (remainingBytes ?: 0L).coerceAtLeast(0L)
        return availableBytes >= remaining + TRANSFER_HEADROOM_BYTES
    }

    /** Free space on the volume downloads are written to — always the private dir in Esei. */
    fun availableBytes(context: Context): Long = StatFs(freeSpacePath(context)).availableBytes

    /**
     * Fail a transfer that cannot finish, before it writes the bytes it would
     * have to throw away.
     *
     * The check at [begin] is a snapshot taken before the first byte; a queue of
     * four lossless albums can fill the device long before the last one starts.
     * This is the same question asked again mid-flight, which is the only way a
     * download that is *already* doomed stops early enough to say why.
     */
    fun requireTransferSpace(context: Context, remainingBytes: Long?) {
        val available = availableBytes(context)
        if (transferFits(available, remainingBytes)) return
        val needed = ((remainingBytes ?: 0L).coerceAtLeast(0L) + TRANSFER_HEADROOM_BYTES) / (1024 * 1024)
        throw InsufficientSpaceException(
            "Not enough free storage to finish this download — $needed MB still to write",
        )
    }

    private fun packageRoot(context: Context): File = File(context.filesDir, "offline-hls")

    /**
     * A package directory younger than this is assumed to be a download that is
     * still running.
     *
     * The only way a package directory exists without a record pointing at it is
     * that its download has not finished yet — [Downloads.remember] is what
     * writes the record, and it runs after the bytes. A day is far longer than
     * any download takes and far shorter than a user would notice storage
     * disappearing, so it separates "in flight" from "abandoned" without asking
     * anything that can rage.
     */
    internal const val ORPHAN_MIN_AGE_MS = 24L * 60 * 60 * 1000L

    /**
     * Package directories that no record points at and that are too old to be a
     * download in progress.
     *
     * Both conditions are necessary. Referenced-only would never delete anything,
     * which is the state this finding describes; age-only would delete the
     * package a download is currently filling. Takes the directory listing and
     * the clock rather than reading them so the rule can be tested on a folder
     * it built itself.
     */
    internal fun orphanedPackages(
        root: File,
        referenced: Set<String>,
        nowMillis: Long,
        minAgeMillis: Long = ORPHAN_MIN_AGE_MS,
    ): List<File> {
        val entries = root.listFiles() ?: return emptyList()
        return entries.filter { entry ->
            entry.isDirectory &&
                entry.name !in referenced &&
                nowMillis - entry.lastModified() >= minAgeMillis
        }
    }

    /**
     * Delete [packages] and everything inside them.
     *
     * Separate from the sweep so the rule and the deleting can be tested without
     * a `Context`, and so nothing here needs a logger: this is called with
     * directories a test built itself.
     *
     * @return how many directories were removed.
     */
    internal fun removePackages(packages: List<File>): Int =
        packages.count { it.deleteRecursively() }

    /**
     * Remove the packages [orphanedPackages] names, and everything inside them.
     *
     * Covers the sidecars as well as the audio: a package holds `playlist.m3u8`,
     * its segments, `lyrics.lrc` and `cover.jpg`, so reclaiming the directory is
     * what reclaims the artwork too — including the covers that belong to a
     * package whose record was lost.
     *
     * @return how many directories were removed.
     */
    fun reclaimOrphanedPackages(
        context: Context,
        referenced: Set<String>,
        nowMillis: Long = System.currentTimeMillis(),
        minAgeMillis: Long = ORPHAN_MIN_AGE_MS,
    ): Int {
        val orphans = orphanedPackages(packageRoot(context), referenced, nowMillis, minAgeMillis)
        val removed = removePackages(orphans)
        if (removed > 0) Log.d(TAG, "reclaimed $removed orphaned offline packages")
        return removed
    }

    private fun freeSpacePath(context: Context): String = context.filesDir.path
}

/**
 * The plain [baseName] when it is free, else the first `Name (n).ext`
 * that is — [taken] answering for both finished files and names other
 * in-flight downloads have claimed.
 */
internal fun allocateDownloadName(baseName: String, taken: (String) -> Boolean): String =
    if (!taken(baseName)) baseName else DownloadStore.nextAvailableName(baseName, taken)

/**
 * In-flight destination-name claims, so choosing a name and holding it
 * are one atomic step.
 *
 * Without the claim, two parallel downloads of different recordings
 * that sanitise to one artist/title name both see no file yet, both
 * write the same `.part`, and one commit overwrites the other — after
 * which both records point at one file and deleting either deletes
 * both. A claim is held from allocation until commit/abort; after
 * commit the finished file keeps the name taken on disk.
 */
internal class DownloadNameReservations {
    private val lock = Any()
    private val reserved = HashSet<String>()

    fun reserve(baseName: String, taken: (String) -> Boolean): String = synchronized(lock) {
        val candidate = allocateDownloadName(baseName) { it in reserved || taken(it) }
        reserved += candidate
        candidate
    }

    fun release(name: String) {
        synchronized(lock) { reserved.remove(name) }
    }
}

/** A `.part` name private to one transfer of [name]; see [DownloadStore.begin]. */
internal fun partFileName(name: String, uniqueToken: String): String = ".$name-$uniqueToken.part"
