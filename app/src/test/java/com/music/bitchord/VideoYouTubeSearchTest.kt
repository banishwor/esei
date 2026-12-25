package com.music.bitchord

import com.music.bitchord.data.VideoFeed
import com.music.bitchord.data.VideoYouTubeSearch
import com.music.bitchord.data.model.PlaybackSourceType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The plain-youtube.com search parser: videoRenderer rows become
 * the Video tab's Song cards, and the tab's guards hold on a
 * source that states less than YT Music — Shorts, missing
 * durations and live/upcoming streams never stand.
 */
class VideoYouTubeSearchTest {

    private fun parse(json: String) =
        VideoYouTubeSearch.parse(Json.parseToJsonElement(json).jsonObject)

    private fun row(
        id: String,
        title: String = "Title $id",
        channel: String = "Sana Leima",
        channelId: String = "UCsana",
        length: String? = "3:30",
        extra: String = "",
    ): String {
        val lengthJson = length?.let { ""","lengthText":{"simpleText":"$it"}""" }.orEmpty()
        return """
            {"videoRenderer":{
              "videoId":"$id",
              "title":{"runs":[{"text":"$title"}]},
              "ownerText":{"runs":[{"text":"$channel",
                "navigationEndpoint":{"browseEndpoint":{"browseId":"$channelId"}}}]},
              "thumbnail":{"thumbnails":[
                {"url":"https://i.ytimg.com/vi/$id/default.jpg","width":120,"height":90},
                {"url":"//i.ytimg.com/vi/$id/hqdefault.jpg","width":480,"height":360}
              ]}$lengthJson$extra
            }}
        """.trimIndent()
    }

    private fun answer(vararg rows: String): String = """
        {"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{
          "sectionListRenderer":{"contents":[
            {"itemSectionRenderer":{"contents":[${rows.joinToString(",")}]}}
          ]}
        }}}}
    """.trimIndent()

    @Test
    fun videoRowsBecomeCards() {
        val songs = parse(answer(row("abc123", title = "Leima ", length = "1:02:03")))
        assertEquals(1, songs.size)
        val song = songs.single()
        assertEquals("abc123", song.videoId)
        assertEquals("Leima ", song.title)
        assertEquals("Sana Leima", song.artist)
        assertEquals("UCsana", song.artistId)
        assertEquals("1:02:03", song.durationText)
        assertTrue(song.isVideo)
        // Widest thumbnail wins, protocol-relative made https.
        assertEquals("https://i.ytimg.com/vi/abc123/hqdefault.jpg", song.thumbnailUrl)
    }

    @Test
    fun shortsMissingDurationAndStreamsDrop() {
        val songs = parse(
            answer(
                row("short", length = "0:45"),
                row("minute", length = "1:00"),
                row("noduration", length = null),
                row(
                    "live",
                    length = "12:34",
                    extra = ""","badges":[{"metadataBadgeRenderer":{"style":"BADGE_STYLE_TYPE_LIVE_NOW","label":"LIVE"}}]""",
                ),
                row(
                    "upcoming",
                    length = "12:34",
                    extra = ""","upcomingEventData":{"startTime":"1893456000"}""",
                ),
                row("keeper", length = "1:01"),
            ),
        )
        // Only the stated upload over a minute stands: a Short, an
        // exact minute, a row whose length is unstated (unverifiable
        // against the Shorts guard), and live/upcoming streams all
        // drop, even when a stream states a length.
        assertEquals(listOf("keeper"), songs.map { it.videoId })
    }

    @Test
    fun nonVideoRowsAndRepeatsDoNotStand() {
        val songs = parse(
            answer(
                """{"channelRenderer":{"channelId":"UCx","title":{"simpleText":"Sana"}}}""",
                """{"playlistRenderer":{"playlistId":"PLx","title":{"simpleText":"Mix"}}}""",
                row("dup", title = "First copy"),
                row("dup", title = "Second copy"),
                // Rows nested in a shelf still count, in answer order.
                """{"shelfRenderer":{"content":{"verticalListRenderer":{"items":[${row("nested")}]}}}}""",
            ),
        )
        assertEquals(listOf("dup", "nested"), songs.map { it.videoId })
        assertEquals("First copy", songs.first().title)
    }

    @Test
    fun searchResultsBehaviourUnchangedOnParsedRows() {
        // The hook still runs rows through VideoFeed.searchResults:
        // dedupe, cap and the Video-origin stamp are unchanged by
        // the new source.
        val results = VideoFeed.searchResults(
            parse(answer(row("one"), row("two", length = "45:00"))),
        )
        assertEquals(listOf("one", "two"), results.map { it.videoId })
        assertTrue(results.all { it.playbackSourceType == PlaybackSourceType.VIDEO })
    }
}
