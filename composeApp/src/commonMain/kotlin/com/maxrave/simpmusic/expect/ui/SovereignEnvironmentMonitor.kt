package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable

/**
 * Attaches platform thermal, Low Power Mode, and display refresh rate observers
 * to [com.streamify.graphics.api.SovereignGraphicsRuntime] strictly while [enabled]
 * is `true`. Detaches cleanly when `sovereignGraphicsBeta` flips off.
 */
@Composable
expect fun BindSovereignGraphicsEnvironment(enabled: Boolean)
