package com.maxrave.simpmusic.ui.navigation

import androidx.navigation.NavHostController

/**
 * Testability hook: publishes the app's root [NavHostController] so instrumented
 * emulator tests (androidApp androidTest) can navigate the REAL graph —
 * including type-safe destinations with arguments — instead of duplicating
 * entry-point taps that break independently of the graph. The holder is a
 * plain reference to the already-existing controller (the app is single-
 * activity; the controller lives as long as `MainAppContent`), wired in
 * `App.kt` next to `rememberNavController()`. Production code never reads it.
 */
object AppNavControllerHolder {
    // No @Volatile: it is not available on every KMP target (Wasm), and this
    // is only written/read on the main thread (Compose effects; tests use
    // runOnMainSync), so plain visibility is sufficient.
    var current: NavHostController? = null
}