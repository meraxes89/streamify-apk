package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class AppleMusicArtworkMorphUiTest {
    @Test
    fun morphLayerComposesAndDrawsWithNegativeBoundsAndExtremeEnvironment() =
        runComposeUiTest {
            val progress = mutableFloatStateOf(0f)
            val fromRect = AppleMusicMorphRect(left = -48f, top = -24f, width = 320f, height = 320f)
            val toRect = AppleMusicMorphRect(left = -12f, top = -8f, width = 55f, height = 55f)

            setContent {
                val widthDp = with(LocalDensity.current) { fromRect.width.toDp() }
                val heightDp = with(LocalDensity.current) { fromRect.height.toDp() }
                val p = remember { progress }
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalDensity provides Density(density = 2f, fontScale = 2f),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(width = widthDp, height = heightDp)
                                .appleMusicArtworkMorphLayer(
                                    fromRect = fromRect,
                                    toRect = toRect,
                                    progress = { p.floatValue },
                                ),
                    )
                }
            }

            // Step through endpoints, midpoints, and out-of-range spring overshoot frames
            listOf(-0.25f, 0f, 0.25f, 0.5f, 0.75f, 1f, 1.25f).forEach { value ->
                runOnIdle { progress.floatValue = value }
                waitForIdle()
            }
        }
}
