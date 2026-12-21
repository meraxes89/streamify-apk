package com.streamify.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackPriorityCoordinatorTest {
    private class SimulatedDispatcher(
        private val coordinator: BackPriorityCoordinator,
    ) {
        private val stack = mutableListOf<Entry>()
        var promoteCount = 0
            private set

        private sealed interface Entry {
            data object Bridge : Entry

            data class NavHost(
                val onPop: () -> Unit,
            ) : Entry
        }

        var bridgeEnabled: Boolean = coordinator.hasActiveHandler.value
            private set

        val session =
            BackBridgeDispatchSession(
                coordinator = coordinator,
                onPromoteNow = {
                    promoteCount += 1
                    stack.remove(Entry.Bridge)
                    stack.add(Entry.Bridge)
                },
                onEnabledChanged = { enabled ->
                    bridgeEnabled = enabled
                },
            )

        init {
            stack.add(Entry.Bridge)
            coordinator.onPromoteBridge = { session.promoteToTop() }
        }

        fun registerNavHost(onPop: () -> Unit) {
            stack.add(Entry.NavHost(onPop))
        }

        fun syncBridgeEnabled() {
            if (!session.hasInFlightGesture) {
                bridgeEnabled = coordinator.hasActiveHandler.value
            }
        }

        fun dispatchBack() {
            for (i in stack.indices.reversed()) {
                when (val entry = stack[i]) {
                    Entry.Bridge -> {
                        if (bridgeEnabled) {
                            session.handleOnBackPressed()
                            return
                        }
                    }

                    is Entry.NavHost -> {
                        entry.onPop()
                        return
                    }
                }
            }
        }
    }

    @Test
    fun coldStartExpandedPlayerOnDeepRouteBeatsNavHostAfterBridgePromotion() {
        val coordinator = BackPriorityCoordinator()
        val dispatcher = SimulatedDispatcher(coordinator)
        var playerCommits = 0
        var navPopCount = 0

        coordinator.register(
            layer = BackLayer.PLAYER_SHEET,
            enabled = true,
            handler =
                object : BackGestureHandler {
                    override fun onBackCommitted() {
                        playerCommits += 1
                    }
                },
        )
        dispatcher.syncBridgeEnabled()
        // Simulate Scaffold SubcomposeLayout registering NavHost AFTER PlayerBottomSheet.
        dispatcher.registerNavHost { navPopCount += 1 }
        // StreamifyNavHost's sibling DisposableEffect promotes the bridge above NavHost.
        coordinator.ensureBridgeAboveNavHost()

        dispatcher.dispatchBack()

        assertEquals(1, playerCommits)
        assertEquals(0, navPopCount)
    }

    @Test
    fun crossLayerResolutionIgnoresLaterActivationOfLowerLayer() {
        val coordinator = BackPriorityCoordinator()
        val events = mutableListOf<String>()

        val playerId =
            coordinator.register(
                layer = BackLayer.PLAYER_SHEET,
                enabled = true,
                handler =
                    object : BackGestureHandler {
                        override fun onBackCommitted() {
                            events += "PLAYER_SHEET"
                        }
                    },
            )
        // Lower layer enabled AFTER PlayerBottomSheet.
        coordinator.register(
            layer = BackLayer.SCREEN_MODE,
            enabled = true,
            handler =
                object : BackGestureHandler {
                    override fun onBackCommitted() {
                        events += "SCREEN_MODE"
                    }
                },
        )

        assertTrue(coordinator.dispatchBack())
        coordinator.unregister(playerId)
        assertTrue(coordinator.dispatchBack())

        assertEquals(listOf("PLAYER_SHEET", "SCREEN_MODE"), events)
    }

    @Test
    fun sameLayerBreaksTiesByActivationSequenceLifo() {
        val coordinator = BackPriorityCoordinator()
        val events = mutableListOf<String>()

        coordinator.register(
            layer = BackLayer.OVERLAY_MENU,
            enabled = true,
            handler =
                object : BackGestureHandler {
                    override fun onBackCommitted() {
                        events += "MENU_1"
                    }
                },
        )
        val menu2Id =
            coordinator.register(
                layer = BackLayer.OVERLAY_MENU,
                enabled = true,
                handler =
                    object : BackGestureHandler {
                        override fun onBackCommitted() {
                            events += "MENU_2"
                        }
                    },
            )

        assertTrue(coordinator.dispatchBack())
        coordinator.unregister(menu2Id)
        assertTrue(coordinator.dispatchBack())

        assertEquals(listOf("MENU_2", "MENU_1"), events)
    }

    @Test
    fun midGestureDisableAndPromotionDeferCleanlyUntilFinishGesture() {
        val coordinator = BackPriorityCoordinator()
        val dispatcher = SimulatedDispatcher(coordinator)
        val events = mutableListOf<String>()
        val playerHandler =
            object : BackGestureHandler {
                override fun onBackStarted(event: PlatformBackEvent) {
                    events += "start:${event.progress}"
                }

                override fun onBackProgressed(event: PlatformBackEvent) {
                    events += "progress:${event.progress}"
                }

                override fun onBackCancelled() {
                    events += "cancel"
                }

                override fun onBackCommitted() {
                    events += "commit"
                }
            }

        val playerId =
            coordinator.register(
                layer = BackLayer.PLAYER_SHEET,
                enabled = true,
                handler = playerHandler,
            )
        dispatcher.syncBridgeEnabled()

        dispatcher.session.handleOnBackStarted(PlatformBackEvent(progress = 0.1f))
        // Mid-swipe: disable handler and request bridge promotion.
        coordinator.update(
            id = playerId,
            layer = BackLayer.PLAYER_SHEET,
            enabled = false,
            handler = playerHandler,
        )
        coordinator.ensureBridgeAboveNavHost()
        assertEquals(0, dispatcher.promoteCount)

        dispatcher.session.handleOnBackProgressed(PlatformBackEvent(progress = 0.6f))
        dispatcher.session.handleOnBackPressed()

        assertEquals(
            listOf("start:0.1", "progress:0.6", "commit"),
            events,
        )
        assertFalse(dispatcher.bridgeEnabled)
        assertEquals(1, dispatcher.promoteCount)
    }

    @Test
    fun navHostReceivesBackWhenAllCoordinatorLayersAreDisabled() {
        val coordinator = BackPriorityCoordinator()
        val dispatcher = SimulatedDispatcher(coordinator)
        var navPopCount = 0

        val id =
            coordinator.register(
                layer = BackLayer.PLAYER_SHEET,
                enabled = false,
                handler =
                    object : BackGestureHandler {
                        override fun onBackCommitted() {}
                    },
            )
        dispatcher.syncBridgeEnabled()
        dispatcher.registerNavHost { navPopCount += 1 }

        assertFalse(coordinator.hasActiveHandler.value)
        assertFalse(dispatcher.bridgeEnabled)

        dispatcher.dispatchBack()
        assertEquals(1, navPopCount)

        coordinator.unregister(id)
    }
}