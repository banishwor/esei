package com.music.bitchord.ui.screens

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.model.Song
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.video_quality
import com.music.bitchord.sharedui.resources.video_quality_auto
import com.music.bitchord.sharedui.resources.video_quality_mobile_data
import com.music.bitchord.sharedui.resources.video_quality_wifi
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.player.AndroidMusicVideo
import com.music.bitchord.ui.player.PlayerPlatform
import com.music.bitchord.ui.player.videoQualityLabel
import com.music.bitchord.ui.theme.HideSystemBars
import com.music.bitchord.ui.theme.rememberScreenOrientation
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource as sharedStringResource

/** How long the controls stay over a playing video untouched. */
private const val WATCH_CONTROLS_IDLE_MS = 3_500L

/** One double-tap step, either way. Repeated double taps stack. */
private const val WATCH_DOUBLE_TAP_SEEK_MS = 10_000L

/** How long the seek flash / brightness-volume HUD lingers. */
private const val WATCH_GESTURE_HUD_MS = 800L

/** Which MX-style adjustment a vertical drag is making. */
private enum class WatchGestureKind { BRIGHTNESS, VOLUME }

/**
 * Phase 1C: the watch page, pushed over the Video tab.
 *
 * The player is pinned at the top — it does not scroll away — with the
 * title and credit under it, then Up next: the rest of the watch queue
 * in order, AutoPlay's related videos included as they land. Native
 * only, in the app's own design language: no comments, no subscribe,
 * no channel page, no WebView, nothing browser-like. Like, download,
 * playlist and share live behind the ⋮ song menu, as everywhere else.
 *
 * The picture carries its own controls, as a video player does: a tap
 * brings them up — transport in the middle, the seek bar along the
 * bottom, quality and full screen in the corners — and they stand
 * down again a few seconds after the last touch while it plays. The
 * still thumbnail stands in only until the first frame lands; once
 * the picture is rendering it is gone, so nothing shows around the
 * letterboxed video. Full screen is the same surface grown to the
 * whole window (the caller hides the tab chrome and the system bars
 * go with it), turned landscape; it never remounts, so the picture
 * does not restart. Inline, the player's height is capped against
 * the window so a landscape phone still reaches the title, the
 * controls and Up next, which scroll under the pinned player.
 *
 * Leaving this page does not stop the picture: the watch context (see
 * MusicOnlyPlayback) keeps it in the mini player, whose tap returns
 * here. "Listen only" is the way out of the picture without touching
 * the global Audio/Video mode.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoWatchScreen(
    song: Song?,
    upNext: List<Song>,
    isPlaying: Boolean,
    // Buffering, the same flag the original player's play button
    // answers to (STATE_BUFFERING incl. stream-URL resolution).
    isLoading: Boolean = false,
    showsPicture: Boolean,
    positionMs: Long,
    durationMs: Long,
    hasPrevious: Boolean,
    hasNext: Boolean,
    fullscreen: Boolean,
    listState: LazyListState,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeekFraction: (Float) -> Unit,
    onSeekByMs: (Long) -> Unit = {},
    onFullscreenChange: (Boolean) -> Unit,
    onBack: () -> Unit = {},
    onListenOnly: () -> Unit,
    onMore: (Song) -> Unit,
    onUpNextClick: (Int) -> Unit,
    onUpNextLongPress: ((Song) -> Unit)? = null,
    // Channel tap: the credit under the title folds a "More from
    // <channel>" shelf open between the details and Up next. Null
    // songs = folded away; the caller only passes a shelf that
    // belongs to the playing video's channel.
    onChannelClick: () -> Unit = {},
    channelShelfTitle: String? = null,
    channelShelf: List<Song>? = null,
    channelShelfLoading: Boolean = false,
    onChannelShelfClick: (Int) -> Unit = {},
    autoplayEnabled: Boolean,
    onToggleAutoplay: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    // Spoken labels for the icon-only controls, from the existing
    // localized strings. Play/Pause follows the current state, so
    // TalkBack names the action a tap will take.
    val playPauseLabel = stringResource(if (isPlaying) R.string.pause else R.string.play)
    val bufferingLabel = stringResource(R.string.video_buffering)
    val moreLabel = stringResource(R.string.more)

    // The still stands in only until this video's first frame lands.
    var rendered by remember(song?.videoId) { mutableStateOf(false) }
    var controlsShown by remember { mutableStateOf(true) }
    // Spoken name of the picture's semantic toggle, following state
    // like Play/Pause above.
    val controlsToggleLabel = stringResource(
        if (controlsShown) R.string.hide_video_controls else R.string.show_video_controls,
    )
    // Bumped by every touch on the controls, so the idle timer starts over.
    var touches by remember { mutableIntStateOf(0) }
    var showQuality by remember { mutableStateOf(false) }
    // A finger held on the seek bar, even perfectly still, keeps the
    // controls up: the idle timer only runs once the scrub ends.
    var scrubbing by remember { mutableStateOf(false) }
    // Double-tap seek flash: signed seconds stacked across rapid
    // double taps, cleared once it has lingered untouched.
    var seekFlashSeconds by remember { mutableIntStateOf(0) }
    var seekFlashNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(seekFlashNonce) {
        if (seekFlashNonce > 0) {
            delay(WATCH_GESTURE_HUD_MS)
            seekFlashSeconds = 0
        }
    }
    // MX-style vertical drags: left side brightness, right side
    // volume. The HUD shows the level while the finger moves and
    // lingers briefly after it lifts.
    var gestureKind by remember { mutableStateOf<WatchGestureKind?>(null) }
    var gestureFraction by remember { mutableFloatStateOf(0f) }
    var gestureNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(gestureNonce) {
        if (gestureNonce > 0) {
            delay(WATCH_GESTURE_HUD_MS)
            gestureKind = null
        }
    }
    val context = LocalContext.current
    val activity = remember(context) { context as? Activity }
    // The window brightness override this page found, restored on the
    // way out so a dimmed video does not dim the whole app after it.
    val originalBrightness = remember(activity) {
        activity?.window?.attributes?.screenBrightness ?: -1f
    }
    DisposableEffect(activity) {
        onDispose {
            activity?.window?.let { window ->
                window.attributes = window.attributes.apply {
                    screenBrightness = originalBrightness
                }
            }
        }
    }
    fun currentBrightness(): Float {
        val override = activity?.window?.attributes?.screenBrightness ?: -1f
        if (override >= 0f) return override
        // No override yet: start from the system level so the first
        // swipe moves from what is on screen, not from a guess.
        val system = runCatching {
            Settings.System.getInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
            ) / 255f
        }.getOrDefault(0.5f)
        return system.coerceIn(0.01f, 1f)
    }
    fun applyBrightness(fraction: Float) {
        val clamped = fraction.coerceIn(0.01f, 1f)
        activity?.window?.let { window ->
            window.attributes = window.attributes.apply {
                screenBrightness = clamped
            }
        }
        gestureKind = WatchGestureKind.BRIGHTNESS
        gestureFraction = clamped
    }
    fun currentVolume(): Float {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return 0f
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
    }
    fun applyVolume(fraction: Float) {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        // No system volume UI: the HUD on the picture is the feedback.
        audio.setStreamVolume(
            AudioManager.STREAM_MUSIC,
            Math.round(fraction.coerceIn(0f, 1f) * max),
            0,
        )
        gestureKind = WatchGestureKind.VOLUME
        // Show the stepped level the stream actually landed on.
        gestureFraction = currentVolume()
    }
    LaunchedEffect(controlsShown, isPlaying, touches, scrubbing) {
        // Touch exploration (TalkBack / switch access) suspends the
        // idle hide outright: a screen-reader user working through
        // the controls must not have them vanish mid-focus. Checked
        // fresh each time the timer would start, so turning TalkBack
        // on while the page is up takes effect on the next touch.
        val touchExploration = (context.getSystemService(Context.ACCESSIBILITY_SERVICE)
            as? AccessibilityManager)?.isTouchExplorationEnabled == true
        if (controlsShown && isPlaying && !scrubbing && !touchExploration) {
            delay(WATCH_CONTROLS_IDLE_MS)
            controlsShown = false
        }
    }

    val screenOrientation = rememberScreenOrientation()
    val enterFullscreen = {
        controlsShown = true
        touches++
        screenOrientation.landscape()
        onFullscreenChange(true)
    }
    val exitFullscreen = {
        controlsShown = true
        touches++
        screenOrientation.portrait()
        onFullscreenChange(false)
    }
    HideSystemBars(fullscreen)
    // Back leaves full screen first; the page itself is the next step.
    // The quality sheet, while up, takes back for itself.
    BackHandler(enabled = fullscreen && !showQuality, onBack = exitFullscreen)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .padding(top = if (fullscreen) 0.dp else contentPadding.calculateTopPadding()),
    ) {
        // Inline, 16:9 off the width but never more than about half the
        // window's height: at 800x360 the uncapped player wants 450dp
        // and everything under it is unreachable. The width follows the
        // capped height so the box stays 16:9 and centres.
        val playerHeight = if (fullscreen) {
            maxHeight
        } else {
            (maxWidth * 9f / 16f).coerceAtMost(maxHeight * 0.52f)
        }
        val playerWidth = if (fullscreen) {
            maxWidth
        } else {
            (playerHeight * 16f / 9f).coerceAtMost(maxWidth)
        }

        Column(Modifier.fillMaxSize()) {
            // Pinned player. One surface inline and full screen alike:
            // growing the box does not remount it, so the picture and
            // its decoder carry straight through the turn.
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .width(playerWidth)
                    .height(playerHeight)
                    .background(Color.Black)
                    // The tap gestures below are invisible to TalkBack
                    // and switch access, so the picture itself carries
                    // the same toggle as a semantic action. No
                    // mergeDescendants: the overlay's own controls
                    // stay independently reachable, and this node is
                    // how they come back once auto-hidden.
                    .semantics {
                        role = Role.Button
                        contentDescription = controlsToggleLabel
                        onClick {
                            controlsShown = !controlsShown
                            if (controlsShown) touches++
                            true
                        }
                    }
                    // MX-style vertical drags: the left side rides the
                    // window brightness, the right side the music
                    // volume, a full-height swipe covering the whole
                    // range. The centre strip keeps swipe-down
                    // minimize: fullscreen steps back first, otherwise
                    // the page goes and the picture keeps playing
                    // (mini player on other tabs).
                    .pointerInput(fullscreen) {
                        var dragged = 0f
                        var kind: WatchGestureKind? = null
                        var startFraction = 0f
                        detectVerticalDragGestures(
                            onDragStart = { offset ->
                                dragged = 0f
                                kind = when {
                                    offset.x < size.width * 0.4f ->
                                        WatchGestureKind.BRIGHTNESS
                                    offset.x > size.width * 0.6f ->
                                        WatchGestureKind.VOLUME
                                    else -> null
                                }
                                startFraction = when (kind) {
                                    WatchGestureKind.BRIGHTNESS -> currentBrightness()
                                    WatchGestureKind.VOLUME -> currentVolume()
                                    null -> 0f
                                }
                            },
                            onVerticalDrag = { change, amount ->
                                dragged += amount
                                val active = kind ?: return@detectVerticalDragGestures
                                change.consume()
                                val fraction =
                                    startFraction - dragged / size.height.coerceAtLeast(1)
                                when (active) {
                                    WatchGestureKind.BRIGHTNESS ->
                                        applyBrightness(fraction)
                                    WatchGestureKind.VOLUME -> applyVolume(fraction)
                                }
                            },
                            onDragEnd = {
                                if (kind == null) {
                                    if (dragged > 140f) {
                                        if (fullscreen) exitFullscreen() else onBack()
                                    }
                                } else {
                                    // Linger, then fade: bump the nonce
                                    // the HUD timer watches.
                                    gestureNonce++
                                }
                                kind = null
                            },
                            onDragCancel = {
                                if (kind != null) gestureNonce++
                                kind = null
                            },
                        )
                    }
                    // Single tap toggles the controls; double tap on
                    // the left/right third seeks ∓10s (stacking on
                    // repeats), centre double tap just toggles. The
                    // overlay's own buttons and seek bar consume
                    // their touches first, so they never reach here.
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = {
                                controlsShown = !controlsShown
                                if (controlsShown) touches++
                            },
                            onDoubleTap = { offset ->
                                val stepMs = when {
                                    offset.x < size.width / 3f ->
                                        -WATCH_DOUBLE_TAP_SEEK_MS
                                    offset.x > size.width * 2f / 3f ->
                                        WATCH_DOUBLE_TAP_SEEK_MS
                                    else -> 0L
                                }
                                if (stepMs == 0L) {
                                    controlsShown = !controlsShown
                                    if (controlsShown) touches++
                                } else {
                                    // A fresh direction restarts the
                                    // stack instead of cancelling out.
                                    val stepSeconds = (stepMs / 1_000L).toInt()
                                    seekFlashSeconds =
                                        if ((seekFlashSeconds < 0) != (stepSeconds < 0)) {
                                            stepSeconds
                                        } else {
                                            seekFlashSeconds + stepSeconds
                                        }
                                    seekFlashNonce++
                                    onSeekByMs(stepMs)
                                }
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (song != null) {
                    if (!rendered) {
                        AsyncImage(
                            model = song.thumbnailUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    if (showsPicture) {
                        AndroidMusicVideo(
                            videoId = song.videoId,
                            fit = true,
                            onRenderedChanged = { rendered = it },
                            modifier = Modifier.fillMaxSize(),
                            // Over the mini player's surface, under nothing:
                            // this page is where the picture belongs now.
                            priority = 2,
                        )
                    }

                    WatchControlsFade(visible = controlsShown) {
                        WatchControlsOverlay(
                            song = song,
                            isPlaying = isPlaying,
                            isLoading = isLoading,
                            playPauseLabel = playPauseLabel,
                            positionMs = positionMs,
                            durationMs = durationMs,
                            hasPrevious = hasPrevious,
                            hasNext = hasNext,
                            fullscreen = fullscreen,
                            onPlayPause = { touches++; onPlayPause() },
                            onPrevious = { touches++; onPrevious() },
                            onNext = { touches++; onNext() },
                            onSeekFraction = { fraction ->
                                touches++
                                onSeekFraction(fraction)
                            },
                            onOpenQuality = { touches++; showQuality = true },
                            onBack = {
                                touches++
                                if (fullscreen) exitFullscreen() else onBack()
                            },
                            onToggleFullscreen = {
                                if (fullscreen) exitFullscreen() else enterFullscreen()
                            },
                            onTouched = { touches++ },
                            onScrubbingChange = { active ->
                                scrubbing = active
                                // Release restarts the idle timer from
                                // the moment the finger lifts.
                                if (!active) touches++
                            },
                        )
                    }

                    // Buffering: the original player's indicator (white
                    // spinner, 2dp stroke) on the picture itself, shown
                    // whether or not the controls are up, so a loading
                    // video never sits looking paused at 0:00. It rides
                    // the centre transport disc's place and size. For
                    // TalkBack it is its own polite loading status,
                    // separate from the centre button under it, so
                    // buffering is announced without renaming that
                    // button's Play/Pause action.
                    if (isLoading) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.45f))
                                .semantics(mergeDescendants = true) {
                                    contentDescription = bufferingLabel
                                    liveRegion = LiveRegionMode.Polite
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                color = Color.White,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(36.dp),
                            )
                        }
                    }

                    // Double-tap seek flash, on the side tapped.
                    if (seekFlashSeconds != 0) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .align(
                                    if (seekFlashSeconds < 0) {
                                        Alignment.CenterStart
                                    } else {
                                        Alignment.CenterEnd
                                    },
                                )
                                .padding(horizontal = 28.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .background(Color.Black.copy(alpha = 0.55f))
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Icon(
                                imageVector = if (seekFlashSeconds < 0) {
                                    Icons.Rounded.FastRewind
                                } else {
                                    Icons.Rounded.FastForward
                                },
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(22.dp),
                            )
                            Text(
                                text = "${kotlin.math.abs(seekFlashSeconds)}s",
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    // Brightness / volume HUD while an MX drag rides.
                    gestureKind?.let { kind ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .align(Alignment.Center)
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color.Black.copy(alpha = 0.55f))
                                .padding(horizontal = 18.dp, vertical = 12.dp),
                        ) {
                            Icon(
                                imageVector = when (kind) {
                                    WatchGestureKind.BRIGHTNESS ->
                                        Icons.Rounded.BrightnessHigh
                                    WatchGestureKind.VOLUME ->
                                        Icons.Rounded.VolumeUp
                                },
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(26.dp),
                            )
                            Box(
                                Modifier
                                    .width(120.dp)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(Color.White.copy(alpha = 0.35f)),
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxWidth(gestureFraction.coerceIn(0f, 1f))
                                        .height(4.dp)
                                        .background(Color.White),
                                )
                            }
                            Text(
                                text = "${(gestureFraction * 100).toInt()}%",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            if (!fullscreen) {
                // Title, controls and Up next scroll together under the
                // pinned player, so a short landscape window (or large
                // fonts) can still reach every one of them.
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(
                        start = PAGE_GUTTER,
                        end = PAGE_GUTTER,
                        bottom = contentPadding.calculateBottomPadding(),
                    ),
                ) {
                    if (song != null) {
                        item(key = "details") {
                            Column(Modifier.padding(top = 14.dp)) {
                                Text(
                                    text = song.title,
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (song.artist.isNotBlank()) {
                                    // The channel credit is a tap target:
                                    // it folds the same-channel shelf
                                    // open below. No channel page, no
                                    // subscribe — just more from here.
                                    Text(
                                        text = song.artist,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .clickable(role = Role.Button, onClick = onChannelClick)
                                            .padding(vertical = 4.dp),
                                    )
                                }
                                // One control layer only: transport lives
                                // on the picture. Under the artist, left,
                                // the song-first action as a small chip;
                                // the overflow stays at the edge.
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(top = 8.dp),
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(16.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.clickable(
                                            role = Role.Button,
                                            onClick = onListenOnly,
                                        ),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(
                                                horizontal = 12.dp,
                                                vertical = 7.dp,
                                            ),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Headphones,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = stringResource(R.string.listen_only),
                                                style = MaterialTheme.typography.labelLarge,
                                            )
                                        }
                                    }
                                    Spacer(Modifier.weight(1f))
                                    IconButton(onClick = { onMore(song) }) {
                                        Icon(
                                            imageVector = Icons.Rounded.MoreVert,
                                            contentDescription = "$moreLabel: ${song.title}",
                                            tint = MaterialTheme.colorScheme.onBackground,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (channelShelf != null && channelShelfTitle != null) {
                        item(key = "channel-shelf-header") {
                            Text(
                                text = channelShelfTitle,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 18.dp, bottom = 8.dp),
                            )
                        }
                        if (channelShelfLoading) {
                            item(key = "channel-shelf-loading") {
                                CircularProgressIndicator(
                                    modifier = Modifier
                                        .padding(bottom = 14.dp)
                                        .size(20.dp),
                                    strokeWidth = 2.dp,
                                )
                            }
                        } else if (channelShelf.isEmpty()) {
                            item(key = "channel-shelf-empty") {
                                Text(
                                    text = stringResource(R.string.no_results),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 14.dp),
                                )
                            }
                        }
                        itemsIndexed(
                            channelShelf,
                            key = { index, item -> "channel-$index-${item.videoId}" },
                        ) { index, item ->
                            WatchUpNextRow(
                                item = item,
                                moreLabel = moreLabel,
                                onClick = { onChannelShelfClick(index) },
                                onMore = onUpNextLongPress,
                            )
                        }
                    }
                    item(key = "up-next-header") {
                        WatchUpNextHeader(
                            count = upNext.size,
                            autoplayEnabled = autoplayEnabled,
                            onToggleAutoplay = onToggleAutoplay,
                        )
                    }
                    itemsIndexed(
                        upNext,
                        key = { index, item -> "$index-${item.videoId}" },
                    ) { index, item ->
                        WatchUpNextRow(
                            item = item,
                            moreLabel = moreLabel,
                            onClick = { onUpNextClick(index) },
                            onMore = onUpNextLongPress,
                        )
                    }
                    item(key = "tail") { Spacer(Modifier.height(8.dp)) }
                }
            }
        }
    }

    if (showQuality) {
        WatchQualitySheet(onDismiss = { showQuality = false })
    }
}

/**
 * Fades the controls in and out. Its own composable on purpose: the
 * player Box sits inside a Column, and inside that ColumnScope the
 * ColumnScope.AnimatedVisibility overload wins resolution and will
 * not compile here.
 */
@Composable
private fun WatchControlsFade(
    visible: Boolean,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(200)),
        exit = fadeOut(tween(300)),
        modifier = Modifier.fillMaxSize(),
    ) {
        content()
    }
}

/**
 * The controls over the picture: quality in the top corner, transport
 * in the middle, the seek bar and full screen along the bottom. The
 * same overlay inline and full screen, so nothing moves between them
 * but the picture's size.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WatchControlsOverlay(
    song: Song,
    isPlaying: Boolean,
    isLoading: Boolean = false,
    playPauseLabel: String,
    positionMs: Long,
    durationMs: Long,
    hasPrevious: Boolean,
    hasNext: Boolean,
    fullscreen: Boolean,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeekFraction: (Float) -> Unit,
    onOpenQuality: () -> Unit,
    onBack: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onTouched: () -> Unit,
    onScrubbingChange: (Boolean) -> Unit,
) {
    // While the thumb is held the bar follows the finger, not the
    // polled position; the seek lands when it is let go.
    var scrubFraction by remember { mutableStateOf<Float?>(null) }
    // Until the player reports a duration (it is 0 while buffering),
    // the song's stated length stands in for display, so the seek row
    // reads 0:00 / 4:32 instead of a stuck-looking 0:00 / 0:00. The
    // slider itself stays disabled until the real duration lands,
    // since a seek needs the player's own clock.
    val shownDurationMs = if (durationMs > 0L) {
        durationMs
    } else {
        statedDurationMs(song.durationText)
    }
    val playedFraction = if (shownDurationMs > 0L) {
        (positionMs.toFloat() / shownDurationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val shownFraction = scrubFraction ?: playedFraction
    // Press or drag on the slider means a scrub is in progress, even
    // when the finger holds still and the value stops changing.
    val sliderInteraction = remember { MutableInteractionSource() }
    val sliderPressed by sliderInteraction.collectIsPressedAsState()
    val sliderDragged by sliderInteraction.collectIsDraggedAsState()
    val scrubbing = sliderPressed || sliderDragged
    LaunchedEffect(scrubbing) { onScrubbingChange(scrubbing) }
    DisposableEffect(Unit) {
        onDispose { onScrubbingChange(false) }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.45f),
                    0.30f to Color.Transparent,
                    0.55f to Color.Transparent,
                    1f to Color.Black.copy(alpha = 0.65f),
                ),
            )
            // No padding on this Box: padding it asymmetrically
            // (status-bar inset on top, 8dp below) moved its centre
            // below the picture's true centre, so the transport row
            // sat off the buffering spinner's centre line on Bani's
            // phone. The top and bottom rows carry their own
            // padding instead; the centre row then centres on the
            // picture itself, exactly where the spinner rides, in
            // portrait, landscape and fullscreen alike.
    ) {
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .padding(
                    start = 12.dp,
                    end = 12.dp,
                    // Clear of the status bar the video now runs under.
                    top = 8.dp + if (fullscreen) {
                        0.dp
                    } else {
                        WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                    },
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Back on the video itself, semi-transparent, hiding with
            // the rest of the controls — no top bar on this page.
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable(role = Role.Button, onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.back),
                    tint = Color.White,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            if (fullscreen) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = song.title,
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (song.artist.isNotBlank()) {
                        Text(
                            text = song.artist,
                            color = Color.White.copy(alpha = 0.7f),
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            } else {
                Spacer(Modifier.weight(1f))
            }
            WatchQualityBox(onClick = onOpenQuality)
        }

        Row(
            modifier = Modifier.align(Alignment.Center),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            IconButton(onClick = onPrevious, enabled = hasPrevious) {
                Icon(
                    imageVector = Icons.Rounded.SkipPrevious,
                    contentDescription = stringResource(R.string.widget_previous),
                    tint = Color.White.copy(alpha = if (hasPrevious) 1f else 0.35f),
                    modifier = Modifier.size(36.dp),
                )
            }
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f))
                    // The label lives on the button itself, not the
                    // icon: while buffering the icon is gone (the
                    // spinner overlay stands here) and the button
                    // must not go unnamed for TalkBack.
                    .semantics { contentDescription = playPauseLabel }
                    .clickable(role = Role.Button, onClick = onPlayPause),
                contentAlignment = Alignment.Center,
            ) {
                if (!isLoading) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(40.dp),
                    )
                }
            }
            IconButton(onClick = onNext, enabled = hasNext) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = stringResource(R.string.widget_next),
                    tint = Color.White.copy(alpha = if (hasNext) 1f else 0.35f),
                    modifier = Modifier.size(36.dp),
                )
            }
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = formatWatchTime((shownFraction * shownDurationMs).toLong()),
                color = Color.White,
                fontSize = 12.sp,
                maxLines = 1,
            )
            Slider(
                value = shownFraction,
                onValueChange = { fraction ->
                    onTouched()
                    scrubFraction = fraction
                },
                onValueChangeFinished = {
                    scrubFraction?.let(onSeekFraction)
                    scrubFraction = null
                },
                enabled = durationMs > 0L,
                interactionSource = sliderInteraction,
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = Color.White,
                    inactiveTrackColor = Color.White.copy(alpha = 0.35f),
                    disabledThumbColor = Color.White.copy(alpha = 0.5f),
                    disabledActiveTrackColor = Color.White.copy(alpha = 0.5f),
                    disabledInactiveTrackColor = Color.White.copy(alpha = 0.25f),
                ),
                // Slim YouTube-style seek: thin track, small thumb.
                thumb = {
                    Box(
                        Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(Color.White),
                    )
                },
                track = {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color.White.copy(alpha = 0.35f)),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth(shownFraction)
                                .height(3.dp)
                                .background(Color.White),
                        )
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp),
            )
            Text(
                text = formatWatchTime(shownDurationMs),
                color = Color.White.copy(alpha = 0.8f),
                fontSize = 12.sp,
                maxLines = 1,
            )
            IconButton(onClick = onToggleFullscreen) {
                Icon(
                    imageVector = if (fullscreen) {
                        Icons.Rounded.FullscreenExit
                    } else {
                        Icons.Rounded.Fullscreen
                    },
                    contentDescription = stringResource(
                        if (fullscreen) R.string.exit_fullscreen else R.string.fullscreen,
                    ),
                    tint = Color.White,
                )
            }
        }
    }
}

/**
 * What the quality box says is playing: the held height, else the one
 * on screen — the full player's box by the same rules. Nothing until
 * the renditions are known and there is a choice to make.
 */
@Composable
private fun WatchQualityBox(onClick: () -> Unit) {
    val quality by PlayerPlatform.host.musicVideoQuality.collectAsStateWithLifecycle()
    if (quality.heights.size < 2) return
    val selected = if (quality.held == null || quality.held !in quality.heights) {
        quality.activeHeight
    } else {
        quality.held
    }
    val label = selected?.let(::videoQualityLabel)
        ?: sharedStringResource(Res.string.video_quality_auto)
    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(
                role = Role.Button,
                onClickLabel = sharedStringResource(Res.string.video_quality),
                onClick = onClick,
            )
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Settings,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.9f),
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.85f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.4.sp,
            maxLines = 1,
        )
    }
}

/**
 * The quality list: Auto, then every height this video offers, the
 * one playing marked. Picking one holds it on this kind of connection
 * from now on — for the next video too, where that video has it. Both
 * remembered picks are named under the title, so the split is visible
 * rather than magic.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WatchQualitySheet(onDismiss: () -> Unit) {
    val quality by PlayerPlatform.host.musicVideoQuality.collectAsStateWithLifecycle()
    val selected = if (quality.held == null || quality.held !in quality.heights) {
        quality.activeHeight
    } else {
        quality.held
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = PAGE_GUTTER, end = PAGE_GUTTER, bottom = 24.dp),
        ) {
            Text(
                text = sharedStringResource(Res.string.video_quality),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            val auto = sharedStringResource(Res.string.video_quality_auto)
            Text(
                text = sharedStringResource(Res.string.video_quality_wifi) + " " +
                    (quality.heldUnmetered?.let { "${it}p" } ?: auto) + " · " +
                    sharedStringResource(Res.string.video_quality_mobile_data) + " " +
                    (quality.heldMetered?.let { "${it}p" } ?: auto),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            // Bounded and scrollable: fullscreen is landscape, where a
            // title plus Auto and every height in a plain column is
            // taller than the window and the last rows clip away.
            // The cap leaves the handle and title reachable, so the
            // sheet can always be dismissed.
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.6f).dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item {
                    WatchQualityRow(
                        name = sharedStringResource(Res.string.video_quality_auto),
                        detail = if (quality.held == null) {
                            selected?.let(::videoQualityLabel)
                        } else {
                            null
                        },
                        active = quality.held == null,
                    ) {
                        PlayerPlatform.host.setMusicVideoQuality(null)
                        onDismiss()
                    }
                }
                items(quality.heights) { height ->
                    WatchQualityRow(
                        name = videoQualityLabel(height),
                        detail = "${height}p",
                        active = quality.held != null && selected == height,
                    ) {
                        PlayerPlatform.host.setMusicVideoQuality(height)
                        onDismiss()
                    }
                }
            }
        }
    }
}

@Composable
private fun WatchQualityRow(
    name: String,
    detail: String?,
    active: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (active) 0.9f else 0.45f),
            )
            .clickable(enabled = !active, onClick = onSelect)
            .padding(horizontal = 16.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = name,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        if (detail != null) {
            Text(
                text = detail,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 10.dp),
            )
        }
        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
            if (active) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/** A position or length as the seek bar reads it: 3:24, or 1:03:24 past the hour. */
/** A stated "m:ss" / "h:mm:ss" length in ms, or 0 when unstated. */
private fun statedDurationMs(text: String?): Long {
    val parts = text?.trim()?.split(":")?.map { it.toIntOrNull() ?: return 0L }
        ?: return 0L
    if (parts.isEmpty() || parts.size > 3) return 0L
    return parts.fold(0L) { total, part -> total * 60L + part } * 1_000L
}

private fun formatWatchTime(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1_000L).toInt()
    val hours = totalSeconds / 3_600
    val minutes = (totalSeconds % 3_600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}
