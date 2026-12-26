package com.music.bitchord.data.innertube

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Which language track a googlevideo audio URL carries, read off its `xtags`
 * parameter: `acont=original:lang=en-US` for the track the video was recorded
 * in, `acont=dubbed-auto:lang=es-419` (or `dubbed`) for a multi-language dub.
 *
 * YouTube serves every language at the same itags, and a dub can carry a
 * higher bitrate than the original, so a picker that scores formats by codec
 * and bitrate alone — InnerTubeX's, and this app's NewPipe fallback before
 * this — can land on any language. Nothing else in the minted URL says which
 * track it is: the player response's `audioTrack` block is consumed inside
 * InnerTubeX and never reaches this app.
 *
 * A URL with no `xtags` (a single-track video, or a client that strips it)
 * parses as untagged and is treated as not dubbed: behaviour for those is
 * exactly what it was before multi-language tracks existed.
 */
internal object AudioTrackTag {

    class Tag(val content: String?, val language: String?) {
        val isDubbed: Boolean get() = content?.startsWith("dubbed") == true
        val isOriginal: Boolean get() = content == "original"

        /** For the track log: `original en-US`, `dubbed-auto es-419`, `untagged`. */
        fun describe(): String =
            if (content == null) "untagged" else "$content ${language ?: "?"}"
    }

    fun parse(url: String): Tag {
        val xtags = url.toHttpUrlOrNull()?.queryParameter("xtags") ?: return Tag(null, null)
        var content: String? = null
        var language: String? = null
        for (pair in xtags.split(':')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            when (pair.substring(0, eq)) {
                "acont" -> content = pair.substring(eq + 1).ifEmpty { null }
                "lang" -> language = pair.substring(eq + 1).ifEmpty { null }
            }
        }
        return Tag(content, language)
    }

    fun isDubbed(url: String): Boolean = parse(url).isDubbed

    /**
     * [StreamResolver]'s ceiling pick, with the original-language track
     * winning over every dub before bitrate is considered: highest at or
     * under [maxKbps] among the non-dubbed candidates, the cheapest of those
     * if all are over, and a dub only when no candidate is non-dubbed — a
     * dubbed track still beats silence.
     */
    fun <T> pickPreferringOriginal(
        candidates: List<Pair<Int, T>>,
        maxKbps: Int,
        urlOf: (T) -> String,
    ): T? {
        if (candidates.isEmpty()) return null
        val nonDubbed = candidates.filterNot { isDubbed(urlOf(it.second)) }
        val pool = nonDubbed.ifEmpty { candidates }
        val withinBudget = pool.filter { it.first <= maxKbps }
        return (withinBudget.maxByOrNull { it.first } ?: pool.minByOrNull { it.first })?.second
    }
}
