package com.maxrave.simpmusic.ui.screen.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.streamify.navigation.BackLayer
import com.streamify.navigation.CoordinatorBackHandler
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * The width Now Playing has always had in landscape: `fillMaxWidth(0.35f)` of what the 80dp
 * NavigationRail left in the Row. The rail and sidebar sit inside the weighted Box in `App`, so
 * that share is taken by hand from the parent width; otherwise it would follow the sidebar. On
 * Desktop it is 8dp less, the spacer it no longer has, so the card keeps its exact size.
 */
internal fun landscapePanelWidthPx(
    parentMaxWidthPx: Int,
    railWidthPx: Int,
    desktopInsetPx: Int,
): Int = (((parentMaxWidthPx - railWidthPx) * 0.35f).roundToInt() - desktopInsetPx)
    .coerceIn(0, parentMaxWidthPx)

/**
 * Placement offset of the fixed-width panel content for a given animated visible width: the
 * content is measured once at full panel width and clipped to the animated bounds revealed from
 * the end edge, exactly as `expandHorizontally(expandFrom = End)` presents it.
 */
internal fun landscapePanelChildOffsetPx(
    visibleWidthPx: Int,
    panelWidthPx: Int,
): Int = visibleWidthPx - panelWidthPx

/**
 * Tablet-landscape Now Playing side panel (#585): always composed at its target width (like the
 * portrait sheet's preserved content, and warming Coil/shader state identically), revealed by
 * animating clip bounds + fade with the same spatial/fade specs `AnimatedVisibility` used — the
 * foundation node likewise measures content once at full constraints and animates bounds, so the
 * presented motion is unchanged while cold-mount and per-frame subtree re-measure are removed.
 * While hidden the content sits fully clipped outside the panel bounds (`invisibleToBounds`
 * semantics, focus rejected until the fade completes).
 */
@Composable
internal fun LandscapePlayerPanel(
    isVisibleTarget: Boolean,
    reduceMotion: Boolean,
    isDesktopShell: Boolean,
    desktopPanel: Color,
    contentPadding: PaddingValues,
    motionScheme: MotionScheme,
    modifier: Modifier = Modifier,
    onDismiss: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    CoordinatorBackHandler(
        layer = BackLayer.PLAYER_SHEET,
        enabled = isVisibleTarget,
        onBack = onDismiss,
    )
    val density = LocalDensity.current
    val railPx = with(density) { 80.dp.roundToPx() }
    val desktopInsetPx = if (isDesktopShell) with(density) { 8.dp.roundToPx() } else 0
    var panelWidthPx by remember { mutableIntStateOf(0) }
    var panelHeightPx by remember { mutableIntStateOf(0) }
    val spatialSpec: FiniteAnimationSpec<IntSize> =
        remember(motionScheme) { motionScheme.defaultSpatialSpec() }
    val fastEffectsSpec: FiniteAnimationSpec<Float> =
        remember(motionScheme) { motionScheme.fastEffectsSpec() }
    val sizeAnim = remember { Animatable(initialValue = IntSize(0, 0), typeConverter = IntSize.VectorConverter) }
    val fadeAnim = remember { Animatable(0f) }

    LaunchedEffect(isVisibleTarget, panelWidthPx, panelHeightPx, reduceMotion) {
        if (panelWidthPx <= 0 || panelHeightPx <= 0) return@LaunchedEffect
        val fullSize = IntSize(panelWidthPx, panelHeightPx)
        val hiddenSize = IntSize(0, panelHeightPx)
        // The foundation transition starts from (0, fullHeight): snap the height component on
        // first run so only the width springs, exactly as expandHorizontally does.
        if (sizeAnim.value.height == 0) {
            sizeAnim.snapTo(IntSize(if (isVisibleTarget) panelWidthPx else 0, panelHeightPx))
        }
        if (reduceMotion) {
            sizeAnim.snapTo(if (isVisibleTarget) fullSize else hiddenSize)
            fadeAnim.animateTo(
                if (isVisibleTarget) 1f else 0f,
                tween(if (isVisibleTarget) 150 else 120),
            )
        } else if (isVisibleTarget) {
            launch { sizeAnim.animateTo(fullSize, spatialSpec) }
            fadeAnim.animateTo(1f, fastEffectsSpec)
        } else {
            launch { sizeAnim.animateTo(hiddenSize, spatialSpec) }
            fadeAnim.animateTo(0f, fastEffectsSpec)
        }
    }

    Box(
        modifier
            .fillMaxHeight()
            .clipToBounds()
            .focusProperties {
                onEnter = { if (fadeAnim.value < 1f) cancelFocusChange() }
            }
            .semantics { if (fadeAnim.value <= 0f) hideFromAccessibility() }
            .graphicsLayer { alpha = fadeAnim.value }
            .layout { measurable, constraints ->
                val targetWidth =
                    landscapePanelWidthPx(
                        parentMaxWidthPx = constraints.maxWidth,
                        railWidthPx = railPx,
                        desktopInsetPx = desktopInsetPx,
                    )
                val targetHeight = constraints.maxHeight
                if (panelWidthPx != targetWidth) panelWidthPx = targetWidth
                if (panelHeightPx != targetHeight) panelHeightPx = targetHeight
                val childConstraints = constraints.copy(minWidth = targetWidth, maxWidth = targetWidth)
                val placeable = measurable.measure(childConstraints)
                val visibleWidthPx = sizeAnim.value.width.coerceIn(0, targetWidth)
                layout(visibleWidthPx, placeable.height) {
                    placeable.placeRelative(
                        landscapePanelChildOffsetPx(visibleWidthPx, targetWidth),
                        0,
                    )
                }
            },
    ) {
        Row(Modifier.fillMaxHeight()) {
            if (!isDesktopShell) Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .padding(contentPadding)
                    .then(
                        // Matches the inset of the content panel so the two read as a pair of
                        // floating cards, not one panel with a seam down the middle.
                        if (isDesktopShell) {
                            Modifier.padding(top = 8.dp, end = 8.dp, bottom = 8.dp)
                        } else {
                            Modifier
                        },
                    ).clip(RoundedCornerShape(12.dp))
                    .then(
                        if (isDesktopShell) {
                            Modifier.background(desktopPanel)
                        } else {
                            Modifier
                        },
                    ),
            ) {
                content()
            }
        }
    }
}
