package com.music.bitchord

import com.music.bitchord.data.VideoFeed
import com.music.bitchord.data.VideoFeedCache
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.ShelfLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Disk-cached last feed (Bani, 29 Dec 2026): instant first press,
 * quiet refresh behind, and the subscriptions shelf never shows
 * to a different listener than the one it was cached under.
 */
class VideoFeedCacheTest {

    private fun shelf(kind: VideoFeed.ShelfKind, vararg ids: String) =
        VideoFeed.KindedShelf(
            kind,
            HomeShelf(
                title = kind.name,
                items = ids.map { id ->
                    ShelfItem(
                        title = "Song $id",
                        subtitle = "Channel $id",
                        thumbnailUrl = "https://img.example/$id.jpg",
                        videoId = id,
                        browseId = null,
                        isVideo = true,
                        durationText = "3:30",
                        viewCountText = "1K views",
                        publishedText = "2 days ago",
                    )
                },
                layout = ShelfLayout.VIDEO,
            ),
        )

    private fun feed() = listOf(
        shelf(VideoFeed.ShelfKind.MOST_SEARCHED, "personal1"),
        shelf(VideoFeed.ShelfKind.SUBSCRIPTIONS, "sub1", "sub2"),
        shelf(VideoFeed.ShelfKind.MANIPURI, "mani1"),
        shelf(VideoFeed.ShelfKind.HINDI, "hindi1"),
    )

    @Test
    fun roundTripKeepsKindsOrderAndCardFields() {
        val text = VideoFeedCache.encode("listener-a", feed(), nowMs = 1_000L)!!
        val decoded = VideoFeedCache.decode(text, "listener-a")
        assertEquals(
            listOf(
                VideoFeed.ShelfKind.MOST_SEARCHED,
                VideoFeed.ShelfKind.SUBSCRIPTIONS,
                VideoFeed.ShelfKind.MANIPURI,
                VideoFeed.ShelfKind.HINDI,
            ),
            decoded.map { it.kind },
        )
        val card = decoded[1].shelf.items.first()
        assertEquals("sub1", card.videoId)
        assertEquals("Song sub1", card.title)
        assertEquals("Channel sub1", card.subtitle)
        assertEquals("3:30", card.durationText)
        assertEquals("1K views", card.viewCountText)
        assertEquals("2 days ago", card.publishedText)
        assertTrue(card.isVideo)
        // Titles are re-titled by kind in the current language.
        assertEquals("", decoded[1].shelf.title)
        // The raw identity never lands in the file.
        assertFalse(text.contains("listener-a"))
    }

    @Test
    fun subscriptionsShelfNeverShowsToAnotherListener() {
        val text = VideoFeedCache.encode("listener-a", feed(), nowMs = 1_000L)!!
        // Same listener: subscriptions stand.
        assertTrue(
            VideoFeedCache.decode(text, "listener-a")
                .any { it.kind == VideoFeed.ShelfKind.SUBSCRIPTIONS },
        )
        // Switched account and signed out: subscriptions gone,
        // device-local and public shelves still stand instantly.
        for (identity in listOf("listener-b", null)) {
            val decoded = VideoFeedCache.decode(text, identity)
            assertEquals(
                listOf(
                    VideoFeed.ShelfKind.MOST_SEARCHED,
                    VideoFeed.ShelfKind.MANIPURI,
                    VideoFeed.ShelfKind.HINDI,
                ),
                decoded.map { it.kind },
            )
        }
    }

    @Test
    fun signedOutCacheNeverCarriesSubscriptions() {
        // Even if a subscriptions shelf was somehow in the feed
        // saved signed-out, it has no identity to belong to and
        // must not stand for anyone.
        val text = VideoFeedCache.encode(null, feed(), nowMs = 1_000L)!!
        for (identity in listOf(null, "listener-a")) {
            assertFalse(
                VideoFeedCache.decode(text, identity)
                    .any { it.kind == VideoFeed.ShelfKind.SUBSCRIPTIONS },
            )
        }
    }

    @Test
    fun corruptCacheIsIgnoredWhole() {
        assertTrue(VideoFeedCache.decode("not json", null).isEmpty())
        assertTrue(VideoFeedCache.decode("{}", null).isEmpty())
        val text = VideoFeedCache.encode(null, feed(), nowMs = 1_000L)!!
        // Wrong version rejects the whole file.
        assertTrue(
            VideoFeedCache.decode(
                text.replace("\"version\":1", "\"version\":2"), null,
            ).isEmpty(),
        )
        // Unknown shelf kind rejects the whole file.
        assertTrue(
            VideoFeedCache.decode(
                text.replace("MANIPURI", "PODCASTS"), null,
            ).isEmpty(),
        )
    }

    @Test
    fun mergeFreshReplacesSameKindAndKeepsUnlandedCached() {
        val cached = listOf(
            shelf(VideoFeed.ShelfKind.SUBSCRIPTIONS, "oldsub"),
            shelf(VideoFeed.ShelfKind.MANIPURI, "oldmani", "shared"),
            shelf(VideoFeed.ShelfKind.HINDI, "oldhindi"),
        )
        // Manipuri landed fresh; subscriptions/Hindi not yet.
        // "shared" now stands on the fresh personal shelf, so the
        // cached Manipuri copy dedupes away.
        val fresh = listOf(
            shelf(VideoFeed.ShelfKind.MOST_SEARCHED, "shared"),
            shelf(VideoFeed.ShelfKind.MANIPURI, "newmani"),
        )
        val merged = VideoFeed.mergeKinded(cached, fresh)
        assertEquals(
            listOf(
                VideoFeed.ShelfKind.MOST_SEARCHED,
                VideoFeed.ShelfKind.SUBSCRIPTIONS,
                VideoFeed.ShelfKind.MANIPURI,
                VideoFeed.ShelfKind.HINDI,
            ),
            merged.map { it.kind },
        )
        assertEquals(
            listOf("newmani"),
            merged.first { it.kind == VideoFeed.ShelfKind.MANIPURI }
                .shelf.items.map { it.videoId },
        )
        assertEquals(
            listOf("oldsub"),
            merged.first { it.kind == VideoFeed.ShelfKind.SUBSCRIPTIONS }
                .shelf.items.map { it.videoId },
        )
    }

    @Test
    fun partialManipuriPublishesOnlyWithEnoughChannelsAndCards() {
        // One channel in: spinner is honester than a shelf that
        // reorders under the thumb.
        assertFalse(VideoFeed.shouldPublishPartial(1, 20, 10))
        assertFalse(VideoFeed.shouldPublishPartial(3, 20, 5))
        assertTrue(VideoFeed.shouldPublishPartial(3, 20, 6))
        assertTrue(VideoFeed.shouldPublishPartial(20, 20, 1))
        assertFalse(VideoFeed.shouldPublishPartial(20, 20, 0))
    }
}
