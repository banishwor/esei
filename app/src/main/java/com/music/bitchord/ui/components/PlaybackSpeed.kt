package com.music.bitchord.ui.components

import java.util.Locale
import kotlin.math.abs

/**
 * The playback-speed picker's arithmetic, kept apart from its rows so it can
 * be tested without a composition.
 *
 * The rate itself is [com.music.bitchord.data.settings.AppSettings.playbackSpeed]:
 * the service applies it to the audio player the moment it changes, and the
 * video picture is held to the audio's rate, so one choice covers a song and
 * its music video alike.
 */
object PlaybackSpeeds {
    /** Offered rates, slowest first. 1x is the recording as made. */
    val PRESETS: List<Float> = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

    const val NORMAL: Float = 1f

    /**
     * Bounds for a stored rate, wider than the presets: a value written by
     * anything else — an older build, a restored backup — is pulled back to
     * something a player can actually run at rather than trusted as read.
     */
    const val MIN: Float = 0.25f
    const val MAX: Float = 3f

    fun clamp(value: Float): Float =
        if (value.isNaN()) NORMAL else value.coerceIn(MIN, MAX)

    /** Whether [current] is [preset], allowing for float storage wobble. */
    fun isSelected(current: Float, preset: Float): Boolean =
        abs(clamp(current) - preset) < 0.01f

    fun isNormal(current: Float): Boolean = isSelected(current, NORMAL)

    /** "1x", "0.5x", "1.25x" — no trailing zeros, dot whatever the locale. */
    fun format(value: Float): String {
        val text = String.format(Locale.ROOT, "%.2f", clamp(value))
            .trimEnd('0')
            .trimEnd('.')
        return text + "x"
    }
}
