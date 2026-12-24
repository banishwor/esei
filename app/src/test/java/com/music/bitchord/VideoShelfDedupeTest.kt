package com.music.bitchord

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.ShelfLayout
import com.music.bitchord.data.model.dedupedByVideoId
import org.junit.Assert.assertEquals
import org.junit.Test

class VideoShelfDedupeTest {

    private fun video(id: String, title: String = id) = ShelfItem(
        title = title,
        subtitle = "",
        thumbnailUrl = null,
        videoId = id,
        browseId = null,
        isVideo = true,
    )

    private fun album(id: String) = ShelfItem(
        title = id,
        subtitle = "",
        thumbnailUrl = null,
        videoId = null,
        browseId = id,
    )

    @Test
    fun theFirstCopyOfAVideoWinsAcrossShelves() {
        // Personal shelves are assembled first, so their copy is the one kept.
        val personal = HomeShelf("Last watched", listOf(video("v1", "Personal copy"), video("v2")))
        val defaults = HomeShelf("Recommended", listOf(video("v1", "Default copy"), video("v3")))

        assertEquals(
            listOf(personal, HomeShelf("Recommended", listOf(video("v3")))),
            listOf(personal, defaults).dedupedByVideoId(),
        )
    }

    @Test
    fun duplicatesWithinAShelfGoAndOrderIsKept() {
        val shelf = HomeShelf(
            "Recommended",
            listOf(video("v2"), video("v1"), video("v2", "Repeat"), video("v3"), video("v1")),
        )

        assertEquals(
            listOf(HomeShelf("Recommended", listOf(video("v2"), video("v1"), video("v3")))),
            listOf(shelf).dedupedByVideoId(),
        )
    }

    @Test
    fun itemsWithoutAVideoIdAreDropped() {
        val shelf = HomeShelf("Mixed", listOf(album("a1"), video("v1"), album("a2")))

        assertEquals(
            listOf(HomeShelf("Mixed", listOf(video("v1")))),
            listOf(shelf).dedupedByVideoId(),
        )
    }

    @Test
    fun aShelfLeftEmptyIsDropped() {
        val first = HomeShelf("First", listOf(video("v1")))
        val allRepeats = HomeShelf("Repeats", listOf(video("v1")))
        val nothingPlayable = HomeShelf("Albums", listOf(album("a1")))

        assertEquals(
            listOf(first),
            listOf(first, allRepeats, nothingPlayable).dedupedByVideoId(),
        )
    }

    @Test
    fun shelvesWithoutDuplicatesAreUnchanged() {
        val shelves = listOf(
            HomeShelf(
                "Recommended",
                listOf(video("v1", "Same title"), video("v2", "Same title")),
                subtitle = "For you",
                moreBrowseId = "more",
                layout = ShelfLayout.VIDEO,
            ),
            HomeShelf("Charts", listOf(video("v3"))),
        )

        assertEquals(shelves, shelves.dedupedByVideoId())
        assertEquals(emptyList<HomeShelf>(), emptyList<HomeShelf>().dedupedByVideoId())
    }
}
