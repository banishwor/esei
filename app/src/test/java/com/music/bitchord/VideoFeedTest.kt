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
        mostSearched, recent, listOf(defaults),
        mostSearchedTitle = "Most searched",
        recentTitle = "Listen again",
        defaultTitle = "Manipuri songs",
    )

    @Test
    fun shelvesAreMostSearchedThenRecentThenDefault() {
        val shelves = assemble(
            mostSearched = listOf(entity("a")),
            recent = listOf(song("b")),
            defaults = listOf(song("c")),
        )
        assertEquals(
            listOf("Most searched", "Listen again", "Manipuri songs"),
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
        assertEquals(listOf("Most searched", "Manipuri songs"), shelves.map { it.title })
        assertEquals(listOf("fresh"), shelves[1].items.map { it.videoId })
    }

    @Test
    fun rawAssemblyKeepsPublicCardBehindRecentForCache() {
        // Display assembly dedupes Recent A over public A; raw
        // assembly keeps both so cache eligibility is decided
        // separately from transient history.
        val raw = VideoFeed.assembleKinded(
            mostSearched = emptyList(),
            recent = listOf(song("a")),
            manipuriChannels = listOf(listOf(song("a"), song("b"))),
            mostSearchedTitle = "Most searched",
            recentTitle = "Listen again",
            defaultTitle = "Manipuri songs",
            dedupeAcrossShelves = false,
        )
        assertEquals(
            listOf("a"),
            raw.first { it.kind == VideoFeed.ShelfKind.RECENT }
                .shelf.items.map { it.videoId },
        )
        assertEquals(
            listOf("a", "b"),
            raw.first { it.kind == VideoFeed.ShelfKind.MANIPURI }
                .shelf.items.map { it.videoId },
        )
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
                song("video"),
            ),
        )
        assertEquals(
            listOf("video"),
            shelves.single().items.map { it.videoId },
        )
    }

    @Test
    fun defaultShelfCapsAtTenMinutesSongsOnly() {
        val shelves = assemble(
            defaults = listOf(
                song("just-over-a-minute", duration = "1:01"),
                song("ten-minutes", duration = "10:00"),
                song("ten-oh-one", duration = "10:01"),
                song("compilation", duration = "1:02:03"),
                // No stated length cannot be shown to be a song, so
                // it stays off this shelf even though a stated
                // video of unknown length stands in video search.
                song("unknown-length", duration = null),
            ),
        )
        assertEquals(
            listOf("just-over-a-minute", "ten-minutes"),
            shelves.single().items.map { it.videoId },
        )
    }

    @Test
    fun personalShelvesHaveNoTenMinuteCap() {
        // The cap is the default shelf's alone: what the user
        // searched and played stands at any length.
        val shelves = assemble(
            mostSearched = listOf(entity("long-searched", duration = "25:00")),
            recent = listOf(song("long-played", duration = "25:00")),
        )
        assertEquals(listOf("long-searched"), shelves[0].items.map { it.videoId })
        assertEquals(listOf("long-played"), shelves[1].items.map { it.videoId })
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
        assertEquals(listOf("Manipuri songs"), shelves.map { it.title })
    }

    @Test
    fun emptySourcesLeaveJustTheDefaultShelf() {
        assertEquals(1, assemble(defaults = listOf(song("c"))).size)
        assertTrue(assemble().isEmpty())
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
    fun statsRideBesideTheChannelIntoCardAndQueue() {
        // Channel and stats stay separate fields end to end, so the
        // card/row can draw stats on their own line instead of a
        // long channel name truncating the age away, and Up next
        // rows state the stats the feed card had.
        val shelves = assemble(
            defaults = listOf(
                song("a").copy(
                    artist = "Mrwhosetheboss",
                    viewCountText = "2.4M views",
                    publishedText = "3 days ago",
                ),
                song("b"),
            ),
        )
        val item = shelves.single().items.first()
        assertEquals("Mrwhosetheboss", item.subtitle)
        assertEquals("2.4M views", item.viewCountText)
        assertEquals("3 days ago", item.publishedText)
        val (queue, _) = VideoFeed.watchQueue(shelves, "a")!!
        assertEquals("Mrwhosetheboss", queue[0].artist)
        assertEquals("2.4M views", queue[0].viewCountText)
        assertEquals("3 days ago", queue[0].publishedText)
        // A row stating neither keeps both null — nothing guessed.
        assertEquals(null, queue[1].viewCountText)
        assertEquals(null, queue[1].publishedText)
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
                song("long-video", duration = "45:00"),
            ),
        )
        // Audio-only, Short and podcast rows drop even though the
        // Videos filter was asked; repeats keep the first copy; a
        // stated video with no duration still stands. No duration
        // cap here — the ten-minute rule is the Manipur shelf's
        // alone, and a long upload the user searched for stands.
        assertEquals(listOf("video1", "video2", "long-video"), results.map { it.videoId })
        // Video origin on every row: playing from video search must
        // never auto-save or bank listening.
        assertTrue(results.all { it.playbackSourceType == PlaybackSourceType.VIDEO })
        assertTrue(results.all { it.isVideoTabOrigin })
    }



    @Test
    fun fillDefaultsStandOnlyWhilePersonalIsThin() {
        fun full(
            mostSearched: List<SearchHistoryEntity>,
            recent: List<Song>,
        ) = VideoFeed.assemble(
            mostSearched, recent, listOf(listOf(song("manipuri"))),
            mostSearchedTitle = "Most searched",
            recentTitle = "Listen again",
            defaultTitle = "Manipuri songs",
            subscriptions = listOf(listOf(song("sub1"))),
            subscriptionsTitle = "From your subscriptions",
            hindiChannels = listOf(listOf(song("hindi"))),
            hindiTitle = "Hindi songs",
            englishChannels = listOf(listOf(song("english"))),
            englishTitle = "English songs",
        ).map { it.title }

        // Fresh install: Manipuri first among defaults, Hindi and
        // English fill below it, subscriptions above every default.
        assertEquals(
            listOf(
                "From your subscriptions", "Manipuri songs",
                "Hindi songs", "English songs",
            ),
            full(emptyList(), emptyList()),
        )
        // Personal at the fill limit: Hindi/English drop first,
        // Manipuri remains.
        val grown = (1..10).map { entity("p$it") }
        assertEquals(
            listOf(
                "Most searched", "From your subscriptions", "Manipuri songs",
            ),
            full(grown, emptyList()),
        )
        assertTrue(VideoFeed.fillDefaultsStand(emptyList(), emptyList()))
        assertTrue(!VideoFeed.fillDefaultsStand(grown, emptyList()))
    }


    @Test
    fun subscriptionSongsRoundRobinNewestFirstNoCap() {
        val songs = VideoFeed.subscriptionSongs(
            listOf(
                listOf(song("a1"), song("a2", duration = "45:00"), song("short", duration = "0:45")),
                listOf(song("b1"), song("audio", isVideo = false)),
            ),
        )
        // Every channel's newest first, then the next rank; the
        // long upload stands (no ten-minute cap on chosen
        // channels), the Short and the audio-only row drop.
        assertEquals(listOf("a1", "b1", "a2"), songs.map { it.videoId })
    }

    @Test
    fun channelSeededSongsRoundRobinWithDefaultRulesPerChannel() {
        val songs = VideoFeed.channelSeededSongs(
            listOf(
                listOf(
                    song("a-short", duration = "0:45"),
                    song("a1"),
                    song("a2", duration = "10:01"),
                    song("a3"),
                ),
                listOf(song("b1", duration = null), song("b2")),
                listOf(song("c1"), song("a1")),
            ),
        )
        // Rank order across channels; each channel's Short,
        // over-cap and missing-duration rows drop before ranking,
        // so the channel contributes its newest song, and a repeat
        // across channels keeps its first copy. No channel floods.
        assertEquals(listOf("a1", "b2", "c1", "a3"), songs.map { it.videoId })
    }

    @Test
    fun duplicatesDoNotSpendShelfSlotsOrInflatePersonalCount() {
        // Same upload on two channels: first copy stands, later
        // ranks backfill to the cap instead of the shelf shrinking.
        val seeded = VideoFeed.channelSeededSongs(
            listOf(
                listOf(song("a1"), song("a2")),
                listOf(song("a1"), song("b2")),
                listOf(song("c1")),
            ),
            limit = 3,
        )
        assertEquals(listOf("a1", "c1", "a2"), seeded.map { it.videoId })
        // Same upload searched and played is one personal card,
        // not two: fill defaults stand while personal is thin.
        val searched = (1..6).map { entity("p$it") }
        val played = (1..5).map { song("p$it") }
        assertEquals(6, VideoFeed.personalCount(searched, played))
        assertTrue(VideoFeed.fillDefaultsStand(searched, played))
        // Repeats inside one shelf backfill from later rows.
        val shelves = assemble(recent = listOf(song("r1"), song("r1"), song("r2")))
        assertEquals(listOf("r1", "r2"), shelves.single().items.map { it.videoId })
    }

    @Test
    fun channelSeededSongsCapAtTwenty() {
        val channels = (1..3).map { c -> (1..10).map { song("c$c-$it") } }
        val songs = VideoFeed.channelSeededSongs(channels)
        assertEquals(20, songs.size)
        // First ranks of every channel stand before later ranks.
        assertEquals(
            listOf("c1-1", "c2-1", "c3-1", "c1-2", "c2-2", "c3-2"),
            songs.take(6).map { it.videoId },
        )
    }

    @Test
    fun manipuriExtrasDedupeNextAndChannelCardsBackfill() {
        val channels = listOf((1..20).map { song("m$it") })
        val extras = listOf(
            song("m1"), // already a channel card: skip to next
            song("extra1"),
            song("long-extra", duration = "45:00"),
            song("extra2"),
            song("extra3"),
        )
        val songs = VideoFeed.manipuriSongs(channels, extras)
        assertEquals(20, songs.size)
        assertEquals((1..18).map { "m$it" } + listOf("extra1", "extra2"), songs.map { it.videoId })
        // No extras standing: channel cards fill the whole shelf.
        assertEquals(
            (1..20).map { "m$it" },
            VideoFeed.manipuriSongs(channels, emptyList()).map { it.videoId },
        )
        // One extra: one channel card backfills behind it.
        assertEquals(
            (1..18).map { "m$it" } + listOf("extra1", "m19"),
            VideoFeed.manipuriSongs(channels, listOf(song("extra1"))).map { it.videoId },
        )
    }

    @Test
    fun defaultChannelListsAreVerifiedShape() {
        assertEquals(20, VideoFeed.MANIPURI_CHANNELS.size)
        assertEquals(19, VideoFeed.HINDI_CHANNELS.size)
        assertEquals(26, VideoFeed.ENGLISH_CHANNELS.size)
        val all = VideoFeed.MANIPURI_CHANNELS + VideoFeed.HINDI_CHANNELS +
            VideoFeed.ENGLISH_CHANNELS
        assertEquals(65, all.map { it.channelId }.distinct().size)
        assertTrue(all.all { it.channelId.matches(Regex("UC[A-Za-z0-9_-]{22}")) })
        assertTrue(all.all { it.name.isNotBlank() })
    }
}
