package com.music.bitchord.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S4 (B7): the storage cap never deletes the save under the listener.
 * Protection follows the current media id, not AutoSave.progress —
 * progress is null for >15-minute, Video-origin, local and paused
 * tracks, and at launch before any sampler tick.
 */
class StorageCapTest {

    @Test
    fun currentTrackProtectedWhateverProgressSays() {
        // Playing, paused, >15min, Video-origin and local all reduce to
        // the same fact here: the id is current, progress may be null.
        AutoSave.noteCurrentMedia("playing")
        assertEquals("playing", AutoSave.currentMediaId.value)
        assertNull(AutoSave.progress.value)
        assertFalse(
            StorageCap.shouldEvict(listOf("playing"), "file:///a.enc", "playing", "file:///a.enc"),
        )
    }

    @Test
    fun aliasIdForSameFileProtected() {
        // A music video and the catalogue track it was saved as are two
        // ids for one file; either current protects the save.
        assertFalse(
            StorageCap.shouldEvict(listOf("catalogue"), "file:///a.enc", "video", "file:///a.enc"),
        )
        assertFalse(
            StorageCap.shouldEvict(listOf("video", "catalogue"), "file:///a.enc", "video", null),
        )
    }

    @Test
    fun staleSnapshotRecheckSparesNewlyCurrent() {
        // Snapshot taken while A was current: B looked evictable. By
        // delete time B is current, so the re-check spares it, while A
        // (no longer current) may go.
        assertTrue(StorageCap.shouldEvict(listOf("b"), "file:///b.enc", "a", "file:///a.enc"))
        assertFalse(StorageCap.shouldEvict(listOf("b"), "file:///b.enc", "b", "file:///b.enc"))
        assertTrue(StorageCap.shouldEvict(listOf("a"), "file:///a.enc", "b", "file:///b.enc"))
    }

    @Test
    fun nonCurrentStillEvictedAndNoCurrentEvicts() {
        assertTrue(StorageCap.shouldEvict(listOf("old"), "file:///old.enc", "playing", "file:///a.enc"))
        assertTrue(StorageCap.shouldEvict(listOf("old"), "file:///old.enc", null, null))
    }

    @Test
    fun launchSeedProtectsRestoredCurrent() {
        // BitChordApplication seeds noteCurrentMedia from the restored
        // queue before the launch enforce; that id alone protects.
        AutoSave.noteCurrentMedia("restored")
        val currentId = AutoSave.currentMediaId.value
        assertFalse(
            StorageCap.shouldEvict(listOf("restored"), "file:///r.enc", currentId, "file:///r.enc"),
        )
        AutoSave.noteCurrentMedia(null)
        assertNull(AutoSave.currentMediaId.value)
    }
}
