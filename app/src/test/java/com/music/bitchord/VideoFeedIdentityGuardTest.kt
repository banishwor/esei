package com.music.bitchord

import com.music.bitchord.ui.VideoFeedIdentityGuard
import com.music.bitchord.ui.listenerCacheKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Video feed's subscriptions shelf belongs to the signed-in
 * listener. Two mocked listeners with distinct subscriptions pin
 * the transitions Lucy flagged: a switch while the old listener's
 * fetch is still pending, and sign-out then revisiting Video —
 * neither may leave the old listener's rows on screen.
 */
class VideoFeedIdentityGuardTest {

    private val listenerA = listenerCacheKey("acctA", "personal")
    private val listenerB = listenerCacheKey("acctB", "personal")

    /** A mocked feed fetch: rows land only if the guard accepts them. */
    private class MockedFeed(private val guard: VideoFeedIdentityGuard) {
        var shown: List<String> = emptyList()
            private set

        fun publish(generation: Int, identity: String?, current: String?, rows: List<String>) {
            if (guard.accepts(generation, identity, current)) shown = rows
        }

        fun clear() {
            shown = emptyList()
        }
    }

    @Test
    fun `switch while pending rejects the old listener's subscriptions`() {
        val guard = VideoFeedIdentityGuard()
        val feed = MockedFeed(guard)

        // A opens Video; the fetch is still in flight.
        val fetchA = guard.begin(listenerA)
        // Switch to B: the cached feed is invalidated and cleared,
        // then B's own fetch begins.
        guard.invalidate()
        feed.clear()
        val fetchB = guard.begin(listenerB)

        // A's pending answer lands late — rejected, nothing of A's shows.
        feed.publish(fetchA, listenerA, listenerB, listOf("A subscription"))
        assertEquals(emptyList<String>(), feed.shown)

        // B's answer publishes under B.
        feed.publish(fetchB, listenerB, listenerB, listOf("B subscription"))
        assertEquals(listOf("B subscription"), feed.shown)
    }

    @Test
    fun `sign out then revisit shows no subscriptions`() {
        val guard = VideoFeedIdentityGuard()
        val feed = MockedFeed(guard)

        val fetchA = guard.begin(listenerA)
        feed.publish(fetchA, listenerA, listenerA, listOf("A subscription"))
        assertEquals(listOf("A subscription"), feed.shown)

        // Sign out: invalidate + clear, then the signed-out reload.
        guard.invalidate()
        feed.clear()
        val signedOutFetch = guard.begin(null)

        // A late answer from before sign-out is rejected, and the
        // signed-out feed publishes with no subscriptions row.
        feed.publish(fetchA, listenerA, null, listOf("A subscription"))
        assertEquals(emptyList<String>(), feed.shown)
        feed.publish(signedOutFetch, null, null, listOf("New Manipuri songs"))
        assertEquals(listOf("New Manipuri songs"), feed.shown)
    }

    @Test
    fun `a newer fetch for the same listener supersedes the older`() {
        val guard = VideoFeedIdentityGuard()
        val first = guard.begin(listenerA)
        val refresh = guard.begin(listenerA)
        assertFalse(guard.accepts(first, listenerA, listenerA))
        assertTrue(guard.accepts(refresh, listenerA, listenerA))
    }

    @Test
    fun `an answer for another profile of the same account is rejected`() {
        val guard = VideoFeedIdentityGuard()
        val personal = listenerCacheKey("acctA", "personal")
        val brand = listenerCacheKey("acctA", "brand")
        val fetch = guard.begin(personal)
        assertFalse(guard.accepts(fetch, personal, brand))
        assertTrue(guard.accepts(fetch, personal, personal))
    }
}
