package com.music.bitchord

import com.music.bitchord.data.VideoChannelUploads
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The plain-youtube.com uploads-playlist parser: lockupViewModel
 * rows become the default shelves' Song cards, and the Video
 * tab's guards hold — Shorts, missing durations, live rows and
 * non-video lockups never stand. Fixture shape is the live
 * guest answer's (26 Dec 2026), trimmed.
 */
class VideoChannelUploadsTest {

    private fun parse(json: String) =
        VideoChannelUploads.parse(Json.parseToJsonElement(json).jsonObject)

    private fun row(
        id: String,
        title: String = "Title $id",
        channel: String = "T-Series",
        channelId: String = "UCq-Fj5jknLsUf-MWSy4_brA",
        badge: String? = "3:52",
        contentType: String = "LOCKUP_CONTENT_TYPE_VIDEO",
    ): String {
        val badgeJson = badge?.let {
            ""","overlays":[{"thumbnailBottomOverlayViewModel":{"badges":[
              {"thumbnailBadgeViewModel":{"text":"$it"}}]}}]"""
        }.orEmpty()
        return """
            {"lockupViewModel":{
              "contentId":"$id",
              "contentType":"$contentType",
              "contentImage":{"thumbnailViewModel":{"image":{"sources":[
                {"url":"https://i.ytimg.com/vi/$id/hqdefault.jpg","width":168,"height":94},
                {"url":"//i.ytimg.com/vi/$id/hq720.jpg","width":336,"height":188}
              ]}$badgeJson}},
              "metadata":{"lockupMetadataViewModel":{
                "title":{"content":"$title"},
                "metadata":{"contentMetadataViewModel":{"metadataRows":[
                  {"metadataParts":[{"text":{"content":"$channel",
                    "commandRuns":[{"startIndex":0,"length":8,"onTap":{
                      "innertubeCommand":{"browseEndpoint":{"browseId":"$channelId"}}}}]}}]},
                  {"metadataParts":[{"text":{"content":"1.2M views"}},
                                     {"text":{"content":"2 days ago"}}]}
                ]}}
              }}
            }}"""
    }

    private fun page(vararg rows: String): String =
        """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[
            {"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
              {"itemSectionRenderer":{"contents":[
                {"playlistVideoListRenderer":{"contents":[${rows.joinToString(",")}]}}
              ]}}
            ]}}}}
          ]}}}"""

    @Test
    fun `video rows stand in answer order with channel and duration`() {
        val songs = parse(page(row("aaa111"), row("bbb222", badge = "1:02:03")))
        assertEquals(listOf("aaa111", "bbb222"), songs.map { it.videoId })
        assertEquals("Title aaa111", songs[0].title)
        assertEquals("T-Series", songs[0].artist)
        assertEquals("UCq-Fj5jknLsUf-MWSy4_brA", songs[0].artistId)
        assertEquals("3:52", songs[0].durationText)
        assertEquals("https://i.ytimg.com/vi/aaa111/hq720.jpg", songs[0].thumbnailUrl)
        assertTrue(songs.all { it.isVideo })
    }

    @Test
    fun `shorts missing durations live and non-videos drop`() {
        val songs = parse(
            page(
                row("short1", badge = "0:30"),
                row("minute", badge = "1:00"),
                row("nobadge", badge = null),
                row("live01", badge = "LIVE"),
                row("plist1", contentType = "LOCKUP_CONTENT_TYPE_PLAYLIST"),
                row("stands", badge = "1:01"),
            ),
        )
        assertEquals(listOf("stands"), songs.map { it.videoId })
    }

    @Test
    fun `repeats keep their first copy`() {
        val songs = parse(page(row("dup001", title = "First"), row("dup001", title = "Second")))
        assertEquals(1, songs.size)
        assertEquals("First", songs[0].title)
    }

    @Test
    fun `empty guest shell parses to no rows`() {
        // The Music client's signed-out uploads answer, and any
        // answer with no lockups, is an empty shelf source — never
        // a crash and never invented rows.
        assertTrue(parse("""{"responseContext":{},"trackingParams":"x"}""").isEmpty())
    }
}
