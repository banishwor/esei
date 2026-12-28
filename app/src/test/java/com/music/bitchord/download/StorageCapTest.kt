package com.music.bitchord.download

import org.junit.Assert.assertEquals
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
    fun newlyLikedAfterSnapshotSparedAtDeleteTime() {
        // Snapshot: B unliked, evictable. While earlier deletions run
        // the listener likes B — by uri (Liked playlist) or by id
        // (account LIKE) — so the delete-time re-read spares it, while
        // an untouched candidate still goes.
        val current = identity().authoritative("playing")
        assertTrue(evictable("b", current))
        assertFalse(
            StorageCap.shouldEvict(
                listOf("b"), "file:///b.enc", current, emptySet(),
                likedUris = setOf("file:///b.enc"),
            ),
        )
        assertFalse(
            StorageCap.shouldEvict(
                listOf("b"), "file:///b.enc", current, emptySet(),
                likedIds = setOf("b"),
            ),
        )
        // Alias ids: liking either id for the file spares the save.
        assertFalse(
            StorageCap.shouldEvict(
                listOf("video", "catalogue"), "file:///b.enc", current, emptySet(),
                likedIds = setOf("catalogue"),
            ),
        )
        assertTrue(
            StorageCap.shouldEvict(
                listOf("c"), "file:///c.enc", current, emptySet(),
                likedUris = setOf("file:///b.enc"), likedIds = setOf("b"),
            ),
        )
    }

    @Test
    fun newlyInFlightAfterSnapshotSparedAtDeleteTime() {
        // Snapshot: B idle, evictable. A re-download of B is then
        // queued/running while earlier deletions run, so the
        // delete-time re-read spares it; others still go.
        val current = identity().authoritative("playing")
        assertTrue(evictable("b", current))
        assertFalse(
            StorageCap.shouldEvict(
                listOf("b"), "file:///b.enc", current, emptySet(),
                inFlightIds = setOf("b"),
            ),
        )
        assertFalse(
            StorageCap.shouldEvict(
                listOf("video", "catalogue"), "file:///b.enc", current, emptySet(),
                inFlightIds = setOf("video"),
            ),
        )
        assertTrue(
            StorageCap.shouldEvict(
                listOf("c"), "file:///c.enc", current, emptySet(),
                inFlightIds = setOf("b"),
            ),
        )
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

    @Test
    fun freedBytesOnlyWhenClaimActuallyDeletedTheBytes() {
        // Lucy #68 integration: the cap deducted the snapshot size
        // and logged "removed" whatever the delete did. Only a
        // completed last-reference claim whose bytes went frees
        // anything; refused, failed and alias-only free nothing.
        val uri = "file:///a.enc"
        assertEquals(
            1_000L,
            StorageCap.freedBytes(
                1_000L,
                DeleteClaim(uri, lastReference = true, bytesDeleted = true,
                    persisted = true, completed = true),
            ),
        )
        assertEquals(0L, StorageCap.freedBytes(1_000L, null))
        assertEquals(
            0L,
            StorageCap.freedBytes(
                1_000L,
                DeleteClaim(uri, lastReference = true, bytesDeleted = false,
                    persisted = true, completed = false),
            ),
        )
        assertEquals(
            0L,
            StorageCap.freedBytes(
                1_000L,
                DeleteClaim(uri, lastReference = false, bytesDeleted = false,
                    persisted = true, completed = true),
            ),
        )
    }
}
