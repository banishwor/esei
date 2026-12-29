package com.music.bitchord

import com.music.bitchord.data.VideoFeed
import com.music.bitchord.data.VideoFeedCache
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.ShelfLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Disk-cached public/subscriptions shelves (Bani, 29 Dec 2026):
 * instant first press,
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
        shelf(VideoFeed.ShelfKind.RECENT, "recent1"),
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
                VideoFeed.ShelfKind.SUBSCRIPTIONS,
                VideoFeed.ShelfKind.MANIPURI,
                VideoFeed.ShelfKind.HINDI,
            ),
            decoded.map { it.kind },
        )
        val card = decoded[0].shelf.items.first()
        assertEquals("sub1", card.videoId)
        assertEquals("Song sub1", card.title)
        assertEquals("Channel sub1", card.subtitle)
        assertEquals("3:30", card.durationText)
        assertEquals("1K views", card.viewCountText)
        assertEquals("2 days ago", card.publishedText)
        assertTrue(card.isVideo)
        // Titles are re-titled by kind in the current language.
        assertEquals("", decoded[0].shelf.title)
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
        // public shelves still stand instantly.
        for (identity in listOf("listener-b", null)) {
            val decoded = VideoFeedCache.decode(text, identity)
            assertEquals(
                listOf(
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
    fun historyDerivedShelvesAreNeverPersisted() {
        val text = VideoFeedCache.encode("listener-a", feed(), nowMs = 1_000L)!!
        // Neither ids nor titles from search/listening history
        // may land in the cache file.
        for (secret in listOf(
            "MOST_SEARCHED", "RECENT", "personal1", "recent1",
            "Song personal1", "Song recent1",
        )) {
            assertFalse(text.contains(secret))
        }
        // A personal-only feed has nothing cacheable to replace
        // an older snapshot with.
        assertNull(
            VideoFeedCache.encode(
                "listener-a",
                listOf(
                    shelf(VideoFeed.ShelfKind.MOST_SEARCHED, "personal1"),
                    shelf(VideoFeed.ShelfKind.RECENT, "recent1"),
                ),
                nowMs = 1_000L,
            ),
        )
    }

    @Test
    fun legacyPersonalShelvesNeverResurfaceAfterClearAndFailedRefresh() {
        // Fictional rows in an older build's cache file. The
        // public shelf deliberately reuses the deleted search
        // row's id: discarding personal shelves before dedupe
        // must not suppress the public card.
        val legacy = """
            {
              "version": 1,
              "savedAtMs": 1000,
              "identityHash": "${VideoFeedCache.identityHash("listener-a")}",
              "shelves": [
                {
                  "kind": "MOST_SEARCHED",
                  "items": [{
                    "videoId": "deleted-search-id",
                    "title": "Deleted Search Title",
                    "subtitle": "Fictional Channel"
                  }]
                },
                {
                  "kind": "RECENT",
                  "items": [{
                    "videoId": "deleted-recent-id",
                    "title": "Deleted Recent Title",
                    "subtitle": "Fictional Channel"
                  }]
                },
                {
                  "kind": "MANIPURI",
                  "items": [{
                    "videoId": "deleted-search-id",
                    "title": "Public Manipuri Title",
                    "subtitle": "Fictional Channel"
                  }]
                }
              ]
            }
        """.trimIndent()

        // Two cold launches. Current local history is cleared
        // (no fresh personal shelves) and the network refresh
        // fails (no fresh network shelves), so each first frame
        // is exactly the decoded cache merged with nothing.
        repeat(2) {
            val firstFrame = VideoFeed.mergeKinded(
                VideoFeedCache.decode(legacy, "listener-a"),
                emptyList(),
            )
            assertEquals(
                listOf(VideoFeed.ShelfKind.MANIPURI),
                firstFrame.map { it.kind },
            )
            val titles = firstFrame.flatMap { it.shelf.items }
                .map { it.title }
            assertEquals(listOf("Public Manipuri Title"), titles)
            assertFalse(titles.contains("Deleted Search Title"))
            assertFalse(titles.contains("Deleted Recent Title"))
        }
    }

    @Test
    fun authoritativeEmptySubscriptionsReplacementInvalidatesOldSnapshot() {
        val dir = Files.createTempDirectory("video-feed-cache-test").toFile()
        try {
            val file = File(dir, "video_feed_cache.json")
            fun seedOldSubscriptions() {
                VideoFeedCache.saveToFile(
                    file,
                    "listener-a",
                    listOf(
                        shelf(VideoFeed.ShelfKind.SUBSCRIPTIONS, "oldsub"),
                        shelf(VideoFeed.ShelfKind.MANIPURI, "mani1"),
                    ),
                    nowMs = 1_000L,
                )
                assertTrue(
                    VideoFeedCache.loadFromFile(file, "listener-a")
                        .any { it.kind == VideoFeed.ShelfKind.SUBSCRIPTIONS },
                )
            }

            // Replacement feed keeps public shelves, drops subs.
            seedOldSubscriptions()
            VideoFeedCache.saveToFile(
                file,
                "listener-a",
                listOf(shelf(VideoFeed.ShelfKind.MANIPURI, "mani1")),
                nowMs = 2_000L,
            )
            repeat(2) {
                assertEquals(
                    listOf(VideoFeed.ShelfKind.MANIPURI),
                    VideoFeedCache.loadFromFile(file, "listener-a")
                        .map { it.kind },
                )
            }

            // Empty replacement deletes the old file outright.
            seedOldSubscriptions()
            VideoFeedCache.saveToFile(
                file, "listener-a", emptyList(), nowMs = 3_000L,
            )
            assertFalse(file.exists())
            repeat(2) {
                assertTrue(
                    VideoFeedCache.loadFromFile(file, "listener-a").isEmpty(),
                )
            }

            // Personal-only replacement likewise cannot leave the
            // old subscriptions snapshot behind.
            seedOldSubscriptions()
            VideoFeedCache.saveToFile(
                file,
                "listener-a",
                listOf(shelf(VideoFeed.ShelfKind.RECENT, "recent1")),
                nowMs = 4_000L,
            )
            assertFalse(file.exists())
            assertTrue(VideoFeedCache.loadFromFile(file, "listener-a").isEmpty())
        } finally {
            dir.deleteRecursively()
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
    fun failedRefreshRetainsVisiblePublicCardsWithEmptyDisk() {
        // Lucy follow-up (29 Dec 2026): good cards A/B are on
        // screen, the disk cache is absent, history is empty and
        // every refresh source fails. The retained visible base
        // is the final merge, so the feed stands instead of
        // falling into Connection failed. Personal shelves on
        // screen never carry over; local records re-derive them.
        val visible = listOf(
            shelf(VideoFeed.ShelfKind.MOST_SEARCHED, "searched"),
            shelf(VideoFeed.ShelfKind.RECENT, "recent"),
            shelf(VideoFeed.ShelfKind.SUBSCRIPTIONS, "sub1"),
            shelf(VideoFeed.ShelfKind.MANIPURI, "a", "b"),
        )
        val base = VideoFeed.presentationBase(
            cached = emptyList(),
            visible = visible,
            visibleIdentity = "listener-a",
            identity = "listener-a",
        )
        val final = VideoFeed.mergeKinded(base, emptyList())
        assertEquals(
            listOf(
                VideoFeed.ShelfKind.SUBSCRIPTIONS,
                VideoFeed.ShelfKind.MANIPURI,
            ),
            final.map { it.kind },
        )
        assertEquals(
            listOf("a", "b"),
            final.first { it.kind == VideoFeed.ShelfKind.MANIPURI }
                .shelf.items.map { it.videoId },
        )

        // Visible wins over an older disk copy of the same kind.
        val olderDisk = listOf(
            shelf(VideoFeed.ShelfKind.MANIPURI, "old"),
            shelf(VideoFeed.ShelfKind.HINDI, "hindi1"),
        )
        val withDisk = VideoFeed.presentationBase(
            olderDisk, visible, "listener-a", "listener-a",
        )
        assertEquals(
            listOf("a", "b"),
            withDisk.first { it.kind == VideoFeed.ShelfKind.MANIPURI }
                .shelf.items.map { it.videoId },
        )

        // Account switch / sign-out: no prior identity's private
        // rows survive retention. Public cards may stand.
        for (identity in listOf("listener-b", null)) {
            val switched = VideoFeed.presentationBase(
                emptyList(), visible, "listener-a", identity,
            )
            assertEquals(
                listOf(VideoFeed.ShelfKind.MANIPURI),
                switched.map { it.kind },
            )
            assertEquals(
                listOf("a", "b"),
                switched.single().shelf.items.map { it.videoId },
            )
        }
    }

    @Test
    fun publicMetadataSurvivesHistoryDedupeAndClear() {
        // Lucy follow-up: Recent A hides public A on screen
        // (display dedupe), but the persisted snapshot must keep
        // public A/B. Clearing Recent and cold-reopening then
        // shows the full public shelf, with no Recent shelf.
        val fresh = listOf(
            shelf(VideoFeed.ShelfKind.RECENT, "a"),
            shelf(VideoFeed.ShelfKind.MANIPURI, "a", "b"),
        )
        val shown = VideoFeed.mergeKinded(emptyList(), fresh)
        assertEquals(
            listOf("b"),
            shown.first { it.kind == VideoFeed.ShelfKind.MANIPURI }
                .shelf.items.map { it.videoId },
        )
        val snapshot = VideoFeed.cacheSnapshot(emptyList(), fresh)
        assertEquals(
            listOf("a", "b"),
            snapshot.single().shelf.items.map { it.videoId },
        )
        val text = VideoFeedCache.encode("listener-a", snapshot, nowMs = 1_000L)!!
        val cold = VideoFeed.mergeKinded(
            VideoFeedCache.decode(text, "listener-a"),
            emptyList(), // Recent cleared: no fresh personal shelf.
        )
        assertEquals(
            listOf(VideoFeed.ShelfKind.MANIPURI),
            cold.map { it.kind },
        )
        assertEquals(
            listOf("a", "b"),
            cold.single().shelf.items.map { it.videoId },
        )

        // Same independence across public kinds: subscriptions A
        // hiding Manipuri A today must not destroy Manipuri
        // metadata if subscriptions later leaves authoritatively.
        val both = VideoFeed.cacheSnapshot(
            emptyList(),
            listOf(
                shelf(VideoFeed.ShelfKind.SUBSCRIPTIONS, "a"),
                shelf(VideoFeed.ShelfKind.MANIPURI, "a", "b"),
            ),
        )
        val decoded = VideoFeedCache.decode(
            VideoFeedCache.encode("listener-a", both, nowMs = 2_000L)!!,
            "listener-a",
        )
        assertEquals(
            listOf("a", "b"),
            decoded.first { it.kind == VideoFeed.ShelfKind.MANIPURI }
                .shelf.items.map { it.videoId },
        )
        val afterSubsLeave = VideoFeed.mergeKinded(
            VideoFeed.cacheSnapshot(decoded, emptyList(), removeSubscriptions = true),
            emptyList(),
        )
        assertEquals(
            listOf("a", "b"),
            afterSubsLeave.single().shelf.items.map { it.videoId },
        )
    }

    @Test
    fun thickPersonalSnapshotDropsCachedFillShelves() {
        // Friday HOLD on e20f1123: with thick personal shelves
        // (fill=false) Hindi/English are dropped from display and
        // not fetched, so the cache snapshot must come from the
        // fill-filtered base. Snapshotting the unfiltered base
        // wrote them back to disk forever, flashing them on every
        // cold start before local shelves dropped them.
        val baseAtStart = listOf(
            shelf(VideoFeed.ShelfKind.MANIPURI, "old-mani"),
            shelf(VideoFeed.ShelfKind.HINDI, "hindi1"),
            shelf(VideoFeed.ShelfKind.ENGLISH, "english1"),
        )
        val snapshot = VideoFeed.cacheSnapshot(
            VideoFeed.fillFilteredBase(baseAtStart, fill = false),
            listOf(shelf(VideoFeed.ShelfKind.MANIPURI, "fresh-mani")),
        )
        assertEquals(
            listOf(VideoFeed.ShelfKind.MANIPURI),
            snapshot.map { it.kind },
        )
        assertEquals(
            listOf("fresh-mani"),
            snapshot.single().shelf.items.map { it.videoId },
        )
        // Thin personal shelves: fill stands, cached Hindi/English
        // stay in the base and therefore in the snapshot.
        assertEquals(
            listOf(
                VideoFeed.ShelfKind.MANIPURI,
                VideoFeed.ShelfKind.HINDI,
                VideoFeed.ShelfKind.ENGLISH,
            ),
            VideoFeed.fillFilteredBase(baseAtStart, fill = true).map { it.kind },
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
