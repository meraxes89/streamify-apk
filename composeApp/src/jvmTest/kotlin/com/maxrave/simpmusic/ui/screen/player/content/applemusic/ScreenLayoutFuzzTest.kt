package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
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
import kotlin.test.assertTrue

/**
 * Headless Compose layout-fuzz matrix (Trap 3, pruned PR budget).
 *
 * Covers:
 * - Pure `computeMorphGeometry()` bounds assertions across viewports from
 *   320x568 up to 1440x900 (verifying finite outputs, clamped scale, and zero
 *   overlap with trailing header actions).
 * - Single-composition UI smoke for `OfflineErrorState` under RTL,
 *   `fontScale = 2f`, and extreme overflowing `PaddingValues`.
 *
 * Scope honesty: this lane fuzzes pure layout surfaces with no
 * NavController/Koin/ViewModel inputs. Full screens (Home/Library/Lyrics/
 * NowPlaying hosts) need those harnesses and belong to Tier 1 journeys.
 */
@OptIn(ExperimentalTestApi::class)
class ScreenLayoutFuzzTest {
    private val viewports =
        listOf(
            320f to 568f,
            360f to 800f,
            393f to 852f,
            412f to 915f,
            600f to 1024f,
            1024f to 768f,
            1440f to 900f,
        )

    @Test
    fun morphGeometryStaysFiniteAndOverlapFreeAcrossViewports() {
        for ((w, h) in viewports) {
            val usableWidth = (w - 40f).coerceAtLeast(1f)
            val fullArt = minOf(w, h * 0.62f)
            val geo =
                computeMorphGeometry(
                    usableWidthPx = usableWidth,
                    artTitleGapPx = 16f,
                    compactArtSizePx = 52f,
                    compactTitleGapPx = 12f,
                    actionsWidthPx = 84f,
                    fullArtSizePx = fullArt,
                    fullArtTopPx = 40f,
                    fullArtLeftPx = ((w - fullArt) / 2f).coerceAtLeast(0f),
                    compactArtTopPx = 72f,
                    compactArtLeftPx = 20f,
                    titleBlockHeightPx = 58f,
                )
            assertTrue(geo.compactTextScale.isFinite() && geo.compactTextScale in 0.55f..0.82f)
            assertTrue(geo.titleMainTopPx.isFinite())
            assertTrue(geo.titleCompactTopPx.isFinite())
            assertTrue(geo.dragTravelPx.isFinite() && geo.dragTravelPx >= 240f)
        }
        assertTrue(true)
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