package com.music.bitchord

import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.mergeAllSearchResults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Search's All tab: catalogue songs and video uploads in one ranked list,
 * always — the merge [mergeAllSearchResults] makes of the two answers.
 */
class AllSearchMergeTest {

    private fun song(
        videoId: String,
        title: String = "Song $videoId",
        artist: String = "Artist $videoId",
        isVideo: Boolean = false,
        durationText: String? = "3:30",
    ) = Song(
        videoId = videoId,
        title = title,
        artist = artist,
        thumbnailUrl = null,
        durationText = durationText,
        isVideo = isVideo,
    )

    private fun track(song: Song) = SearchResult.Track(song)

    private fun ids(rows: List<SearchResult>): List<String> = rows.map {
        when (it) {
            is SearchResult.TopTrack -> "top:${it.song.videoId}"
            is SearchResult.Track -> it.song.videoId
            is SearchResult.Browse -> "browse:${it.item.browseId}"
        }
    }

    @Test
    fun `songs and videos interleave by rank, catalogue winning ties`() {
        val all = listOf(track(song("s1")), track(song("s2")), track(song("s3")))
        val videos = listOf(
            track(song("v1", isVideo = true)),
            track(song("v2", isVideo = true)),
        )

        assertEquals(
            listOf("s1", "v1", "s2", "v2", "s3"),
            ids(mergeAllSearchResults(all, videos)),
        )
    }

    @Test
    fun `video rows stay flagged as videos for the badge, songs do not`() {
        val merged = mergeAllSearchResults(
            listOf(track(song("s1"))),
            listOf(track(song("v1", isVideo = true))),
        )
        val byId = merged.filterIsInstance<SearchResult.Track>().associate { it.song.videoId to it.song }

        assertEquals(false, byId.getValue("s1").isVideo)
        assertEquals(true, byId.getValue("v1").isVideo)
    }

    @Test
    fun `a Manipuri upload with no catalogue row is in All`() {
        val merged = mergeAllSearchResults(
            listOf(track(song("s1", title = "Catalogue Hit"))),
            listOf(
                track(
                    song(
                        "mv1",
                        title = "SHIRE NUNGSHIRE ~ Official MV",
                        artist = "GBDA Production House",
                        isVideo = true,
                    ),
                ),
            ),
        )

        assertEquals(listOf("s1", "mv1"), ids(merged))
    }

    @Test
    fun `the same upload in both answers appears once`() {
        val merged = mergeAllSearchResults(
            listOf(track(song("x1"))),
            listOf(track(song("x1", isVideo = true)), track(song("v2", isVideo = true))),
        )

        assertEquals(listOf("x1", "v2"), ids(merged))
    }

    @Test
    fun `a catalogue song and its music video appear once, as the song`() {
        val merged = mergeAllSearchResults(
            listOf(track(song("s1", title = "Nungshire", artist = "Singer", durationText = "4:01"))),
            listOf(
                track(
                    song(
                        "mv1",
                        title = "Nungshire (Official Music Video)",
                        artist = "Singer",
                        isVideo = true,
                        durationText = "4:05",
                    ),
                ),
                track(song("v2", title = "Another Upload", artist = "Channel", isVideo = true)),
            ),
        )

        assertEquals(listOf("s1", "v2"), ids(merged))
    }

    @Test
    fun `a live cut with the same title and artist is kept`() {
        val merged = mergeAllSearchResults(
            listOf(track(song("s1", title = "Nungshire", artist = "Singer", durationText = "4:01"))),
            listOf(
                track(
                    song(
                        "live1",
                        title = "Nungshire (Live)",
                        artist = "Singer",
                        isVideo = true,
                        durationText = "6:40",
                    ),
                ),
            ),
        )

        assertEquals(listOf("s1", "live1"), ids(merged))
    }

    @Test
    fun `top result leads and is not repeated below`() {
        val top = SearchResult.TopTrack(song("s1"))
        val merged = mergeAllSearchResults(
            listOf(top, track(song("s1")), track(song("s2"))),
            listOf(track(song("s1", isVideo = true)), track(song("v1", isVideo = true))),
        )

        assertEquals(listOf("top:s1", "s2", "v1"), ids(merged))
    }

    @Test
    fun `browse rows follow the tracks, deduped`() {
        val artist = SearchResult.Browse(
            BrowseItem(browseId = "UC1", title = "Singer", subtitle = "Artist", thumbnailUrl = null, type = BrowseType.ARTIST),
        )
        val merged = mergeAllSearchResults(
            listOf(track(song("s1")), artist, artist),
            listOf(track(song("v1", isVideo = true))),
        )

        assertEquals(listOf("s1", "v1", "browse:UC1"), ids(merged))
    }

    @Test
    fun `either answer alone still lists its rows`() {
        assertEquals(
            listOf("s1"),
            ids(mergeAllSearchResults(listOf(track(song("s1"))), emptyList())),
        )
        assertEquals(
            listOf("v1"),
            ids(mergeAllSearchResults(emptyList(), listOf(track(song("v1", isVideo = true))))),
        )
        assertTrue(mergeAllSearchResults(emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun `longer video list continues after songs run out`() {
        val merged = mergeAllSearchResults(
            listOf(track(song("s1"))),
            listOf(
                track(song("v1", isVideo = true)),
                track(song("v2", isVideo = true)),
                track(song("v3", isVideo = true)),
            ),
        )

        assertEquals(listOf("s1", "v1", "v2", "v3"), ids(merged))
    }
}
