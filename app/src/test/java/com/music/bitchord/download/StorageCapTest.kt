package com.music.bitchord.download

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S4 (B7): the storage cap never deletes the save under the listener.
 * Protection follows authoritative current identity, not
 * AutoSave.progress — progress is null for >15-minute, Video-origin,
 * local and paused tracks, and at launch before any sampler tick.
 * Identity is uncertain until the service publishes the queue it
 * actually restored; while uncertain, eviction defers entirely.
 */
class StorageCapTest {

    private fun evictable(
        id: String,
        identity: AutoSave.CurrentMediaIdentity,
        protectedUris: Set<String> = identity.protectedIds.map { "file:///$it.enc" }.toSet(),
    ): Boolean = StorageCap.shouldEvict(listOf(id), "file:///$id.enc", identity, protectedUris)

    private fun identity() = AutoSave.CurrentMediaIdentity()

    @Test
    fun currentTrackProtectedWhateverProgressSays() {
        // Playing, paused, >15min, Video-origin and local all reduce to
        // the same fact here: the id is current, progress may be null.
        assertNull(AutoSave.progress.value)
        assertFalse(evictable("playing", identity().authoritative("playing")))
    }

    @Test
    fun aliasIdForSameFileProtected() {
        // A music video and the catalogue track it was saved as are two
        // ids for one file; either current protects the save.
        val current = identity().authoritative("video")
        assertFalse(
            StorageCap.shouldEvict(listOf("catalogue"), "file:///a.enc", current, setOf("file:///a.enc")),
        )
        assertFalse(
            StorageCap.shouldEvict(listOf("video", "catalogue"), "file:///a.enc", current, emptySet()),
        )
    }

    @Test
    fun staleSnapshotRecheckSparesNewlyCurrent() {
        // Snapshot taken while A was current: B looked evictable. By
        // delete time B is current, so the re-check spares it, while A
        // (no longer current) may go.
        assertTrue(evictable("b", identity().authoritative("a")))
        assertFalse(evictable("b", identity().authoritative("b")))
        assertTrue(evictable("a", identity().authoritative("b")))
    }

    @Test
    fun nonCurrentStillEvictedAndKnownEmptyEvicts() {
        assertTrue(evictable("old", identity().authoritative("playing")))
        assertTrue(evictable("old", identity().authoritative(null)))
    }

    @Test
    fun uncertainIdentityDefersAllEviction() {
        // Launch before restore publishes: nothing may go, however old.
        assertFalse(evictable("old", identity()))
        assertFalse(evictable("anything", identity().seeded("a")))
    }

    @Test
    fun lastPlayedSeedVersusActualRestoredPausedB() {
        // Lucy: LastPlayed says A, but party stash / bounded context
        // restored paused B. The seed alone must not let B be deleted,
        // and the authoritative restore publish protects B, freeing A.
        val seeded = identity().seeded("a")
        assertFalse(evictable("b", seeded))
        val restored = seeded.authoritative("b")
        assertFalse(evictable("b", restored))
        assertTrue(evictable("a", restored))
    }

    @Test
    fun launchSeedRacingAuthoritativePublishCannotOverwrite() {
        // Seed lands after the service already published B: ignored.
        val published = identity().authoritative("b").seeded("a")
        assertFalse(evictable("b", published))
        assertTrue(evictable("a", published))
        // Seed lands first, publish second: B wins either way.
        val seededFirst = identity().seeded("a").authoritative("b")
        assertFalse(evictable("b", seededFirst))
        assertTrue(evictable("a", seededFirst))
    }

    @Test
    fun crossfadeProtectsBothBeforeSamplerAndUntilSettled() {
        // Arming/handoff publish both readers; cap enforcement before
        // any sampler tick (or while paused, when none runs) spares
        // incoming B and outgoing A alike. A sampler tick on either
        // side must not drop the other. Settling narrows to B.
        val armed = identity().authoritative("a").transition("a", "b")
        assertFalse(evictable("a", armed))
        assertFalse(evictable("b", armed))
        assertFalse(evictable("b", armed.playing("a")))
        assertFalse(evictable("a", armed.playing("b")))
        val settled = armed.playing("b").authoritative("b")
        assertFalse(evictable("b", settled))
        assertTrue(evictable("a", settled))
    }
}
