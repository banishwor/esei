package com.music.bitchord.download

import com.music.bitchord.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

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
                ) { savedMap, _ -> persisted += savedMap; true }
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

    @Test
    fun `parallel alias deletes delete the shared bytes exactly once`() {
        // Two ids aliased onto one file, both deleted at once. The
        // claims serialise under the lock: whichever goes first keeps
        // the bytes for the other, the second is last and deletes
        // them. Both keeping would orphan the file uncounted; both
        // deleting would take it from under a live record.
        val lock = Any()
        val uri = "file:///x.m4a"
        val saved = MutableStateFlow(mapOf("song-a" to uri, "song-b" to uri))
        val meta = MutableStateFlow(mapOf("song-a" to "meta-a", "song-b" to "meta-b"))
        val byteDeletes = AtomicInteger(0)
        val claims = Collections.synchronizedList(mutableListOf<DeleteClaim?>())
        val pool = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        listOf("song-a" to "meta-a", "song-b" to "meta-b").forEach { (id, observedMeta) ->
            pool.execute {
                start.await()
                claims += claimRecordForDelete(
                    lock, saved, meta, id, uri, observedMeta,
                    persist = { _, _ -> true },
                    deleteBytes = { byteDeletes.incrementAndGet(); true },
                )
            }
        }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))

        assertEquals(2, claims.size)
        assertTrue(claims.all { it != null })
        assertEquals(1, claims.count { it!!.lastReference })
        assertEquals(1, byteDeletes.get())
        assertTrue(saved.value.isEmpty())
        assertTrue(meta.value.isEmpty())
    }

    @Test
    fun `delete racing a fresh remember never forgets the replacement`() {
        val lock = Any()
        val oldUri = "file:///Artist%20-%20Intro.m4a"
        val newUri = "file:///Artist%20-%20Intro%20(2).m4a"
        val saved = MutableStateFlow(mapOf("song-a" to oldUri))
        val meta = MutableStateFlow(mapOf("song-a" to "meta-old"))
        // The delete observed the old record; a re-download then
        // remembered its suffixed replacement before the claim.
        applyRecordUpdate(
            lock, saved, meta,
            savedUpdate = { it + ("song-a" to newUri) },
            metaUpdate = { it + ("song-a" to "meta-new") },
        ) { _, _ -> true }

        var byteDeletes = 0
        val claim = claimRecordForDelete(
            lock, saved, meta, "song-a", oldUri, "meta-old",
            persist = { _, _ -> true },
            deleteBytes = { byteDeletes++; true },
        )
        // No claim, no bytes touched, replacement record intact.
        assertNull(claim)
        assertEquals(0, byteDeletes)
        assertEquals(newUri, saved.value["song-a"])
        assertEquals("meta-new", meta.value["song-a"])

        // Same for a new alias recorded onto the observed file after
        // the delete looked: the claim sees it and keeps the bytes.
        val aliasSaved = MutableStateFlow(mapOf("song-a" to oldUri))
        val aliasMeta = MutableStateFlow(mapOf("song-a" to "meta-a"))
        applyRecordUpdate(
            lock, aliasSaved, aliasMeta,
            savedUpdate = { it + ("song-b" to oldUri) },
            metaUpdate = { it + ("song-b" to "meta-b") },
        ) { _, _ -> true }
        val aliasClaim = claimRecordForDelete(
            lock, aliasSaved, aliasMeta, "song-a", oldUri, "meta-a",
            persist = { _, _ -> true },
            deleteBytes = { byteDeletes++; true },
        )
        assertNotNull(aliasClaim)
        assertFalse(aliasClaim!!.lastReference)
        assertEquals(0, byteDeletes)
        assertEquals(oldUri, aliasSaved.value["song-b"])
        assertEquals("meta-b", aliasMeta.value["song-b"])
    }

    @Test
    fun `remember cannot interleave between a delete claim and its byte deletion`() {
        // The claim holds the lock through deleteBytes, so a remember
        // arriving mid-delete waits, then lands whole after it —
        // it can neither be forgotten by the claim nor lose its file.
        val lock = Any()
        val oldUri = "file:///old.m4a"
        val newUri = "file:///new.m4a"
        val saved = MutableStateFlow(mapOf("song-a" to oldUri))
        val meta = MutableStateFlow(mapOf("song-a" to "meta-old"))
        val deletingBytes = CountDownLatch(1)
        val finishDelete = CountDownLatch(1)
        val rememberDone = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        val claimFuture = pool.submit<DeleteClaim?> {
            claimRecordForDelete(
                lock, saved, meta, "song-a", oldUri, "meta-old",
                persist = { _, _ -> true },
                deleteBytes = {
                    deletingBytes.countDown()
                    finishDelete.await(30, TimeUnit.SECONDS)
                    true
                },
            )
        }
        assertTrue(deletingBytes.await(30, TimeUnit.SECONDS))
        pool.execute {
            applyRecordUpdate(
                lock, saved, meta,
                savedUpdate = { it + ("song-a" to newUri) },
                metaUpdate = { it + ("song-a" to "meta-new") },
            ) { _, _ -> true }
            rememberDone.countDown()
        }
        // Still blocked on the lock while the claimed bytes delete.
        assertFalse(rememberDone.await(300, TimeUnit.MILLISECONDS))
        finishDelete.countDown()
        val claim = claimFuture.get(30, TimeUnit.SECONDS)
        assertTrue(rememberDone.await(30, TimeUnit.SECONDS))
        pool.shutdown()

        assertNotNull(claim)
        assertTrue(claim!!.lastReference)
        assertTrue(claim.bytesDeleted)
        assertEquals(newUri, saved.value["song-a"])
        assertEquals("meta-new", meta.value["song-a"])
    }

    @Test
    fun `a failed record persist is retried once and then surfaced`() {
        var attempts = 0
        assertTrue(persistWithRetry { ++attempts > 1 })
        assertEquals(2, attempts)

        attempts = 0
        assertFalse(persistWithRetry { attempts++; false })
        assertEquals(2, attempts)

        attempts = 0
        assertTrue(persistWithRetry { attempts++; true })
        assertEquals(1, attempts)

        // The failure reaches the record caller, so remember() can
        // refuse to report a non-durable save as done.
        val lock = Any()
        val saved = MutableStateFlow<Map<String, String>>(emptyMap())
        val meta = MutableStateFlow<Map<String, String>>(emptyMap())
        assertFalse(
            applyRecordUpdate(
                lock, saved, meta,
                savedUpdate = { it + ("song-a" to "file:///x.m4a") },
                metaUpdate = { it + ("song-a" to "meta-a") },
            ) { _, _ -> false },
        )
        // A delete whose removal will not persist does not touch the
        // bytes and restores the exact record, visible and retryable.
        var byteDeletes = 0
        val claim = claimRecordForDelete(
            lock, saved, meta, "song-a", "file:///x.m4a", "meta-a",
            persist = { _, _ -> false },
            deleteBytes = { byteDeletes++; true },
        )
        assertNotNull(claim)
        assertFalse(claim!!.completed)
        assertFalse(claim.persisted)
        assertEquals(0, byteDeletes)
        assertEquals("file:///x.m4a", saved.value["song-a"])
        assertEquals("meta-a", meta.value["song-a"])
    }

    @Test
    fun `failed physical delete restores the record and a retry succeeds`() {
        val lock = Any()
        val uri = "file:///x.m4a"
        val saved = MutableStateFlow(mapOf("song-a" to uri))
        val meta = MutableStateFlow(mapOf("song-a" to "meta-a"))
        val persistedStates = Collections.synchronizedList(mutableListOf<Map<String, String>>())

        // Injected failure: the last reference's bytes will not go.
        val failed = claimRecordForDelete(
            lock, saved, meta, "song-a", uri, "meta-a",
            persist = { savedMap, _ -> persistedStates += savedMap; true },
            deleteBytes = { false },
        )
        assertNotNull(failed)
        assertTrue(failed!!.lastReference)
        assertFalse(failed.bytesDeleted)
        assertFalse(failed.completed)
        // Exact record and metadata remain, and the restored state
        // is what was last persisted — not an invisible orphan.
        assertEquals(uri, saved.value["song-a"])
        assertEquals("meta-a", meta.value["song-a"])
        assertEquals(saved.value, persistedStates.last())

        // Retry with the fault cleared completes the same delete.
        val retried = claimRecordForDelete(
            lock, saved, meta, "song-a", uri, "meta-a",
            persist = { savedMap, _ -> persistedStates += savedMap; true },
            deleteBytes = { true },
        )
        assertNotNull(retried)
        assertTrue(retried!!.completed)
        assertTrue(retried.bytesDeleted)
        assertTrue(saved.value.isEmpty())
        assertTrue(meta.value.isEmpty())
        assertEquals(saved.value, persistedStates.last())
    }

    @Test
    fun `cap claim refuses whole when one observed alias was replaced`() {
        // Lucy #68 integration: the cap snapshot judged A+B on one
        // file; B was then replaced while earlier deletions ran.
        // Claiming by id alone would remove the replacement on the
        // snapshot's eligibility. The exact-record claim refuses
        // whole: neither record is touched, no bytes deleted.
        val lock = Any()
        val uri = "file:///x.m4a"
        val saved = MutableStateFlow(mapOf("song-a" to uri, "song-b" to uri))
        val meta = MutableStateFlow(mapOf("song-a" to "meta-a", "song-b" to "meta-b"))
        val observed = mapOf(
            "song-a" to (uri to "meta-a"),
            "song-b" to (uri to "meta-b"),
        )
        applyRecordUpdate(
            lock, saved, meta,
            savedUpdate = { it + ("song-b" to "file:///x-new.m4a") },
            metaUpdate = { it + ("song-b" to "meta-b-new") },
        ) { _, _ -> true }

        var byteDeletes = 0
        val claim = claimRecordsForDelete(
            lock, saved, meta, observed,
            persist = { _, _ -> true },
            deleteBytes = { byteDeletes++; true },
            onlyIfLastReference = true,
        )
        assertNull(claim)
        assertEquals(0, byteDeletes)
        assertEquals(uri, saved.value["song-a"])
        assertEquals("meta-a", meta.value["song-a"])
        assertEquals("file:///x-new.m4a", saved.value["song-b"])
        assertEquals("meta-b-new", meta.value["song-b"])

        // Same refusal when the file itself changed under an
        // identical-looking record (same path, same metadata):
        // stillObserved is judged inside the claim lock.
        val fileClaim = claimRecordsForDelete(
            lock, saved, meta,
            mapOf("song-a" to (uri to "meta-a")),
            persist = { _, _ -> true },
            deleteBytes = { byteDeletes++; true },
            onlyIfLastReference = true,
            stillObserved = { false },
        )
        assertNull(fileClaim)
        assertEquals(0, byteDeletes)
        assertEquals(uri, saved.value["song-a"])
    }

    @Test
    fun `only-if-last claim refuses when a surviving alias keeps the bytes`() {
        // A new alias recorded after the snapshot means removing
        // the observed ids would free no bytes. The cap's claim
        // refuses untouched rather than stripping records for
        // nothing; the plain claim still removes its own alias.
        val lock = Any()
        val uri = "file:///x.m4a"
        val saved = MutableStateFlow(
            mapOf("song-a" to uri, "song-b" to uri, "song-c" to uri),
        )
        val meta = MutableStateFlow(
            mapOf("song-a" to "meta-a", "song-b" to "meta-b", "song-c" to "meta-c"),
        )
        var byteDeletes = 0
        val claim = claimRecordsForDelete(
            lock, saved, meta,
            mapOf("song-a" to (uri to "meta-a"), "song-b" to (uri to "meta-b")),
            persist = { _, _ -> true },
            deleteBytes = { byteDeletes++; true },
            onlyIfLastReference = true,
        )
        assertNull(claim)
        assertEquals(0, byteDeletes)
        assertEquals(3, saved.value.size)
        assertEquals(3, meta.value.size)
    }

    @Test
    fun `failed byte delete restores every alias record and retry frees`() {
        val lock = Any()
        val uri = "file:///x.m4a"
        val saved = MutableStateFlow(mapOf("song-a" to uri, "song-b" to uri))
        val meta = MutableStateFlow(mapOf("song-a" to "meta-a", "song-b" to "meta-b"))
        val observed = mapOf(
            "song-a" to (uri to "meta-a"),
            "song-b" to (uri to "meta-b"),
        )
        val failed = claimRecordsForDelete(
            lock, saved, meta, observed,
            persist = { _, _ -> true },
            deleteBytes = { false },
            onlyIfLastReference = true,
        )
        assertNotNull(failed)
        assertFalse(failed!!.completed)
        assertFalse(failed.bytesDeleted)
        assertEquals(mapOf("song-a" to uri, "song-b" to uri), saved.value)
        assertEquals(mapOf("song-a" to "meta-a", "song-b" to "meta-b"), meta.value)

        val retried = claimRecordsForDelete(
            lock, saved, meta, observed,
            persist = { _, _ -> true },
            deleteBytes = { true },
            onlyIfLastReference = true,
        )
        assertNotNull(retried)
        assertTrue(retried!!.completed)
        assertTrue(retried.lastReference)
        assertTrue(retried.bytesDeleted)
        assertTrue(saved.value.isEmpty())
        assertTrue(meta.value.isEmpty())
    }
}
