package com.music.bitchord.data

import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CancellationException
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
