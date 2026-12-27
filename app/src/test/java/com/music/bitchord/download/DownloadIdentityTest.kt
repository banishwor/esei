package com.music.bitchord.download

import com.music.bitchord.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * S5 (audit B3+B8): a download's identity is its track id, not its
 * artist/title filename, and a finished record cannot be lost to a
 * parallel finish.
 */
class DownloadIdentityTest {

    private fun song(id: String) = Song(
        videoId = id,
        title = "Intro",
        artist = "Artist",
        thumbnailUrl = null,
    )

    @Test
    fun `same artist title different ids allocate distinct files`() {
        // The collision source: the filename carries no identity.
        val baseA = DownloadStore.fileNameFor(song("song-a"), "m4a")
        val baseB = DownloadStore.fileNameFor(song("song-b"), "m4a")
        assertEquals(baseA, baseB)

        val reservations = DownloadNameReservations()
        val onDisk = mutableSetOf<String>()
        val nameA = reservations.reserve(baseA) { it in onDisk }
        // Still in flight, nothing on disk yet: the second same-name
        // download must not be handed the first one's destination.
        val nameB = reservations.reserve(baseB) { it in onDisk }
        assertNotEquals(nameA, nameB)
        assertEquals("Artist - Intro.m4a", nameA)
        assertEquals("Artist - Intro (2).m4a", nameB)

        // After A commits, its file keeps the plain name taken, so a
        // third same-name recording suffixes past both.
        onDisk += nameA
        reservations.release(nameA)
        onDisk += nameB
        reservations.release(nameB)
        assertEquals(
            "Artist - Intro (3).m4a",
            reservations.reserve(baseA) { it in onDisk },
        )
    }

    @Test
    fun `parallel same-name reservations never share a destination or part file`() {
        val reservations = DownloadNameReservations()
        val base = DownloadStore.fileNameFor(song("song-a"), "flac")
        val count = 16
        val pool = Executors.newFixedThreadPool(count)
        val start = CountDownLatch(1)
        val names = Collections.synchronizedList(mutableListOf<String>())
        repeat(count) {
            pool.execute {
                start.await()
                names += reservations.reserve(base) { false }
            }
        }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
        assertEquals(count, names.toSet().size)

        // Each transfer's partial file is private to it, even for one name.
        val parts = (1..count).map { partFileName(base, "token-$it") }
        assertEquals(count, parts.toSet().size)
        assertTrue(parts.all { it.endsWith(".part") })
    }

    @Test
    fun `legacy recorded file resolves for its own id and is not adopted by another`() {
        val legacyUri = "file:///data/encrypted/Artist%20-%20Intro.m4a"
        val saved = mapOf("song-a" to legacyUri)
        // Identity proven by the existing record: adoption/resolution
        // for the owning id keeps working exactly as before.
        assertTrue(isOwnedDownload("song-a", legacyUri, saved))
        // Filename alone proves nothing for a different recording.
        assertFalse(isOwnedDownload("song-b", legacyUri, saved))
        // And allocation for song-b suffixes beside the legacy file
        // instead of overwriting or sharing it.
        assertEquals(
            "Artist - Intro (2).m4a",
            allocateDownloadName("Artist - Intro.m4a") { it == "Artist - Intro.m4a" },
        )
    }

    @Test
    fun `deleting one same-name save keeps the other`() {
        val saved = mapOf(
            "song-a" to "file:///data/encrypted/Artist%20-%20Intro.m4a",
            "song-b" to "file:///data/encrypted/Artist%20-%20Intro%20(2).m4a",
        )
        // Distinct files: neither delete is blocked by the other, and
        // each record names only its own file.
        assertFalse(fileStillReferenced("song-a", saved.getValue("song-a"), saved))
        assertFalse(fileStillReferenced("song-b", saved.getValue("song-b"), saved))
        assertNotEquals(saved.getValue("song-a"), saved.getValue("song-b"))

        // Legacy alias: two ids recorded onto one file before identity
        // was enforced. Deleting one must keep the file for the other;
        // only the last referencing record may delete the bytes.
        val aliased = mapOf("song-a" to "file:///x.m4a", "song-b" to "file:///x.m4a")
        assertTrue(fileStillReferenced("song-a", "file:///x.m4a", aliased))
        assertFalse(fileStillReferenced("song-b", "file:///x.m4a", aliased - "song-a"))
    }

    @Test
    fun `parallel finishes both survive in the record and on disk`() {
        val lock = Any()
        val saved = MutableStateFlow<Map<String, String>>(emptyMap())
        val meta = MutableStateFlow<Map<String, String>>(emptyMap())
        val persisted = Collections.synchronizedList(mutableListOf<Map<String, String>>())
        val count = 32
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        repeat(count) { i ->
            pool.execute {
                start.await()
                applyRecordUpdate(
                    lock,
                    saved,
                    meta,
                    savedUpdate = { it + ("song-$i" to "file:///song-$i.m4a") },
                    metaUpdate = { it + ("song-$i" to "meta-$i") },
                ) { savedMap, _ -> persisted += savedMap }
            }
        }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))

        // No finish was overwritten by a racing one, in either map.
        assertEquals(count, saved.value.size)
        assertEquals(count, meta.value.size)
        // Persists serialised with the updates: every snapshot is a
        // superset of the one before, and the last one persisted is
        // the full record — an older map can never land after a newer.
        assertEquals(count, persisted.size)
        persisted.zipWithNext { older, newer ->
            assertTrue(newer.entries.containsAll(older.entries))
        }
        assertEquals(saved.value, persisted.last())
    }
}
