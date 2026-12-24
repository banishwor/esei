package com.music.bitchord.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.model.Song
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.up_next
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.player.AndroidMusicVideo
import org.jetbrains.compose.resources.stringResource as sharedStringResource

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
 * Leaving this page does not stop the picture: the watch context (see
 * MusicOnlyPlayback) keeps it in the mini player, whose tap returns
 * here. "Audio only" is the way out of the picture without touching
 * the global Audio/Video mode.
 */
@Composable
fun VideoWatchScreen(
    song: Song?,
    upNext: List<Song>,
    isPlaying: Boolean,
    showsPicture: Boolean,
    listState: LazyListState,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onAudioOnly: () -> Unit,
    onMore: (Song) -> Unit,
    onUpNextClick: (Int) -> Unit,
    onUpNextLongPress: ((Song) -> Unit)? = null,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    // Spoken labels for the icon-only controls, from the existing
    // localized strings. Play/Pause follows the current state, so
    // TalkBack names the action a tap will take.
    val playPauseLabel = stringResource(if (isPlaying) R.string.pause else R.string.play)
    val moreLabel = stringResource(R.string.more)
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(top = contentPadding.calculateTopPadding()),
    ) {
        // Pinned player: 16:9, still thumbnail under the picture until
        // its first frame lands, tap toggles play/pause.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .background(Color.Black)
                .semantics(mergeDescendants = true) {
                    contentDescription = playPauseLabel
                }
                .clickable(
                    role = Role.Button,
                    onClickLabel = playPauseLabel,
                    onClick = onPlayPause,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (song != null) {
                AsyncImage(
                    model = song.thumbnailUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                if (showsPicture) {
                    AndroidMusicVideo(
                        videoId = song.videoId,
                        fit = true,
                        onRenderedChanged = {},
                        modifier = Modifier.fillMaxSize(),
                        // Over the mini player's surface, under nothing:
                        // this page is where the picture belongs now.
                        priority = 2,
                    )
                }
                if (!isPlaying) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(64.dp),
                    )
                }
            }
        }

        if (song != null) {
            Column(
                Modifier.padding(
                    start = PAGE_GUTTER,
                    end = PAGE_GUTTER,
                    top = 14.dp,
                ),
            ) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (song.artist.isNotBlank()) {
                    Text(
                        text = song.artist,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(top = 6.dp),
                ) {
                    IconButton(onClick = onPlayPause) {
                        Icon(
                            imageVector = if (isPlaying) {
                                Icons.Rounded.Pause
                            } else {
                                Icons.Rounded.PlayArrow
                            },
                            contentDescription = playPauseLabel,
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    IconButton(onClick = onNext, enabled = upNext.isNotEmpty()) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = stringResource(R.string.widget_next),
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = onAudioOnly) {
                        Text(stringResource(R.string.audio_only))
                    }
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

        Text(
            text = sharedStringResource(Res.string.up_next),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(
                start = PAGE_GUTTER,
                end = PAGE_GUTTER,
                top = 18.dp,
                bottom = 10.dp,
            ),
        )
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
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            itemsIndexed(upNext, key = { index, item -> "$index-${item.videoId}" }) { index, item ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onUpNextClick(index) },
                ) {
                    Box(
                        modifier = Modifier
                            .width(128.dp)
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        AsyncImage(
                            model = item.thumbnailUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (item.artist.isNotBlank()) {
                            Text(
                                text = item.artist,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (onUpNextLongPress != null) {
                        IconButton(onClick = { onUpNextLongPress(item) }) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "$moreLabel: ${item.title}",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            item(key = "tail") { Spacer(Modifier.height(8.dp)) }
        }
    }
}
