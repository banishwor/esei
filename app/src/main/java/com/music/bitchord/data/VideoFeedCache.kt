package com.music.bitchord.data

import android.content.Context
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.ShelfLayout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * Disk cache for Video feed shelves (Bani, 29 Dec 2026):
 * first press used to wait for all 65 channel uploads plus extras
 * and subscriptions and show nothing for 3-4s. Now cached public
 * and subscriptions shelves stand instantly from disk and refresh
 * quietly behind it, shelves swapping in as each fresh one lands.
 *
 * Metadata guard: shelves are stored without deduping across
 * kinds. Display dedupe is separate, so a public card hidden
 * behind a Recent or subscriptions copy remains in its own
 * shelf when that copy clears or leaves; only repeats inside
 * one shelf collapse.
 *
 * Privacy guard: most-searched and listen-again shelves are
 * derived from search/listening history, so they are never
 * persisted here and are discarded when an older cache file is
 * read. The caller derives them only from the current local
 * records on every launch; clearing or removing history can
 * therefore never be undone by this cache, including on the
 * first frame or after a failed refresh.
 *
 * Identity guard: the subscriptions shelf belongs to whoever was
 * signed in when the feed was cached. The cache stores only a
 * SHA-256 hash of that identity (never the identity itself), and
 * [decode] drops the subscriptions shelf unless the identity
 * asking now hashes to the same value — a previous listener's
 * subscriptions can never show after a switch or sign-out. The
 * public default shelves stand for anyone.
 *
 * The file lives in cacheDir: it is a cache, excluded from backup,
 * and losing it only costs one slow first press. Writes are
 * atomic (temp file + rename) and reads validate strictly — a
 * corrupt or oversized file is ignored whole, never partially
 * applied. Shelf titles are not stored; the caller re-titles by
 * kind in the current language.
 */
object VideoFeedCache {

    @Serializable
    private data class CachedItem(
        val videoId: String,
        val title: String,
        val subtitle: String,
        val thumbnailUrl: String? = null,
        val durationText: String? = null,
        val viewCountText: String? = null,
        val publishedText: String? = null,
    )

    @Serializable
    private data class CachedShelf(
        val kind: String,
        val items: List<CachedItem>,
    )

    @Serializable
    private data class CachedFeed(
        val version: Int,
        val savedAtMs: Long,
        val identityHash: String? = null,
        val shelves: List<CachedShelf>,
    )

    private val json = Json { ignoreUnknownKeys = false }
    private val lock = Any()

    /** The cached feed visible to [identity], or empty when none stands. */
    fun load(context: Context, identity: String?): List<VideoFeed.KindedShelf> =
        loadFromFile(file(context), identity)

    internal fun loadFromFile(
        file: File,
        identity: String?,
    ): List<VideoFeed.KindedShelf> {
        val text = synchronized(lock) {
            runCatching {
                if (!file.isFile || file.length() > MAX_FILE_BYTES) null
                else file.readText()
            }.getOrNull()
        } ?: return emptyList()
        return decode(text, identity)
    }

    /**
     * Replaces the cached feed with the cacheable shelves in
     * [shelves] for [identity]. Best-effort. When nothing cacheable
     * stands, the old file is deleted rather than left behind:
     * an authoritative-empty subscriptions answer must invalidate
     * the previous snapshot even if the replacement feed is empty
     * or personal-only.
     */
    fun save(
        context: Context,
        identity: String?,
        shelves: List<VideoFeed.KindedShelf>,
        nowMs: Long = System.currentTimeMillis(),
    ) = saveToFile(file(context), identity, shelves, nowMs)

    internal fun saveToFile(
        file: File,
        identity: String?,
        shelves: List<VideoFeed.KindedShelf>,
        nowMs: Long,
    ) {
        val text = encode(identity, shelves, nowMs)
        synchronized(lock) {
            runCatching {
                if (text == null) {
                    file.delete()
                    File(file.parentFile, "$FILE_NAME.tmp").delete()
                    return@runCatching
                }
                val tmp = File(file.parentFile, "$FILE_NAME.tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(file)) {
                    file.delete()
                    if (!tmp.renameTo(file)) tmp.delete()
                }
            }
        }
    }

    /**
     * Pure encode; null when nothing cacheable stands.
     * History-derived personal shelves are never persisted.
     */
    fun encode(
        identity: String?,
        shelves: List<VideoFeed.KindedShelf>,
        nowMs: Long,
    ): String? {
        val cached = shelves
            .filter { it.kind !in HISTORY_DERIVED_KINDS }
            .mapNotNull { kinded ->
                val items = kinded.shelf.items.mapNotNull { item ->
                    val videoId = item.videoId?.takeIf { isCacheableId(it) }
                        ?: return@mapNotNull null
                    CachedItem(
                        videoId = videoId,
                        title = item.title.take(MAX_TEXT_CHARS),
                        subtitle = item.subtitle.take(MAX_TEXT_CHARS),
                        thumbnailUrl = item.thumbnailUrl
                            ?.takeIf { it.startsWith("https://") && it.length <= MAX_URL_CHARS },
                        durationText = item.durationText?.take(MAX_STAT_CHARS),
                        viewCountText = item.viewCountText?.take(MAX_STAT_CHARS),
                        publishedText = item.publishedText?.take(MAX_STAT_CHARS),
                    )
                }.distinctBy { it.videoId }.take(MAX_ITEMS_PER_SHELF)
                if (items.isEmpty()) null
                else CachedShelf(kinded.kind.name, items)
            }
        if (cached.isEmpty()) return null
        return json.encodeToString(
            CachedFeed.serializer(),
            CachedFeed(
                version = VERSION,
                savedAtMs = nowMs,
                identityHash = identity?.let(::identityHash),
                shelves = cached,
            ),
        )
    }

    /**
     * Pure decode + privacy/identity guards. History-derived
     * shelves in an older cache file are discarded before any
     * card is read or deduped. Anything else malformed — wrong
     * version, unknown/duplicate retained kind, oversized or
     * uncacheable rows — rejects the whole file. The
     * subscriptions shelf stands only for the exact identity it
     * was cached under.
     */
    fun decode(text: String, identity: String?): List<VideoFeed.KindedShelf> {
        if (text.length > MAX_FILE_BYTES) return emptyList()
        val feed = runCatching {
            json.decodeFromString(CachedFeed.serializer(), text)
        }.getOrNull() ?: return emptyList()
        if (feed.version != VERSION || feed.savedAtMs <= 0L) return emptyList()
        if (feed.shelves.isEmpty() || feed.shelves.size > VideoFeed.ShelfKind.entries.size) {
            return emptyList()
        }
        val kinds = feed.shelves.map { shelf ->
            VideoFeed.ShelfKind.entries.firstOrNull { it.name == shelf.kind }
                ?: return emptyList()
        }
        // Older builds persisted personal shelves. Discard them
        // before validation/dedupe so cleared history cannot
        // appear on the first frame or suppress a public card
        // with the same video id.
        val retained = kinds.zip(feed.shelves)
            .filter { (kind, _) -> kind !in HISTORY_DERIVED_KINDS }
        if (retained.isEmpty()) return emptyList()
        if (retained.map { it.first }.distinct().size != retained.size) {
            return emptyList()
        }
        val subscriptionsVisible = identity != null &&
            feed.identityHash != null &&
            feed.identityHash == identityHash(identity)
        val out = mutableListOf<VideoFeed.KindedShelf>()
        for ((kind, shelf) in retained.sortedBy { it.first.ordinal }) {
            if (kind == VideoFeed.ShelfKind.SUBSCRIPTIONS && !subscriptionsVisible) {
                continue
            }
            if (shelf.items.isEmpty() || shelf.items.size > MAX_ITEMS_PER_SHELF) {
                return emptyList()
            }
            // Dedupe inside this shelf only. The same upload may
            // legitimately stand in another kind's shelf; display
            // merge decides which copy shows today without
            // destroying the other shelf's metadata.
            val seen = HashSet<String>()
            val items = shelf.items.mapNotNull { item ->
                if (!isCacheableId(item.videoId) ||
                    item.title.isBlank() || item.title.length > MAX_TEXT_CHARS ||
                    item.subtitle.length > MAX_TEXT_CHARS ||
                    (item.thumbnailUrl != null &&
                        (!item.thumbnailUrl.startsWith("https://") ||
                            item.thumbnailUrl.length > MAX_URL_CHARS)) ||
                    listOf(item.durationText, item.viewCountText, item.publishedText)
                        .any { it != null && it.length > MAX_STAT_CHARS }
                ) {
                    return emptyList()
                }
                if (!seen.add(item.videoId)) return@mapNotNull null
                ShelfItem(
                    title = item.title,
                    subtitle = item.subtitle,
                    thumbnailUrl = item.thumbnailUrl,
                    videoId = item.videoId,
                    browseId = null,
                    isVideo = true,
                    durationText = item.durationText,
                    viewCountText = item.viewCountText,
                    publishedText = item.publishedText,
                )
            }
            if (items.isNotEmpty()) {
                out += VideoFeed.KindedShelf(
                    kind,
                    HomeShelf(title = "", items = items, layout = ShelfLayout.VIDEO),
                )
            }
        }
        return out
    }

    /** SHA-256 hex of an identity; the raw identity is never stored. */
    fun identityHash(identity: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun isCacheableId(videoId: String): Boolean =
        videoId.isNotBlank() && videoId.length <= MAX_ID_CHARS &&
            "://" !in videoId && videoId.none { it.isWhitespace() }

    private fun file(context: Context) = File(context.cacheDir, FILE_NAME)

    private val HISTORY_DERIVED_KINDS = setOf(
        VideoFeed.ShelfKind.MOST_SEARCHED,
        VideoFeed.ShelfKind.RECENT,
    )

    private const val FILE_NAME = "video_feed_cache.json"
    private const val VERSION = 1
    private const val MAX_FILE_BYTES = 1024 * 1024
    private const val MAX_ITEMS_PER_SHELF = 20
    private const val MAX_ID_CHARS = 64
    private const val MAX_TEXT_CHARS = 300
    private const val MAX_URL_CHARS = 2048
    private const val MAX_STAT_CHARS = 64
}
