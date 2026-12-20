package com.maxrave.simpmusic.ui.component.menu

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class MenuSessionStateTest {
    @Test
    fun showCreatesMonotonicActiveSessionAndDismissMovesItToExiting() {
        val state = MenuSessionState<Any>()
        val first = Any()

        state.sync(first)
        val active = state.active
        assertEquals(1L, active?.id)
        assertSame(first, active?.request)
        assertEquals(MenuPhase.Active, active?.phase)
        assertNull(state.exiting)

        state.sync(null)
        assertNull(state.active)
        assertEquals(1L, state.exiting?.id)
        assertEquals(MenuPhase.Exiting, state.exiting?.phase)

        state.onExitFinished(1L)
        assertNull(state.exiting)
    }

    @Test
    fun replacingActiveSessionImmediatelyDemotesPreviousWithoutBlockingNew() {
        val state = MenuSessionState<Any>()
        val popover = Any()
        val held = Any()

        state.sync(popover)
        state.sync(held)

        assertEquals(2L, state.active?.id)
        assertSame(held, state.active?.request)
        assertEquals(MenuPhase.Active, state.active?.phase)

        assertEquals(1L, state.exiting?.id)
        assertSame(popover, state.exiting?.request)
        assertEquals(MenuPhase.Exiting, state.exiting?.phase)
    }

    @Test
    fun staleExitCallbackDoesNotClearNewerExitingSession() {
        val state = MenuSessionState<Any>()
        val first = Any()
        val second = Any()
        val third = Any()

        state.sync(first)
        state.sync(second)
        state.sync(third)

        // Session 1 was already evicted when session 3 replaced session 2.
        assertEquals(2L, state.exiting?.id)
        state.onExitFinished(1L)
        assertEquals(2L, state.exiting?.id)

        state.onExitFinished(2L)
        assertNull(state.exiting)
    }

    @Test
    fun syncingSameRequestInstanceIsNoOp() {
        val state = MenuSessionState<Any>()
        val request = Any()

        state.sync(request)
        state.sync(request)

        assertEquals(1L, state.active?.id)
        assertNull(state.exiting)
    }
}
