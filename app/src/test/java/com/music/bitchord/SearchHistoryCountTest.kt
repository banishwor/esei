package com.music.bitchord

import com.music.bitchord.data.model.EntityType
import com.music.bitchord.data.model.SearchHistoryEntity
import com.music.bitchord.data.settings.SearchHistory
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Most-searched ranking counts taps from the build that added counts.
 * The counts live in their own preference, never in the history JSON:
 * released builds strict-decode that JSON on a backup restore and fall
 * back to an empty list, so its shape must stay exactly as it was.
 */
class SearchHistoryCountTest {

    private fun entity(id: String, timestamp: Long) = SearchHistoryEntity(
        id = id,
        title = "Title $id",
        subtitle = "Artist",
        artworkUrl = null,
        entityType = EntityType.TRACK,
        timestamp = timestamp,
    )

    @Test
    fun `old-shape history decodes under a strict reader and counts start at one`() {
        val stored = """
            [{"id":"vid1","title":"Song","subtitle":"Artist","artworkUrl":null,
              "entityType":"TRACK","timestamp":123}]
        """.trimIndent()

        // Strict Json, no ignoreUnknownKeys — the released build's reader.
        val decoded = Json.decodeFromString(
            ListSerializer(SearchHistoryEntity.serializer()),
            stored,
        )

        assertEquals("vid1", decoded.single().id)
        assertEquals(1, SearchHistory.countOf(emptyMap(), "vid1"))
    }

    @Test
    fun `history this build writes still decodes under a strict reader`() {
        val written = Json.encodeToString(
            ListSerializer(SearchHistoryEntity.serializer()),
            listOf(entity("vid1", timestamp = 123)),
        )

        assertFalse(written.contains("count"))
        val decoded = Json.decodeFromString(
            ListSerializer(SearchHistoryEntity.serializer()),
            written,
        )
        assertEquals("vid1", decoded.single().id)
    }

    @Test
    fun `re-tapping bubbles to the top`() {
        val current = listOf(entity("other", timestamp = 200), entity("vid1", timestamp = 100))

        val recorded = SearchHistory.recorded(current, entity("VID1", timestamp = 300))

        assertEquals(listOf("VID1", "other"), recorded.map { it.id })
        assertEquals(300L, recorded.first().timestamp)
    }

    @Test
    fun `most searched ranks by count, then recency`() {
        val current = listOf(
            entity("recent-once", timestamp = 400),
            entity("often-old", timestamp = 100),
            entity("often-new", timestamp = 300),
        )
        val counts = mapOf("often-old" to 5, "often-new" to 5)

        assertEquals(
            listOf("often-new", "often-old", "recent-once"),
            SearchHistory.mostSearched(current, counts, limit = 5).map { it.id },
        )
        assertEquals(
            listOf("often-new"),
            SearchHistory.mostSearched(current, counts, limit = 1).map { it.id },
        )
        assertTrue(SearchHistory.mostSearched(current, counts, limit = 0).isEmpty())
    }

    @Test
    fun `video metadata never enters the history JSON`() {
        val written = Json.encodeToString(
            ListSerializer(SearchHistoryEntity.serializer()),
            listOf(entity("vid1", timestamp = 123).copy(isVideo = true, durationText = "3:30")),
        )

        assertFalse(written.contains("isVideo"))
        assertFalse(written.contains("durationText"))
        // Still decodes under the released build's strict reader, and the
        // decoded entry is unknown-typed rather than a claimed video.
        val decoded = Json.decodeFromString(
            ListSerializer(SearchHistoryEntity.serializer()),
            written,
        )
        assertEquals(null, decoded.single().isVideo)
    }

    @Test
    fun `stored video metadata reattaches and a confirmed video sticks`() {
        val meta = mapOf("vid1" to SearchHistory.VideoMeta(isVideo = true, durationText = "3:30"))

        val reattached = SearchHistory.withStoredMeta(entity("VID1", 1), meta)
        assertEquals(true, reattached.isVideo)
        assertEquals("3:30", reattached.durationText)
        assertEquals(null, SearchHistory.withStoredMeta(entity("other", 1), meta).isVideo)

        // A re-tap stating nothing keeps the stored meta; a later
        // unstated-type row (false) does not downgrade a confirmed video.
        assertEquals(meta["vid1"], SearchHistory.mergedMeta(meta["vid1"], entity("vid1", 2)))
        assertEquals(
            SearchHistory.VideoMeta(isVideo = true, durationText = "3:30"),
            SearchHistory.mergedMeta(
                meta["vid1"],
                entity("vid1", 2).copy(isVideo = false, durationText = null),
            ),
        )
        assertEquals(
            mapOf("vid1" to meta["vid1"]),
            SearchHistory.prunedMeta(meta + ("gone" to meta.getValue("vid1")), listOf(entity("VID1", 1))),
        )
    }

    @Test
    fun `counts prune to the retained history`() {
        val counts = mapOf("vid1" to 3, "gone" to 9, "other" to 2)

        assertEquals(
            mapOf("vid1" to 3, "other" to 2),
            SearchHistory.prunedCounts(counts, listOf(entity("VID1", 1), entity("other", 2))),
        )
        assertTrue(SearchHistory.prunedCounts(counts, emptyList()).isEmpty())
    }
}
