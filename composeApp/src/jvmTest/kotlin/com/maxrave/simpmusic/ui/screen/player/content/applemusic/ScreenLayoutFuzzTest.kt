package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.maxrave.simpmusic.ui.component.OfflineErrorState
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Headless Compose layout-fuzz matrix (Trap 3, pruned PR budget).
 *
 * The only literal "crash" fix in recent history was a negative-padding
 * crash in the artwork morph (`29e41cd14`); the existing
 * [AppleMusicArtworkMorphUiTest] covers one rect/environment combination.
 * This widens it with:
 * - Pure pose math assertions across valid, zero-size, negative, and oversized
 *   rects × spring-overshoot progress values (verifying finite outputs and
 *   null short-circuiting on invalid rects).
 * - Single-composition UI smoke for `appleMusicArtworkMorphLayer` (which is a
 *   `graphicsLayer` independent of viewport/RTL/fontScale).
 * - Single-composition UI smoke for `OfflineErrorState` under RTL,
 *   `fontScale = 2f`, and extreme overflowing `PaddingValues`.
 *
 * Scope honesty: this lane fuzzes pure layout surfaces with no
 * NavController/Koin/ViewModel inputs. Full screens (Home/Library/Lyrics/
 * NowPlaying hosts) need those harnesses and belong to Tier 1 journeys.
 */
@OptIn(ExperimentalTestApi::class)
class ScreenLayoutFuzzTest {
    private val rectSets =
        listOf(
            // Negative offsets (the 29e41cd14 crash shape)
            AppleMusicMorphRect(left = -48f, top = -24f, width = 320f, height = 320f) to
                AppleMusicMorphRect(left = -12f, top = -8f, width = 55f, height = 55f),
            // Zero-size endpoints (must return null instead of dividing by zero)
            AppleMusicMorphRect(left = 0f, top = 0f, width = 0f, height = 0f) to
                AppleMusicMorphRect(left = 10f, top = 10f, width = 0f, height = 0f),
            // Oversized rects beyond any viewport
            AppleMusicMorphRect(left = -500f, top = -500f, width = 4_000f, height = 4_000f) to
                AppleMusicMorphRect(left = 900f, top = 900f, width = 2_000f, height = 2_000f),
        )
    private val progresses = listOf(-0.25f, 0f, 0.01f, 0.5f, 0.99f, 1f, 1.25f)

    @Test
    fun artworkMorphPoseStaysFiniteAcrossRectAndProgressMatrix() {
        for ((from, to) in rectSets) {
            for (p in progresses) {
                val pose = computeArtworkMorphPose(from, to, p)
                if (!from.isValid || !to.isValid) {
                    assertNull(pose, "invalid rect must short-circuit: from=$from to=$to")
                } else {
                    assertNotNull(pose, "valid rect must produce a pose: from=$from to=$to p=$p")
                    assertTrue(pose.translationX.isFinite(), "translationX not finite: $pose")
                    assertTrue(pose.translationY.isFinite(), "translationY not finite: $pose")
                    assertTrue(pose.scaleX.isFinite() && pose.scaleX > 0f, "scaleX invalid: $pose")
                    assertTrue(pose.scaleY.isFinite() && pose.scaleY > 0f, "scaleY invalid: $pose")
                    assertTrue(pose.cornerRadiusDp.isFinite() && pose.cornerRadiusDp >= 0f, "cornerRadius invalid: $pose")
                }
            }
        }
    }

    @Test
    fun artworkMorphLayerSurvivesRectAndProgressMatrix() =
        runComposeUiTest {
            val progress = mutableFloatStateOf(0f)
            val fromRect = mutableStateOf(rectSets.first().first)
            val toRect = mutableStateOf(rectSets.first().second)

            setContent {
                val p = remember { progress }
                val fr = remember { fromRect }
                val tr = remember { toRect }
                Box(
                    modifier =
                        Modifier
                            .size(width = 100.dp, height = 100.dp)
                            .appleMusicArtworkMorphLayer(
                                fromRect = fr.value,
                                toRect = tr.value,
                                progress = { p.floatValue },
                            ),
                )
            }

            for ((from, to) in rectSets) {
                runOnIdle {
                    fromRect.value = from
                    toRect.value = to
                }
                for (p in progresses) {
                    runOnIdle { progress.floatValue = p }
                    waitForIdle()
                }
            }
            onRoot().assertExists()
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
            onRoot().assertExists()
        }
}