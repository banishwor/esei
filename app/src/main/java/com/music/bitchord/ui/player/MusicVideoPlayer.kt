package com.music.bitchord.ui.player

import android.content.Context
import android.os.SystemClock
import android.view.TextureView
import android.view.ViewGroup
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.metrolist.innertubex.extraction.StreamResolveException
import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.innertube.InnerTubeXResolver
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.ChunkedDataSource
import com.music.bitchord.playback.MusicOnlyPlayback
import com.music.bitchord.playback.toSong
import com.music.bitchord.ui.rememberIsForeground
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A music video's picture, the way the web player's videoDeck plays one: a
 * second ExoPlayer, video only and silent, held to the main player's clock.
 *
 * The audio is untouched — it stays in [com.music.bitchord.playback.PlaybackService]
 * with everything that runs on it (the cache, the EQ, crossfade, Listen
 * Together) — and stays the clock. The picture follows it: its rate nudged a
 * few percent for small drift, a seek for a large one. It streams only while a
 * surface wants it, so a music video playing with the screen off or the player
 * shut costs no more data than the song.
 *
 * Surfaces take turns holding the one decoder, the last one mounted in front —
 * the full player over the mini player, the landscape player over either — as
 * only one of them is ever on screen at a time.
 */
@OptIn(UnstableApi::class)
object MusicVideoEngine {

    private const val TAG = "MusicVideo"

    /** Past this the picture jumps to the audio; under it, its rate is nudged. */
    private const val SEEK_DRIFT_MS = 450L
    private const val IGNORE_DRIFT_MS = 25L
    private const val SYNC_EVERY_MS = 250L

    /** No second seek inside this, while the first is still landing. */
    private const val SEEK_COOLDOWN_MS = 1_500L

    /** How long the picture outlives its last surface: a rotation, a sheet reopened. */
    private const val RELEASE_GRACE_MS = 4_000L

    /** Bounded ranges, for the same reason as the audio — see [ChunkedDataSource]. */
    private const val CHUNK_BYTES = 1L * 1024 * 1024

    /** A googlevideo URL lives about six hours; a resolved stream is reused well inside that. */
    private const val STREAM_TTL_MS = 60 * 60 * 1000L

    private val scope = MainScope()

    private var controller: Player? = null
    private var player: ExoPlayer? = null
    private class Surface(val view: TextureView, val priority: Int)

    private val surfaces = ArrayList<Surface>()

    /** The surface in front: the highest priority, the latest of equals. */
    private fun top(): TextureView? = surfaces.lastOrNull { s -> surfaces.none { it.priority > s.priority } }?.view

    /** The video loaded (or loading) into [player]. */
    private var loadedId: String? = null
    private var loadJob: Job? = null
    private var syncJob: Job? = null
    private var releaseJob: Job? = null
    private var lastSeekAt = 0L
    private var seekStartedAt = 0L

    /** Resolve / first-frame / buffering timings for the debug log. */
    private val stallTiming = StallTiming()

    /** How far ahead of the audio a seek is aimed: what the last one took to land. */
    private var seekLeadMs = 250L

    /** Resolved streams by video: the stream, the height it was asked at, and when. */
    private val streams = LinkedHashMap<String, Triple<InnerTubeXResolver.VideoStream, Int, Long>>()

    /**
     * Tracks with no picture to show, so a track change back to one doesn't ask
     * again — until the session changes, which can open an age gate.
     */
    private val noPicture = HashSet<String>()

    /** Videos the age gate stopped, asked as age-restricted from the start. */
    private val ageGated = HashSet<String>()

    /** Clients whose picture googlevideo refused mid-playback, by video. */
    private val refused = HashMap<String, MutableSet<String>>()

    /** The client that minted the loaded picture, for [refused]. */
    private var loadedProfile: String? = null

    init {
        // Signing in is what opens an age gate, so every "no picture" verdict
        // and every URL minted for the old session is owed a fresh ask.
        scope.launch {
            InnerTubeXResolver.sessionGeneration.drop(1).collect {
                noPicture.clear()
                streams.clear()
                refused.clear()
                refresh()
            }
        }
        scope.launch {
            AppSettings.preferMusicOnly.drop(1).collect { refresh() }
        }
        scope.launch {
            // The remembered pick is per kind of connection, so crossing
            // between metered and unmetered can change the cap mid-video.
            AppSettings.meteredConnection.drop(1).collect { onConnectionChanged() }
        }
        scope.launch {
            // A held video that found no audio version settles as itself
            // without a media item change, so its picture is asked for here.
            MusicOnlyPlayback.pictureChanges.drop(1).collect { refresh() }
        }
    }

    private val _shownVideoId = MutableStateFlow<String?>(null)

    /** The video whose frames are on screen now, once its first one has landed. */
    val shownVideoId: StateFlow<String?> = _shownVideoId.asStateFlow()

    private val _frameOn = MutableStateFlow<TextureView?>(null)

    /** The surface the last frame was drawn to. */
    internal val frameOn: StateFlow<TextureView?> = _frameOn.asStateFlow()

    private val _quality = MutableStateFlow(MusicVideoQualityUi())

    /** The heights the loaded video offers, the held one, and the one on screen. */
    val quality: StateFlow<MusicVideoQualityUi> = _quality.asStateFlow()

    private var prefs: android.content.SharedPreferences? = null

    /** The remembered picks, one per kind of connection; null is Auto. */
    private var heldUnmetered: Int? = null
    private var heldMetered: Int? = null

    /** What the loaded stream was asked for, so a failed high one can step down once. */
    private var loadedCap = 0

    /** Videos whose held height wouldn't decode here, played at [AUTO_HEIGHT] instead. */
    private val stepDown = HashSet<String>()

    private val _playing = MutableStateFlow(false)

    /** Whether the audio the picture follows is playing — what keeps the screen awake. */
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    private val _aspect = MutableStateFlow(16f / 9f)

    /** The picture's width over its height. */
    val aspect: StateFlow<Float> = _aspect.asStateFlow()

    private val controllerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = refresh()
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _playing.value = isPlaying
            sync()
        }
        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) = sync()
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            // A seek on the audio: follow it at once rather than on the next tick.
            lastSeekAt = 0L
            sync()
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            // Evidence for the screenshot walk (and Copy Log): what size
            // actually reached which surface, not just what was asked for.
            val surface = top()
            // Priority included so the screenshot walk can tell a frame
            // rendered on the watch page's surface (2) from one rendered
            // on the mini player's (1): a surface claim alone, logged in
            // claim() before setVideoTextureView, is not frame proof.
            val priority = surfaces.lastOrNull { it.view === surface }?.priority
            TrackLog.i(
                TAG,
                "video: first frame at cap ${loadedCap}p on surface " +
                    "${surface?.width}x${surface?.height} at priority $priority",
                about = loadedId,
            )
            // Timings only: how the wait split, and how far the picture
            // sat from the audio when it landed (the quality-switch
            // no-jump proof). No title or query rides along.
            stallTiming.firstFrame(
                nowMs = SystemClock.elapsedRealtime(),
                audioPositionMs = controller?.currentPosition ?: 0L,
                picturePositionMs = player?.currentPosition ?: 0L,
            )?.let { frame ->
                TrackLog.i(
                    TAG,
                    "stall-timing: first frame cap=${frame.cap}p resolveMs=${frame.resolveMs} " +
                        "openToFrameMs=${frame.openToFrameMs} totalMs=${frame.totalMs} " +
                        "audioPosMs=${frame.audioPositionMs} picturePosMs=${frame.picturePositionMs} " +
                        "driftMs=${frame.driftMs}",
                    about = loadedId,
                )
            }
            _frameOn.value = top()
            _shownVideoId.value = loadedId
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            TrackLog.i(
                TAG,
                "video: decoder size ${videoSize.width}x${videoSize.height} " +
                    "at cap ${loadedCap}p",
                about = loadedId,
            )
            val width = videoSize.width * videoSize.pixelWidthHeightRatio
            if (width > 0f && videoSize.height > 0) {
                _aspect.value = width / videoSize.height
                _quality.value = _quality.value.copy(activeHeight = videoSize.height)
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> stallTiming.bufferingStarted(
                    nowMs = SystemClock.elapsedRealtime(),
                    atPositionMs = player?.currentPosition ?: 0L,
                )
                Player.STATE_READY -> stallTiming.bufferingEnded(
                    nowMs = SystemClock.elapsedRealtime(),
                )?.let { episode ->
                    TrackLog.i(
                        TAG,
                        "stall-timing: buffering cap=${episode.cap}p durationMs=${episode.durationMs} " +
                            "atPosMs=${episode.atPositionMs} phase=${if (episode.initial) "initial" else "mid-play"}",
                        about = loadedId,
                    )
                }
            }
            if (playbackState == Player.STATE_READY && seekStartedAt > 0L) {
                val took = System.currentTimeMillis() - seekStartedAt
                seekLeadMs = ((seekLeadMs + took) / 2).coerceIn(0L, 1_500L)
                seekStartedAt = 0L
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val id = loadedId ?: return
            TrackLog.w(TAG, "video: playback failed at ${loadedCap}p (${error.errorCodeName})", about = id)
            streams.remove(id)
            // googlevideo turned this client's URL away: the next client in
            // InnerTubeX's catalog gets a turn, as the audio's probe does.
            val profile = loadedProfile
            if (profile != null && isRefusal(error)) {
                val skip = refused.getOrPut(id) { HashSet() }
                if (skip.add(profile) && skip.size <= MAX_REFUSED_CLIENTS) {
                    TrackLog.w(TAG, "video: $profile refused; asking the next client", about = id)
                    InnerTubeXResolver.onVideoRefused()
                    load(id)
                    return
                }
            }
            // Above 1080p YouTube serves VP9 and AV1, which not every phone
            // decodes: one more try on the H.264 ladder before giving up.
            if (loadedCap > AUTO_HEIGHT && stepDown.add(id)) {
                load(id)
                return
            }
            noPicture += id
            unload()
        }
    }

    /** The app's MediaController, whose position the picture follows. Main thread. */
    fun attach(controller: Player?) {
        if (this.controller === controller) return
        this.controller?.removeListener(controllerListener)
        this.controller = controller
        controller?.addListener(controllerListener)
        _playing.value = controller?.isPlaying == true
        refresh()
    }

    /**
     * Puts the picture on [view] until the returned release is called, unless
     * a surface of higher [priority] holds it — the full player's outranks the
     * mini player's, whichever was mounted last. Main thread.
     */
    internal fun claim(view: TextureView, priority: Int): () -> Unit {
        releaseJob?.cancel()
        surfaces.removeAll { it.view === view }
        surfaces += Surface(view, priority)
        val app = view.context.applicationContext
        if (prefs == null) {
            prefs = app.getSharedPreferences("music_video", Context.MODE_PRIVATE).also { stored ->
                // One pick used to cover both kinds of connection. It
                // migrates to both sides, so nobody loses their choice;
                // the split keys store 0 for an explicit Auto, which is
                // how "never picked" stays apart from "picked Auto".
                val legacy = stored.getInt(KEY_QUALITY, 0).takeIf { it > 0 }
                val (unmetered, metered) = VideoQualityMemory.migrated(
                    legacy = legacy,
                    unmetered = if (stored.contains(KEY_QUALITY_UNMETERED)) {
                        stored.getInt(KEY_QUALITY_UNMETERED, 0).takeIf { it > 0 }
                    } else {
                        null
                    },
                    metered = if (stored.contains(KEY_QUALITY_METERED)) {
                        stored.getInt(KEY_QUALITY_METERED, 0).takeIf { it > 0 }
                    } else {
                        null
                    },
                    unmeteredStored = stored.contains(KEY_QUALITY_UNMETERED),
                    meteredStored = stored.contains(KEY_QUALITY_METERED),
                )
                heldUnmetered = unmetered
                heldMetered = metered
                if (legacy != null) {
                    stored.edit()
                        .putInt(KEY_QUALITY_UNMETERED, unmetered ?: 0)
                        .putInt(KEY_QUALITY_METERED, metered ?: 0)
                        .remove(KEY_QUALITY)
                        .apply()
                }
                val onMetered = AppSettings.meteredConnection.value == true
                TrackLog.i(
                    TAG,
                    "video: held quality read as unmetered " +
                        "${unmetered?.let { "${it}p" } ?: "auto"}, metered " +
                        "${metered?.let { "${it}p" } ?: "auto"}",
                )
                _quality.value = _quality.value.copy(
                    held = VideoQualityMemory.held(onMetered, unmetered, metered),
                    heldUnmetered = unmetered,
                    heldMetered = metered,
                    metered = onMetered,
                )
            }
        }
        val exo = ensurePlayer(app)
        if (top() === view) {
            TrackLog.i(
                TAG,
                "video: surface claimed at priority $priority, " +
                    "${view.width}x${view.height}, loaded $loadedId",
            )
            _frameOn.value = null
            exo.setVideoTextureView(view)
            repaint()
        }
        refresh()
        return release@{
            val wasTop = top() === view
            surfaces.removeAll { it.view === view }
            if (!wasTop) return@release
            if (_frameOn.value === view) _frameOn.value = null
            val next = top()
            if (next != null) {
                exo.setVideoTextureView(next)
                repaint()
            } else {
                exo.clearVideoTextureView(view)
                releaseJob = scope.launch {
                    delay(RELEASE_GRACE_MS)
                    if (surfaces.isEmpty()) unload()
                }
            }
        }
    }

    private fun ensurePlayer(context: Context): ExoPlayer = player ?: ExoPlayer.Builder(context)
        .build()
        .apply {
            volume = 0f
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                .build()
            addListener(playerListener)
        }
        .also { player = it }

    /** A paused decoder handed a new surface draws nothing until asked to. */
    private fun repaint() {
        val exo = player ?: return
        if (!exo.playWhenReady && exo.playbackState != Player.STATE_IDLE) {
            exo.seekTo(exo.currentPosition)
        }
    }

    /** The track the picture should be of: the controller's, when it is a music video. */
    private fun wanted(): Song? {
        val song = controller?.currentMediaItem?.toSong() ?: return null
        return song.takeIf {
            it.isVideo && it.videoId !in noPicture && MusicOnlyPlayback.showsPicture(it.videoId)
        }
    }

    private fun refresh() {
        val song = if (surfaces.isEmpty()) null else wanted()
        if (song == null) {
            // The picture is kept through the grace period after its last
            // surface goes; a track change to one with none drops it now.
            if (surfaces.isNotEmpty() || wanted()?.videoId != loadedId) unload()
            return
        }
        if (song.videoId == loadedId) {
            startSync()
            return
        }
        load(song.videoId)
    }

    /**
     * Holds the picture at [height] on this kind of connection from now on,
     * or lets it choose with null — the web player's quality box. The other
     * connection's pick is untouched: 720p on Wi-Fi and Auto on mobile data
     * are different lives. The playing video switches at the moment the
     * audio is at, without dropping the picture it already has: the old
     * stream keeps playing while the new one resolves, so the switch is a
     * change of sharpness, not a blank, a thumbnail flash and a jump.
     */
    fun setQuality(height: Int?) {
        val metered = AppSettings.meteredConnection.value == true
        if (metered) heldMetered = height else heldUnmetered = height
        prefs?.edit()
            ?.putInt(if (metered) KEY_QUALITY_METERED else KEY_QUALITY_UNMETERED, height ?: 0)
            ?.apply()
        _quality.value = _quality.value.copy(
            held = height,
            heldUnmetered = heldUnmetered,
            heldMetered = heldMetered,
            metered = metered,
        )
        val id = loadedId ?: return
        streams.remove(id)
        stepDown.remove(id)
        load(id, keepPicture = true)
    }

    /**
     * The connection crossed between metered and unmetered: the other
     * remembered pick takes over, and the picture reloads only when that
     * actually changes the cap — a switch between two Auto defaults that
     * land on the same height, or a held pick equal on both sides, costs
     * no re-resolve. Going offline reloads nothing; the reconnect decides.
     */
    private fun onConnectionChanged() {
        val metered = AppSettings.meteredConnection.value
        val onMetered = metered == true
        _quality.value = _quality.value.copy(
            held = VideoQualityMemory.held(onMetered, heldUnmetered, heldMetered),
            heldUnmetered = heldUnmetered,
            heldMetered = heldMetered,
            metered = onMetered,
        )
        if (metered == null || surfaces.isEmpty()) return
        val id = loadedId ?: return
        if (capFor(id) == loadedCap) return
        TrackLog.i(
            TAG,
            "video: connection now ${if (onMetered) "metered" else "unmetered"}, " +
                "re-asking picture at cap ${capFor(id)}p",
            about = id,
        )
        streams.remove(id)
        load(id, keepPicture = true)
    }

    /** The height asked for: this connection's held pick, else its Auto height. */
    private fun capFor(videoId: String): Int = VideoQualityMemory.cap(
        metered = AppSettings.meteredConnection.value == true,
        unmetered = heldUnmetered,
        meteredHeld = heldMetered,
        stepDown = videoId in stepDown,
        autoUnmetered = AUTO_HEIGHT,
        autoMetered = METERED_HEIGHT,
    )

    /** A refusal from googlevideo itself, as opposed to a decoder or network failure. */
    private fun isRefusal(error: PlaybackException): Boolean =
        generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .any { it.responseCode in REFUSAL_CODES }

    /**
     * [videoId]'s picture, asked plainly and then — when that found nothing —
     * as age-restricted, which InnerTubeX needs told: see
     * [InnerTubeXResolver.extractVideo]. A video that needed it is asked that
     * way from the start next time.
     */
    private suspend fun resolve(videoId: String, cap: Int): InnerTubeXResolver.VideoStream? {
        val refusedHere = refused[videoId].orEmpty()
        return try {
            withVisionOsFallback(videoId, cap, refusedHere - StreamResolver.NEWPIPE_VIDEO_PROFILE)
        } catch (e: StreamResolveException) {
            // Every client InnerTubeX may take a picture from was turned away.
            // NewPipe asks with clients of its own; a video with no picture at
            // all (NO_MUSIC_VIDEO), or one NewPipe's link was already refused
            // for, keeps InnerTubeX's answer.
            if (e.reason !in NEWPIPE_REASONS || StreamResolver.NEWPIPE_VIDEO_PROFILE in refusedHere) throw e
            TrackLog.w(TAG, "video: InnerTubeX found no picture (${e.reason}); asking NewPipe", about = videoId)
            val fallback = try {
                StreamResolver.newPipeVideo(videoId, cap)
            } catch (c: CancellationException) {
                throw c
            } catch (n: Exception) {
                TrackLog.w(TAG, "video: NewPipe found none either: ${n.javaClass.simpleName}: ${n.message}", about = videoId)
                null
            }
            fallback ?: throw e
        }
    }

    /**
     * InnerTubeX's usual ask for the picture, with the visionOS client
     * ([InnerTubeXResolver.VISIONOS_CLIENT]) as its fallback.
     *
     * A fallback that waits for the usual ask to give up starts late: when
     * every video client is refused, InnerTubeX tries them signed in, then
     * signed out, then embedded, and that took 16 seconds in a listener's log.
     * So visionOS starts once the usual ask is [VISIONOS_DELAY_MS] in without a
     * picture, or as soon as it fails, and the first picture either finds is
     * shown. An answer that the video has no picture (a catalogue track's still
     * cover) stands, and visionOS isn't asked again once its link was refused.
     */
    private suspend fun withVisionOsFallback(
        videoId: String,
        cap: Int,
        skip: Set<String>,
    ): InnerTubeXResolver.VideoStream? = coroutineScope {
        val usual = async { attempt { innerTubeXPicture(videoId, cap, skip) } }
        if (skip.any { it.startsWith(InnerTubeXResolver.VISIONOS_CLIENT) }) {
            return@coroutineScope usual.await().getOrThrow()
        }
        val early = withTimeoutOrNull(VISIONOS_DELAY_MS) { usual.await() }
        // Found, or found there is none: either way the usual answer stands.
        if (early?.isSuccess == true) return@coroutineScope early.getOrThrow()

        TrackLog.d(
            TAG,
            if (early == null) "video: nothing after ${VISIONOS_DELAY_MS}ms; asking visionOS alongside"
            else "video: usual clients failed; asking visionOS",
            about = videoId,
        )
        val vision = async {
            attempt {
                withContext(Dispatchers.IO) {
                    InnerTubeXResolver.extractVideo(
                        videoId, cap, skip, client = InnerTubeXResolver.VISIONOS_CLIENT,
                    )
                }
            }
        }
        val usualFirst = early == null && select {
            usual.onAwait { true }
            vision.onAwait { false }
        }
        if (usualFirst) {
            val result = usual.await()
            if (result.isSuccess) {
                vision.cancel()
                return@coroutineScope result.getOrThrow()
            }
        }
        // The usual ask failed, or visionOS answered first.
        val found = vision.await().getOrNull()
        if (found != null) {
            usual.cancel()
            TrackLog.d(TAG, "video: visionOS found the picture", about = videoId)
            return@coroutineScope found
        }
        // visionOS had nothing: the usual ask's answer is the one to act on.
        usual.await().getOrThrow()
    }

    /** [block]'s outcome, with cancellation still cancelling. */
    private suspend inline fun <T> attempt(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            Result.failure(e)
        }

    private suspend fun innerTubeXPicture(
        videoId: String,
        cap: Int,
        skip: Set<String>,
    ): InnerTubeXResolver.VideoStream? {
        if (videoId !in ageGated) {
            val plain = try {
                withContext(Dispatchers.IO) { InnerTubeXResolver.extractVideo(videoId, cap, skip) }
            } catch (e: StreamResolveException) {
                if (e.reason !in ESCALATED_REASONS) throw e
                null
            }
            if (plain != null) return plain
            TrackLog.d(TAG, "video: nothing asked plainly; asking as age-restricted", about = videoId)
        }
        return withContext(Dispatchers.IO) {
            InnerTubeXResolver.extractVideo(videoId, cap, skip, ageRestricted = true)
        }?.also { ageGated += videoId }
    }

    /**
     * Loads [videoId]'s picture. With [keepPicture] — a quality switch on the
     * video already on screen — the old stream is left playing and shown
     * while the new one resolves, and is only replaced once its replacement
     * is in hand; a failed resolve then costs nothing but the switch itself.
     * Any other load drops the old picture first, as before.
     */
    private fun load(videoId: String, keepPicture: Boolean = false) {
        val keeping = QualitySwitch.keepsPicture(
            asked = keepPicture,
            sameVideo = loadedId == videoId,
            frameShown = _shownVideoId.value == videoId,
            playerActive = player?.playbackState?.let {
                it != Player.STATE_IDLE && it != Player.STATE_ENDED
            } == true,
        )
        if (keeping) {
            // Only the pending resolve goes; the playing stream, its sync
            // loop and its shown frame all stay until the swap below.
            loadJob?.cancel()
            loadJob = null
        } else {
            unload()
        }
        loadedId = videoId
        val cap = capFor(videoId)
        // While keeping, loadedCap still names the stream on screen, so an
        // error from it is judged against its own cap; the swap moves it.
        if (!keeping) loadedCap = cap
        stallTiming.begin(nowMs = SystemClock.elapsedRealtime(), cap = cap)
        TrackLog.i(
            TAG,
            "video: asking for picture at cap ${cap}p " +
                "(held ${_quality.value.held?.let { "${it}p" } ?: "auto"})" +
                (if (keeping) ", keeping current picture until it lands" else ""),
            about = videoId,
        )
        loadJob = scope.launch {
            val stream = try {
                cachedStream(videoId, cap)
                    ?: resolve(videoId, cap)?.also { streams[videoId] = Triple(it, cap, System.currentTimeMillis()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: StreamResolveException) {
                TrackLog.w(TAG, "video: no picture (${e.reason}): ${e.message}", about = videoId)
                // InnerTubeX's message is generic; what each client was told is
                // only in its diagnostics, and it's what says why.
                e.diagnostics?.let { d ->
                    d.attempts.forEach { a ->
                        TrackLog.w(TAG, "video: ${a.profileId} (${a.clientName}): ${a.outcome}", about = videoId)
                    }
                    if (d.attempts.isEmpty()) {
                        TrackLog.w(TAG, "video: no client attempts recorded", about = videoId)
                    }
                }
                if (loadedId != videoId) return@launch
                if (keeping) {
                    // The switch failed, not the picture: what is on screen
                    // keeps playing, and the held pick is retried on the
                    // next surface, track or quality change.
                    TrackLog.w(TAG, "video: quality switch found no picture; keeping current", about = videoId)
                    stallTiming.reset()
                    return@launch
                }
                loadedId = null
                // Settled until something changes it: the age gate by a sign-in
                // (which clears [noPicture]), the rest not at all. A network
                // failure is asked again on the next surface or track change.
                if (e.reason != StreamResolveException.Reason.NETWORK) noPicture += videoId
                return@launch
            } catch (e: Exception) {
                // Not remembered as pictureless: the next surface or track
                // change asks again. A failed switch keeps its picture.
                TrackLog.w(TAG, "video: couldn't resolve the picture: ${e.message}", about = videoId)
                if (keeping) stallTiming.reset()
                if (!keeping && loadedId == videoId) loadedId = null
                return@launch
            }
            if (loadedId != videoId) return@launch
            // A catalogue track's "video" is its cover held still; nothing to show.
            // On a switch that answer contradicts the frame on screen, so the
            // frame wins and the switch alone is dropped.
            if (stream == null || stream.aspect < MIN_VIDEO_ASPECT) {
                if (keeping) stallTiming.reset()
                if (!keeping) {
                    noPicture += videoId
                    loadedId = null
                }
                return@launch
            }
            stallTiming.streamOpened(nowMs = SystemClock.elapsedRealtime())
            TrackLog.i(
                TAG,
                "video: opening stream ${stream.width}x${stream.height} " +
                    "${stream.mimeType} for cap ${cap}p via ${stream.profileId}",
                about = videoId,
            )
            val exo = player ?: return@launch
            val upstream = OkHttpDataSource.Factory(Http.client)
                .setDefaultRequestProperties(stream.headers)
            val source = ProgressiveMediaSource.Factory(ChunkedDataSource.Factory(upstream, CHUNK_BYTES))
                .createMediaSource(MediaItem.fromUri(stream.url))
            if (stream.aspect > 0f) _aspect.value = stream.aspect
            _quality.value = _quality.value.copy(heights = stream.heights, activeHeight = stream.height)
            loadedProfile = stream.profileId
            loadedCap = cap
            // Sampled now, not when the switch was asked for: the audio kept
            // moving while the new stream resolved, and landing where it is
            // (plus the seek lead while playing, exactly on it while paused)
            // is what makes the swap land without a jump. The shown frame
            // stays up through prepare; the first new frame replaces it.
            val playing = controller?.isPlaying == true
            val start = QualitySwitch.landingPositionMs(
                audioPositionMs = controller?.currentPosition ?: 0L,
                seekLeadMs = seekLeadMs,
                playing = playing,
            )
            exo.setMediaSource(source, start)
            exo.playWhenReady = playing
            exo.prepare()
            lastSeekAt = System.currentTimeMillis()
            seekStartedAt = if (playing) lastSeekAt else 0L
            startSync()
        }
    }

    private fun cachedStream(videoId: String, cap: Int): InnerTubeXResolver.VideoStream? {
        val (stream, askedFor, at) = streams[videoId] ?: return null
        if (askedFor != cap || System.currentTimeMillis() - at > STREAM_TTL_MS) {
            streams.remove(videoId)
            return null
        }
        return stream
    }

    private fun unload() {
        stallTiming.reset()
        loadJob?.cancel()
        loadJob = null
        syncJob?.cancel()
        syncJob = null
        loadedId = null
        loadedProfile = null
        _shownVideoId.value = null
        _frameOn.value = null
        _quality.value = _quality.value.copy(heights = emptyList(), activeHeight = null)
        player?.let {
            it.stop()
            it.clearMediaItems()
        }
        while (streams.size > 8) streams.remove(streams.keys.first())
    }

    private fun startSync() {
        if (syncJob?.isActive == true) return
        syncJob = scope.launch {
            while (isActive) {
                sync()
                delay(SYNC_EVERY_MS)
            }
        }
    }

    /** Holds the picture to the audio: same play state, same rate, the same moment. */
    private fun sync() {
        val audio = controller ?: return
        val exo = player ?: return
        if (loadedId == null || exo.playbackState == Player.STATE_IDLE || exo.playbackState == Player.STATE_ENDED) return
        val speed = audio.playbackParameters.speed
        val audioPos = audio.currentPosition
        val now = System.currentTimeMillis()
        if (!audio.isPlaying) {
            exo.playWhenReady = false
            setSpeed(exo, speed)
            // Paused: the exact frame, so a scrub shows where it lands.
            if (abs(exo.currentPosition - audioPos) > 40L && now - lastSeekAt > 120L) seek(exo, audioPos)
            return
        }
        exo.playWhenReady = true
        if (exo.playbackState == Player.STATE_BUFFERING) return
        val drift = exo.currentPosition - audioPos
        if (abs(drift) > SEEK_DRIFT_MS) {
            if (now - lastSeekAt > SEEK_COOLDOWN_MS) seek(exo, audioPos + seekLeadMs)
            return
        }
        // Catch up (or wait) over about a second, rather than jumping.
        val nudge = if (abs(drift) > IGNORE_DRIFT_MS) (-drift / 1000f).coerceIn(-0.1f, 0.1f) else 0f
        setSpeed(exo, speed * (1f + nudge))
    }

    private fun seek(exo: ExoPlayer, positionMs: Long) {
        lastSeekAt = System.currentTimeMillis()
        seekStartedAt = lastSeekAt
        exo.seekTo(positionMs.coerceAtLeast(0L))
    }

    private fun setSpeed(exo: ExoPlayer, speed: Float) {
        if (abs(exo.playbackParameters.speed - speed) > 0.005f) {
            exo.playbackParameters = PlaybackParameters(speed)
        }
    }

    /** Narrower than this is a cover held still, not a picture worth showing. */
    private const val MIN_VIDEO_ASPECT = 1.2f

    /** Where Auto opens, as on the web player: the top of YouTube's H.264 ladder. */
    private const val AUTO_HEIGHT = 1080
    private const val METERED_HEIGHT = 480
    private const val KEY_QUALITY = "quality"
    private const val KEY_QUALITY_UNMETERED = "quality_unmetered"
    private const val KEY_QUALITY_METERED = "quality_metered"

    /** The same as the audio's: googlevideo's ways of refusing a URL. */
    private val REFUSAL_CODES = setOf(403, 404, 410)

    /** How many refused clients a picture is worth before it's given up — the audio's three. */
    private const val MAX_REFUSED_CLIENTS = 3

    /**
     * What the plain ask fails with when the age gate is why: InnerTubeX names
     * the gate only when no client answered at all, and otherwise reports the
     * clients that answered without a picture as no playable stream.
     */
    private val ESCALATED_REASONS = setOf(
        StreamResolveException.Reason.AGE_RESTRICTED,
        StreamResolveException.Reason.NO_PLAYABLE_STREAM,
    )

    /**
     * What InnerTubeX fails with when its video clients were turned away rather
     * than the video having no picture: worth NewPipe's second opinion. Not the
     * age gate, which NewPipe can't pass signed out, nor a network failure,
     * which would fail NewPipe the same way.
     */
    /**
     * How long the usual picture ask has before visionOS starts beside it.
     * A working one answers in well under a second, PO token included.
     */
    private const val VISIONOS_DELAY_MS = 2_000L

    private val NEWPIPE_REASONS = setOf(
        StreamResolveException.Reason.UNAVAILABLE,
        StreamResolveException.Reason.NO_PLAYABLE_STREAM,
        StreamResolveException.Reason.EXPLICIT_UNSUPPORTED,
        StreamResolveException.Reason.UNKNOWN,
    )
}

/**
 * Where the playing music video shows: [videoId]'s picture, fitted into or
 * cropped to these bounds. Shows nothing until a frame of that video has
 * landed here, so a caller keeps its still artwork underneath and the picture
 * fades in over it. Holds the picture only while the app is on screen.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun AndroidMusicVideo(
    videoId: String,
    fit: Boolean,
    onRenderedChanged: (Boolean) -> Unit,
    modifier: Modifier,
    /** Which surface wins when two are mounted: the full player's, over the mini player's. */
    priority: Int = 1,
) {
    val foreground = rememberIsForeground()
    var view by remember { mutableStateOf<TextureView?>(null) }
    DisposableEffect(view, foreground, priority) {
        val target = view
        val release = if (target != null && foreground) MusicVideoEngine.claim(target, priority) else null
        onDispose { release?.invoke() }
    }

    val shown by MusicVideoEngine.shownVideoId.collectAsStateWithLifecycle()
    val frameOn by MusicVideoEngine.frameOn.collectAsStateWithLifecycle()
    val aspect by MusicVideoEngine.aspect.collectAsStateWithLifecycle()
    val rendered = view != null && frameOn === view && shown == videoId
    val playing by MusicVideoEngine.playing.collectAsStateWithLifecycle()

    // A video being watched keeps the screen awake, as any video player does —
    // only while it plays, and only on the surface its frames are reaching.
    val awake = rendered && playing
    LaunchedEffect(view, awake) { view?.keepScreenOn = awake }

    val report by rememberUpdatedState(onRenderedChanged)
    LaunchedEffect(rendered) { report(rendered) }
    DisposableEffect(Unit) { onDispose { report(false) } }

    val alpha by animateFloatAsState(
        targetValue = if (rendered) 1f else 0f,
        animationSpec = tween(durationMillis = 320),
        label = "musicVideoAlpha",
    )

    Box(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { context ->
                TextureView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    // Blend rather than punch a hole: the still art stays
                    // visible underneath for the length of the fade.
                    isOpaque = false
                    this.alpha = 0f
                    view = this
                }
            },
            update = { it.alpha = alpha },
            onRelease = { if (view === it) view = null },
            // The picture at its own shape: letterboxed into the bounds, or
            // overflowing them and cropped by the clip above.
            modifier = Modifier.layout { measurable, constraints ->
                val width = constraints.maxWidth
                val height = if (constraints.hasBoundedHeight) {
                    constraints.maxHeight
                } else {
                    (width / aspect).roundToInt()
                }
                val boundsAspect = width.toFloat() / height.coerceAtLeast(1)
                val wider = boundsAspect > aspect
                val (w, h) = if (wider == fit) {
                    (height * aspect).roundToInt() to height
                } else {
                    width to (width / aspect).roundToInt()
                }
                val placeable = measurable.measure(Constraints.fixed(w.coerceAtLeast(1), h.coerceAtLeast(1)))
                layout(width, height) {
                    placeable.place((width - w) / 2, (height - h) / 2)
                }
            },
        )
    }
}

/**
 * The two decisions a quality switch makes, kept pure so they are
 * test-pinned: whether the picture on screen survives the switch, and
 * where the new stream lands.
 *
 * A switch used to unload first and resolve second, so picking a height
 * blanked the picture to its thumbnail for as long as the resolve took —
 * seconds, when a fallback client had to be asked — then restarted ahead
 * of the audio by the seek lead, paused or not. Keeping the old stream
 * playing through the resolve and landing on the audio's current moment
 * makes the same pick a change of sharpness only.
 */
internal object QualitySwitch {

    /**
     * The current picture is kept only for a switch on the very video whose
     * frame is on screen, with its player still alive. Anything else — a
     * track change, no frame yet, an ended or idle player — loads the old
     * way, dropping what was there first.
     */
    fun keepsPicture(
        asked: Boolean,
        sameVideo: Boolean,
        frameShown: Boolean,
        playerActive: Boolean,
    ): Boolean = asked && sameVideo && frameShown && playerActive

    /**
     * Where the new stream starts. Playing, it aims the seek lead ahead of
     * the audio, so its first frame lands on the audio rather than behind
     * it. Paused, it lands exactly on the audio: a paused switch that
     * started a lead ahead showed the wrong frame, then jumped back.
     */
    fun landingPositionMs(audioPositionMs: Long, seekLeadMs: Long, playing: Boolean): Long =
        (audioPositionMs.coerceAtLeast(0L) + if (playing) seekLeadMs.coerceAtLeast(0L) else 0L)
}

/**
 * Which remembered video-quality pick applies, kept pure so the split is
 * test-pinned: one pick per kind of connection, metered rather than
 * literally Wi-Fi — a tethered hotspot is Wi-Fi that costs money, the same
 * test the audio ceilings make.
 */
internal object VideoQualityMemory {

    /** The pick for the connection in hand; null is Auto. */
    fun held(metered: Boolean, unmetered: Int?, meteredHeld: Int?): Int? =
        if (metered) meteredHeld else unmetered

    /**
     * The height asked for: the held pick, else Auto for this connection.
     * A video whose held height would not decode here steps down to the
     * unmetered Auto height, as before the split.
     */
    fun cap(
        metered: Boolean,
        unmetered: Int?,
        meteredHeld: Int?,
        stepDown: Boolean,
        autoUnmetered: Int,
        autoMetered: Int,
    ): Int {
        val held = held(metered, unmetered, meteredHeld)
            ?: return if (metered) autoMetered else autoUnmetered
        return if (stepDown) minOf(held, autoUnmetered) else held
    }

    /**
     * The old single pick, spread over both sides. A side already stored
     * (including an explicit Auto) wins over the legacy value, so clearing
     * one side can never be resurrected by it.
     */
    fun migrated(
        legacy: Int?,
        unmetered: Int?,
        metered: Int?,
        unmeteredStored: Boolean,
        meteredStored: Boolean,
    ): Pair<Int?, Int?> = Pair(
        if (unmeteredStored) unmetered else legacy,
        if (meteredStored) metered else legacy,
    )
}
