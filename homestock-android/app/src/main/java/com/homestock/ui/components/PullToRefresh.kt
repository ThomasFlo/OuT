package com.homestock.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshContainer
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.nestedscroll.nestedScroll

/**
 * Pull-to-refresh around a scrollable list (Material 3 1.2
 * PullToRefreshContainer): pulling down runs [onRefresh] — by default the
 * app's sync with the NAS (push the pending changes, then pull everything,
 * see [SyncStatus.refresh]) — and the spinner stays until it returns.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RefreshableBox(
    modifier: Modifier = Modifier,
    onRefresh: suspend () -> Unit = LocalSyncStatus.current.refresh,
    content: @Composable BoxScope.() -> Unit,
) {
    val state = rememberPullToRefreshState()
    val currentOnRefresh by rememberUpdatedState(onRefresh)
    if (state.isRefreshing) {
        LaunchedEffect(Unit) {
            try {
                currentOnRefresh()
            } finally {
                state.endRefresh()
            }
        }
    }
    // clipToBounds: the indicator waits above the list, under the top bar.
    Box(
        modifier
            .nestedScroll(state.nestedScrollConnection)
            .clipToBounds(),
    ) {
        content()
        PullToRefreshContainer(
            state = state,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}
