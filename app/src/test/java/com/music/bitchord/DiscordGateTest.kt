package com.music.bitchord

import com.music.bitchord.data.discord.DISCORD_RICH_PRESENCE_AVAILABLE
import com.music.bitchord.data.discord.discordPresenceToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DiscordGateTest {

    @Test
    fun `rich presence is unavailable while its entry is hidden`() {
        assertFalse(DISCORD_RICH_PRESENCE_AVAILABLE)
        assertNull(discordPresenceToken("stored-token", enabled = true))
    }

    @Test
    fun `available presence still needs the switch and a token`() {
        assertEquals(
            "stored-token",
            discordPresenceToken("stored-token", enabled = true, available = true),
        )
        assertNull(discordPresenceToken("stored-token", enabled = false, available = true))
        assertNull(discordPresenceToken(" ", enabled = true, available = true))
    }
}
