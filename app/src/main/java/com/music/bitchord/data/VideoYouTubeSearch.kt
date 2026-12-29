package com.music.bitchord.data

import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Plain youtube.com search for the Video tab only.
 *
 * Bani's rule: the Video tab is full YouTube, everything else is
 * YouTube Music. The tab's search used to ride the YT Music Videos
 * filter, which buries or misses non-music uploads; this asks
 * youtube.com's own search as the WEB client instead (see
 * [Innertube.webSearch], the same anonymous pattern as `webNext` —
 * no cookie, so nothing lands in the account's search history, and
 * the caller records nothing locally either).
 *
 * Modular by construction: this file plus one hook in
 * `MainViewModel.searchVideos` is the whole slice. Main Search,
 * Home, Library and Explore keep asking YT Music and never touch
 * this. The Manipuri shelf's search extras ride [search] too, so
 * no Video surface searches Music.
 */
object VideoYouTubeSearch {

    /**
     * One page of plain-YouTube results for [query], already kept
     * to playable video rows by [parse]. A failure is a [Result]
     * failure, like the music repository's, so the search page can
     * say so; shelf callers take `getOrDefault(emptyList())`.
     */
    suspend fun search(query: String): Result<List<Song>> =
        try {
            Result.success(parse(Innertube.webSearch(query)))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Result.failure(failure)
        }

    /**
     * Each named channel's newest uploads, one list per channel
     * in the order asked — the channel-seeded default shelves'
     * source. Asked of plain youtube.com ([Innertube.webBrowse]
     * on the channel's uploads playlist, `VLUU…`), never YT
     * Music: guest Music browse of that playlist answers empty
     * (see [Innertube.webBrowse]), so the Music route left the
     * channel-only Hindi/English shelves missing signed-out
     * while Manipuri stood on its search extras alone. A
     * channel that fails contributes an empty list in its
     * place; concurrency is bounded so three shelves never ask
     * ~65 pages at once.
     */
    suspend fun channelUploads(
        channelIds: List<String>,
        onProgress: ((landed: Int, total: Int, uploads: List<List<Song>>) -> Unit)? = null,
    ): List<List<Song>> = coroutineScope {
        val ids = channelIds
            .filter { CHANNEL_ID.matches(it) }
            .distinct()
            .take(MAX_CHANNEL_UPLOADS)
        // Progressive snapshots for the first shelf a reader waits
        // on (Manipuri): slots stay in asked order, pending
        // channels read as empty, and each landing publishes a
        // snapshot so the shelf can stand before every channel
        // answers. The mutex serialises snapshot + callback, so
        // an older snapshot can never land after a newer one.
        val slots = arrayOfNulls<List<Song>>(ids.size)
        var landed = 0
        val progressLock = Mutex()
        ids.mapIndexed { index, channelId ->
            async {
                val uploads = uploadsGate.withPermit {
                    try {
                        parseUploads(
                            Innertube.webBrowse("VLUU" + channelId.drop(2)),
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Throwable) {
                        emptyList()
                    }
                }
                if (onProgress != null) {
                    progressLock.withLock {
                        slots[index] = uploads
                        landed++
                        runCatching {
                            onProgress(
                                landed,
                                ids.size,
                                slots.map { it ?: emptyList() },
                            )
                        }
                    }
                }
                uploads
            }
        }.awaitAll()
    }

    /** Channels one [channelUploads] ask reads; bounds the fan-out. */
    private const val MAX_CHANNEL_UPLOADS = 40

    /** Uploads pages in flight at once, across every shelf. */
    private val uploadsGate = Semaphore(6)

    /** A YouTube channel id, exactly: `UC` plus 22 id characters. */
    private val CHANNEL_ID = Regex("UC[A-Za-z0-9_-]{22}")

    /**
     * A whole metadata part stating a view count, e.g. `456K
     * views` or `No views` — never a substring, so a part that
     * merely contains "view" (a channel name, say) cannot pass.
     */
    private val VIEW_COUNT = Regex("""(?i)^(no|\d[\d.,]*\s*[kmb]?)\s+views?$""")

    /** A whole metadata part stating an age, e.g. `2 weeks ago`. */
    private val PUBLISHED_AGE = Regex(
        """(?i)^((streamed(\s+live)?|premiered)\s+)?\d+\s+""" +
            """(seconds?|minutes?|hours?|days?|weeks?|months?|years?)\s+ago$""",
    )

    /**
     * The one part matching [shape], or null when none does or
     * several disagree — an ambiguous stat stays hidden rather
     * than guessed.
     */
    private fun List<String>.singleStat(shape: Regex): String? =
        map { it.trim() }.filter { shape.matches(it) }.distinct().singleOrNull()

    /**
     * `lockupViewModel` rows out of a youtube.com uploads-playlist
     * browse answer, in answer order, repeats keeping their first
     * copy. Same guards as [parse]: stated duration over a
     * minute, or the row drops.
     */
    fun parseUploads(root: JsonObject): List<Song> {
        val rows = mutableListOf<Song>()
        collectLockups(root, rows)
        return rows.distinctBy { it.videoId }
    }

    private fun collectLockups(element: JsonElement, out: MutableList<Song>) {
        when (element) {
            is JsonObject -> {
                element["lockupViewModel"]?.let { renderer ->
                    (renderer as? JsonObject)?.let { lockupRow(it)?.let(out::add) }
                }
                element.values.forEach { collectLockups(it, out) }
            }
            is JsonArray -> element.forEach { collectLockups(it, out) }
            else -> Unit
        }
    }

    private fun lockupRow(renderer: JsonObject): Song? {
        if (renderer.text("contentType") != "LOCKUP_CONTENT_TYPE_VIDEO") return null
        val videoId = renderer.text("contentId")?.takeIf { it.isNotBlank() } ?: return null
        val metadata = (renderer["metadata"] as? JsonObject)
            ?.get("lockupMetadataViewModel") as? JsonObject ?: return null
        val title = (metadata["title"] as? JsonObject)?.text("content")
            ?.takeIf { it.isNotBlank() } ?: return null
        // The duration badge on the thumbnail; no stated length
        // drops, exactly as a search row's missing lengthText.
        val durationText = renderer.lockupDuration() ?: return null
        val seconds = durationSeconds(durationText) ?: return null
        if (seconds <= 60) return null
        val channel = metadata.lockupChannel()
        // Channel identity is not a display stat: its part leaves
        // the pool before views/age are picked, so a channel named
        // e.g. "Interview Studio" or "Chicago Studio" can never
        // stand in for the count or the age it merely contains
        // as a substring.
        val parts = metadata.lockupMetadataParts()
            .let { all ->
                if (all.firstOrNull() == channel?.first) all.drop(1) else all
            }
        return Song(
            videoId = videoId,
            title = title,
            artist = channel?.first.orEmpty(),
            thumbnailUrl = renderer.lockupThumbnailUrl(),
            durationText = durationText,
            artistId = channel?.second,
            artists = channel?.let { listOf(ArtistRef(it.first, it.second)) }.orEmpty(),
            isVideo = true,
            viewCountText = parts.singleStat(VIEW_COUNT),
            publishedText = parts.singleStat(PUBLISHED_AGE),
        )
    }

    /** First duration-shaped thumbnail badge text, e.g. `3:52`. */
    private fun JsonObject.lockupDuration(): String? {
        val overlays = ((this["contentImage"] as? JsonObject)
            ?.get("thumbnailViewModel") as? JsonObject)
            ?.get("overlays") as? JsonArray ?: return null
        for (overlay in overlays) {
            val badges = ((overlay as? JsonObject)
                ?.get("thumbnailBottomOverlayViewModel") as? JsonObject)
                ?.get("badges") as? JsonArray ?: continue
            for (badge in badges) {
                val text = ((badge as? JsonObject)
                    ?.get("thumbnailBadgeViewModel") as? JsonObject)
                    ?.text("text") ?: continue
                if (durationSeconds(text) != null) return text
            }
        }
        return null
    }

    /** Channel name and browse id from the first metadata row. */
    private fun JsonObject.lockupChannel(): Pair<String, String?>? {
        val rows = ((this["metadata"] as? JsonObject)
            ?.get("contentMetadataViewModel") as? JsonObject)
            ?.get("metadataRows") as? JsonArray ?: return null
        for (row in rows) {
            val parts = (row as? JsonObject)?.get("metadataParts") as? JsonArray
                ?: continue
            for (part in parts) {
                val text = (part as? JsonObject)?.get("text") as? JsonObject
                    ?: continue
                val name = text.text("content")?.takeIf { it.isNotBlank() }
                    ?: continue
                val runs = text["commandRuns"] as? JsonArray
                val browseId = runs?.firstNotNullOfOrNull { run ->
                    ((run as? JsonObject)?.get("onTap") as? JsonObject)
                        ?.get("innertubeCommand")?.let { it as? JsonObject }
                        ?.get("browseEndpoint")?.let { it as? JsonObject }
                        ?.text("browseId")
                }
                return name to browseId
            }
        }
        return null
    }

    /** Every metadata part's text, in row order (channel, views, age…). */
    private fun JsonObject.lockupMetadataParts(): List<String> {
        val rows = ((this["metadata"] as? JsonObject)
            ?.get("contentMetadataViewModel") as? JsonObject)
            ?.get("metadataRows") as? JsonArray ?: return emptyList()
        return rows.flatMap { row ->
            ((row as? JsonObject)?.get("metadataParts") as? JsonArray)
                .orEmpty()
                .mapNotNull { part ->
                    ((part as? JsonObject)?.get("text") as? JsonObject)
                        ?.text("content")?.takeIf { it.isNotBlank() }
                }
        }
    }

    private fun JsonObject.lockupThumbnailUrl(): String? {
        val sources = (((this["contentImage"] as? JsonObject)
            ?.get("thumbnailViewModel") as? JsonObject)
            ?.get("image") as? JsonObject)
            ?.get("sources") as? JsonArray ?: return null
        val widest = sources
            .mapNotNull { it as? JsonObject }
            .maxByOrNull { it["width"]?.jsonPrimitive?.intOrNull ?: 0 }
            ?: return null
        val url = widest.text("url") ?: return null
        return if (url.startsWith("//")) "https:$url" else url
    }

    /**
     * `videoRenderer` rows out of a youtube.com search answer, in
     * answer order, repeats keeping their first copy.
     *
     * The guards are the Video tab's, applied here because plain
     * YouTube states less than YT Music does: a row with no stated
     * duration drops (with no length there is no way to verify it
     * is not a Short), a stated minute or less drops as a Short,
     * and live/upcoming rows drop even when they state a length —
     * the watch page is for uploads, not streams. Channel,
     * playlist and shelf rows are not videos and never stand.
     * Every row is a stated video ([Song.isVideo]); the Video
     * origin stamp stays with [VideoFeed.searchResults] and the
     * shelf assembly, exactly as for YT Music rows.
     */
    fun parse(root: JsonObject): List<Song> {
        val rows = mutableListOf<Song>()
        collectVideoRenderers(root, rows)
        return rows.distinctBy { it.videoId }
    }

    /**
     * Walk the whole answer in document order. The layout nests
     * rows under section/item-section renderers today and shelves
     * tomorrow; collecting by renderer name keeps the parser
     * standing through layout shuffles that do not change what a
     * video row is.
     */
    private fun collectVideoRenderers(element: JsonElement, out: MutableList<Song>) {
        when (element) {
            is JsonObject -> {
                element["videoRenderer"]?.let { renderer ->
                    (renderer as? JsonObject)?.let { row(it)?.let(out::add) }
                }
                element.values.forEach { collectVideoRenderers(it, out) }
            }
            is JsonArray -> element.forEach { collectVideoRenderers(it, out) }
            else -> Unit
        }
    }

    private fun row(renderer: JsonObject): Song? {
        val videoId = renderer.text("videoId")?.takeIf { it.isNotBlank() } ?: return null
        val title = renderer.runsText("title")?.takeIf { it.isNotBlank() } ?: return null
        // Live and upcoming rows are streams, not uploads; they
        // also tend to state no length, but the badge/event is the
        // stated fact, so it decides even if a length rides along.
        if (renderer["upcomingEventData"] != null) return null
        val badges = renderer["badges"] as? JsonArray
        val live = badges?.any { badge ->
            val style = (badge as? JsonObject)
                ?.get("metadataBadgeRenderer")?.let { it as? JsonObject }
                ?.text("style")
            style == "BADGE_STYLE_TYPE_LIVE_NOW"
        } == true
        if (live) return null
        val durationText = renderer.runsText("lengthText") ?: return null
        val seconds = durationSeconds(durationText) ?: return null
        if (seconds <= 60) return null
        val channel = renderer.channel()
        return Song(
            videoId = videoId,
            title = title,
            artist = channel?.first.orEmpty(),
            thumbnailUrl = renderer.thumbnailUrl(),
            durationText = durationText,
            artistId = channel?.second,
            artists = channel?.let { listOf(ArtistRef(it.first, it.second)) }.orEmpty(),
            isVideo = true,
            // Short form first ("1.2M views"), as YouTube cards
            // state it; the long count is the fallback.
            viewCountText = renderer.runsText("shortViewCountText")
                ?: renderer.runsText("viewCountText"),
            publishedText = renderer.runsText("publishedTimeText"),
        )
    }

    /** Channel name and browse id from the byline's first linked run. */
    private fun JsonObject.channel(): Pair<String, String?>? {
        val byline = (this["ownerText"] ?: this["longBylineText"]) as? JsonObject ?: return null
        val runs = byline["runs"] as? JsonArray ?: return null
        for (run in runs) {
            val runObject = run as? JsonObject ?: continue
            val name = runObject.text("text")?.takeIf { it.isNotBlank() } ?: continue
            val browseId = runObject["navigationEndpoint"]?.let { it as? JsonObject }
                ?.get("browseEndpoint")?.let { it as? JsonObject }
                ?.text("browseId")
            return name to browseId
        }
        return null
    }

    /** The widest stated thumbnail; protocol-relative urls made https. */
    private fun JsonObject.thumbnailUrl(): String? {
        val thumbnails = (this["thumbnail"] as? JsonObject)
            ?.get("thumbnails") as? JsonArray ?: return null
        val widest = thumbnails
            .mapNotNull { it as? JsonObject }
            .maxByOrNull { it["width"]?.jsonPrimitive?.intOrNull ?: 0 }
            ?: return null
        val url = widest.text("url") ?: return null
        return if (url.startsWith("//")) "https:$url" else url
    }

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    /** `{"runs":[…]}` or `{"simpleText":…}`, whichever the row states. */
    private fun JsonObject.runsText(key: String): String? {
        val value = this[key] as? JsonObject ?: return null
        value.text("simpleText")?.let { return it }
        val runs = value["runs"] as? JsonArray ?: return null
        return runs.joinToString("") { run ->
            (run as? JsonObject)?.text("text").orEmpty()
        }.takeIf { it.isNotBlank() }
    }

    private fun durationSeconds(text: String): Int? {
        val parts = text.trim().split(":").map { it.toIntOrNull() ?: return null }
        if (parts.isEmpty() || parts.size > 3) return null
        return parts.fold(0) { total, part -> total * 60 + part }
    }
}
