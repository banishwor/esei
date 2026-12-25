package com.music.bitchord

import com.music.bitchord.data.VideoFeed
import com.music.bitchord.data.model.EntityType
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.SearchHistoryEntity
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.ShelfLayout
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.isVideoTabOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The 1B assembly-site ordering test: most-searched, then last five,
 * then the Manipuri default — personal first so dedupe keeps the
 * personal copy, Shorts and non-videos filtered before dedupe.
 */
class VideoFeedTest {

    // A confirmed video by default, as a tap on a video row records it;
    // catalogue/unknown/short cases state their metadata explicitly.
    private fun entity(
        id: String,
        type: EntityType = EntityType.TRACK,
        isVideo: Boolean? = true,
        duration: String? = "3:30",
    ) = SearchHistoryEntity(
        id, "Title $id", "Song • Artist", null, type,
        timestamp = 1L, isVideo = isVideo, durationText = duration,
    )

    private fun song(
        id: String,
        isVideo: Boolean = true,
        duration: String? = "3:30",
        isPodcast: Boolean = false,
        localUri: String? = null,
    ) = Song(
        videoId = id,
        title = "Title $id",
        artist = "Artist",
        thumbnailUrl = null,
        durationText = duration,
        isVideo = isVideo,
        isPodcast = isPodcast,
        localUri = localUri,
    )

    private fun assemble(
        mostSearched: List<SearchHistoryEntity> = emptyList(),
        recent: List<Song> = emptyList(),
        defaults: List<Song> = emptyList(),
    ) = VideoFeed.assemble(
        mostSearched, recent, defaults,
        mostSearchedTitle = "Most searched",
        recentTitle = "Listen again",
        defaultTitle = "New Manipuri songs",
    )

    @Test
    fun shelvesAreMostSearchedThenRecentThenDefault() {
        val shelves = assemble(
            mostSearched = listOf(entity("a")),
            recent = listOf(song("b")),
            defaults = listOf(song("c")),
        )
        assertEquals(
            listOf("Most searched", "Listen again", "New Manipuri songs"),
            shelves.map { it.title },
        )
        assertTrue(shelves.all { it.layout == ShelfLayout.VIDEO })
    }

    @Test
    fun personalCopyWinsDedupeAndEmptiedShelfDrops() {
        val shelves = assemble(
            mostSearched = listOf(entity("shared")),
            recent = listOf(song("shared")),
            defaults = listOf(song("shared"), song("fresh")),
        )
        assertEquals(listOf("Most searched", "New Manipuri songs"), shelves.map { it.title })
        assertEquals(listOf("fresh"), shelves[1].items.map { it.videoId })
    }

    @Test
    fun mostSearchedKeepsOnlyTracksWithRealVideos() {
        val shelves = assemble(
            mostSearched = listOf(
                entity("album1", EntityType.ALBUM),
                entity("q:manipur song"),
                entity("track1"),
            ),
        )
        assertEquals(listOf("track1"), shelves.single().items.map { it.videoId })
    }

    @Test
    fun recentIsCappedAtFiveAndLocalRowsDrop() {
        val recent = listOf(song("local", localUri = "content://media/1")) +
            (1..7).map { song("r$it") }
        val shelves = assemble(recent = recent)
        // The local row is filtered at assembly, so five YouTube rows stand.
        assertEquals(
            listOf("r1", "r2", "r3", "r4", "r5"),
            shelves.single().items.map { it.videoId },
        )
    }

    @Test
    fun defaultsDropShortsNonVideosAndPodcasts() {
        val shelves = assemble(
            defaults = listOf(
                song("short", duration = "0:45"),
                song("catalogue", isVideo = false),
                song("podcast", isPodcast = true),
                song("unknown-length", duration = null),
                song("video"),
            ),
        )
        assertEquals(
            listOf("unknown-length", "video"),
            shelves.single().items.map { it.videoId },
        )
    }

    @Test
    fun personalShelvesKeepOnlyConfirmedVideosOfKnownLength() {
        val shelves = assemble(
            mostSearched = listOf(
                entity("catalogue", isVideo = false),
                entity("unknown", isVideo = null, duration = null),
                entity("short", duration = "0:45"),
                entity("unknown-length", duration = null),
                entity("confirmed"),
            ),
            recent = listOf(
                song("recent-catalogue", isVideo = false),
                song("recent-short", duration = "0:30"),
                song("recent-unknown-length", duration = null),
                song("recent-confirmed"),
            ),
        )
        // Ranking among the confirmed stands; nothing unverified is
        // relabelled a video to fill the shelf.
        assertEquals(listOf("Most searched", "Listen again"), shelves.map { it.title })
        assertEquals(listOf("confirmed"), shelves[0].items.map { it.videoId })
        assertEquals(listOf("recent-confirmed"), shelves[1].items.map { it.videoId })
        assertTrue(shelves.all { shelf -> shelf.items.all { it.isVideo } })
    }

    @Test
    fun unverifiedPersonalRowsLeaveNoPersonalShelf() {
        val shelves = assemble(
            mostSearched = listOf(entity("old-history", isVideo = null, duration = null)),
            recent = listOf(song("old-play", isVideo = false, duration = null)),
            defaults = listOf(song("fresh")),
        )
        assertEquals(listOf("New Manipuri songs"), shelves.map { it.title })
    }

    @Test
    fun emptySourcesLeaveJustTheDefaultShelf() {
        assertEquals(1, assemble(defaults = listOf(song("c"))).size)
        assertTrue(assemble().isEmpty())
    }

    @Test
    fun thinDefaultAsksForTheBackup() {
        assertTrue(VideoFeed.isThin((1..4).map { song("v$it") }))
        assertTrue(!VideoFeed.isThin((1..5).map { song("v$it") }))
        // Shorts don't count toward standing alone.
        assertTrue(VideoFeed.isThin((1..9).map { song("s$it", duration = "0:30") }))
    }

    @Test
    fun watchQueueIsFeedOrderFromTheTappedCard() {
        val shelves = assemble(
            mostSearched = listOf(entity("a")),
            recent = listOf(song("b")),
            defaults = listOf(song("c"), song("d")),
        )
        val (queue, index) = VideoFeed.watchQueue(shelves, "b")!!
        assertEquals(listOf("a", "b", "c", "d"), queue.map { it.videoId })
        assertEquals(1, index)
        // Up next is what followed the tapped card in the feed.
        assertEquals(listOf("c", "d"), queue.drop(index + 1).map { it.videoId })
        assertTrue(queue.all { it.isVideo })
        // Phase 1D: seed and every Up-next row carry the Video origin
        // AutoSave refuses; a queue row without it would auto-save.
        assertTrue(queue.all { it.playbackSourceType == PlaybackSourceType.VIDEO })
        assertTrue(queue.all { it.isVideoTabOrigin })
        assertEquals(null, VideoFeed.watchQueue(shelves, "missing"))
    }

    @Test
    fun watchQueueCarriesEachCardsOwnType() {
        // A card the feed did not confirm as a video stays not-a-video
        // in the queue; queueing must not relabel it.
        val shelf = HomeShelf(
            title = "Mixed",
            items = listOf(
                ShelfItem("Video", "Artist", null, "v", null, isVideo = true),
                ShelfItem("Catalogue", "Artist", null, "c", null, isVideo = false),
            ),
            layout = ShelfLayout.VIDEO,
        )
        val (queue, _) = VideoFeed.watchQueue(listOf(shelf), "v")!!
        assertEquals(listOf(true, false), queue.map { it.isVideo })
    }

    @Test
    fun watchQueuePutsSameChannelFirstAfterTheTappedCard() {
        fun card(id: String, artist: String) =
            ShelfItem("Title $id", artist, null, id, null, isVideo = true, durationText = "3:30")
        val shelf = HomeShelf(
            title = "Feed",
            items = listOf(
                card("before", "Sana"),
                card("tapped", "Sana - Topic"),
                card("other1", "Leima"),
                card("same1", "sana"),
                card("other2", "Thoibi"),
                card("same2", "Sana • 12K views"),
            ),
            layout = ShelfLayout.VIDEO,
        )
        val (queue, index) = VideoFeed.watchQueue(listOf(shelf), "tapped")!!
        assertEquals(1, index)
        // Before the tapped card: feed order untouched. After it:
        // same channel first (Topic suffix, case and view tail all
        // fold to one channel), stable within each group.
        assertEquals(
            listOf("before", "tapped", "same1", "same2", "other1", "other2"),
            queue.map { it.videoId },
        )
        // The stated length rides into the queue for the duration chip.
        assertTrue(queue.all { it.durationText == "3:30" })
    }

    @Test
    fun watchQueueBlankCreditReordersNothing() {
        fun card(id: String, artist: String) =
            ShelfItem("Title $id", artist, null, id, null, isVideo = true)
        val shelf = HomeShelf(
            title = "Feed",
            items = listOf(card("tapped", ""), card("blank", ""), card("named", "Sana")),
            layout = ShelfLayout.VIDEO,
        )
        val (queue, _) = VideoFeed.watchQueue(listOf(shelf), "tapped")!!
        // Unknown channels are not one channel: feed order stands.
        assertEquals(listOf("tapped", "blank", "named"), queue.map { it.videoId })
    }

    @Test
    fun channelNameDropsTopicSuffixAndViewTail() {
        assertEquals("Sana", VideoFeed.channelName("Sana - Topic"))
        assertEquals("Sana", VideoFeed.channelName("Sana • 12K views"))
        assertEquals("Sana Leima", VideoFeed.channelName("  Sana Leima  "))
        assertEquals("", VideoFeed.channelName(""))
    }

    @Test
    fun sameChannelShelfKeepsOnlyThatChannelsVideos() {
        fun row(
            id: String,
            artist: String,
            isVideo: Boolean = true,
            duration: String? = "3:30",
        ) = Song(
            videoId = id,
            title = "Title $id",
            artist = artist,
            thumbnailUrl = null,
            durationText = duration,
            isVideo = isVideo,
        )
        val shelf = VideoFeed.sameChannelShelf(
            artist = "Sana - Topic",
            results = listOf(
                row("current", "Sana"),
                row("same1", "sana"),
                row("other-channel", "Leima"),
                row("same2", "Sana • 12K views"),
                row("same1", "Sana"),
                row("short", "Sana", duration = "0:45"),
                row("catalogue", "Sana", isVideo = false),
            ),
            currentVideoId = "current",
        )
        // Same credit only (Topic/case/view tail fold together),
        // playing video and repeats out, Shorts/catalogue out.
        assertEquals(listOf("same1", "same2"), shelf.map { it.videoId })
        // Video origin on every row: playing from the shelf must
        // never auto-save.
        assertTrue(shelf.all { it.playbackSourceType == PlaybackSourceType.VIDEO })
        assertTrue(shelf.all { it.isVideoTabOrigin })
        // A blank credit shelves nothing rather than every blank row.
        assertTrue(
            VideoFeed.sameChannelShelf("", listOf(row("x", "")), null).isEmpty(),
        )
    }

    @Test
    fun searchResultsAreStrictlyVideosWithVideoOrigin() {
        val results = VideoFeed.searchResults(
            listOf(
                song("video1"),
                song("catalogue", isVideo = false),
                song("short", duration = "0:45"),
                song("podcast", isPodcast = true),
                song("video1"),
                song("video2", duration = null),
            ),
        )
        // Audio-only, Short and podcast rows drop even though the
        // Videos filter was asked; repeats keep the first copy; a
        // stated video with no duration still stands.
        assertEquals(listOf("video1", "video2"), results.map { it.videoId })
        // Video origin on every row: playing from video search must
        // never auto-save or bank listening.
        assertTrue(results.all { it.playbackSourceType == PlaybackSourceType.VIDEO })
        assertTrue(results.all { it.isVideoTabOrigin })
    }

    @Test
    fun defaultQueryIsLastMonth() {
        assertEquals("Manipur Song after:2026-11-24", VideoFeed.defaultQuery("2026-12-24"))
        assertEquals("Manipur Song after:2025-12-28", VideoFeed.defaultQuery("2026-01-31"))
    }
}
