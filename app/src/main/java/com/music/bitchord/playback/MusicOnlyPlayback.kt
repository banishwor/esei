package com.music.bitchord.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.isVideoTabOrigin
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Replace music videos with tracks": a music video is heard as its catalogue
 * song, and never starts as the video first.
 *
 * [PlaybackService] converts the playing row and the next one, so a blend into
 * the next track is planned against the song rather than found to be a video
 * when it arrives. A converted row is an ordinary audio row — no `&m=1`, not
 * video-origin — which is all it takes for Automix, crossfade and the source
 * upgrade path to treat it like any other song. See [asMusicOnlyOf].
 *
 * The audio row comes from an installed addon when one has the recording, and
 * otherwise from YouTube Music's own audio version. Both lookups run at once,
 * so a slow addon cannot delay YouTube's answer; see
 * [ADDON_PREFERENCE_WINDOW_MS].
 *
 * Until a row has its answer its bytes are held above the cache, at
 * [holdingFactory], the same way [DirectSourceGate] holds a track at the
 * resolver: above, because a video already on disk would otherwise start at
 * once. The player sits buffering meanwhile, and replacing the row interrupts
 * the loader thread, which ends the wait.
 *
 * A row with no audio version is let go — see [settle] — and plays the
 * original upload's audio under its artwork, rather than leaving the listener
 * with a failure. Audio mode never fetches the video stream: see
 * [showsPicture].
 */
object MusicOnlyPlayback {

    private const val TAG = "BitChord"

    /** How long a row waits for its audio version before playing the original music video. */
    const val ANSWER_TIMEOUT_MS = 15_000L

    /**
     * How long YouTube's audio answer waits for a slower addon match before it
     * wins. An addon that answers by then is preferred; one still searching
     * after it is cancelled, so the setting never pays a slow catalogue's
     * latency on top of YouTube's own.
     */
    const val ADDON_PREFERENCE_WINDOW_MS = 400L

    /** The hold's own limit, past [ANSWER_TIMEOUT_MS]: nothing may wait on the service forever. */
    private const val HOLD_LIMIT_MS = ANSWER_TIMEOUT_MS + 5_000L

    /**
     * The listener's per-track picture choices, made from the song menu:
     * [PictureOverrides.kept] videos show their picture despite Audio mode,
     * [PictureOverrides.hidden] videos hide it despite Video mode. A choice
     * lasts for this play of the track — moving to another track clears it
     * ([forgetOverridesExcept]), and changing the mode clears all of them
     * ([reset]) — so a replay always starts from the global preference.
     */
    private val overrides = MutableStateFlow(PictureOverrides())

    /**
     * Queue rows started from the Video tab's watch page carry this as
     * their playback-source id, AutoPlay rows included (they copy the
     * seed's source). It is the watch-context marker: Phase 1D's
     * no-auto-download rule reads the same flag, so it must survive
     * leaving the page and moving through Up next, and only end when
     * playback leaves the watch queue or the listener picks Listen only.
     */
    const val WATCH_SOURCE_ID = "esei:video-watch"

    private val watchContext = MutableStateFlow(WatchContext())

    /**
     * The latch is persisted (AppSettings) so a kill/reboot after
     * "Listen only" or closing the PiP restores the queue in the
     * music place instead of reactivating the watch context off
     * the restored rows' marker — picture back, auto-save paused
     * again. Seeded once, lazily, because this object can be
     * touched before AppSettings has read its preferences; until
     * then the latch is unknown, not absent.
     */
    private var latchRestored = false

    private fun ensureLatchRestored() {
        if (latchRestored) return
        val stored = AppSettings.watchLatchOrNull() ?: return
        latchRestored = true
        watchContext.value = WatchContext.restored(WatchLatch.fromName(stored))
    }

    /** Live watch-context read, for Compose and the mini player. */
    fun watchContextActive(): Boolean {
        ensureLatchRestored()
        return decisions >= 0 && watchContext.value.active
    }

    /**
     * The listener deliberately opened a video to watch — a feed,
     * search or channel tap into the watch page, or a tap on the
     * in-app PiP window: picture on, mode
     * untouched, and any "Listen only" conversion ends here, so
     * auto-save pauses from this deliberate watch until "Listen
     * only" — or closing the PiP window — resumes it. Merely
     * browsing the Video tab never calls this and never pauses a
     * converted queue. The tapped track's
     * per-track picture choice is dropped, so a "Listen only" hide
     * on that same track cannot leave the watch page pictureless.
     */
    fun enterWatchContext(videoId: String? = null) = decide {
        watchContext.update { it.enter() }
        if (videoId != null) overrides.update { it.clear(videoId) }
    }

    /**
     * "Listen only" from the watch page or the song menu: the queue
     * moves to the music place — picture off by default for the whole
     * watch queue, latched so the next Up-next row does not turn it
     * back on. This is also the conversion to listening: from here
     * the queue is heard in the music player, so the auto-save rule
     * starts applying to it — see [isListenOnlyConverted]. Watching
     * the picture again from the music place ([watchFromMenu]) does
     * not undo it, and neither does browsing the Video tab;
     * deliberately tapping a video to watch there
     * ([enterWatchContext]) is the way back to the watch place.
     */
    fun listenOnlyFromWatch(videoId: String?) = decide {
        watchContext.update { it.listenOnly() }
        if (videoId != null) overrides.update { it.hide(videoId) }
    }

    /**
     * Closing the in-app PiP window: done watching, so the queue
     * moves to the music place exactly as "Listen only" moves it —
     * auto-save counting resumes from the close, watched time
     * counting, not only from a later "Listen only" tap. The caller
     * pauses playback and runs the same conversion trigger, so a
     * track already past halfway is saved at the close; resuming
     * from the mini player then hears it as listening, picture off
     * by default for the queue.
     */
    fun closeWatchPip(videoId: String?) = decide {
        watchContext.update { it.closePip() }
        if (videoId != null) overrides.update { it.hide(videoId) }
    }

    /**
     * Whether [song] is a Video-tab play the listener has converted to
     * listening — "Listen only", or closing the PiP window: still a
     * watch-queue row by origin, but in the music place, Up-next
     * rows included. This is the one
     * state in which a Video-origin play may auto-save; watching in
     * the Video tab never does. The picture may still show for the
     * playing track — "Watch video" in the music place is the old
     * music-player video style, and auto-save continues through it.
     * Browsing the Video tab keeps the conversion (and the
     * counting); deliberately tapping a video to watch there, or a
     * non-watch track, ends it.
     */
    fun isListenOnlyConverted(song: Song): Boolean {
        ensureLatchRestored()
        return song.isVideoTabOrigin && song.isVideoWatchRow && watchContext.value.converted
    }

    /** Playback became [song]: the flag follows the queue's marker. */
    fun onCurrentSong(song: Song?) = decide {
        watchContext.update { it.onCurrent(song?.isVideoWatchRow == true) }
    }

    /** Videos playing as themselves for now, because no audio version was found. */
    private val settled = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Bumped whenever [overrides] or [settled] changes. [showsPicture] reads it, so
     * a composable that asked is asked again when a held video settles: that
     * changes no media item, and nothing else would tell the mini player.
     */
    private var decisions by mutableIntStateOf(0)

    /** Emits whenever a video's picture verdict may have changed, for callers outside Compose. */
    val pictureChanges: Flow<Unit> = combine(overrides, settled, watchContext) { _, _, _ -> }

    private fun decide(change: () -> Unit) {
        ensureLatchRestored()
        val before = watchContext.value
        change()
        val after = watchContext.value
        if (after != before) AppSettings.setWatchLatch(after.latch().name)
        decisions++
    }

    /**
     * Never in a party, where everyone hears the one cut — see
     * [ListenTogether] — and never in the watch context: a video opened
     * to watch plays as itself with its picture, whatever the global
     * Audio/Video mode says. Watching never flips that mode; leaving
     * the watch page keeps the picture (mini player included) until
     * Listen only or a non-watch track ends the context.
     */
    fun isActive(): Boolean {
        ensureLatchRestored()
        return AppSettings.preferMusicOnly.value && !ListenTogether.state.value.inParty &&
            !watchContext.value.active
    }

    /**
     * Whether [videoId], a music video, shows its picture rather than its artwork.
     *
     * In Audio mode the answer is no — settled or not — so the video stream
     * is never fetched and no loading box stands where the artwork belongs.
     * The one exception is a video the listener switched to by hand for this
     * track ([keep]): that explicit ask outranks the mode until the mode
     * itself is changed, which resets it.
     */
    fun showsPicture(videoId: String): Boolean {
        ensureLatchRestored()
        // [decisions] is read only so that Compose re-asks when it moves.
        if (decisions < 0) return false
        // A converted queue keeps the picture off by default, in
        // Video mode too; an explicit Watch video for this track —
        // the music place's own video style — still wins over it,
        // without ending the conversion.
        if (videoId in overrides.value.kept) return true
        if (watchContext.value.converted) return false
        return overrides.value.showsPicture(videoId, musicOnlyActive = isActive())
    }

    /** Whether this playback URI is a music video still owed its answer. */
    fun holds(uri: Uri): Boolean {
        if (uri.scheme != "bitchord" || uri.authority != "watch") return false
        // `m` marks a video row, and a row reverted by hand is that exact upload.
        if (uri.getQueryParameter("m") != "1") return false
        if (uri.getQueryParameter(DIRECT_YOUTUBE_PARAMETER) == "1") return false
        val videoId = mediaIdIn(uri) ?: return false
        // A video the listener chose to hear audio-only is not owed a
        // conversion either: it plays as itself, picture hidden.
        return isActive() && videoId !in overrides.value.kept &&
            videoId !in overrides.value.hidden && videoId !in settled.value
    }

    /** A download has no `bitchord` URI, so it is never converted: it is what's on the device. */
    fun wants(item: MediaItem): Boolean = item.localConfiguration?.uri?.let(::holds) == true

    /** [videoId] plays as itself: no audio version, or none in time. */
    fun settle(videoId: String) = decide { settled.update { it + videoId } }

    /** A later play asks again, as a failed lookup may only have been the network. */
    fun forgetExcept(videoIds: Set<String>) = decide { settled.update { it intersect videoIds } }

    /** The listener switched to [videoId] by hand: its picture shows. */
    fun keep(videoId: String) = decide { overrides.update { it.watch(videoId) } }

    /** The listener switched away from [videoId] by hand. */
    fun letGo(videoId: String) = decide { overrides.update { it.letGo(videoId) } }

    /** "Watch video" from the song menu: [videoId]'s picture shows for this play. */
    fun watch(videoId: String) = keep(videoId)

    /**
     * "Watch video" from the song menu for the playing [song].
     * Presentation follows place: in the music place this is the old
     * music-player video style for this track, and on a converted
     * Video-tab play the conversion — and auto-save with it —
     * continues untouched. Only deliberately opening a video to
     * watch in the Video tab pauses auto-save; browsing it does
     * not. Any other play is the plain per-track picture choice
     * it always was.
     */
    fun watchFromMenu(song: Song) {
        watch(song.videoId)
    }

    /** "Listen only" from the song menu: [videoId]'s picture hides for this play. */
    fun hidePicture(videoId: String) = decide { overrides.update { it.hide(videoId) } }

    /**
     * "Listen only" from the song menu for the playing [song]: one
     * label, one action, wherever it is tapped. On a Video-tab watch
     * play it is the same conversion as the watch page's button —
     * picture latched off for the queue, auto-save starts, watched
     * time counting — and this returns true so the caller can run
     * the conversion trigger. Any other play keeps the per-track
     * picture choice it always had, and returns false: a Search or
     * Home video already auto-saves as ordinary listening, and the
     * global Audio/Video preference is untouched either way.
     */
    fun listenOnlyFromMenu(song: Song): Boolean {
        if (!song.isVideoTabOrigin || !song.isVideoWatchRow) {
            hidePicture(song.videoId)
            return false
        }
        listenOnlyFromWatch(song.videoId)
        return true
    }

    /**
     * Playback moved on: choices made for other tracks are spent, so a
     * replay of one starts from the global preference again.
     */
    fun forgetOverridesExcept(videoId: String?) =
        decide { overrides.update { it.only(videoId) } }

    /** The setting changed, so nothing decided under the old value stands. */
    fun reset() = decide {
        overrides.value = PictureOverrides()
        settled.value = emptySet()
        watchContext.update { it.modeChanged() }
    }

    private suspend fun awaitAnswer(videoId: String) {
        withTimeoutOrNull(HOLD_LIMIT_MS) {
            combine(
                AppSettings.preferMusicOnly,
                ListenTogether.state,
                overrides,
                settled,
                watchContext,
            ) { on, party, overridesNow, settledNow, watchNow ->
                !on || party.inParty || watchNow.active ||
                    videoId in overridesNow.kept ||
                    videoId in overridesNow.hidden || videoId in settledNow
            }.first { it }
        }
    }

    /** [upstream], except that a music video owed its answer does not open until it has one. */
    @OptIn(UnstableApi::class)
    fun holdingFactory(upstream: DataSource.Factory): DataSource.Factory = DataSource.Factory {
        val inner = upstream.createDataSource()
        object : DataSource {
            override fun addTransferListener(transferListener: TransferListener) =
                inner.addTransferListener(transferListener)

            override fun open(dataSpec: DataSpec): Long {
                if (holds(dataSpec.uri)) {
                    mediaIdIn(dataSpec.uri)?.let { videoId ->
                        TrackLog.d(TAG, "holding music video for its audio version", about = videoId)
                        runBlocking { awaitAnswer(videoId) }
                    }
                }
                return inner.open(dataSpec)
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                inner.read(buffer, offset, length)

            override fun getUri(): Uri? = inner.uri

            override fun getResponseHeaders(): Map<String, List<String>> = inner.responseHeaders

            override fun close() = inner.close()
        }
    }
}

/** Whether this queue row was started from the Video tab's watch page. */
val Song.isVideoWatchRow: Boolean
    get() = playbackSourceId == MusicOnlyPlayback.WATCH_SOURCE_ID

/**
 * The watch context as a pure state machine, so its edges are testable
 * without a player: entering is the listener tapping a video to watch
 * in the Video tab; the flag then follows the queue marker across
 * Up-next rows and page exits; Listen only — and closing the PiP
 * window — moves the queue to the music place and latches the
 * conversion for it, so the next row
 * stays music style and auto-save keeps applying — even if the
 * playing track's picture is switched back on there. Browsing the
 * Video tab leaves a converted queue counting; deliberately
 * opening a video to watch there pauses auto-save. Flipping the
 * global mode latches the context off
 * without converting; a non-watch track clears every latch, and
 * tapping to watch again always re-enters.
 */
data class WatchContext(
    val active: Boolean = false,
    val suppressed: Boolean = false,
    /**
     * Converted to listening — Listen only picked, or the PiP
     * window closed: this watch queue is in the music place,
     * picture off by default and auto-save applying — browsing the
     * Video tab included — until a video is deliberately opened to
     * watch or playback leaves the queue.
     */
    val converted: Boolean = false,
) {
    fun enter(): WatchContext = WatchContext(active = true)

    fun listenOnly(): WatchContext =
        WatchContext(active = false, suppressed = true, converted = true)

    /** Closing the PiP window converts exactly as Listen only does. */
    fun closePip(): WatchContext = listenOnly()

    /** The global Audio/Video mode was flipped by hand: it wins. */
    fun modeChanged(): WatchContext = WatchContext(active = false, suppressed = true)

    fun onCurrent(isWatchRow: Boolean): WatchContext = when {
        !isWatchRow -> WatchContext()
        suppressed -> this
        else -> copy(active = true)
    }

    /** The part of this state that must survive process death. */
    fun latch(): WatchLatch = when {
        converted -> WatchLatch.CONVERTED
        suppressed -> WatchLatch.SUPPRESSED
        else -> WatchLatch.NONE
    }

    companion object {
        /**
         * The context a persisted [latch] restores to before the
         * queue's first row is judged: a converted queue comes
         * back in the music place (picture off, auto-save
         * applying), a mode-flip suppression stays suppressed,
         * and no latch means the restored watch rows re-enter
         * the watch context as they always have. A non-watch
         * first row clears any of it via [onCurrent], so a stale
         * latch can never convert ordinary listening.
         */
        fun restored(latch: WatchLatch): WatchContext = when (latch) {
            WatchLatch.CONVERTED -> WatchContext(suppressed = true, converted = true)
            WatchLatch.SUPPRESSED -> WatchContext(suppressed = true)
            WatchLatch.NONE -> WatchContext()
        }
    }
}

/** The persisted form of [WatchContext]'s latch; see AppSettings.watchLatch. */
enum class WatchLatch {
    NONE, SUPPRESSED, CONVERTED;

    companion object {
        fun fromName(name: String?): WatchLatch =
            entries.firstOrNull { it.name == name } ?: NONE
    }
}

/**
 * The listener's per-track picture choices for this play of a track.
 *
 * Pure, so the menu's behaviour can be tested without a player: [watch]
 * and [hide] are the song menu's two presentation rows, [only] is playback
 * moving on, and [showsPicture] is the verdict the picture player keys
 * off — hiding the picture is what stops the video stream being fetched.
 */
data class PictureOverrides(
    val kept: Set<String> = emptySet(),
    val hidden: Set<String> = emptySet(),
) {
    /** Show [videoId]'s picture whatever the mode says. */
    fun watch(videoId: String): PictureOverrides =
        copy(kept = kept + videoId, hidden = hidden - videoId)

    /** Hide [videoId]'s picture whatever the mode says. */
    fun hide(videoId: String): PictureOverrides =
        copy(kept = kept - videoId, hidden = hidden + videoId)

    /** Drop the "show" choice for [videoId], leaving the mode to decide. */
    fun letGo(videoId: String): PictureOverrides = copy(kept = kept - videoId)

    /** Drop either choice for [videoId]: the place it is in decides. */
    fun clear(videoId: String): PictureOverrides =
        copy(kept = kept - videoId, hidden = hidden - videoId)

    /** Keep only [videoId]'s choice; every other track's is spent. */
    fun only(videoId: String?): PictureOverrides = PictureOverrides(
        kept = kept intersect setOfNotNull(videoId),
        hidden = hidden intersect setOfNotNull(videoId),
    )

    fun showsPicture(videoId: String, musicOnlyActive: Boolean): Boolean =
        videoId !in hidden && (!musicOnlyActive || videoId in kept)
}

/** Which presentation row the song menu offers for the playing track. */
enum class PresentationAction { WATCH_VIDEO, LISTEN_ONLY }

/**
 * The menu's presentation row for a playing track: a video row offers the
 * opposite of what is on screen; an audio row has no picture to toggle,
 * so it offers nothing (its path to video is the version swap).
 */
fun presentationAction(isVideoRow: Boolean, pictureShowing: Boolean): PresentationAction? =
    when {
        !isVideoRow -> null
        pictureShowing -> PresentationAction.LISTEN_ONLY
        else -> PresentationAction.WATCH_VIDEO
    }

/**
 * This audio version, standing in [video]'s place in the queue.
 *
 * Not video-origin, unlike the player menu's switch: that flag is what keeps
 * Automix off a row, and the point of converting ahead of time is to have it on.
 */
fun Song.asMusicOnlyOf(video: Song): Song = copy(
    isVideoOrigin = false,
    // The audio row names the recording, but an addon row may be missing the
    // artwork, credits or playlist identity the queue row carried. Fall back to
    // the video's copy rather than losing them with the picture.
    thumbnailUrl = thumbnailUrl ?: video.thumbnailUrl,
    durationText = durationText ?: video.durationText,
    artistId = artistId ?: video.artistId,
    artists = artists.ifEmpty { video.artists },
    albumId = albumId ?: video.albumId,
    albumName = albumName ?: video.albumName,
    isExplicit = isExplicit ?: video.isExplicit,
    setVideoId = setVideoId ?: video.setVideoId,
    feedbackToken = feedbackToken ?: video.feedbackToken,
    queueTier = video.queueTier,
    queueEntryId = video.queueEntryId,
    radioName = video.radioName,
    playbackSource = video.playbackSource,
    playbackSourceType = video.playbackSourceType,
    playbackSourceId = video.playbackSourceId,
)
