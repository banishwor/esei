package com.music.bitchord.data.discord

/**
 * Esei does not offer Discord Rich Presence: its settings entry is hidden, so
 * a token connected before that decision must not keep publishing with no UI
 * left to disconnect it. Restoring the feature means restoring the entry and
 * flipping this gate together.
 */
const val DISCORD_RICH_PRESENCE_AVAILABLE = false

/** The token playback may publish with, or null when presence must stay off. */
internal fun discordPresenceToken(
    token: String,
    enabled: Boolean,
    available: Boolean = DISCORD_RICH_PRESENCE_AVAILABLE,
): String? = token.takeIf { available && enabled && it.isNotBlank() }
