/**
 * Tests for the pure pagination presentation math in [SduiPagerLogic.kt]:
 *
 * - [footerState] — the [SduiPaginationStatus] → [SduiFooterState] mapping the inline pager
 *   footer renders (Idle/Exhausted → Hidden, Loading → Loading, Failed → Retry with the
 *   caller-owned backoff clock deciding visibility).
 * - [shouldTriggerPrefetch] — the prefetch trigger arithmetic mirroring the core actor's
 *   [com.streamify.sdui.core.pagination.SectionPaginationState.shouldPrefetch] math, including
 *   the exact-distance boundary, the zero-distance end-of-list behavior and the negative guard.
 */
package com.streamify.sdui.compose.logic

import com.streamify.sdui.core.pagination.SduiPaginationStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SduiPagerLogicTest {

    // ------------------------------------------------------------- footerState

    @Test
    fun `Idle and Exhausted both map to the Hidden footer`() {
        assertEquals(SduiFooterState.Hidden, footerState(SduiPaginationStatus.Idle, canRetry = false))
        assertEquals(SduiFooterState.Hidden, footerState(SduiPaginationStatus.Exhausted, canRetry = false))
    }

    @Test
    fun `Hidden ignores the retry clock entirely`() {
        assertEquals(
            footerState(SduiPaginationStatus.Idle, canRetry = false),
            footerState(SduiPaginationStatus.Idle, canRetry = true),
        )
        assertEquals(
            footerState(SduiPaginationStatus.Exhausted, canRetry = false),
            footerState(SduiPaginationStatus.Exhausted, canRetry = true),
        )
    }

    @Test
    fun `Loading maps to the Loading footer echoing the in-flight page`() {
        assertEquals(SduiFooterState.Loading(page = 3), footerState(SduiPaginationStatus.Loading(3), canRetry = false))
        assertEquals(SduiFooterState.Loading(page = 1), footerState(SduiPaginationStatus.Loading(1), canRetry = true))
    }

    @Test
    fun `Failed while backoff is open maps to an invisible Retry for the failed page`() {
        val failed = SduiPaginationStatus.Failed(page = 2, attempt = 3, nextRetryAtMs = 1_000L)

        assertEquals(
            SduiFooterState.Retry(visible = false, page = 2),
            footerState(failed, canRetry = false),
        )
    }

    @Test
    fun `Failed once retry is admissible maps to a visible Retry for the failed page`() {
        val failed = SduiPaginationStatus.Failed(page = 2, attempt = 3, nextRetryAtMs = 1_000L)

        assertEquals(
            SduiFooterState.Retry(visible = true, page = 2),
            footerState(failed, canRetry = true),
        )
    }

    @Test
    fun `Failed backoff fields never change the footer mapping - only canRetry does`() {
        val earlyFailure = SduiPaginationStatus.Failed(page = 5, attempt = 1, nextRetryAtMs = 500L)
        val lateFailure = SduiPaginationStatus.Failed(page = 5, attempt = 6, nextRetryAtMs = 60_000L)

        assertEquals(
            footerState(earlyFailure, canRetry = false),
            footerState(lateFailure, canRetry = false),
        )
        assertEquals(
            footerState(earlyFailure, canRetry = true),
            footerState(lateFailure, canRetry = true),
        )
    }

    // ------------------------------------------------------------- shouldTriggerPrefetch

    @Test
    fun `prefetch fires exactly at the prefetch distance`() {
        // 100 - 95 = 5 remaining items == distance 5
        assertTrue(shouldTriggerPrefetch(lastVisibleIndex = 95, totalItems = 100, prefetchDistance = 5))
    }

    @Test
    fun `prefetch stays quiet one item beyond the distance`() {
        // 100 - 94 = 6 remaining items > distance 5
        assertFalse(shouldTriggerPrefetch(lastVisibleIndex = 94, totalItems = 100, prefetchDistance = 5))
    }

    @Test
    fun `prefetch fires for every position within the distance`() {
        for (lastVisible in 95..99) {
            assertTrue(
                shouldTriggerPrefetch(lastVisibleIndex = lastVisible, totalItems = 100, prefetchDistance = 5),
                "lastVisibleIndex=$lastVisible",
            )
        }
        // deep in the list nothing fires
        assertFalse(shouldTriggerPrefetch(lastVisibleIndex = 0, totalItems = 100, prefetchDistance = 5))
        assertFalse(shouldTriggerPrefetch(lastVisibleIndex = 50, totalItems = 100, prefetchDistance = 5))
    }

    @Test
    fun `a zero prefetch distance fires only when nothing remains below the viewport`() {
        assertFalse(shouldTriggerPrefetch(lastVisibleIndex = 9, totalItems = 10, prefetchDistance = 0))
        assertTrue(shouldTriggerPrefetch(lastVisibleIndex = 10, totalItems = 10, prefetchDistance = 0))
    }

    @Test
    fun `an empty list fires the prefetch`() {
        assertTrue(shouldTriggerPrefetch(lastVisibleIndex = 0, totalItems = 0, prefetchDistance = 0))
        assertTrue(shouldTriggerPrefetch(lastVisibleIndex = 0, totalItems = 0, prefetchDistance = 4))
    }

    @Test
    fun `a negative prefetch distance never fires`() {
        // even where the raw arithmetic would hold (5 - 6 = -1 <= -1), the guard rejects it
        assertFalse(shouldTriggerPrefetch(lastVisibleIndex = 6, totalItems = 5, prefetchDistance = -1))
        assertFalse(shouldTriggerPrefetch(lastVisibleIndex = 0, totalItems = 0, prefetchDistance = -1))
        assertFalse(shouldTriggerPrefetch(lastVisibleIndex = 95, totalItems = 100, prefetchDistance = -5))
    }
}
