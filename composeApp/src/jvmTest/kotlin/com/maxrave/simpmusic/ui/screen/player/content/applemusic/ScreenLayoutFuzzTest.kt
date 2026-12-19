package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.maxrave.simpmusic.ui.component.OfflineErrorState
import kotlin.test.Test

/**
 * Headless Compose layout-fuzz matrix (Trap 3, pruned PR budget).
 *
 * The only literal "crash" fix in recent history was a negative-padding
 * crash in the artwork morph (`29e41cd14`); the existing
 * [AppleMusicArtworkMorphUiTest] covers one rect/environment combination.
 * This widens it to a state-driven matrix in a SINGLE composition (state
 * mutation + waitForIdle per frame): 4 viewports × 3 rect sets × 7 progress
 * values (incl. spring overshoot) × 2 layout directions × 2 font scales
 * ≈ 336 frames in a few seconds — the senior blueprint's "<60 s" only
 * holds with this single-composition shape; remounting per case would not.
 *
 * Scope honesty: this lane fuzzes pure layout surfaces with no
 * NavController/Koin/ViewModel inputs (morph layer, offline state).
 * Full screens (Home/Library/Lyrics/NowPlaying hosts) need those harnesses
 * and are covered by Tier 1 instrumented journeys on device instead.
 */
@OptIn(ExperimentalTestApi::class)
class ScreenLayoutFuzzTest {

    @Test
    fun artworkMorphSurvivesViewportRectProgressDirectionFontScaleMatrix() =
        runComposeUiTest {
            val progress = mutableFloatStateOf(0f)
            val fromRect = mutableStateOf(AppleMusicMorphRect(left = -48f, top = -24f, width = 320f, height = 320f))
            val toRect = mutableStateOf(AppleMusicMorphRect(left = -12f, top = -8f, width = 55f, height = 55f))
            val viewportWidth = mutableStateOf(100.dp)
            val viewportHeight = mutableStateOf(100.dp)
            val layoutDirection = mutableStateOf(LayoutDirection.Ltr)
            val fontScale = mutableFloatStateOf(1f)

            setContent {
                val p = remember { progress }
                val fr = remember { fromRect }
                val tr = remember { toRect }
                val w = remember { viewportWidth }
                val h = remember { viewportHeight }
                val dir = remember { layoutDirection }
                val fs = remember { fontScale }
                CompositionLocalProvider(
                    LocalLayoutDirection provides dir.value,
                    LocalDensity provides Density(density = 2f, fontScale = fs.floatValue),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(width = w.value, height = h.value)
                                .appleMusicArtworkMorphLayer(
                                    fromRect = fr.value,
                                    toRect = tr.value,
                                    progress = { p.floatValue },
                                ),
                    )
                }
            }

            val rectSets =
                listOf(
                    // Negative offsets (the 29e41cd14 crash shape)
                    AppleMusicMorphRect(left = -48f, top = -24f, width = 320f, height = 320f) to
                        AppleMusicMorphRect(left = -12f, top = -8f, width = 55f, height = 55f),
                    // Zero-size endpoints
                    AppleMusicMorphRect(left = 0f, top = 0f, width = 0f, height = 0f) to
                        AppleMusicMorphRect(left = 10f, top = 10f, width = 0f, height = 0f),
                    // Oversized rects beyond any viewport
                    AppleMusicMorphRect(left = -500f, top = -500f, width = 4_000f, height = 4_000f) to
                        AppleMusicMorphRect(left = 900f, top = 900f, width = 2_000f, height = 2_000f),
                )
            val viewports =
                listOf(
                    100.dp to 100.dp, // extreme mini-window / PiP
                    320.dp to 480.dp, // small phone
                    1_600.dp to 280.dp, // ultra-short split screen
                    1_920.dp to 1_080.dp,
                )
            val progresses = listOf(-0.25f, 0f, 0.01f, 0.5f, 0.99f, 1f, 1.25f)

            for ((w, h) in viewports) {
                for ((from, to) in rectSets) {
                    for (direction in listOf(LayoutDirection.Ltr, LayoutDirection.Rtl)) {
                        for (scale in listOf(1f, 2f)) {
                            runOnIdle {
                                viewportWidth.value = w
                                viewportHeight.value = h
                                fromRect.value = from
                                toRect.value = to
                                layoutDirection.value = direction
                                fontScale.floatValue = scale
                            }
                            for (p in progresses) {
                                runOnIdle { progress.floatValue = p }
                                waitForIdle()
                            }
                        }
                    }
                }
            }
        }

    @Test
    fun offlineErrorStateSurvivesExtremeContentPadding() =
        runComposeUiTest {
            val padding = mutableStateOf(PaddingValues())
            setContent {
                val p = remember { padding }
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalDensity provides Density(density = 2f, fontScale = 2f),
                ) {
                    Box(modifier = Modifier.size(100.dp)) {
                        OfflineErrorState(
                            contentPadding = p.value,
                            onRetry = {},
                            onOpenDownloaded = {},
                        )
                    }
                }
            }
            listOf(
                PaddingValues(),
                PaddingValues(horizontal = 200.dp, vertical = 200.dp), // padding > viewport
                PaddingValues(horizontal = 1_000.dp),
                PaddingValues(start = 0.dp, top = 500.dp, end = 0.dp, bottom = 500.dp),
            ).forEach { value ->
                runOnIdle { padding.value = value }
                waitForIdle()
            }
        }
}
