package com.music.bitchord.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.bitchord.data.model.Song
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.autoplay
import com.music.bitchord.sharedui.resources.up_next
import com.music.bitchord.ui.components.IosSwitch
import org.jetbrains.compose.resources.stringResource as sharedStringResource

/**
 * The Up-next header: the count on the left, the AutoPlay switch on
 * the right, YouTube-style. The switch is the app's existing AutoPlay
 * setting — the same one the full player draws — so turning it off
 * here stops AutoPlay lining up related videos after the queue, and
 * the choice is remembered everywhere. It stands even when Up next
 * is momentarily empty, so it can always be turned back on.
 */
@Composable
fun WatchUpNextHeader(
    count: Int,
    autoplayEnabled: Boolean,
    onToggleAutoplay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 18.dp, bottom = 2.dp),
    ) {
        Text(
            text = sharedStringResource(Res.string.up_next),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        if (count > 0) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.weight(1f))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .toggleable(
                    value = autoplayEnabled,
                    role = Role.Switch,
                    onValueChange = { onToggleAutoplay() },
                )
                .padding(start = 8.dp),
        ) {
            Text(
                text = sharedStringResource(Res.string.autoplay),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
            // The row owns the tap and the switch semantics; this is
            // the drawing only.
            // Toned down: the full-size green switch shouted over
            // the Up-next header; same switch, drawn smaller.
            IosSwitch(
                checked = autoplayEnabled,
                onCheckedChange = null,
                modifier = Modifier.scale(0.72f),
            )
        }
    }
}

/**
 * One Up-next row on the watch page, YouTube-clean: 16:9 thumbnail
 * with the stated duration as a chip in its corner, title (two lines
 * at most), then the channel on its own line and "1.2M views •
 * 3 days ago" small under it — packed into one line, a long channel
 * name truncated the age away (Bani's phone, 26 Dec 2026). Only
 * what the source stated shows. The ⋮ menu at the edge. No avatar.
 * Video search rows are this same row, so they get the same lines.
 * The duration chip only stands
 * where the source row stated a length; an unknown length shows
 * nothing rather than a guessed one.
 */
@Composable
fun WatchUpNextRow(
    item: Song,
    moreLabel: String,
    onClick: () -> Unit,
    onMore: ((Song) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(bottom = 14.dp),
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
            val duration = item.durationText?.takeIf { it.isNotBlank() }
            if (duration != null) {
                Text(
                    text = duration,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = 0.75f))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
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
            val stats = listOfNotNull(
                item.viewCountText?.takeIf { it.isNotBlank() },
                item.publishedText?.takeIf { it.isNotBlank() },
            ).joinToString(" • ")
            if (stats.isNotBlank()) {
                Text(
                    text = stats,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onMore != null) {
            IconButton(onClick = { onMore(item) }) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "$moreLabel: ${item.title}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
