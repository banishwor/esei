package com.music.bitchord

import com.music.bitchord.download.SavedSongMetadata
import com.music.bitchord.download.shouldPruneObservedRecord
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Explicit cleanup of a stale download record, held at the exact point
 * the race lives: a check has observed a record whose file is missing,
 * and before it removes anything a fresh save replaces the record.
 *
 * Download names are deterministic, so the replacement can land at the
 * SAME path the check found missing, with metadata identical to the
 * obsolete record's (a re-download reuses the original date-added).
 * URI equality and metadata equality are therefore neither of them
 * record identity; removal is allowed only when both are unchanged
 * AND the file is still missing at removal instant.
 *
 * This models the decision Downloads.forgetObserved makes under its
 * lock, with synthetic records and a real file appearing at the path.
 * It does not run Downloads itself — that needs a device — so the
 * lock discipline and the callers' still-invalid rechecks remain
 * code-read, as with the passive peek's harness.
 */
class DownloadRecordPruneTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun meta(uri: String, dateAddedSeconds: Long = 1_700_000_000L) =
        SavedSongMetadata(
            videoId = "song",
            title = "Title",
            artist = "Artist",
            uri = uri,
            dateAddedSeconds = dateAddedSeconds,
        )

    @Test
    fun `same uri replacement - fresh file at the missing path blocks removal`() {
        val path = File(temp.root, "Artist - Title.m4a")
        val uri = "file://${path.path}"
        // Observed: record names P, file at P is gone. Cleanup is held
        // here, before removal.
        val observedMeta = meta(uri)
        assertFalse(path.exists())
        // A fresh save replaces record and file at the same P. Metadata
        // is identical — date-added is reused on re-download — so only
        // the file's presence can tell the records apart.
        path.writeBytes(ByteArray(64))
        val freshMeta = meta(uri)
        assertTrue(freshMeta == observedMeta)
        // Removal instant: still-invalid is rechecked and now false.
        assertFalse(
            shouldPruneObservedRecord(
                observedUri = uri,
                observedMeta = observedMeta,
                currentUri = uri,
                currentMeta = freshMeta,
                stillInvalid = !path.exists(),
            ),
        )
        assertTrue(path.exists()) // fresh file and its record remain
    }

    @Test
    fun `different uri replacement blocks removal`() {
        val oldUri = "file:///saves/Artist - Title.m4a"
        val freshUri = "file:///saves/Artist - Title (1).m4a"
        assertFalse(
            shouldPruneObservedRecord(
                observedUri = oldUri,
                observedMeta = meta(oldUri),
                currentUri = freshUri,
                currentMeta = meta(freshUri),
                stillInvalid = true, // old path still missing; irrelevant
            ),
        )
    }

    @Test
    fun `changed metadata at the same uri blocks removal`() {
        val uri = "file:///saves/Artist - Title.m4a"
        assertFalse(
            shouldPruneObservedRecord(
                observedUri = uri,
                observedMeta = meta(uri, dateAddedSeconds = 1_700_000_000L),
                currentUri = uri,
                currentMeta = meta(uri, dateAddedSeconds = 1_800_000_000L),
                stillInvalid = true,
            ),
        )
    }

    @Test
    fun `unchanged record whose file is still missing is pruned`() {
        val path = File(temp.root, "Artist - Title.m4a")
        val uri = "file://${path.path}"
        val observedMeta = meta(uri)
        assertTrue(
            shouldPruneObservedRecord(
                observedUri = uri,
                observedMeta = observedMeta,
                currentUri = uri,
                currentMeta = observedMeta,
                stillInvalid = !path.exists(),
            ),
        )
    }

    @Test
    fun `record already gone is not pruned again`() {
        val uri = "file:///saves/Artist - Title.m4a"
        assertFalse(
            shouldPruneObservedRecord(
                observedUri = uri,
                observedMeta = meta(uri),
                currentUri = null,
                currentMeta = null,
                stillInvalid = true,
            ),
        )
    }
}
