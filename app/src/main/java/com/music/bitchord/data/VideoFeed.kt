package com.music.bitchord.data

import com.music.bitchord.data.model.EntityType
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.SearchHistoryEntity
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.ShelfLayout
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.dedupedByVideoId
import com.music.bitchord.data.model.toSong

/**
 * Phase 1B: how the Video tab's shelves are assembled, and from what.
 *
 * Order is the product decision, so it lives in one pure function the
 * ordering test can pin: most-searched first, then the last five played,
 * then the Manipuri default shelf. Personal shelves come before the
 * default so that when [dedupedByVideoId] keeps one copy of an upload,
 * the personal copy is the one that wins.
 *
 * Native shelves only: a title, 16:9 cards, title and credit. No views,
 * dates, avatars or Shorts — nothing that would make this feel like a
 * browser inside the app.
 */
object VideoFeed {

    /** Bani's seed for the default shelf, Videos filter, last month. */
    const val DEFAULT_QUERY = "Manipur Song"

    /** Asked only when the last-month answer is thin; all-time. */
    const val BACKUP_QUERY = "Manipuri song"

    /** Fewer playable defaults than this and the backup query is asked too. */
    const val THIN_DEFAULT = 5

    /** Cards per personal shelf; the last-played shelf is five by definition. */
    const val MOST_SEARCHED_LIMIT = 10
    const val RECENT_LIMIT = 5
    const val DEFAULT_LIMIT = 20

    /**
     * The default query with YouTube's upload-date operator for the last
     * month. YouTube Music's search params carry no date filter of their
     * own (the Videos params encode type only), so the date rides in the
     * query text, as it does on youtube.com. [today] is ISO `yyyy-MM-dd`,
     * passed in so this stays pure and testable.
     */
    fun defaultQuery(today: String): String {
        val (year, month, day) = today.split("-").map { it.toInt() }
        // One calendar month back, clamped by construction: the operator
        // only needs the month boundary, not an exact day count.
        val fromYear = if (month == 1) year - 1 else year
        val fromMonth = if (month == 1) 12 else month - 1
        val fromDay = minOf(day, 28)
        return "$DEFAULT_QUERY after:%04d-%02d-%02d".format(fromYear, fromMonth, fromDay)
    }

    /** Whether [songs] are too few to stand as the default shelf alone. */
    fun isThin(songs: List<Song>): Boolean = playableVideos(songs).size < THIN_DEFAULT

    /**
     * The feed, in order. Any source may be empty — a fresh install has
     * no searches and no plays, and still gets the default shelf.
     *
     * [mostSearched] is the raw ranking (all entity types); only TRACK
     * entries with a real video behind them belong here, so albums,
     * artists and raw `q:` terms are filtered at this assembly site.
     * [recent] is last-played, newest first. [defaults] is the seed
     * search's video rows, backup rows already appended by the caller
     * when the last-month answer was thin.
     */
    fun assemble(
        mostSearched: List<SearchHistoryEntity>,
        recent: List<Song>,
        defaults: List<Song>,
        mostSearchedTitle: String,
        recentTitle: String,
        defaultTitle: String,
    ): List<HomeShelf> {
        val shelves = listOfNotNull(
            shelf(
                mostSearchedTitle,
                mostSearched
                    .filter { it.entityType == EntityType.TRACK && !it.id.startsWith("q:") }
                    .mapNotNull { it.toSong() },
                MOST_SEARCHED_LIMIT,
            ),
            shelf(recentTitle, recent, RECENT_LIMIT),
            shelf(defaultTitle, playableVideos(defaults), DEFAULT_LIMIT),
        )
        // Shorts and non-videos are filtered before this call (see
        // playableVideos and shelf), personal shelves are already first,
        // and dedupe happens exactly once, after every source has landed.
        return shelves.dedupedByVideoId()
    }

    private fun shelf(title: String, songs: List<Song>, limit: Int): HomeShelf? {
        val items = songs.filter(::isPlayableHere).take(limit).map { song ->
            ShelfItem(
                title = song.title,
                subtitle = song.artist,
                thumbnailUrl = song.thumbnailUrl,
                videoId = song.videoId,
                browseId = null,
                isVideo = true,
            )
        }
        return if (items.isEmpty()) null
        else HomeShelf(title = title, items = items, layout = ShelfLayout.VIDEO)
    }

    /** Seed-search rows that belong on the feed: video uploads, no Shorts. */
    private fun playableVideos(songs: List<Song>): List<Song> =
        songs.filter { it.isVideo && isPlayableHere(it) }

    /**
     * A row the Video tab can actually play: a YouTube id (not a local
     * file or a peer's `content://` row, which recent plays can carry),
     * not a podcast, and not a Short — a known duration of a minute or
     * less. Unknown duration is kept; the search row simply didn't say.
     */
    private fun isPlayableHere(song: Song): Boolean {
        if (song.isPodcast) return false
        if (song.localUri != null || "://" in song.videoId) return false
        val seconds = durationSeconds(song.durationText)
        return seconds == null || seconds > 60
    }

    private fun durationSeconds(text: String?): Int? {
        val parts = text?.trim()?.split(":")?.map { it.toIntOrNull() ?: return null }
            ?: return null
        if (parts.isEmpty() || parts.size > 3) return null
        return parts.fold(0) { total, part -> total * 60 + part }
    }
}
