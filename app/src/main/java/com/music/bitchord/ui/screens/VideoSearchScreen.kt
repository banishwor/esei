package com.music.bitchord.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.music.bitchord.R
import com.music.bitchord.data.model.Song
import com.music.bitchord.ui.MainViewModel
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.SearchField

/**
 * The Video tab's own search page, YouTube-style: one field, video-only
 * 16:9 rows with duration and channel, a tap opens the watch page with
 * the rest of the results as Up next. It is deliberately not the main
 * Search tab — that stays music-first — and asking here records no
 * search history and bumps no count, so the feed's personal shelves
 * are never skewed by a video query. Rows arrive already stamped
 * with the Video origin (see VideoFeed.searchResults), so playing
 * from here never auto-saves.
 */
@Composable
fun VideoSearchScreen(
    search: MainViewModel.VideoSearch?,
    // The draft lives in the parent: this page leaves composition while
    // the watch page is up, and coming back must find the query (and
    // the scroll, via [listState]) exactly as it was left.
    query: String,
    onQueryChange: (String) -> Unit,
    // Focus + keyboard only on a fresh entry from the feed, never on
    // the return from watch.
    autoFocus: Boolean,
    listState: LazyListState = rememberLazyListState(),
    onSubmit: (String) -> Unit,
    onBack: () -> Unit,
    onResultClick: (Int) -> Unit,
    onMore: (Song) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        if (autoFocus) {
            focusRequester.requestFocus()
            keyboardController?.show()
        }
    }
    Column(
        modifier = modifier.fillMaxSize().padding(
            // Same lift as the feed's title row (VIDEO_TITLE_LIFT in
            // VideoScreen): the shared padding clears the whole top
            // bar (52dp) plus its gap (12dp), but on the Video tab
            // that bar is empty — no account, no download button
            // (MainActivity keeps it that way, search page included)
            // — so the back+field row rides 48dp up into the bar's
            // own band, 16dp below the status bar, instead of
            // stacking under an empty header. Bani's phone verdict
            // on 35c55862: field far below the status bar.
            // No bottom padding on the column: that hard-clipped
            // the list above the nav/mini-player and left a solid
            // black bar with the last row half-hidden (Bani's
            // screenshot, 26 Dec 2026). The shared bottom padding
            // rides inside the list instead, so rows scroll under
            // the frosted bar and still clear it at rest — as the
            // feed and Home already do.
            PaddingValues(
                top = (contentPadding.calculateTopPadding() - VIDEO_SEARCH_LIFT)
                    .coerceAtLeast(0.dp),
            ),
        ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = PAGE_GUTTER, bottom = 10.dp),
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.back),
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
            SearchField(
                query = query,
                onQueryChange = onQueryChange,
                onSubmit = { onSubmit(query) },
                focusRequester = focusRequester,
                placeholder = stringResource(R.string.search_videos),
                modifier = Modifier.weight(1f),
            )
        }
        when {
            search == null -> Unit
            search.loading -> Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 48.dp),
            ) {
                CircularProgressIndicator()
            }
            // A failed search is not an empty one: say the
            // connection failed, never "No results" — the user
            // would think nothing exists (RC must-fix, 27 Dec 2026).
            search.failed -> MessageState(
                message = stringResource(R.string.video_connection_failed),
                actionLabel = stringResource(R.string.retry),
                onAction = { onSubmit(search.query) },
            )
            search.songs.isEmpty() -> MessageState(
                message = stringResource(R.string.no_results),
            )
            else -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = PAGE_GUTTER,
                    end = PAGE_GUTTER,
                    bottom = contentPadding.calculateBottomPadding() + 24.dp,
                ),
            ) {
                itemsIndexed(search.songs, key = { _, song -> song.videoId }) { index, song ->
                    WatchUpNextRow(
                        item = song,
                        moreLabel = stringResource(R.string.more),
                        onClick = { onResultClick(index) },
                        onMore = onMore,
                    )
                }
            }
        }
    }
}

/**
 * How far the back+field row rides up into the empty top bar: the
 * bar's 52dp plus its 12dp gap, less the 16dp the row keeps below
 * the status bar. Same number as VIDEO_TITLE_LIFT on the feed;
 * keep both in step with TopBarContentHeight/Gap in
 * FrostedTopBar if either ever moves.
 */
private val VIDEO_SEARCH_LIFT = 48.dp
