package com.music.bitchord.data.innertube

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AudioTrackTagTest {

    private fun url(xtags: String?, rung: Int = 251) =
        "https://rr1---sn.example.googlevideo.com/videoplayback?itag=$rung" +
            (xtags?.let { "&xtags=${it.replace(":", "%3A").replace("=", "%3D")}" } ?: "")

    @Test
    fun `original and dubbed tracks parse from xtags`() {
        val original = AudioTrackTag.parse(url("acont=original:lang=en-US"))
        assertTrue(original.isOriginal)
        assertFalse(original.isDubbed)
        assertEquals("en-US", original.language)
        assertEquals("original en-US", original.describe())

        val dubbed = AudioTrackTag.parse(url("acont=dubbed-auto:lang=es-419"))
        assertTrue(dubbed.isDubbed)
        assertEquals("es-419", dubbed.language)
        assertEquals("dubbed-auto es-419", dubbed.describe())

        assertTrue(AudioTrackTag.parse(url("acont=dubbed:lang=hi")).isDubbed)
    }

    @Test
    fun `an untagged url is not a dub`() {
        val tag = AudioTrackTag.parse(url(null))
        assertFalse(tag.isDubbed)
        assertNull(tag.language)
        assertEquals("untagged", tag.describe())
        assertFalse(AudioTrackTag.isDubbed("not a url"))
        assertFalse(AudioTrackTag.isDubbed(""))
    }

    @Test
    fun `the original wins over a higher-bitrate dub`() {
        val candidates = listOf(
            134 to url("acont=dubbed-auto:lang=id"),
            125 to url("acont=original:lang=en-US"),
            131 to url("acont=dubbed-auto:lang=es"),
        )
        assertEquals(
            url("acont=original:lang=en-US"),
            AudioTrackTag.pickPreferringOriginal(candidates, Int.MAX_VALUE) { it },
        )
    }

    @Test
    fun `the ceiling still applies within the original track`() {
        val candidates = listOf(
            256 to url("acont=original:lang=en-US", rung = 774),
            128 to url("acont=original:lang=en-US"),
            64 to url("acont=dubbed-auto:lang=fr", rung = 249),
        )
        assertEquals(
            url("acont=original:lang=en-US"),
            AudioTrackTag.pickPreferringOriginal(candidates, 160) { it },
        )
        // Everything original over the ceiling: cheapest original, not the dub.
        assertEquals(
            url("acont=original:lang=en-US", rung = 774),
            AudioTrackTag.pickPreferringOriginal(candidates.filter { it.first != 128 }, 160) { it },
        )
    }

    @Test
    fun `a dub is picked only when nothing else exists`() {
        val dubs = listOf(
            134 to url("acont=dubbed-auto:lang=id"),
            64 to url("acont=dubbed-auto:lang=es"),
        )
        assertEquals(
            url("acont=dubbed-auto:lang=id"),
            AudioTrackTag.pickPreferringOriginal(dubs, Int.MAX_VALUE) { it },
        )
        assertNull(AudioTrackTag.pickPreferringOriginal(emptyList<Pair<Int, String>>(), 128) { it })
    }

    @Test
    fun `untagged candidates keep the old ceiling pick`() {
        val candidates = listOf(
            256 to url(null, rung = 774),
            128 to url(null),
            64 to url(null, rung = 249),
        )
        assertEquals(url(null), AudioTrackTag.pickPreferringOriginal(candidates, 160) { it })
    }
}
