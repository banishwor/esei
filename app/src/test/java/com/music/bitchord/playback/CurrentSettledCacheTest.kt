package com.music.bitchord.playback

import com.music.bitchord.playback.CurrentSettledCache.Key
import com.music.bitchord.playback.CurrentSettledCache.Validation
import com.music.bitchord.playback.NextSongCacheGate.CurrentState
import com.music.bitchord.playback.NextSongCacheGate.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The settled-storage cache behind the next-song gate, driven the way
 * PlaybackService drives it: a main-thread tick that reads player
 * properties only, an off-main validation when the cache hands one out,
 * and the answer latched for the next tick to publish.
 *
 * What this honestly covers is the decision logic — throttling, latching,
 * stale-generation drops, paused/idle asking storage nothing — against a
 * fake validator that counts its calls and models the real check's
 * contract: strictly read-only (Downloads.hasVerifiedSave, never the
 * pruning verifiedSavedUri), so a validation already running when it is
 * superseded or the player pauses can write nothing however it ends.
 * What it does not cover, because this repo has no Robolectric harness and
 * androidTest needs a device: the real ExoPlayer/PlaybackService wiring,
 * the real Downloads/SmartTrackBuffer/AudioCache checks, the crossfade
 * player swap, and the clear-cache UI path. Those remain phone proof;
 * the scenarios below model their effect on the cache (item change,
 * storage cleared, restart) rather than pretending to run them.
 */
class CurrentSettledCacheTest {

    /**
     * The service loop in miniature. [tick] composes the published gate
     * state from player properties exactly as updateCurrentGateState
     * does; a due validation runs immediately unless the test holds it
     * pending to model a slow IO check.
     */
    private class Harness(throttleMs: Long = 1_000L) {
        val cache = CurrentSettledCache(throttleMs)
        var nowMs = 0L
        var validatorCalls = 0
        /** Writes the validator performed. The real peek has no write path; this stays 0. */
        var writes = 0

        /** What storage would answer for each item, if asked. */
        val storageSettled = mutableMapOf<Key, Boolean>()

        /** Download records by media id, and their metadata, as Downloads holds them. */
        val savedRecords = mutableMapOf<String, String>()
        val savedMetadata = mutableMapOf<String, String>()

        /** Record uris whose file is gone: the peek reports absent, prunes nothing. */
        val missingUris = mutableSetOf<String>()

        /** A validation the test is holding, as a slow IO check would be held. */
        var pending: Validation? = null
            private set

        fun tick(
            key: Key?,
            active: Boolean = true,
            localScheme: Boolean = false,
            bufferedToEnd: Boolean = false,
            durationMs: Long = 240_000L,
            positionMs: Long = 0L,
            bufferedPositionMs: Long = 0L,
            speed: Float = 1f,
            idle: Boolean = false,
            runValidation: Boolean = true,
        ): CurrentState {
            val tick = cache.onTick(key, active, localScheme, bufferedToEnd, nowMs)
            if (tick.supersededPending) {
                // The service cancels the superseded job, but cancellation
                // is cooperative: a check already running still finishes.
                // Tests hold its token and release it after superseding,
                // exactly as a blocking IO call would finish; safety
                // must come from the check being read-only, not from the
                // cancellation. The harness merely stops tracking it as
                // the pending one.
                pending = null
            }
            tick.validation?.let { validation ->
                if (runValidation) complete(validation) else pending = validation
            }
            return NextSongCacheGate.currentState(
                settled = tick.settled,
                durationMs = durationMs,
                positionMs = positionMs,
                bufferedPositionMs = bufferedPositionMs,
                speed = speed,
                idle = idle,
            )
        }

        /**
         * The off-main check, first half: read the record it will judge.
         * Split from [finish] so a test can hold the check here — after
         * reading an obsolete record, before answering — while the
         * record is replaced and the job superseded, as a slow stat
         * would be held in the real service.
         */
        fun begin(validation: Validation): String? {
            validatorCalls++
            return savedRecords[validation.key.mediaId]
        }

        /** The check's second half: judge the record [begin] read. Writes nothing, ever. */
        fun finish(validation: Validation, recorded: String?): Boolean {
            if (pending == validation) pending = null
            val settled = storageSettled[validation.key] == true ||
                (recorded != null && recorded !in missingUris)
            return cache.complete(validation, settled)
        }

        /** The off-main check itself, unheld: read, judge, write nothing. */
        fun complete(validation: Validation): Boolean =
            finish(validation, begin(validation))

        fun advance(ms: Long) {
            nowMs += ms
        }
    }

    private fun key(id: String, uri: String = "bitchord://watch?v=$id") = Key(id, uri)

    /** The AudioCache poll's mapping of a published state into a decision. */
    private fun decide(
        state: CurrentState,
        smartHolding: Boolean = false,
        nextAlreadyWhole: Boolean = false,
        metered: Boolean = false,
    ): Decision = NextSongCacheGate.decide(
        NextSongCacheGate.Inputs(
            currentLocal = state.settled,
            currentFullyCached = false,
            currentSmartCopyComplete = false,
            currentBufferedToEnd = false,
            currentSmartBufferHolding = smartHolding,
            currentRemainingMs = state.remainingMs,
            currentBufferedAheadMs = state.bufferedAheadMs,
            currentIdle = state.idle,
            nextAlreadyWhole = nextAlreadyWhole,
            metered = metered,
        ),
    )

    @Test
    fun `first playing tick validates off the tick and publishes on the next`() {
        val h = Harness()
        h.storageSettled[key("a")] = true
        // The tick that schedules the check cannot already know its answer:
        // settled publishes one tick later, never from the IO thread.
        assertFalse(h.tick(key("a")).settled)
        assertEquals(1, h.validatorCalls)
        assertTrue(h.tick(key("a")).settled)
        assertEquals(1, h.validatorCalls)
    }

    @Test
    fun `unsettled revalidates only after the throttle, never in flight`() {
        val h = Harness()
        h.storageSettled[key("a")] = false
        h.tick(key("a"))
        assertEquals(1, h.validatorCalls)
        h.advance(999)
        h.tick(key("a"))
        assertEquals(1, h.validatorCalls)
        h.advance(1)
        h.tick(key("a"))
        assertEquals(2, h.validatorCalls)

        // A check still running is not duplicated however long it takes.
        val slow = Harness()
        slow.tick(key("a"), runValidation = false)
        slow.advance(60_000)
        slow.tick(key("a"), runValidation = false)
        assertEquals(0, slow.validatorCalls)
        assertEquals(key("a"), slow.pending?.key)
    }

    @Test
    fun `throttle runs from when the check started, not when it answered`() {
        val h = Harness()
        h.tick(key("a"), runValidation = false)
        val validation = h.pending!!
        h.advance(900)
        assertTrue(h.complete(validation)) // answered unsettled at t=900
        h.advance(99)
        h.tick(key("a"))
        assertEquals(1, h.validatorCalls)
        h.advance(1) // t=1000 from the start: due again
        h.tick(key("a"))
        assertEquals(2, h.validatorCalls)
    }

    @Test
    fun `once settled, storage is never asked again for that item`() {
        val h = Harness()
        h.storageSettled[key("a")] = true
        h.tick(key("a"))
        repeat(20) {
            h.advance(60_000)
            assertTrue(h.tick(key("a"), positionMs = it * 1_000L).settled)
        }
        assertEquals(1, h.validatorCalls)
        // Even if storage is then cleared underneath it: the latch stands
        // for the item that is already playing.
        h.storageSettled[key("a")] = false
        h.advance(60_000)
        assertTrue(h.tick(key("a")).settled)
        assertEquals(1, h.validatorCalls)
    }

    @Test
    fun `paused and idle ask storage nothing, but remaining and idle still update`() {
        val h = Harness()
        h.storageSettled[key("a")] = true
        val paused = h.tick(key("a"), active = false, positionMs = 60_000)
        assertFalse(paused.settled) // unknown until it plays; not guessed
        assertEquals(180_000L, paused.remainingMs)
        assertEquals(0, h.validatorCalls)

        val idle = h.tick(key("a"), active = false, idle = true, positionMs = 60_000)
        assertTrue(idle.idle)
        assertEquals(0, h.validatorCalls)
        // Existing fallback semantics survive: idle releases the next song
        // even though storage was never asked.
        assertEquals(Decision.FETCH_WHOLE, decide(idle))

        // Resuming asks, and the answer then stands through later pauses.
        h.tick(key("a"), active = true)
        assertEquals(1, h.validatorCalls)
        assertTrue(h.tick(key("a"), active = false).settled)
        h.advance(60_000)
        assertTrue(h.tick(key("a"), active = false).settled)
        assertEquals(1, h.validatorCalls)
    }

    @Test
    fun `paused ready with no cushion holds bytes until it plays`() {
        val h = Harness()
        h.storageSettled[key("a")] = true
        val paused = h.tick(
            key("a"), active = false, positionMs = 10_000, bufferedPositionMs = 20_000,
        )
        assertEquals(Decision.PREPARE_ONLY, decide(paused))
        h.tick(key("a"), active = true, positionMs = 10_000, bufferedPositionMs = 20_000)
        val playing = h.tick(
            key("a"), active = true, positionMs = 10_000, bufferedPositionMs = 20_000,
        )
        assertEquals(Decision.FETCH_WHOLE, decide(playing))
        // Metered changes nothing, by decision.
        assertEquals(Decision.FETCH_WHOLE, decide(playing, metered = true))
    }

    @Test
    fun `local scheme and buffered to end settle a paused player with no storage call`() {
        val h = Harness()
        assertTrue(
            h.tick(key("a", "file:///music/a.flac"), active = false, localScheme = true)
                .settled,
        )
        assertEquals(0, h.validatorCalls)

        val buffered = Harness()
        assertTrue(
            buffered.tick(key("b"), active = false, bufferedToEnd = true).settled,
        )
        assertEquals(0, buffered.validatorCalls)
        // Buffered-to-end does not latch: a seek that discards the buffer
        // un-settles it, and storage validation resumes on the next
        // playing tick.
        assertFalse(buffered.tick(key("b"), active = true, bufferedToEnd = false).settled)
        assertEquals(1, buffered.validatorCalls)
    }

    @Test
    fun `item change invalidates - queue replacement, rendition swap, same uri new id`() {
        val h = Harness()
        h.storageSettled[key("a")] = true
        h.tick(key("a"))
        assertTrue(h.tick(key("a")).settled)

        // Queue replaced: b starts unknown and validates promptly,
        // unthrottled by a's history.
        assertFalse(h.tick(key("b")).settled)
        assertEquals(2, h.validatorCalls)

        // Same song, swapped rendition uri: a different item to storage.
        h.storageSettled[key("b")] = true
        h.advance(1_000)
        h.tick(key("b"))
        assertTrue(h.tick(key("b")).settled)
        assertFalse(h.tick(key("b", "bitchord://watch?v=b&alt=1")).settled)

        // Same uri under a different media id is likewise a new item.
        val calls = h.validatorCalls
        h.tick(Key("c", "bitchord://watch?v=b&alt=1"))
        assertEquals(calls + 1, h.validatorCalls)

        // Nothing current settles nothing and asks nothing.
        val none = h.tick(null, active = false, idle = true)
        assertFalse(none.settled)
        assertEquals(calls + 1, h.validatorCalls)
    }

    @Test
    fun `stale validation for a previous track never publishes`() {
        val h = Harness()
        h.storageSettled[key("a")] = true
        h.storageSettled[key("b")] = false
        h.tick(key("a"), runValidation = false)
        val staleA = h.pending!!
        // Skip to b before a's check answers: superseded and cancelled,
        // so a is never even asked about.
        assertFalse(h.tick(key("b")).settled)
        assertEquals(1, h.validatorCalls) // b's check only
        // A late answer for a anyway — cancellation is best-effort against
        // a blocking file check — is dropped whole and does not settle b.
        assertFalse(h.cache.complete(staleA, settled = true))
        h.advance(60_000)
        assertFalse(h.tick(key("b")).settled)
    }

    @Test
    fun `returning to the same item is a new generation, old answer still stale`() {
        val h = Harness()
        h.storageSettled[key("a")] = true
        h.tick(key("a"), runValidation = false)
        val firstA = h.pending!!
        h.tick(key("b"))
        // Back to a (repeat-all wrap, queue restored): validated afresh,
        // and the first visit's late answer cannot settle this visit.
        h.tick(key("a"), runValidation = false)
        val secondA = h.pending!!
        assertTrue(secondA.generation > firstA.generation)
        assertFalse(h.cache.complete(firstA, settled = true))
        assertFalse(h.tick(key("a"), runValidation = false).settled)
        assertTrue(h.complete(secondA))
        assertTrue(h.tick(key("a")).settled)
    }

    @Test
    fun `stale answer does not clear the new item's in-flight check`() {
        val h = Harness()
        h.tick(key("a"), runValidation = false)
        val staleA = h.pending!!
        h.tick(key("b"), runValidation = false)
        val pendingB = h.pending!!
        assertFalse(h.cache.complete(staleA, settled = true))
        // b's check is still the one in flight: no duplicate is issued,
        // and its own answer still lands.
        h.advance(60_000)
        h.tick(key("b"), runValidation = false)
        assertEquals(pendingB, h.pending)
        h.storageSettled[key("b")] = true
        assertTrue(h.complete(pendingB))
        assertTrue(h.tick(key("b")).settled)
    }

    @Test
    fun `seek keeps the latch, recomputes remaining, scrubbing paused asks nothing`() {
        val h = Harness()
        h.storageSettled[key("a")] = true
        h.tick(key("a"), positionMs = 10_000)
        val seekedBack = h.tick(key("a"), positionMs = 0)
        assertTrue(seekedBack.settled)
        assertEquals(240_000L, seekedBack.remainingMs)
        val seekedNearEnd = h.tick(key("a"), positionMs = 230_000)
        assertTrue(seekedNearEnd.settled)
        assertEquals(10_000L, seekedNearEnd.remainingMs)
        assertEquals(1, h.validatorCalls)

        // Scrubbing an unsettled song while paused starts no checks; the
        // near-transition fallback still reads the seeked position.
        val scrub = Harness()
        val nearEnd = scrub.tick(
            key("x"), active = false, positionMs = 230_000, bufferedPositionMs = 230_000,
        )
        assertEquals(0, scrub.validatorCalls)
        assertEquals(Decision.FETCH_WHOLE, decide(nearEnd))
    }

    @Test
    fun `repeat one loops on the latch and has no next target, shuffle is an item change`() {
        val h = Harness()
        h.storageSettled[key("a")] = true
        h.tick(key("a"))
        // The loop restarts the same item: settled throughout, storage
        // asked once, and read-ahead still has no next track to fetch.
        repeat(3) {
            assertTrue(h.tick(key("a"), positionMs = 0).settled)
        }
        assertEquals(1, h.validatorCalls)
        assertFalse(NextSongCacheGate.hasNextTrack(0, 0, repeatOne = true))

        // Shuffle lands on a different item: unknown until validated.
        assertFalse(h.tick(key("z")).settled)
        assertEquals(2, h.validatorCalls)
    }

    @Test
    fun `crossfade landing supersedes the outgoing track's check`() {
        val h = Harness()
        h.storageSettled[key("next")] = true
        // Outgoing track still being checked when the blend lands and the
        // incoming track becomes current.
        h.tick(key("outgoing"), runValidation = false)
        val outgoing = h.pending!!
        val landed = h.tick(key("next"))
        assertFalse(landed.settled) // publishes next tick, as ever
        assertEquals(Decision.PREPARE_ONLY, decide(landed))
        assertFalse(h.cache.complete(outgoing, settled = true))
        val settled = h.tick(key("next"), positionMs = 500)
        assertTrue(settled.settled)
        assertEquals(Decision.FETCH_WHOLE, decide(settled))
        // A smart copy still filling still owns the connection over it.
        assertEquals(Decision.PREPARE_ONLY, decide(settled, smartHolding = true))
    }

    @Test
    fun `restart validates afresh - no latch survives a new cache or a cleared queue`() {
        val first = Harness()
        first.storageSettled[key("a")] = true
        first.tick(key("a"))
        assertTrue(first.tick(key("a")).settled)

        // Process restart: a new cache knows nothing about a.
        val restarted = Harness()
        restarted.storageSettled[key("a")] = true
        assertFalse(restarted.tick(key("a")).settled)
        assertEquals(1, restarted.validatorCalls)
        assertTrue(restarted.tick(key("a")).settled)

        // Queue cleared and the same item restored is likewise a fresh
        // visit, not a remembered latch.
        restarted.tick(null, active = false, idle = true)
        assertFalse(restarted.tick(key("a")).settled)
        assertEquals(2, restarted.validatorCalls)
    }

    @Test
    fun `clear cache while paused writes nothing and asks nothing`() {
        // Settled, then cleared under a paused player: no check runs, no
        // write lands, the latch stands — and still stands on resume.
        val h = Harness()
        h.storageSettled[key("a")] = true
        h.tick(key("a"))
        assertTrue(h.tick(key("a")).settled)
        h.storageSettled[key("a")] = false // cache cleared
        h.savedRecords["a"] = "file:///saves/a"
        h.missingUris += "file:///saves/a"
        repeat(5) {
            h.advance(60_000)
            assertTrue(h.tick(key("a"), active = false).settled)
        }
        assertEquals(1, h.validatorCalls)
        assertEquals(0, h.writes)
        assertTrue(h.tick(key("a"), active = true).settled)
        assertEquals(1, h.validatorCalls)

        // Cleared before ever settling, while paused: no check runs, and
        // on resume the read-only peek reports the missing file without
        // pruning its record — cleanup belongs to an explicit path, so
        // the gate honestly holds bytes and writes nothing, however
        // often it re-asks.
        val cleared = Harness()
        cleared.savedRecords["a"] = "file:///saves/a"
        cleared.missingUris += "file:///saves/a"
        repeat(5) {
            cleared.advance(60_000)
            val paused = cleared.tick(
                key("a"), active = false, positionMs = 10_000, bufferedPositionMs = 20_000,
            )
            assertEquals(Decision.PREPARE_ONLY, decide(paused))
        }
        assertEquals(0, cleared.validatorCalls)
        assertEquals(0, cleared.writes)
        cleared.tick(key("a"), active = true, positionMs = 10_000, bufferedPositionMs = 20_000)
        assertEquals(1, cleared.validatorCalls)
        assertEquals(0, cleared.writes)
        assertEquals("file:///saves/a", cleared.savedRecords["a"]) // not pruned
        cleared.advance(60_000)
        cleared.tick(key("a"), active = true, positionMs = 20_000, bufferedPositionMs = 30_000)
        assertEquals(0, cleared.writes) // re-asking writes nothing either
    }

    @Test
    fun `running check superseded after its record is replaced deletes nothing`() {
        val h = Harness()
        // Obsolete record A: its file is gone. The check starts and is
        // held after reading A, as a slow stat would hold it.
        h.savedRecords["a"] = "file:///saves/a-obsolete"
        h.savedMetadata["a"] = "meta-obsolete"
        h.missingUris += "file:///saves/a-obsolete"
        h.tick(key("a"), runValidation = false)
        val validation = h.pending!!
        val recorded = h.begin(validation)
        assertEquals("file:///saves/a-obsolete", recorded)
        // A fresh save replaces the record, metadata and all, and the
        // queue moves on: the running job is superseded and cancelled —
        // but cancellation cannot recall a non-suspending call already
        // inside the check, so releasing it must still be harmless.
        h.savedRecords["a"] = "file:///saves/a-fresh"
        h.savedMetadata["a"] = "meta-fresh"
        h.tick(key("b"))
        assertFalse(h.finish(validation, recorded)) // stale answer dropped
        // The replacement and its metadata survive whole, and the check
        // wrote nothing at any point.
        assertEquals("file:///saves/a-fresh", h.savedRecords["a"])
        assertEquals("meta-fresh", h.savedMetadata["a"])
        assertEquals(0, h.writes)
    }

    @Test
    fun `pause during a running validation writes nothing and asks nothing new`() {
        val h = Harness()
        h.savedRecords["a"] = "file:///saves/a"
        h.savedMetadata["a"] = "meta-a"
        h.tick(key("a"), runValidation = false)
        val validation = h.pending!!
        val recorded = h.begin(validation)
        // Paused while the check is still running: ticks ask storage
        // nothing new, and the held check finishing under the pause
        // latches its answer without writing.
        repeat(5) {
            h.advance(60_000)
            assertFalse(h.tick(key("a"), active = false).settled)
        }
        assertEquals(1, h.validatorCalls)
        assertTrue(h.finish(validation, recorded))
        assertTrue(h.tick(key("a"), active = false).settled)
        assertEquals("file:///saves/a", h.savedRecords["a"])
        assertEquals("meta-a", h.savedMetadata["a"])
        assertEquals(0, h.writes)
    }

    @Test
    fun `answer completed on another thread is visible to the next tick`() {
        val h = Harness()
        h.storageSettled[key("a")] = true
        h.tick(key("a"), runValidation = false)
        val validation = h.pending!!
        val io = Thread { h.complete(validation) }
        io.start()
        io.join()
        assertTrue(h.tick(key("a")).settled)
        assertNull(h.pending)
    }

    @Test
    fun `current state arithmetic - unknown duration, speed floor, cushion floor`() {
        val unknown = NextSongCacheGate.currentState(
            settled = false,
            durationMs = Long.MIN_VALUE + 1, // the player's unset value
            positionMs = 10_000,
            bufferedPositionMs = 5_000,
            speed = 1f,
            idle = false,
        )
        assertNull(unknown.remainingMs)
        assertEquals(0L, unknown.bufferedAheadMs) // never negative

        val pastEnd = NextSongCacheGate.currentState(
            settled = true,
            durationMs = 240_000,
            positionMs = 250_000,
            bufferedPositionMs = 240_000,
            speed = 0f, // floored, not a division by zero
            idle = false,
        )
        assertEquals(0L, pastEnd.remainingMs)

        val doubleSpeed = NextSongCacheGate.currentState(
            settled = false,
            durationMs = 240_000,
            positionMs = 120_000,
            bufferedPositionMs = 240_000,
            speed = 2f,
            idle = true,
        )
        assertEquals(60_000L, doubleSpeed.remainingMs)
        assertEquals(120_000L, doubleSpeed.bufferedAheadMs)
        assertTrue(doubleSpeed.idle)
    }
}
