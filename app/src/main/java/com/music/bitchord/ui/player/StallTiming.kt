package com.music.bitchord.ui.player

/**
 * Timings for one picture load and the buffering episodes after it, for the
 * debug / Copy Log only.
 *
 * Why: "the video took ages" and "the quality switch jumped" were both
 * unanswerable from a pasted log — the lines said what was asked for and
 * that a frame landed, never how long resolve, stream-open and buffering
 * each took, nor how far the picture sat from the audio when its first
 * frame landed. These numbers split the wait into its parts, and the
 * drift at first frame is the proof a quality reload kept the position.
 *
 * Timings and positions only: no title, no query, nothing that identifies
 * what was watched beyond the track the log line is already filed under.
 * Pure and clock-fed so the edges are unit-tested; the engine feeds it
 * `SystemClock.elapsedRealtime()` and logs what it returns.
 */
internal class StallTiming {

    /** A completed load: how the wait split, and where the picture landed. */
    data class FirstFrame(
        val cap: Int,
        /** Asking for the picture to a stream in hand (cache hits near 0). */
        val resolveMs: Long,
        /** Stream opened to its first frame on screen. */
        val openToFrameMs: Long,
        val totalMs: Long,
        val audioPositionMs: Long,
        val picturePositionMs: Long,
    ) {
        /** Picture minus audio at first frame; near 0 means no jump. */
        val driftMs: Long get() = picturePositionMs - audioPositionMs
    }

    /** A buffering episode worth a log line. */
    data class Buffering(
        val cap: Int,
        val durationMs: Long,
        /** Playhead where the episode began. */
        val atPositionMs: Long,
        /** True before the first frame (the opening wait), false mid-play. */
        val initial: Boolean,
    )

    private var cap = 0
    private var loadStartedAt: Long? = null
    private var streamOpenedAt: Long? = null
    private var firstFrameSeen = false
    private var bufferingStartedAt: Long? = null
    private var bufferingAtPositionMs = 0L

    /** A picture load begins (a track change, or a quality reload). */
    fun begin(nowMs: Long, cap: Int) {
        reset()
        this.cap = cap
        loadStartedAt = nowMs
    }

    /** The resolved stream is being opened. */
    fun streamOpened(nowMs: Long) {
        if (loadStartedAt != null && streamOpenedAt == null) streamOpenedAt = nowMs
    }

    /**
     * The load's first frame landed; null for repaints and for frames with
     * no load behind them, so each load logs exactly once.
     */
    fun firstFrame(nowMs: Long, audioPositionMs: Long, picturePositionMs: Long): FirstFrame? {
        val started = loadStartedAt ?: return null
        if (firstFrameSeen) return null
        firstFrameSeen = true
        val opened = streamOpenedAt ?: started
        return FirstFrame(
            cap = cap,
            resolveMs = (opened - started).coerceAtLeast(0L),
            openToFrameMs = (nowMs - opened).coerceAtLeast(0L),
            totalMs = (nowMs - started).coerceAtLeast(0L),
            audioPositionMs = audioPositionMs.coerceAtLeast(0L),
            picturePositionMs = picturePositionMs.coerceAtLeast(0L),
        )
    }

    fun bufferingStarted(nowMs: Long, atPositionMs: Long) {
        if (bufferingStartedAt != null) return
        bufferingStartedAt = nowMs
        bufferingAtPositionMs = atPositionMs.coerceAtLeast(0L)
    }

    /**
     * Buffering ended. Null when there was no episode, or it was shorter
     * than [MIN_LOGGED_BUFFERING_MS] — a seek landing is not a stall, and
     * logging every one would bury the episodes that are.
     */
    fun bufferingEnded(nowMs: Long): Buffering? {
        val started = bufferingStartedAt ?: return null
        bufferingStartedAt = null
        val duration = (nowMs - started).coerceAtLeast(0L)
        if (duration < MIN_LOGGED_BUFFERING_MS) return null
        return Buffering(
            cap = cap,
            durationMs = duration,
            atPositionMs = bufferingAtPositionMs,
            initial = !firstFrameSeen,
        )
    }

    /** The picture went away; an unfinished load or episode logs nothing. */
    fun reset() {
        cap = 0
        loadStartedAt = null
        streamOpenedAt = null
        firstFrameSeen = false
        bufferingStartedAt = null
        bufferingAtPositionMs = 0L
    }

    companion object {
        const val MIN_LOGGED_BUFFERING_MS = 250L
    }
}
