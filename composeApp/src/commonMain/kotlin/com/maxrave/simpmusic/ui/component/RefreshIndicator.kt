package com.maxrave.simpmusic.ui.component

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics

/**
 * Expressive pull-to-refresh indicator that adapts to `MaterialTheme.colorScheme` tokens and
 * clears accessibility semantics while collapsed/idle.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RefreshIndicator(
    state: PullToRefreshState,
    isRefreshing: Boolean,
    modifier: Modifier = Modifier,
) {
    PullToRefreshDefaults.LoadingIndicator(
        state = state,
        isRefreshing = isRefreshing,
        modifier =
            modifier.then(
                if (!isRefreshing && state.distanceFraction == 0f) {
                    Modifier.clearAndSetSemantics {}
                } else {
                    Modifier
                },
            ),
    )
}
