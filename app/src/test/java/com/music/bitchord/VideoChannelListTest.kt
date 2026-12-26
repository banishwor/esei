package com.music.bitchord

import com.music.bitchord.data.VideoChannelList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The remote channel list rules: a valid `channels.json`
 * applies, anything invalid is ignored whole, and offline
 * stands on the cache or the bundled 65.
 */
class VideoChannelListTest {

    private fun file(
        manipuri: String = """[{"name":"A","id":"UCaaaaaaaaaaaaaaaaaaaaaa"}]""",
        hindi: String = """[{"name":"B","id":"UCbbbbbbbbbbbbbbbbbbbbbb"}]""",
        english: String = """[{"name":"C","id":"UCcccccccccccccccccccccc"}]""",
    ) = """{"manipuri":$manipuri,"hindi":$hindi,"english":$english}"""

    @Test
    fun validFileApplies() {
        val shelves = VideoChannelList.parse(file())!!
        assertEquals(listOf("A"), shelves.manipuri.map { it.name })
        assertEquals("UCbbbbbbbbbbbbbbbbbbbbbb", shelves.hindi.single().channelId)
        assertEquals(1, shelves.english.size)
        // A valid remote answer stands over cache and bundled.
        assertEquals(shelves, VideoChannelList.resolve(cachedText = null, remoteText = file()))
    }

    @Test
    fun bundledFallbackIsThe65() {
        val bundled = VideoChannelList.bundled
        assertEquals(20, bundled.manipuri.size)
        assertEquals(19, bundled.hindi.size)
        assertEquals(26, bundled.english.size)
    }

    @Test
    fun invalidFilesAreIgnoredWhole() {
        // Bad channel id.
        assertNull(VideoChannelList.parse(file(manipuri = """[{"name":"A","id":"nope"}]""")))
        // Unknown shelf key.
        assertNull(VideoChannelList.parse(file().replace("\"hindi\"", "\"punjabi\"")))
        // Extra entry key.
        assertNull(
            VideoChannelList.parse(
                file(manipuri = """[{"name":"A","id":"UCaaaaaaaaaaaaaaaaaaaaaa","x":1}]"""),
            ),
        )
        // Blank name, empty shelf, duplicate id across shelves.
        assertNull(VideoChannelList.parse(file(manipuri = """[{"name":" ","id":"UCaaaaaaaaaaaaaaaaaaaaaa"}]""")))
        assertNull(VideoChannelList.parse(file(hindi = "[]")))
        assertNull(
            VideoChannelList.parse(
                file(hindi = """[{"name":"B","id":"UCaaaaaaaaaaaaaaaaaaaaaa"}]"""),
            ),
        )
        // Not JSON at all.
        assertNull(VideoChannelList.parse("<html>404</html>"))
    }

    @Test
    fun oversizedFileAndShelfAreIgnored() {
        val bigShelf = (1..41).joinToString(",", "[", "]") {
            """{"name":"C$it","id":"UC${it.toString().padStart(22, '0')}"}"""
        }
        assertNull(VideoChannelList.parse(file(manipuri = bigShelf)))
        assertNull(VideoChannelList.parse(file() + " ".repeat(70_000)))
    }

    @Test
    fun offlineUsesCacheThenBundled() {
        // No remote answer (offline): the last good cache stands.
        val cached = VideoChannelList.resolve(cachedText = file(), remoteText = null)
        assertEquals(listOf("A"), cached.manipuri.map { it.name })
        // A bad remote answer never displaces the cache.
        val kept = VideoChannelList.resolve(cachedText = file(), remoteText = "garbage")
        assertEquals(cached, kept)
        // First launch / no cache: the bundled 65 stand.
        assertEquals(
            VideoChannelList.bundled,
            VideoChannelList.resolve(cachedText = null, remoteText = null),
        )
        assertEquals(
            VideoChannelList.bundled,
            VideoChannelList.resolve(cachedText = "garbage", remoteText = null),
        )
    }

    @Test
    fun refreshIsAtMostDaily() {
        val day = 24L * 60 * 60 * 1000
        assertTrue(VideoChannelList.shouldRefresh(0L, 1_000L))
        assertFalse(VideoChannelList.shouldRefresh(1_000L, 1_000L + day - 1))
        assertTrue(VideoChannelList.shouldRefresh(1_000L, 1_000L + day))
    }
}
