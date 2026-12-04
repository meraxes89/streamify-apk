/**
 * Pure pagination presentation math — no Compose imports, fully unit-testable. The composable
 * data renderer and pager footer consume these decisions; tests pin the mapping from
 * [com.streamify.sdui.core.pagination.SduiPaginationStatus] to footer UI states and the
 * prefetch trigger arithmetic.
 */
package com.streamify.sdui.compose.logic

import com.streamify.sdui.core.pagination.SduiPaginationStatus

/**
 * What the inline pager footer should render for one pagination status.
 */
sealed interface SduiFooterState {

    /** Nothing to render: idle with more pages possibly available, or exhausted. */
    object Hidden : SduiFooterState

    /** A page load is in flight — render the inline loading row for [page]. */
    data class Loading(val page: Int) : SduiFooterState

    /**
     * The last load failed. [visible] is false while the exponential backoff window is still
     * open (render nothing) and true once a retry would actually be attempted.
     */
    data class Retry(val visible: Boolean, val page: Int) : SduiFooterState
}

/**
 * Maps a pagination status (+ whether a retry is currently admissible) to the footer state.
 * Loading and Exhausted/Idle are direct; Failed becomes [SduiFooterState.Retry] whose
 * visibility is the caller's [canRetry] (backoff clock decision — see
 * [com.streamify.sdui.core.pagination.SectionPaginationState.canRetryNow]).
 */
fun footerState(status: SduiPaginationStatus, canRetry: Boolean): SduiFooterState = when (status) {
    SduiPaginationStatus.Idle,
    SduiPaginationStatus.Exhausted,
    -> SduiFooterState.Hidden

    is SduiPaginationStatus.Loading -> SduiFooterState.Loading(status.page)
    is SduiPaginationStatus.Failed -> SduiFooterState.Retry(visible = canRetry, page = status.page)
}

/**
 * Prefetch trigger arithmetic, mirroring the core actor's
 * [com.streamify.sdui.core.pagination.SectionPaginationState.shouldPrefetch] math exactly:
 * fire when the remaining items below the last visible one are within [prefetchDistance]
 * (distance 0 fires only when nothing remains below the viewport). Negative distances never
 * fire; callers pre-clamp per the validator's 0..50 range.
 */
fun shouldTriggerPrefetch(lastVisibleIndex: Int, totalItems: Int, prefetchDistance: Int): Boolean {
    if (prefetchDistance < 0) return false
    return totalItems - lastVisibleIndex <= prefetchDistance
}
