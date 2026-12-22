package com.music.bitchord.data.settings

/**
 * The player's Audio|Video choice: one global, persistent mode.
 *
 * It is not a second setting beside `preferMusicOnly` — it *is* that
 * setting, read in the words the switch uses. Audio is music-only: a video
 * upload is heard as its audio track and no video stream is ever fetched.
 * Video shows the music-video picture. Anyone who already set
 * `preferMusicOnly` either way keeps exactly that behaviour; a phone that
 * never touched it (including a fresh install) starts in Audio.
 */
enum class AudioVideoMode {
    AUDIO,
    VIDEO;

    /** The stored `preferMusicOnly` value this mode stands for. */
    val preferMusicOnly: Boolean get() = this == AUDIO

    companion object {
        /** Where a phone that never made the choice starts. */
        val DEFAULT: AudioVideoMode = AUDIO

        fun fromPreferMusicOnly(preferMusicOnly: Boolean): AudioVideoMode =
            if (preferMusicOnly) AUDIO else VIDEO

        /** [stored] is the saved value, or null when the choice was never made. */
        fun resolve(stored: Boolean?): AudioVideoMode =
            stored?.let(::fromPreferMusicOnly) ?: DEFAULT
    }
}
