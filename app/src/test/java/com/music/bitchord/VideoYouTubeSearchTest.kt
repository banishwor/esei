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
        val songs = parse(
            answer(
                row(
                    "abc123",
                    title = "Leima ",
                    length = "1:02:03",
                    // As youtube.com states them: both counts ride
                    // along, the short one is the card form.
                    extra = ""","viewCountText":{"simpleText":"1,234,567 views"}""" +
                        ""","shortViewCountText":{"simpleText":"1.2M views"}""" +
                        ""","publishedTimeText":{"simpleText":"3 days ago"}""",
                ),
            ),
        )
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
        assertEquals("1.2M views", song.viewCountText)
        assertEquals("3 days ago", song.publishedText)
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
        // No stated views/age: null, the card shows channel only.
        assertEquals(null, songs.single().viewCountText)
        assertEquals(null, songs.single().publishedText)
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

    private fun lockup(
        id: String,
        title: String = "Upload $id",
        duration: String? = "3:52",
        contentType: String = "LOCKUP_CONTENT_TYPE_VIDEO",
        channel: String = "T-Series",
        views: String? = "456K views",
        age: String? = "2 weeks ago",
    ): String {
        val stats = listOfNotNull(views, age)
            .joinToString(",") { """{"text":{"content":"$it"}}""" }
        val badge = duration?.let {
            ""","overlays":[{"thumbnailBottomOverlayViewModel":{"badges":[
              {"thumbnailBadgeViewModel":{"text":"$it"}}]}}]"""
        }.orEmpty()
        return """
            {"lockupViewModel":{
              "contentId":"$id","contentType":"$contentType",
              "contentImage":{"thumbnailViewModel":{
                "image":{"sources":[
                  {"url":"https://i.ytimg.com/vi/$id/hq.jpg","width":168,"height":94},
                  {"url":"https://i.ytimg.com/vi/$id/max.jpg","width":336,"height":188}
                ]}$badge}},
              "metadata":{"lockupMetadataViewModel":{
                "title":{"content":"$title"},
                "metadata":{"contentMetadataViewModel":{"metadataRows":[
                  {"metadataParts":[{"text":{"content":"$channel",
                    "commandRuns":[{"onTap":{"innertubeCommand":{
                      "browseEndpoint":{"browseId":"UCq-Fj5jknLsUf-MWSy4_brA"}}}}]}}]},
                  {"metadataParts":[$stats]}
                ]}}
              }}
            }}
        """.trimIndent()
    }

    @Test
    fun uploadsLockupsBecomeCards() {
        // The guest youtube.com uploads-playlist shape: lockup rows
        // with the duration on the thumbnail badge. Shorts, missing
        // durations and non-video lockups drop, as search rows do.
        val json = """{"contents":[${lockup("up1")},${lockup("short", duration = "0:45")},
            ${lockup("nodur", duration = null)},
            ${lockup("pl", contentType = "LOCKUP_CONTENT_TYPE_PLAYLIST")},
            ${lockup("up1", title = "Second copy")}]}"""
        val songs = VideoYouTubeSearch.parseUploads(
            Json.parseToJsonElement(json).jsonObject,
        )
        assertEquals(listOf("up1"), songs.map { it.videoId })
        val song = songs.single()
        assertEquals("Upload up1", song.title)
        assertEquals("T-Series", song.artist)
        assertEquals("UCq-Fj5jknLsUf-MWSy4_brA", song.artistId)
        assertEquals("3:52", song.durationText)
        assertTrue(song.isVideo)
        assertEquals("https://i.ytimg.com/vi/up1/max.jpg", song.thumbnailUrl)
        assertEquals("456K views", song.viewCountText)
        assertEquals("2 weeks ago", song.publishedText)
    }

    @Test
    fun channelNameNeverStandsInForViewsOrAge() {
        // Lucy: substring picks made "Interview Studio" the view
        // count and "Chicago Studio" the age, repeating the
        // channel in the byline and losing the real stat.
        val json = """{"contents":[
            ${lockup("interview", channel = "Interview Studio")},
            ${lockup("chicago", channel = "Chicago Studio")},
            ${lockup("nostats", channel = "Interview Chicago", views = null, age = null)},
            ${lockup("ambiguous", views = "456K views", age = "789K views")},
            ${lockup("streamed", age = "Streamed live 3 days ago")}
        ]}"""
        val songs = VideoYouTubeSearch.parseUploads(
            Json.parseToJsonElement(json).jsonObject,
        )
        assertEquals(
            listOf("interview", "chicago", "nostats", "ambiguous", "streamed"),
            songs.map { it.videoId },
        )
        assertEquals("Interview Studio", songs[0].artist)
        assertEquals("456K views", songs[0].viewCountText)
        assertEquals("2 weeks ago", songs[0].publishedText)
        assertEquals("Chicago Studio", songs[1].artist)
        assertEquals("456K views", songs[1].viewCountText)
        assertEquals("2 weeks ago", songs[1].publishedText)
        // Absent stats stay hidden, never borrowed from the name.
        assertEquals(null, songs[2].viewCountText)
        assertEquals(null, songs[2].publishedText)
        // Two disagreeing counts: hidden rather than guessed.
        assertEquals(null, songs[3].viewCountText)
        assertEquals(null, songs[3].publishedText)
        // A finished stream's stated age stands as stated.
        assertEquals("Streamed live 3 days ago", songs[4].publishedText)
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
