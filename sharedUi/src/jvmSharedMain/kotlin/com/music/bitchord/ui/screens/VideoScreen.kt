package com.music.bitchord.ui.screens

import com.music.bitchord.sharedui.resources.*
import org.jetbrains.compose.resources.stringResource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.UiState
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.PullToRefresh
import com.music.bitchord.ui.components.feedSkeleton

/**
 * Phase 1B: the Video tab's feed — native shelves of 16:9 cards, the
 * same [Shelf] Home draws, assembled most-searched, last-played, then
 * the Manipuri default (see VideoFeed in the app module). A tap plays
 * through the ordinary player for now; the watch page is 1C. No views,
 * dates, avatars or Shorts: nothing browser-like.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoScreen(
    state: UiState<List<HomeShelf>>,
    listState: LazyListState,
    currentSong: Song?,
    isPlaying: Boolean,
    onItemClick: (ShelfItem, String) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)? = null,
    /**
     * The Video tab's own search entry, at the head of the feed.
     * Null where the surface has no video search page to open; the
     * main Search tab is a different, music-first page and is never
     * what this opens.
     */
    onSearchClick: (() -> Unit)? = null,
    onRetry: () -> Unit,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    pullState: PullToRefreshState,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    PullToRefresh(
        refreshing = refreshing,
        onRefresh = onRefresh,
        state = pullState,
        modifier = modifier,
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            // Bani's phone verdicts on the compact header: still too
            // tall above the first shelf, twice. The shared padding
            // clears the whole top bar (52dp) plus its gap (12dp),
            // but on the Video root that bar is empty — no back, no
            // account, no download button (MainActivity keeps it
            // that way) — so the slim title row rides almost the
            // whole bar height up into it, YouTube-style, instead
            // of stacking a second header under an empty one. The
            // row then sits in the bar's own band, 16dp below the
            // status bar, and the first shelf follows it directly.
            contentPadding = PaddingValues(
                top = (contentPadding.calculateTopPadding() - VIDEO_TITLE_LIFT)
                    .coerceAtLeast(0.dp),
                bottom = contentPadding.calculateBottomPadding(),
            ),
        ) {
            item(key = "title") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        // Compact, YouTube-style: one slim title+search
                        // row, no large heading pushing the feed down.
                        .padding(
                            start = PAGE_GUTTER,
                            end = PAGE_GUTTER,
                            bottom = 2.dp,
                        ),
                ) {
                    Text(
                        text = stringResource(Res.string.video),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    if (onSearchClick != null) {
                        Spacer(Modifier.weight(1f))
                        IconButton(
                            onClick = onSearchClick,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = stringResource(Res.string.search),
                                tint = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                    }
                }
            }
            // A visible spinner while shelves first load. The
            // skeleton alone read as "nothing happening" on Bani's
            // phone, so first load spins here. A refresh does not:
            // the frosted top bar already draws its pull-refresh
            // puck, and with the title lifted into the bar's band
            // both showed at once (Bani's screenshot, 26 Dec 2026)
            // — one spinner per state, puck for refresh, this for
            // first load.
            if (state is UiState.Loading && !refreshing) {
                item(key = "feed-loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(36.dp),
                            strokeWidth = 3.dp,
                        )
                    }
                }
            }
            when (state) {
                UiState.Loading -> feedSkeleton()
                is UiState.Error -> item(key = "error") {
                    MessageState(
                        state.message,
                        actionLabel = stringResource(Res.string.retry),
                        onAction = onRetry,
                    )
                }
                is UiState.Success -> items(state.data, key = { it.title }) { shelf ->
                    Shelf(
                        shelf = shelf,
                        onItemClick = { item -> onItemClick(item, shelf.title) },
                        onItemLongPress = onItemLongPress,
                        currentSong = currentSong,
                        isPlaying = isPlaying,
                    )
                }
            }
        }
    }
}

/**
 * How far the slim title row rides up into the empty top bar: the
 * bar's 52dp plus its 12dp gap, less the 16dp the row keeps below
 * the status bar. Keep in step with TopBarContentHeight/Gap in
 * the app module's FrostedTopBar if either ever moves.
 */
private val VIDEO_TITLE_LIFT = 48.dp
