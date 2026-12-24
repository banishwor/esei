package com.music.bitchord

import com.music.bitchord.data.model.EntityType
import com.music.bitchord.data.model.SearchHistoryEntity
import com.music.bitchord.data.settings.SearchHistory
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Most-searched ranking counts taps from the build that added the count
 * field: a stored entry from before it starts at 1, each re-tap adds one,
 * and ranking is count first, recency only to break ties.
 */
class SearchHistoryCountTest {

    private fun entity(id: String, timestamp: Long, count: Int = 1) = SearchHistoryEntity(
        id = id,
        title = "Title $id",
        subtitle = "Artist",
        artworkUrl = null,
        entityType = EntityType.TRACK,
        timestamp = timestamp,
        count = count,
    )

    @Test
    fun `history stored before the count field decodes starting at one`() {
        val stored = """
            [{"id":"vid1","title":"Song","subtitle":"Artist","artworkUrl":null,
              "entityType":"TRACK","timestamp":123}]
        """.trimIndent()

        val decoded = Json { ignoreUnknownKeys = true }.decodeFromString(
            ListSerializer(SearchHistoryEntity.serializer()),
            stored,
        )

        assertEquals(1, decoded.single().count)
    }

    @Test
    fun `re-tapping bumps the count and bubbles to the top`() {
        val current = listOf(entity("other", timestamp = 200), entity("vid1", timestamp = 100, count = 3))

        val recorded = SearchHistory.recorded(current, entity("VID1", timestamp = 300))

        assertEquals(listOf("VID1", "other"), recorded.map { it.id })
        assertEquals(4, recorded.first().count)
        assertEquals(300L, recorded.first().timestamp)
    }

    @Test
    fun `a first tap counts once`() {
        val recorded = SearchHistory.recorded(emptyList(), entity("vid1", timestamp = 100, count = 0))

        assertEquals(1, recorded.single().count)
    }

    @Test
    fun `most searched ranks by count, then recency`() {
        val current = listOf(
            entity("recent-once", timestamp = 400, count = 1),
            entity("often-old", timestamp = 100, count = 5),
            entity("often-new", timestamp = 300, count = 5),
        )

        assertEquals(
            listOf("often-new", "often-old", "recent-once"),
            SearchHistory.mostSearched(current, limit = 5).map { it.id },
        )
        assertEquals(
            listOf("often-new"),
            SearchHistory.mostSearched(current, limit = 1).map { it.id },
        )
        assertTrue(SearchHistory.mostSearched(current, limit = 0).isEmpty())
    }
}
