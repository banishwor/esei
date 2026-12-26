package com.music.bitchord.data

import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Each official channel's newest uploads, asked of plain
 * youtube.com for the Video tab's default shelves.
 *
 * Bani's rule: the Video tab is full YouTube, everything else is
 * YouTube Music. The shelves first seeded through the Music
 * client's uploads-playlist browse (`YtMusicRepository
 * .channelUploads`), which answers with no contents at all when
 * signed out — verified 26 Dec 2026 against Bani's phone test:
 * Manipuri stood on its search extras alone and the channel-only
 * Hindi/English shelves never appeared on a fresh install.
 * youtube.com answers the same uploads playlist (`VL` + `UU…`)
 * guest, so the defaults ask there, anonymous like
 * [VideoYouTubeSearch] — no cookie, nothing in the account's
 * history. The subscriptions shelf keeps the Music path: it is
 * signed-in only, where that browse answers.
 *
 * Modular by construction: this file plus the `fetchVideo` hook
 * in `MainViewModel` is the whole slice.
 */
object VideoChannelUploads {

    /**
     * One uploads list per channel in [channelIds], in the order
     * asked, newest first per channel. Ids are validated to the
     * `UC…` shape, deduped and capped, so a bad seed list cannot
     * fan out; a channel that fails or has no uploads contributes
     * an empty list in its place rather than failing the shelf or
     * shifting the order. Concurrency is bounded across every
     * caller by [gate], so three seed shelves never ask ~65 pages
     * at once.
     */
    suspend fun uploads(channelIds: List<String>): Result<List<List<Song>>> =
        try {
            val channels = channelIds
                .filter { CHANNEL_ID.matches(it) }
                .distinct()
                .take(MAX_CHANNELS)
            Result.success(
                coroutineScope {
                    channels.map { channelId ->
                        async {
                            gate.withPermit {
                                try {
                                    parse(Innertube.webBrowse("VLUU" + channelId.drop(2)))
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (failure: Throwable) {
                                    emptyList()
                                }
                            }
                        }
                    }.awaitAll()
                },
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Result.failure(failure)
        }

    /**
     * `lockupViewModel` video rows out of a youtube.com uploads
     * playlist answer, in answer order (newest first), repeats
     * keeping their first copy.
     *
     * The guards are the Video tab's, the same as
     * [VideoYouTubeSearch.parse]: a row with no stated duration
     * drops (with no length there is no way to verify it is not a
     * Short — a live row's badge states no length, so streams drop
     * here too), and a stated minute or less drops as a Short. The
     * shelf assembly applies its own 1–10 minute rule on top.
     * Every row is a stated video ([Song.isVideo]); the Video
     * origin stamp stays with the shelf assembly, exactly as for
     * search rows.
     */
    fun parse(root: JsonObject): List<Song> {
        val rows = mutableListOf<Song>()
        collectLockups(root, rows)
        return rows.distinctBy { it.videoId }
    }

    /**
     * Walk the whole answer in document order. The layout nests
     * rows under section renderers today and shelves tomorrow;
     * collecting by view-model name keeps the parser standing
     * through layout shuffles that do not change what a video row
     * is.
     */
    private fun collectLockups(element: JsonElement, out: MutableList<Song>) {
        when (element) {
            is JsonObject -> {
                element["lockupViewModel"]?.let { lockup ->
                    (lockup as? JsonObject)?.let { row(it)?.let(out::add) }
                }
                element.values.forEach { collectLockups(it, out) }
            }
            is JsonArray -> element.forEach { collectLockups(it, out) }
            else -> Unit
        }
    }

    private fun row(lockup: JsonObject): Song? {
        // Playlists and channels ride the same view model; only a
        // stated video row stands.
        if (lockup.text("contentType") != "LOCKUP_CONTENT_TYPE_VIDEO") return null
        val videoId = lockup.text("contentId")?.takeIf { it.isNotBlank() } ?: return null
        val metadata = (lockup["metadata"] as? JsonObject)
            ?.get("lockupMetadataViewModel") as? JsonObject ?: return null
        val title = (metadata["title"] as? JsonObject)
            ?.text("content")?.takeIf { it.isNotBlank() } ?: return null
        val durationText = lockup.durationBadge() ?: return null
        val seconds = durationSeconds(durationText) ?: return null
        if (seconds <= 60) return null
        val channel = metadata.channel()
        return Song(
            videoId = videoId,
            title = title,
            artist = channel?.first.orEmpty(),
            thumbnailUrl = lockup.thumbnailUrl(),
            durationText = durationText,
            artistId = channel?.second,
            artists = channel?.let { listOf(ArtistRef(it.first, it.second)) }.orEmpty(),
            isVideo = true,
        )
    }

    /**
     * The stated length on the thumbnail's duration badge. Other
     * badges (live, new, quality) state no `m:ss` length, so the
     * first badge that parses as one is the duration — and a row
     * with none states no length at all.
     */
    private fun JsonObject.durationBadge(): String? {
        val badges = mutableListOf<String>()
        collectBadgeTexts(this, badges)
        return badges.firstOrNull { durationSeconds(it) != null }
    }

    private fun collectBadgeTexts(element: JsonElement, out: MutableList<String>) {
        when (element) {
            is JsonObject -> {
                (element["thumbnailBadgeViewModel"] as? JsonObject)
                    ?.text("text")?.let(out::add)
                element.values.forEach { collectBadgeTexts(it, out) }
            }
            is JsonArray -> element.forEach { collectBadgeTexts(it, out) }
            else -> Unit
        }
    }

    /**
     * Channel name and browse id from the first metadata row's
     * first part — the byline youtube.com states under the title.
     */
    private fun JsonObject.channel(): Pair<String, String?>? {
        val rows = ((this["metadata"] as? JsonObject)
            ?.get("contentMetadataViewModel") as? JsonObject)
            ?.get("metadataRows") as? JsonArray ?: return null
        for (rowElement in rows) {
            val parts = (rowElement as? JsonObject)
                ?.get("metadataParts") as? JsonArray ?: continue
            for (partElement in parts) {
                val text = (partElement as? JsonObject)
                    ?.get("text") as? JsonObject ?: continue
                val name = text.text("content")?.takeIf { it.isNotBlank() } ?: continue
                val browseId = (text["commandRuns"] as? JsonArray)
                    ?.firstNotNullOfOrNull { run ->
                        ((run as? JsonObject)?.get("onTap") as? JsonObject)
                            ?.get("innertubeCommand") as? JsonObject
                    }
                    ?.let { command ->
                        (command["browseEndpoint"] as? JsonObject)?.text("browseId")
                    }
                return name to browseId
            }
        }
        return null
    }

    /** The widest stated thumbnail; protocol-relative urls made https. */
    private fun JsonObject.thumbnailUrl(): String? {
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

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun durationSeconds(text: String): Int? {
        val parts = text.trim().split(":").map { it.toIntOrNull() ?: return null }
        if (parts.isEmpty() || parts.size > 3) return null
        return parts.fold(0) { total, part -> total * 60 + part }
    }

    /** Channels one [uploads] ask reads; bounds the fan-out. */
    private const val MAX_CHANNELS = 40

    /** Uploads pages in flight at once, across every shelf. */
    private val gate = Semaphore(6)

    /** A YouTube channel id, exactly: `UC` plus 22 id characters. */
    private val CHANNEL_ID = Regex("UC[A-Za-z0-9_-]{22}")
}
