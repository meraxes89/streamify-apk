package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.TouchBoundsExpansion
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.maxrave.domain.mediaservice.handler.ControlState
import com.maxrave.domain.mediaservice.handler.RepeatState
import com.maxrave.domain.repository.ListenTogetherRepository
import com.maxrave.simpmusic.expect.ui.DeviceVolumeController
import com.maxrave.simpmusic.extension.LeftToRight
import com.maxrave.simpmusic.extension.formatDuration
import com.maxrave.simpmusic.ui.component.ExplicitBadge
import com.maxrave.simpmusic.ui.component.ExpandedPlayPauseGlyph
import com.maxrave.simpmusic.ui.component.PlayerSkipGlyph
import com.maxrave.simpmusic.ui.component.expandedPlayPausePressCircle
import com.maxrave.simpmusic.ui.component.heartBurst
import com.maxrave.simpmusic.ui.component.playerSkipPressCircle
import com.maxrave.simpmusic.ui.component.rememberExpandedPlayPauseMotion
import com.maxrave.simpmusic.ui.component.rememberHeartBurstState
import com.maxrave.simpmusic.ui.component.rememberHolderPainter
import com.maxrave.simpmusic.ui.component.rememberPlayerSkipMotion
import com.maxrave.simpmusic.ui.icon.AddCircleOutline
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.CheckCircle
import com.maxrave.simpmusic.ui.icon.CommentOutline
import com.maxrave.simpmusic.ui.icon.FastForward
import com.maxrave.simpmusic.ui.icon.FastRewind
import com.maxrave.simpmusic.ui.icon.Groups
import com.maxrave.simpmusic.ui.icon.Headphones
import com.maxrave.simpmusic.ui.icon.Lyrics
import com.maxrave.simpmusic.ui.icon.MoreVert
import com.maxrave.simpmusic.ui.component.menu.menuAnchor
import com.maxrave.simpmusic.ui.icon.Pause
import com.maxrave.simpmusic.ui.icon.PlayArrow
import com.maxrave.simpmusic.ui.icon.QueueMusic
import com.maxrave.simpmusic.ui.icon.Repeat
import com.maxrave.simpmusic.ui.icon.RepeatOne
import com.maxrave.simpmusic.ui.icon.Shuffle
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.Star
import com.maxrave.simpmusic.ui.icon.StarBorder
import com.maxrave.simpmusic.ui.icon.VolumeDown
import com.maxrave.simpmusic.ui.icon.VolumeUp
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentActions
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentState
import com.maxrave.simpmusic.ui.screen.player.content.QualityBadge
import com.maxrave.simpmusic.ui.screen.player.content.qualityBadge
import com.maxrave.simpmusic.ui.theme.ArtworkShape
import com.maxrave.simpmusic.ui.theme.LocalReduceMotion
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.UIEvent
import kotlinx.coroutines.delay
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import org.jetbrains.compose.resources.stringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.back
import simpmusic.composeapp.generated.resources.comments
import simpmusic.composeapp.generated.resources.crossfading
import simpmusic.composeapp.generated.resources.favorite
import simpmusic.composeapp.generated.resources.like
import simpmusic.composeapp.generated.resources.liked
import simpmusic.composeapp.generated.resources.listen_together
import simpmusic.composeapp.generated.resources.live_badge
import simpmusic.composeapp.generated.resources.lyrics
import simpmusic.composeapp.generated.resources.more
import simpmusic.composeapp.generated.resources.next_track
import simpmusic.composeapp.generated.resources.pause
import simpmusic.composeapp.generated.resources.play
import simpmusic.composeapp.generated.resources.player_high_quality
import simpmusic.composeapp.generated.resources.player_upgrading_quality
import simpmusic.composeapp.generated.resources.previous_track
import simpmusic.composeapp.generated.resources.queue
import simpmusic.composeapp.generated.resources.repeat
import simpmusic.composeapp.generated.resources.shuffle
import com.maxrave.simpmusic.extension.ensureLyricsBackdropContrast
import kotlin.math.roundToLong
import org.koin.compose.koinInject

/** Which body the dock is currently showing. Held by the top-level Apple Music composable. */
internal enum class AppleMusicView { MAIN, LYRICS, QUEUE }

/**
 * The page gradient's colour at [fraction] of the screen height: the seed barely darkened at the
 * top, ~32%-darkened by mid-page (48%), ~78%-darkened at the bottom. Used to BUILD the gradient
 * and to land the artwork fade on the gradient's own colour at the exact Y where it ends.
 */
internal fun appleMusicGradientStops(seedColor: Color): Triple<Color, Color, Color> {
    val safeSeed = seedColor.ensureLyricsBackdropContrast()
    return Triple(
        lerp(safeSeed, Color.Black, 0.05f),
        lerp(safeSeed, Color.Black, 0.32f),
        lerp(safeSeed, Color.Black, 0.78f),
    )
}

internal fun appleMusicGradientColorAt(
    seedColor: Color,
    fraction: Float,
): Color {
    val (top, mid, bottom) = appleMusicGradientStops(seedColor)
    return if (fraction <= 0.48f) {
        lerp(top, mid, (fraction / 0.48f).coerceIn(0f, 1f))
    } else {
        lerp(mid, bottom, ((fraction - 0.48f) / 0.52f).coerceIn(0f, 1f))
    }
}

internal val AppleMusicTextSecondary = Color.White.copy(alpha = 0.72f)

// Artist, times and captions (raised to 0.72f floor for contrast on bright artwork meshes).
internal val AppleMusicSecondaryText = Color.White.copy(alpha = 0.72f)
internal val AppleMusicPillInactive = Color.White.copy(alpha = 0.24f)
internal val AppleMusicTrackInactive = Color.White.copy(alpha = 0.26f)
internal val AppleMusicTrackActive = Color.White.copy(alpha = 0.92f)

@Immutable
internal data class AppleMusicTypography(
    val mainTitle: TextStyle,
    val mainArtist: TextStyle,
    val compactTitle: TextStyle,
    val compactArtist: TextStyle,
    val queueSectionHeader: TextStyle,
    val queueSectionSubtitle: TextStyle,
    val times: TextStyle,
    val footer: TextStyle,
    val idleLyric: TextStyle,
    val idleTranslated: TextStyle,
    val lyricStrip: TextStyle,
)

/**
 * Maps every Apple Music text slot 1:1 onto the [typo] roles the OTHER styles use for the same
 * element — no custom sizes, no custom scaling (owner's rule: this style types like the rest of
 * the app). Precedents: M3E's track title/artist row (titleMedium/bodyMedium), LyricsView's
 * in-player line (headlineMedium), SongFullWidthItems rows (titleSmall/bodySmall), the queue
 * sheet's section headers (titleMedium) and M3E's canvas overlay lines (bodyMedium white/yellow).
 *
 * Secondary text is a translucent white rather than typo()'s body grey: an opaque
 * #A8A8A8 is darker than a bright sleeve's page and read as a dark grey smudge on it, where a
 * translucent white stays lighter than whatever it sits on.
 */
@Immutable
internal data class AppleMusicMetrics(
    val playGlyph: Dp,
    val playBox: Dp,
    val skipGlyph: Dp,
    val skipBox: Dp,
    val transportGap: Dp,
    val pressRing: Dp,
    val sliderTrackResting: Dp,
    val sliderTrackPressed: Dp,
    val dockButtonSize: Dp,
    val dockGlyphSize: Dp,
    val gapTimesToTransport: Dp,
    val gapTransportToVolume: Dp,
    val gapVolumeToDock: Dp,
    val gapDockToCaption: Dp,
    val bottomReserve: Dp,
    val artworkMaxHeightFraction: Float,
    val typographyScale: Float,
    val showEmbeddedTransport: Boolean,
) {
    companion object {
        val Phone =
            AppleMusicMetrics(
                playGlyph = 66.dp,
                playBox = 76.dp,
                skipGlyph = 46.dp,
                skipBox = 56.dp,
                transportGap = 58.dp,
                pressRing = 92.dp,
                sliderTrackResting = 8.4.dp,
                sliderTrackPressed = 16.8.dp,
                dockButtonSize = 40.dp,
                dockGlyphSize = 22.dp,
                gapTimesToTransport = 22.dp,
                gapTransportToVolume = 18.dp,
                gapVolumeToDock = 24.dp,
                gapDockToCaption = 14.dp,
                bottomReserve = 36.dp,
                artworkMaxHeightFraction = 0.62f,
                typographyScale = 1f,
                showEmbeddedTransport = true,
            )

        fun fromConstraints(
            maxWidth: Dp,
            maxHeight: Dp,
            isSidePanel: Boolean,
            hasExternalTransportBar: Boolean,
        ): AppleMusicMetrics {
            val isTight = isSidePanel || maxWidth < 400.dp || maxHeight < 700.dp
            if (!isTight) return Phone.copy(showEmbeddedTransport = !hasExternalTransportBar)

            return AppleMusicMetrics(
                playGlyph = 44.dp,
                playBox = 54.dp,
                skipGlyph = 32.dp,
                skipBox = 48.dp,
                transportGap = 28.dp,
                pressRing = 68.dp,
                sliderTrackResting = 6.dp,
                sliderTrackPressed = 12.dp,
                dockButtonSize = 36.dp,
                dockGlyphSize = 20.dp,
                gapTimesToTransport = 12.dp,
                gapTransportToVolume = 12.dp,
                gapVolumeToDock = 14.dp,
                gapDockToCaption = 10.dp,
                bottomReserve = 16.dp,
                artworkMaxHeightFraction = 0.46f,
                typographyScale = 0.88f,
                showEmbeddedTransport = !hasExternalTransportBar,
            )
        }
    }
}

internal val LocalAppleMusicMetrics = staticCompositionLocalOf { AppleMusicMetrics.Phone }

private fun TextStyle.scaleTypography(scale: Float): TextStyle {
    if (scale == 1f) return this
    return copy(
        fontSize = if (fontSize.isSpecified) fontSize * scale else fontSize,
        lineHeight = if (lineHeight.isSpecified) lineHeight * scale else lineHeight,
    )
}

@Composable
internal fun rememberAppleMusicTypography(): AppleMusicTypography {
    val t = typo()
    val scale = LocalAppleMusicMetrics.current.typographyScale
    return remember(t, scale) {
        AppleMusicTypography(
            mainTitle = t.titleMedium.scaleTypography(scale),
            mainArtist = t.bodyMedium.copy(color = AppleMusicSecondaryText).scaleTypography(scale),
            // The compact header — Lyrics, Queue, and the row under a running canvas — carries the
            // SIZES FullscreenLyricsSheet uses for the same job (LyricsView.kt: labelSmall over
            // bodySmall), while mainTitle/mainArtist stay 18/13 because they head the controller
            // layout. Borrow the size from labelSmall but keep the titleMedium ROLE: typo() bakes a
            // color into every role — title* carry titleColor, body*/label* carry bodyColor — so
            // switching the title to labelSmall outright would also switch it to the subtitle's grey.
            compactTitle = t.titleMedium.copy(fontSize = t.labelSmall.fontSize).scaleTypography(scale),
            compactArtist = t.bodySmall.copy(color = AppleMusicSecondaryText).scaleTypography(scale),
            queueSectionHeader = t.titleMedium.scaleTypography(scale),
            queueSectionSubtitle = t.bodySmall.copy(color = AppleMusicSecondaryText).scaleTypography(scale),
            times = t.bodyMedium.copy(color = AppleMusicSecondaryText).scaleTypography(scale),
            footer = t.bodySmall.copy(color = AppleMusicSecondaryText).scaleTypography(scale),
            idleLyric = t.bodyMedium.copy(color = Color.White).scaleTypography(scale),
            idleTranslated = t.bodyMedium.copy(color = Color.Yellow).scaleTypography(scale),
            // The line over the progress bar is the inline lyric line Classic and M3E draw under their
            // artwork: labelSmall in white, the same role and colour.
            lyricStrip = t.labelSmall.copy(color = Color.White).scaleTypography(scale),
        )
    }
}

/**
 * True alpha fade at the top/bottom edges of a scrolling region (DstIn mask): content dissolves
 * into whatever is behind it — the missing "scrim" on the lyrics list's hard-clipped edges —
 * without painting a color and without touching the wrapped component.
 *
 * Both ramps follow smoothstep, the curve [com.maxrave.simpmusic.extension.smoothScrimBrush] uses and
 * for the reason it gives: a linear ramp has a corner where it leaves 0, and the eye reads that corner
 * as an edge — on the artwork it was a visible line where the picture started to dissolve.
 */
internal fun Modifier.appleMusicVerticalFadeEdges(
    topFade: Dp,
    bottomFade: Dp,
): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val topPx = topFade.toPx().coerceAtMost(size.height / 2f)
            val bottomPx = bottomFade.toPx().coerceAtMost(size.height / 2f)
            val topStop = if (size.height > 0f) topPx / size.height else 0f
            val bottomStop = if (size.height > 0f) 1f - bottomPx / size.height else 1f
            val brush = Brush.verticalGradient(colorStops = fadeEdgeStops(topStop, bottomStop))
            onDrawWithContent {
                drawContent()
                drawRect(brush = brush, blendMode = BlendMode.DstIn)
            }
        }

/**
 * Dynamic `BlendMode.DstIn` alpha mask for constant-height Queue and Lyrics lists underneath
 * the overlay `SlidingPlayerDeck`. Reads [measuredDeckHeightPx] and [deckVisibility] strictly
 * inside `drawWithContent` (zero recompositions, zero `LazyColumn` viewport resizing).
 */
internal fun Modifier.appleMusicDeckAwareFadeMask(
    topFadeDp: Dp,
    baseBottomFadeDp: Dp,
    measuredDeckHeightPx: () -> Float,
    deckVisibility: () -> Float,
    featherDp: Dp = 44.dp,
): Modifier =
    this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val h = size.height
            if (h <= 0f) return@drawWithContent

            val topPx = topFadeDp.toPx().coerceAtMost(h * 0.25f)
            if (topPx > 0f) {
                drawRect(
                    brush =
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            1f to Color.Black,
                            startY = 0f,
                            endY = topPx,
                        ),
                    size = Size(size.width, topPx),
                    blendMode = BlendMode.DstIn,
                )
            }

            val vis = deckVisibility().coerceIn(0f, 1f)
            val deckPx = measuredDeckHeightPx().coerceAtLeast(0f) * vis
            val featherPx = featherDp.toPx()
            val basePx = baseBottomFadeDp.toPx()

            val fadeStartY = (h - deckPx - featherPx - basePx * (1f - vis)).coerceIn(topPx, h)
            val fadeOpaqueEndY = (h - deckPx + 8.dp.toPx()).coerceIn(fadeStartY, h)

            if (fadeStartY < h) {
                val stopAtSolidZero = ((fadeOpaqueEndY - fadeStartY) / (h - fadeStartY)).coerceIn(0.01f, 1f)
                drawRect(
                    brush =
                        Brush.verticalGradient(
                            0f to Color.Black,
                            stopAtSolidZero to Color.Transparent,
                            1f to Color.Transparent,
                            startY = fadeStartY,
                            endY = h,
                        ),
                    topLeft = Offset(0f, fadeStartY),
                    size = Size(size.width, h - fadeStartY),
                    blendMode = BlendMode.DstIn,
                )
            }
        }

/**
 * Transparent at [transparentAt] and beyond it, opaque at [opaqueAt] and beyond it, on the same
 * smoothstep curve as [appleMusicVerticalFadeEdges] — a fade placed anywhere in the element rather
 * than at its edge, in either direction.
 */
internal fun Modifier.appleMusicFadeBetween(
    transparentAt: Dp,
    opaqueAt: Dp,
): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val brush =
                Brush.verticalGradient(
                    colorStops = FADE_IN_STOPS,
                    startY = transparentAt.toPx(),
                    endY = opaqueAt.toPx(),
                )
            onDrawWithContent {
                drawContent()
                drawRect(brush = brush, blendMode = BlendMode.DstIn)
            }
        }

private const val FADE_EDGE_STEPS = 24
private val FADE_IN_STOPS: Array<Pair<Float, Color>> =
    Array(FADE_EDGE_STEPS + 1) { i ->
        val t = i / FADE_EDGE_STEPS.toFloat()
        t to Color.Black.copy(alpha = smoothstep(t))
    }

private fun smoothstep(t: Float): Float = t * t * (3f - 2f * t)

// Transparent → opaque over [0, topStop], held, then opaque → transparent over [bottomStop, 1]. A
// zero-length ramp is skipped rather than drawn as a pile of stops at one position.
private fun fadeEdgeStops(
    topStop: Float,
    bottomStop: Float,
): Array<Pair<Float, Color>> =
    buildList {
        if (topStop > 0f) {
            for (i in 0..FADE_EDGE_STEPS) {
                val t = i / FADE_EDGE_STEPS.toFloat()
                add(topStop * t to Color.Black.copy(alpha = smoothstep(t)))
            }
        } else {
            add(0f to Color.Black)
        }
        if (bottomStop < 1f) {
            for (i in 0..FADE_EDGE_STEPS) {
                val t = i / FADE_EDGE_STEPS.toFloat()
                add(bottomStop + (1f - bottomStop) * t to Color.Black.copy(alpha = 1f - smoothstep(t)))
            }
        } else {
            add(1f to Color.Black)
        }
    }.toTypedArray()

/**
 * Press-to-swell ("phồng to ra") like the liquid-glass buttons: the control springs up while a
 * finger is on it and settles back on release.
 *
 * Detection is a plain awaitEachGesture down/up watch, NOT GlassInteraction's drag inspector —
 * that one only starts its animation from a DRAG start, so a normal tap on these buttons never
 * animated anything. `requireUnconsumed = false` keeps it working under the wrapped `clickable`,
 * and nothing here consumes events, so clicks and slider drags still land.
 */
@Composable
internal fun Modifier.appleMusicPressInflate(pressedScale: Float = 1.35f): Modifier {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = spring(dampingRatio = 0.45f, stiffness = 380f),
        label = "appleMusicPressInflate",
    )
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }.pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                pressed = true
                waitForUpOrCancellation()
                pressed = false
            }
        }
}

/**
 * Expands pointer hit-test bounds to at least [minSize] without changing layout dimensions.
 * Used so compact Apple Music player controls keep their optical rhythm while meeting the
 * 48×48dp accessibility touch-target minimum.
 */
internal fun Modifier.expandTouchTarget(minSize: Dp = 48.dp): Modifier =
    this.then(ExpandTouchTargetElement(minSize))

private data class ExpandTouchTargetElement(
    val minSize: Dp,
) : ModifierNodeElement<ExpandTouchTargetNode>() {
    override fun create(): ExpandTouchTargetNode = ExpandTouchTargetNode(minSize)

    override fun update(node: ExpandTouchTargetNode) {
        node.minSize = minSize
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "expandTouchTarget"
        properties["minSize"] = minSize
    }
}

private class ExpandTouchTargetNode(
    var minSize: Dp,
) : Modifier.Node(),
    PointerInputModifierNode {
    override val touchBoundsExpansion: TouchBoundsExpansion
        get() {
            if (!isAttached) return TouchBoundsExpansion.None
            val minPx = with(requireDensity()) { minSize.roundToPx() }
            val size = requireLayoutCoordinates().size
            val padX = ((minPx - size.width) / 2).coerceAtLeast(0)
            val padY = ((minPx - size.height) / 2).coerceAtLeast(0)
            return TouchBoundsExpansion(
                start = padX,
                top = padY,
                end = padX,
                bottom = padY,
            )
        }

    override fun onPointerEvent(
        pointerEvent: PointerEvent,
        pass: PointerEventPass,
        bounds: IntSize,
    ) = Unit

    override fun onCancelPointerInput() = Unit
}

/**
 * Shared interactive icon control enforcing explicit [contentDescription] (localized action
 * label or `null` for decorative), 48dp expanded hit bounds without layout shift, [Role.Button]
 * semantics, optional [selected] / [stateDescription], and draw-phase press scale via
 * [MutableInteractionSource.collectIsPressedAsState].
 */
@Composable
internal fun AppleMusicIconControl(
    onClick: () -> Unit,
    contentDescription: String?,
    visualSize: Dp,
    modifier: Modifier = Modifier,
    selected: Boolean? = null,
    stateDescription: String? = null,
    enabled: Boolean = true,
    pressedScale: Float = 1.18f,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    content: @Composable BoxScope.() -> Unit,
) {
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) pressedScale else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "appleMusicIconControlScale",
    )

    Box(
        modifier =
            modifier
                .size(visualSize)
                .expandTouchTarget(minSize = 48.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }.clip(CircleShape)
                .semantics {
                    if (contentDescription != null) this.contentDescription = contentDescription
                    if (selected != null) this.selected = selected
                    if (stateDescription != null) this.stateDescription = stateDescription
                }.clickable(
                    enabled = enabled,
                    role = Role.Button,
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick,
                ),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

/**
 * One 24dp glyph button routed through [AppleMusicIconControl] so visual size stays compact
 * while touch target expands to 48dp and [contentDescription] is required.
 */
@Composable
internal fun AppleMusicGlyphButton(
    icon: ImageVector,
    onClick: () -> Unit,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    tint: Color = Color.White,
    selected: Boolean? = null,
) {
    AppleMusicIconControl(
        onClick = onClick,
        contentDescription = contentDescription,
        visualSize = size,
        selected = selected,
        modifier = modifier,
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint)
    }
}

/**
 * Translucent circular button matching the Apple Music player chrome (action capsule, dock,
 * and floating lyrics controls). Follows [LocalPlayerChrome] so it blends with artwork meshes
 * and falls back to crisp white-on-scrim over video backdrops.
 */
@Composable
internal fun AppleMusicFloatingCircleButton(
    icon: ImageVector,
    onClick: () -> Unit,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
) {
    val chrome = LocalPlayerChrome.current
    AppleMusicIconControl(
        onClick = onClick,
        contentDescription = contentDescription,
        visualSize = size,
        modifier =
            modifier
                .brightRowChrome(chrome)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.24f)),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (chrome) brightRowInk() else Color.White,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * The ⊕ (YouTube-liked) / ☆ (favourite, with the heart-burst) / ⋯ (more sheet) trio — shared by
 * the MAIN title row and the LYRICS/QUEUE compact header. Fires the heart-burst on the tap that
 * likes, never on state, matching every other style's like button.
 */
@Composable
internal fun AppleMusicHeaderActions(
    state: NowPlayingContentState,
    actions: NowPlayingContentActions,
    modifier: Modifier = Modifier,
) {
    val likeLabel = stringResource(if (state.likeStatus) Res.string.liked else Res.string.like)
    val favoriteLabel = stringResource(Res.string.favorite)
    val moreLabel = stringResource(Res.string.more)
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.isUserLoggedIn) {
            AppleMusicIconControl(
                onClick = { actions.onAddToYouTubeLiked() },
                contentDescription = likeLabel,
                selected = state.likeStatus,
                visualSize = 24.dp,
            ) {
                Crossfade(targetState = state.likeStatus, label = "appleMusicYtLiked") { liked ->
                    Icon(
                        imageVector = if (liked) SimpIcons.CheckCircle else SimpIcons.AddCircleOutline,
                        contentDescription = null,
                        tint = Color.White,
                    )
                }
            }
        }
        val likeBurst = rememberHeartBurstState()
        AppleMusicIconControl(
            onClick = {
                if (!state.controllerState.isLiked) likeBurst.fire()
                actions.onUIEvent(UIEvent.ToggleLike)
            },
            contentDescription = favoriteLabel,
            selected = state.controllerState.isLiked,
            visualSize = 32.dp,
            modifier = Modifier.heartBurst(likeBurst),
        ) {
            Crossfade(targetState = state.controllerState.isLiked, label = "appleMusicFavorite") { liked ->
                // 24dp like ⊕ and ⋮ beside it; the 32dp box stays, since the burst's reach scales with it.
                Icon(
                    imageVector = if (liked) SimpIcons.Star else SimpIcons.StarBorder,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        AppleMusicGlyphButton(
            icon = SimpIcons.MoreVert,
            contentDescription = moreLabel,
            modifier = Modifier.menuAnchor(),
            onClick = { actions.onShowMoreSheet() },
        )
    }
}

/**
 * 56dp rounded thumbnail + title/artist column + [AppleMusicHeaderActions], used where the
 * artwork isn't on screen (LYRICS and QUEUE bodies).
 */
@Composable
internal fun AppleMusicCompactHeader(
    state: NowPlayingContentState,
    actions: NowPlayingContentActions,
    typography: AppleMusicTypography,
    modifier: Modifier = Modifier,
    // A back button ahead of the artwork; only the SoundCloud style passes one, to leave its
    // borrowed Lyrics page for its card.
    onBack: (() -> Unit)? = null,
) {
    val backLabel = stringResource(Res.string.back)
    val moreLabel = stringResource(Res.string.more)
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            // On the circle the page's floating buttons sit on.
            AppleMusicFloatingCircleButton(
                icon = SimpIcons.ArrowBackIosNew,
                contentDescription = backLabel,
                onClick = onBack,
            )
            Spacer(modifier = Modifier.width(12.dp))
        }
        AsyncImage(
            model =
                ImageRequest
                    .Builder(LocalPlatformContext.current)
                    .data(state.screenData.thumbnailURL)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .diskCacheKey(state.screenData.thumbnailURL)
                    .crossfade(300)
                    .build(),
            placeholder = rememberHolderPainter(),
            error = rememberHolderPainter(),
            contentDescription = null,
            modifier =
                Modifier
                    .size(55.dp)
                    .clip(ArtworkShape),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier =
                Modifier
                    .weight(1f)
                    .additiveChrome(LocalPlayerChrome.current),
        ) {
            // Ellipsis, not marquee: a marquee in this narrow header scrolls constantly and
            // snapshots as garbage ("Vill Be Okay … Eve" in the first device screenshots).
            Text(
                text = state.screenData.nowPlayingTitle,
                style = typography.compactTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().semantics { heading() },
            )
            Spacer(modifier = Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (state.screenData.isExplicit) {
                    ExplicitBadge(modifier = Modifier.size(20.dp).padding(end = 4.dp))
                }
                Text(
                    text = state.screenData.artistName,
                    style = typography.compactArtist.copy(color = chromeWhite(0.72f)),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable { actions.onNavigateToArtist() },
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        if (onBack != null) {
            // The SoundCloud style keeps like and add-to-liked on its card, so only more stays here.
            AppleMusicGlyphButton(
                icon = SimpIcons.MoreVert,
                contentDescription = moreLabel,
                modifier = Modifier.menuAnchor(),
                onClick = { actions.onShowMoreSheet() },
            )
        } else {
            AppleMusicHeaderActions(state = state, actions = actions)
        }
    }
}

internal const val APPLE_MUSIC_SLIDER_LOADING_MIN_MS = 600L
private const val APPLE_MUSIC_SLIDER_RETRACT_MS = 450
private const val APPLE_MUSIC_SLIDER_EXIT_MS = 240
private const val APPLE_MUSIC_SLIDER_SWEEP_MS = 1_000
private const val APPLE_MUSIC_SLIDER_SHEEN_BAND_FRACTION = 0.34f
private const val APPLE_MUSIC_SLIDER_REDUCE_MOTION_TINT_ALPHA = 0.55f

/** Returns how many milliseconds remain to satisfy the minimum sheen hold window. */
internal fun remainingSliderLoadingHoldMs(
    elapsedMs: Long,
    minHoldMs: Long = APPLE_MUSIC_SLIDER_LOADING_MIN_MS,
): Long = (minHoldMs - elapsedMs).coerceAtLeast(0L)

/** 8.4dp track shared by the progress bar and the volume row — same visual language, only the color and callbacks differ. */
@Composable
internal fun AppleMusicThinSlider(
    value: Float,
    activeColor: Color,
    inactiveColor: Color = AppleMusicTrackInactive,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    vibrant: Boolean = false,
    loading: Boolean = false,
    onValueChangeFinished: (() -> Unit)? = null,
    onActiveChanged: (Boolean) -> Unit = {},
) {
    // The slider's "phồng" is a track that thickens while touched/dragged — same spring feel as
    // the button inflate, expressed the way a bar can.
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val dragged by interactionSource.collectIsDraggedAsState()
    val isActive = pressed || dragged
    val latestOnActiveChanged by rememberUpdatedState(onActiveChanged)
    LaunchedEffect(isActive) {
        latestOnActiveChanged(isActive)
    }

    val reduceMotion = LocalReduceMotion.current
    var shownLoading by remember { mutableStateOf(loading) }
    var loadingStartedAt by remember { mutableStateOf<TimeMark?>(null) }
    LaunchedEffect(loading) {
        if (loading) {
            if (!shownLoading) loadingStartedAt = TimeSource.Monotonic.markNow()
            shownLoading = true
        } else if (shownLoading) {
            val elapsedMs = loadingStartedAt?.elapsedNow()?.inWholeMilliseconds ?: APPLE_MUSIC_SLIDER_LOADING_MIN_MS
            val remainingMs = remainingSliderLoadingHoldMs(elapsedMs)
            if (remainingMs > 0L) delay(remainingMs)
            shownLoading = false
            loadingStartedAt = null
        }
    }

    val sheenVisible = shownLoading && !isActive
    val fillFactor by animateFloatAsState(
        targetValue = if (sheenVisible) 0f else 1f,
        animationSpec =
            if (reduceMotion) {
                snap()
            } else {
                tween(durationMillis = APPLE_MUSIC_SLIDER_RETRACT_MS, easing = FastOutSlowInEasing)
            },
        label = "appleMusicSliderFillFactor",
    )

    // 20% thicker than the original 7dp/14dp at the owner's request, so the bar is easier to hit.
    // The swollen height still fits the 18dp shells both callers wrap it in.
    val metrics = LocalAppleMusicMetrics.current
    val trackHeight by animateDpAsState(
        targetValue = if (pressed || dragged) metrics.sliderTrackPressed else metrics.sliderTrackResting,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 300f),
        label = "appleMusicSliderInflate",
    )
    val sliderState = rememberSliderState(value = value)
    sliderState.value = value
    Slider(
        state = sliderState,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        modifier = modifier,
        interactionSource = interactionSource,
        track = {
            // Hand-drawn instead of SliderDefaults.Track so both ends of the capsule share
            // the same fully-rounded corner radius, and scaling the played width by
            // fillFactor happens strictly in the draw phase (zero per-frame recompositions).
            val fraction = value.coerceIn(0f, 1f)
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(trackHeight)
                        .clip(RoundedCornerShape(percent = 50)),
            ) {
                Canvas(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .fillMaxHeight()
                            .vibrantChrome(vibrant),
                ) {
                    val radius = CornerRadius(size.height / 2f)
                    drawRoundRect(color = inactiveColor, cornerRadius = radius)
                    val filledWidth = size.width * fraction * fillFactor
                    if (filledWidth > 0f) {
                        drawRect(
                            color = activeColor,
                            size = Size(width = filledWidth.coerceAtMost(size.width), height = size.height),
                        )
                    }
                }
                // Mounted strictly while loading so rememberInfiniteTransition costs zero
                // frames during normal playback.
                AnimatedVisibility(
                    visible = sheenVisible,
                    enter =
                        if (reduceMotion) {
                            fadeIn(snap())
                        } else {
                            fadeIn(tween(durationMillis = APPLE_MUSIC_SLIDER_RETRACT_MS, easing = FastOutSlowInEasing)) +
                                scaleIn(
                                    animationSpec =
                                        tween(
                                            durationMillis = APPLE_MUSIC_SLIDER_RETRACT_MS,
                                            easing = FastOutSlowInEasing,
                                        ),
                                    initialScale = 0.01f,
                                    transformOrigin = TransformOrigin(0f, 0.5f),
                                )
                        },
                    exit =
                        if (reduceMotion) {
                            fadeOut(snap())
                        } else {
                            fadeOut(tween(durationMillis = APPLE_MUSIC_SLIDER_EXIT_MS, easing = FastOutSlowInEasing))
                        },
                ) {
                    AppleMusicMixSheen(
                        color = if (vibrant) Color.White.copy(alpha = 0.92f) else activeColor,
                        reduceMotion = reduceMotion,
                    )
                }
            }
        },
        thumb = {
            // No thumb — the approved mock and Apple's own bars are track-only; the
            // active/inactive split marks the position (same call the MiniPlayer makes).
            Spacer(Modifier.size(0.dp))
        },
    )
}

@Composable
private fun AppleMusicMixSheen(
    color: Color,
    reduceMotion: Boolean,
) {
    if (reduceMotion) {
        Canvas(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(),
        ) {
            drawRoundRect(
                color = color.copy(alpha = color.alpha * APPLE_MUSIC_SLIDER_REDUCE_MOTION_TINT_ALPHA),
                cornerRadius = CornerRadius(size.height / 2f),
            )
        }
        return
    }
    val transition = rememberInfiniteTransition(label = "appleMusicMixSheen")
    val sheenCenter by transition.animateFloat(
        initialValue = -APPLE_MUSIC_SLIDER_SHEEN_BAND_FRACTION / 2f,
        targetValue = 1f + APPLE_MUSIC_SLIDER_SHEEN_BAND_FRACTION / 2f,
        animationSpec =
            infiniteRepeatable(
                animation = tween(durationMillis = APPLE_MUSIC_SLIDER_SWEEP_MS, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
        label = "appleMusicMixSheenCenter",
    )
    Canvas(
        modifier =
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(),
    ) {
        val bandWidth = size.width * APPLE_MUSIC_SLIDER_SHEEN_BAND_FRACTION
        val startX = sheenCenter * size.width - bandWidth / 2f
        drawRoundRect(
            brush =
                Brush.horizontalGradient(
                    colorStops =
                        arrayOf(
                            0f to Color.Transparent,
                            0.5f to color,
                            1f to Color.Transparent,
                        ),
                    startX = startX,
                    endX = startX + bandWidth,
                ),
            size = Size(size.width, size.height),
            cornerRadius = CornerRadius(size.height / 2f),
        )
    }
}

/** Elapsed time, the quality line (hidden when unknown), and the remaining time as "-m:ss". */
@Composable
internal fun AppleMusicTimesRow(
    state: NowPlayingContentState,
    timeline: com.maxrave.domain.data.model.streams.TimeLine,
    sliderValue: Float,
    typography: AppleMusicTypography,
    modifier: Modifier = Modifier,
) {
    // `total` stays -1 until the player reports a duration, and SimpleMediaState.Ready carries
    // ONLY the duration — never a position. After a queue restore nothing is playing, and the
    // position poll only runs while isPlaying, so no later event arrives to correct it. Deriving
    // elapsed from total therefore zeroed BOTH numbers at once, which is why a restored queue read
    // 00:00 / -00:00: the played time was never actually unknown, TimeLine.current held it.
    val knownTotal = timeline.total.takeIf { it > 0L }
    val elapsedMs =
        if (knownTotal != null) {
            // Still derived from the slider while the duration IS known, so this number tracks the
            // finger while scrubbing instead of waiting for the player to report the seek back.
            (knownTotal * (sliderValue / 100f)).roundToLong()
        } else {
            timeline.current.coerceAtLeast(0L)
        }
    // Clamp BEFORE formatDuration — it renders any negative as "NA:NA", and the remaining time
    // must never show that at the end of a track whose length IS known. An UNKNOWN length is
    // exactly what that string is for, so null deliberately takes the negative path below.
    val remainingMs = knownTotal?.let { (it - elapsedMs).coerceAtLeast(0L) }
    // A Box, not a three-way weighted Row: the quality line ("154 kbps · 48 kHz") is far wider than
    // the codec pill it replaced, and a third of the row wrapped it onto two lines. Pinned to the
    // row's own centre it has everything between the two times, and a minute rolling over on
    // either side cannot nudge it.
    // PlayerChrome (#558): timestamps dodged like the bottom row's glyphs, or added in
    // white at chromeWhite strength — the same figures, tinted by the cover behind them.
    val chrome = LocalPlayerChrome.current
    val dodged = chrome && SCRUBBER_LABELS_DODGED
    val timeColor = if (dodged) brightRowInk() else chromeWhite(0.55f)
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .then(if (dodged) Modifier.brightRowChrome(true) else Modifier.additiveChrome(chrome)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                // Blank for a live broadcast: where it sits in the broadcast's seek window means nothing.
                text = if (timeline.isLive) "" else formatDuration(elapsedMs),
                style = typography.times.copy(color = timeColor),
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Left,
            )
            Text(
                // No leading "-" when the length is unknown: "-NA:NA" reads as a negative amount of
                // nothing. formatDuration's own out-of-range string is the app's established way to
                // say "no value here".
                text =
                    if (timeline.isLive) {
                        stringResource(Res.string.live_badge)
                    } else {
                        remainingMs?.let { "-" + formatDuration(it) } ?: formatDuration(-1L)
                    },
                style = typography.times.copy(color = timeColor),
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Right,
            )
        }
        // ONE slot holding two alternatives — and both of them stay composed, swapping on alpha
        // rather than on presence. AnimatedVisibility removes its content from the LAYOUT, so the
        // slot would take the height of whichever state was up, and with NEITHER showing (no
        // quality known, not crossfading) it would collapse to nothing — every swap resizing this
        // row and shoving the transport below it. Holding both keeps the height fixed. The
        // cross-fade looks identical — alpha is what fadeIn/fadeOut animated anyway.
        Box(contentAlignment = Alignment.Center) {
            val crossfadeSweepState =
                com.maxrave.simpmusic.ui.screen.player.content.rememberCrossfadeSweepHead(
                    isCrossfading = timeline.isCrossfading,
                )
            // BitChord's badge tiers (#551): breathing "Upgrading quality" while
            // resolution is in flight, a quiet "High quality" at/above 256 kbps,
            // and an empty slot below that — raw figures live in the pipeline dialog.
            val badgeTier = qualityBadge(state.activePlaybackQuality)
            val crossfadeLabelAlpha by animateFloatAsState(
                targetValue = if (timeline.isCrossfading) 1f else 0f,
                label = "appleMusicCrossfadeLabelAlpha",
            )
            val qualityLabelAlpha by animateFloatAsState(
                targetValue = if (!timeline.isCrossfading && badgeTier != QualityBadge.Hidden) 1f else 0f,
                label = "appleMusicQualityLabelAlpha",
            )
            Box(modifier = Modifier.graphicsLayer { alpha = crossfadeLabelAlpha }) {
                if (crossfadeLabelAlpha > 0f) {
                    // Identical treatment to Classic and M3 Expressive: a highlight swept through the
                    // glyphs with a text brush — no overlay, no clipping.
                    val shimmerSpan = 140f
                    val shimmerHead = crossfadeSweepState.value * (shimmerSpan * 3f) - shimmerSpan
                val labelColor = typography.times.color
                Text(
                    text = stringResource(Res.string.crossfading),
                    style =
                        typography.times.copy(
                            brush =
                                Brush.horizontalGradient(
                                    0f to labelColor.copy(alpha = 0.45f),
                                    // The sweep head is PURE white, not the resting label colour — that
                                    // colour is an adaptive grey, and a grey gleam reads as no gleam.
                                    0.5f to Color.White,
                                    1f to labelColor.copy(alpha = 0.45f),
                                    startX = shimmerHead,
                                    endX = shimmerHead + shimmerSpan,
                                    tileMode = TileMode.Clamp,
                                ),
                        ),
                    textAlign = TextAlign.Center,
                )
                }
            }
            // The quality line: a small headphones glyph ahead of the stream's own figures,
            // bare on the page and dimmer than the times either side of it. The figures change
            // with the track and so crossfade in with it rather than snapping.
            Crossfade(
                targetState = badgeTier,
                animationSpec = tween(300),
                label = "appleMusicQualityLabel",
                modifier = Modifier.alpha(qualityLabelAlpha),
            ) { badge ->
                // The pulse breathes in the draw layer only (BitChord parity): the alpha
                // is read inside graphicsLayer, so a breath redraws this one label with
                // no recomposition or relayout. Reduced motion holds it still.
                val reduceMotion = LocalReduceMotion.current
                val pulse =
                    if (badge == QualityBadge.Upgrading && !reduceMotion) {
                        rememberInfiniteTransition(label = "upgradingPulse").animateFloat(
                            initialValue = 1f,
                            targetValue = UPGRADING_PULSE_LOW,
                            animationSpec =
                                infiniteRepeatable(
                                    animation = tween(durationMillis = UPGRADING_PULSE_MS, easing = FastOutSlowInEasing),
                                    repeatMode = RepeatMode.Reverse,
                                ),
                            label = "upgradingPulseAlpha",
                        )
                    } else {
                        null
                    }
                // Dodged like the timestamps either side, but not while the upgrading pulse
                // runs: its fading white would dodge the cover straight to a flat glare (#558).
                val badgeChrome = LocalPlayerChrome.current
                val badgeDodged = badgeChrome && SCRUBBER_LABELS_DODGED && badge != QualityBadge.Upgrading
                val badgeTint =
                    when {
                        badgeDodged -> brightRowInk()
                        badge == QualityBadge.Upgrading -> chromeWhite(0.7f)
                        else -> chromeWhite(0.45f)
                    }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier =
                        Modifier
                            .graphicsLayer {
                                alpha = pulse?.value ?: 1f
                                compositingStrategy = CompositingStrategy.ModulateAlpha
                            }
                            .then(
                                if (badgeDodged) {
                                    Modifier.brightRowChrome(true)
                                } else {
                                    Modifier.additiveChrome(badgeChrome)
                                },
                            ),
                ) {
                    Icon(
                        imageVector = SimpIcons.Headphones,
                        contentDescription = null,
                        tint = badgeTint,
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    // Hidden renders empty text: the alpha above already hides the slot,
                    // and rendering the row keeps its height so swaps never move the transport.
                    Text(
                        text =
                            when (badge) {
                                QualityBadge.Upgrading -> stringResource(Res.string.player_upgrading_quality)
                                QualityBadge.HighQuality -> stringResource(Res.string.player_high_quality)
                                QualityBadge.Hidden -> ""
                            },
                        style = typography.times.copy(color = badgeTint),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** BitChord's "Upgrading quality" breath (#551): 1f down to 0.4f over 900 ms, reversed. */
private const val UPGRADING_PULSE_LOW = 0.4f

private const val UPGRADING_PULSE_MS = 900

/** FastRewind(44dp) → Previous, Play/Pause(62dp, plain white — no container disc), FastForward(44dp) → Next. */
@Composable
internal fun AppleMusicTransportRow(
    controllerState: ControlState,
    onUIEvent: (UIEvent) -> Unit,
    modifier: Modifier = Modifier,
    // Only the fullscreen lyrics page asks for these; the Now Playing page keeps its three buttons.
    showShuffleAndRepeat: Boolean = false,
) {
    // Skip conveyor motion (#538 P1): a tap only requests the visual cycle; the
    // playback action below stays the sole dispatch, gated on availability.
    val metrics = LocalAppleMusicMetrics.current
    val reduceMotion = LocalReduceMotion.current
    val previousSkipMotion = rememberPlayerSkipMotion(active = true, reduceMotion = reduceMotion)
    val nextSkipMotion = rememberPlayerSkipMotion(active = true, reduceMotion = reduceMotion)
    val previousInteraction = remember { MutableInteractionSource() }
    val nextInteraction = remember { MutableInteractionSource() }
    val playPauseMotion =
        rememberExpandedPlayPauseMotion(
            isPlaying = controllerState.isPlaying,
            active = true,
            reduceMotion = reduceMotion,
        )
    val playPauseInteraction = remember { MutableInteractionSource() }
    val shuffleLabel = stringResource(Res.string.shuffle)
    val previousLabel = stringResource(Res.string.previous_track)
    val playPauseLabel = stringResource(if (controllerState.isPlaying) Res.string.pause else Res.string.play)
    val nextLabel = stringResource(Res.string.next_track)
    val repeatLabel = stringResource(Res.string.repeat)
    val playPressed by playPauseInteraction.collectIsPressedAsState()
    val playScale by animateFloatAsState(
        targetValue = if (playPressed) 1.18f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "appleMusicPlayScale",
    )
    Row(
        modifier = modifier.fillMaxWidth(),
        // Mock: a tight centered cluster with metrics.transportGap — NOT SpaceEvenly, which spreads
        // the rewind/forward glyphs to the screen edges. With shuffle and repeat on the two ends
        // the five span the row instead, the way Apple's desktop player lays them out.
        horizontalArrangement =
            if (showShuffleAndRepeat) {
                Arrangement.SpaceBetween
            } else {
                Arrangement.spacedBy(metrics.transportGap, Alignment.CenterHorizontally)
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showShuffleAndRepeat) {
            AppleMusicGlyphButton(
                icon = SimpIcons.Shuffle,
                contentDescription = shuffleLabel,
                selected = controllerState.isShuffle,
                onClick = { onUIEvent(UIEvent.Shuffle) },
                size = 40.dp,
                tint = Color.White.copy(alpha = if (controllerState.isShuffle) 1f else 0.5f),
            )
        }
        IconButton(
            onClick = {
                if (controllerState.isPreviousAvailable) {
                    previousSkipMotion.onTap()
                    onUIEvent(UIEvent.Previous)
                }
            },
            interactionSource = previousInteraction,
            modifier =
                Modifier
                    .playerSkipPressCircle(
                        motion = previousSkipMotion,
                        interactionSource = previousInteraction,
                        enabled = controllerState.isPreviousAvailable,
                        tint = Color.White,
                        glyphSize = metrics.skipGlyph,
                        diameter = metrics.pressRing,
                    ).size(metrics.skipBox)
                    .clip(CircleShape),
        ) {
            PlayerSkipGlyph(
                motion = previousSkipMotion,
                vector = SimpIcons.FastRewind,
                contentDescription = previousLabel,
                tint = Color.White.copy(alpha = if (controllerState.isPreviousAvailable) 1f else 0.5f),
                modifier = Modifier.size(metrics.skipGlyph),
                previous = true,
            )
        }
        // No loading state on this button. It is play/pause and nothing else: it stays pressable
        // and keeps showing the transport glyph even while the player is buffering, so the control
        // never disappears out from under a finger reaching for it. The #538 expanded motion
        // therefore only ever animates the glyph swap (scale/blur handoff, tap circle) — its
        // click path and visibility are untouched, and inactive/reduced-motion states snap.
        Box(
            modifier =
                Modifier
                    .expandedPlayPausePressCircle(
                        motion = playPauseMotion,
                        interactionSource = playPauseInteraction,
                        tint = Color.White,
                        glyphSize = metrics.playGlyph,
                        diameter = metrics.pressRing,
                    ).size(metrics.playBox)
                    .graphicsLayer {
                        scaleX = playScale
                        scaleY = playScale
                    }.clip(CircleShape)
                    .semantics {
                        contentDescription = playPauseLabel
                        stateDescription = playPauseLabel
                    }.clickable(
                        role = Role.Button,
                        interactionSource = playPauseInteraction,
                        indication = null,
                    ) {
                        playPauseMotion.onTap()
                        onUIEvent(UIEvent.PlayPause)
                    },
            contentAlignment = Alignment.Center,
        ) {
            ExpandedPlayPauseGlyph(
                motion = playPauseMotion,
                interactionSource = playPauseInteraction,
                playVector = SimpIcons.PlayArrow,
                pauseVector = SimpIcons.Pause,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(metrics.playGlyph),
            )
        }
        IconButton(
            onClick = {
                if (controllerState.isNextAvailable) {
                    nextSkipMotion.onTap()
                    onUIEvent(UIEvent.Next)
                }
            },
            interactionSource = nextInteraction,
            modifier =
                Modifier
                    .playerSkipPressCircle(
                        motion = nextSkipMotion,
                        interactionSource = nextInteraction,
                        enabled = controllerState.isNextAvailable,
                        tint = Color.White,
                        glyphSize = metrics.skipGlyph,
                        diameter = metrics.pressRing,
                    ).size(metrics.skipBox)
                    .clip(CircleShape),
        ) {
            PlayerSkipGlyph(
                motion = nextSkipMotion,
                vector = SimpIcons.FastForward,
                contentDescription = nextLabel,
                tint = Color.White.copy(alpha = if (controllerState.isNextAvailable) 1f else 0.5f),
                modifier = Modifier.size(metrics.skipGlyph),
                previous = false,
            )
        }
        if (showShuffleAndRepeat) {
            val repeatState = controllerState.repeatState
            AppleMusicGlyphButton(
                icon = if (repeatState is RepeatState.One) SimpIcons.RepeatOne else SimpIcons.Repeat,
                contentDescription = repeatLabel,
                selected = repeatState !is RepeatState.None,
                onClick = { onUIEvent(UIEvent.Repeat) },
                size = 40.dp,
                tint = Color.White.copy(alpha = if (repeatState !is RepeatState.None) 1f else 0.5f),
            )
        }
    }
}

@Composable
internal fun AppleMusicVolumeRow(
    controller: DeviceVolumeController,
    modifier: Modifier = Modifier,
    onDraggingChanged: (Boolean) -> Unit = {},
) = LeftToRight {
    val chrome = LocalPlayerChrome.current
    val speakerTint = if (chrome) brightRowInk() else AppleMusicTextSecondary
    val volumeInk = sliderInk()
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = SimpIcons.VolumeDown,
            contentDescription = null,
            tint = speakerTint,
            modifier = Modifier.size(18.dp).brightRowChrome(chrome),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Box(modifier = Modifier.weight(1f).height(48.dp), contentAlignment = Alignment.Center) {
            AppleMusicThinSlider(
                value = controller.volumeFraction,
                activeColor = volumeInk?.active ?: AppleMusicTrackActive,
                inactiveColor = volumeInk?.inactive ?: AppleMusicTrackInactive,
                onValueChange = { controller.setVolumeFraction(it) },
                vibrant = isSliderChromeVibrant(volumeInk),
                onActiveChanged = onDraggingChanged,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Icon(
            imageVector = SimpIcons.VolumeUp,
            contentDescription = null,
            tint = speakerTint,
            modifier = Modifier.size(18.dp).brightRowChrome(chrome),
        )
    }
}

/** One dock button routed through [AppleMusicIconControl]: a light circle behind a DARK glyph while [active]. */
@Composable
internal fun AppleMusicDockButton(
    icon: ImageVector,
    active: Boolean,
    activeColor: Color,
    activeContentColor: Color,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    // PlayerChrome (#558): an active tile is dodged whole (fill + glyph keep their
    // contrast, the cover's hue comes through both); an inactive glyph dodges alone.
    val chrome = LocalPlayerChrome.current
    val metrics = LocalAppleMusicMetrics.current
    AppleMusicIconControl(
        onClick = onClick,
        contentDescription = contentDescription,
        selected = active,
        enabled = enabled,
        visualSize = metrics.dockButtonSize,
        modifier =
            modifier
                .then(if (active && chrome) Modifier.vibrantChrome(true) else Modifier)
                .clip(CircleShape)
                .background(if (active) activeColor else Color.Transparent),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint =
                when {
                    !enabled -> Color.White.copy(alpha = 0.5f)
                    active -> activeContentColor
                    chrome -> brightRowInk()
                    else -> Color.White.copy(alpha = 0.85f)
                },
            modifier = Modifier.size(metrics.dockGlyphSize).then(if (!active) Modifier.brightRowChrome(chrome) else Modifier),
        )
    }
}

/**
 * Lyrics · [Output | Listen Together | Comments] · Queue. The capsule holds the two
 * answers to "where is this playing": which speaker (the output sheet, which is also where Cast
 * lives now) and which people (Listen Together), with the comments sheet at its right end. Joined
 * by hairlines rather than gaps, so the segments read as one object.
 */
@Composable
internal fun AppleMusicActionRow(
    viewState: AppleMusicView,
    onSelectView: (AppleMusicView) -> Unit,
    lyricsAvailable: Boolean,
    activeColor: Color,
    activeContentColor: Color,
    onOpenOutput: () -> Unit,
    onOpenListenTogether: () -> Unit,
    onOpenComments: () -> Unit,
    activeOutput: com.maxrave.simpmusic.ui.screen.player.content.ActiveOutputUiState =
        com.maxrave.simpmusic.ui.screen.player.content.ActiveOutputUiState(),
    shuffleEnabled: Boolean = false,
    repeatState: RepeatState = RepeatState.None,
    autoplayEnabled: Boolean = false,
    queueBadgesVisible: Boolean = false,
    modifier: Modifier = Modifier,
) = LeftToRight {
    // Straight off the repository, like ListenTogetherIconButton: one boolean off a StateFlow is all
    // the capsule needs, and a ViewModel for it would be built every time the player opens.
    val listenTogether = koinInject<ListenTogetherRepository>()
    val room by listenTogether.room.collectAsStateWithLifecycle()
    val chrome = LocalPlayerChrome.current
    val metrics = LocalAppleMusicMetrics.current
    val lyricsLabel = stringResource(Res.string.lyrics)
    val listenTogetherLabel = stringResource(Res.string.listen_together)
    val commentsLabel = stringResource(Res.string.comments)
    val queueLabel = stringResource(Res.string.queue)
    val queueRepeatBadgePresence =
        rememberQueueBadgePresence(
            showBadge = queueBadgesVisible && (shuffleEnabled || repeatState !is RepeatState.None),
            label = "appleMusicQueueRepeatBadge",
        )
    val queueAutoplayBadgePresence =
        rememberQueueBadgePresence(
            showBadge = queueBadgesVisible && autoplayEnabled,
            label = "appleMusicQueueAutoplayBadge",
        )
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        // At full width the row is 274dp, more than the landscape side panel holds on a narrow
        // tablet or Desktop window. There the segments give up width first, keeping 16dp spare, down
        // to 36dp (the glyph still clear of the capsule's rounded ends): the row fits down to 190dp.
        val segmentWidth =
            ((maxWidth - metrics.dockButtonSize * 2 - 2.dp - 16.dp) / 3).coerceIn(36.dp, CAPSULE_SEGMENT_WIDTH)
        // A quarter of the spare width at each end, the rest between. SpaceEvenly
        // over the full row pushed the two glyphs out to the gutters, away from the capsule.
        val content = metrics.dockButtonSize * 2 + segmentWidth * 3 + 2.dp
        val edgeInset = ((maxWidth - content) / 4).coerceAtLeast(0.dp)
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = edgeInset),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Re-tapping the active tab returns to MAIN — the dock is a toggle, not one-way nav.
            AppleMusicDockButton(
                icon = SimpIcons.Lyrics,
                active = viewState == AppleMusicView.LYRICS,
                activeColor = activeColor,
                activeContentColor = activeContentColor,
                contentDescription = lyricsLabel,
                enabled = lyricsAvailable,
                onClick = {
                    onSelectView(if (viewState == AppleMusicView.LYRICS) AppleMusicView.MAIN else AppleMusicView.LYRICS)
                },
            )
            Row(
                modifier =
                    Modifier
                        .height(metrics.dockButtonSize)
                        .clip(CircleShape)
                        .brightRowChrome(chrome)
                        .background(Color.White.copy(alpha = 0.12f)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppleMusicCapsuleSegment(
                    icon = activeOutput.icon(),
                    width = segmentWidth,
                    highlighted = activeOutput.isExternalOrRemote,
                    showPresenceDot = activeOutput.hasAvailableConnectPeers,
                    accessibilityLabel = activeOutput.accessibilityStateLabel(),
                    onClick = onOpenOutput,
                )
                Box(
                    modifier =
                        Modifier
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(Color.White.copy(alpha = 0.20f)),
                )
                AppleMusicCapsuleSegment(
                    icon = SimpIcons.Groups,
                    width = segmentWidth,
                    highlighted = room.inRoom,
                    accessibilityLabel = listenTogetherLabel,
                    onClick = onOpenListenTogether,
                )
                Box(
                    modifier =
                        Modifier
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(Color.White.copy(alpha = 0.20f)),
                )
                AppleMusicCapsuleSegment(
                    icon = SimpIcons.CommentOutline,
                    width = segmentWidth,
                    highlighted = false,
                    accessibilityLabel = commentsLabel,
                    onClick = onOpenComments,
                )
            }
            QueueDockIconWithBadges(
                active = viewState == AppleMusicView.QUEUE,
                activeColor = activeColor,
                activeContentColor = activeContentColor,
                contentDescription = queueLabel,
                shuffleEnabled = shuffleEnabled,
                repeatState = repeatState,
                autoplayEnabled = autoplayEnabled,
                repeatBadgePresence = queueRepeatBadgePresence,
                autoplayBadgePresence = queueAutoplayBadgePresence,
                onClick = {
                    onSelectView(if (viewState == AppleMusicView.QUEUE) AppleMusicView.MAIN else AppleMusicView.QUEUE)
                },
            )
        }
    }
}

/**
 * Queue dock icon with BitChord-style corner mode badges:
 * - Top-right priority slot: Repeat One -> Repeat All -> Shuffle.
 * - Bottom-right slot: Autoplay / Endless Queue (`Infinity`).
 *
 * Uses a tightly scoped `CompositingStrategy.Offscreen` layer on the icon box only so
 * `BlendMode.DstOut` cuts cleanly through the Queue strokes without punching a hole in the
 * blurred artwork backdrop on Android HWUI or Desktop Skiko.
 */
@Composable
private fun QueueDockIconWithBadges(
    active: Boolean,
    activeColor: Color,
    activeContentColor: Color,
    contentDescription: String?,
    shuffleEnabled: Boolean,
    repeatState: RepeatState,
    autoplayEnabled: Boolean,
    repeatBadgePresence: State<Float>,
    autoplayBadgePresence: State<Float>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val chrome = LocalPlayerChrome.current
    val metrics = LocalAppleMusicMetrics.current
    val badgeIcon =
        when {
            repeatState is RepeatState.One -> SimpIcons.RepeatOne
            repeatState is RepeatState.All -> SimpIcons.Repeat
            shuffleEnabled -> SimpIcons.Shuffle
            else -> null
        }
    val hasAnyBadge = badgeIcon != null || autoplayEnabled
    val badgeInk =
        when {
            active -> activeContentColor
            chrome -> brightRowInk()
            else -> Color.White.copy(alpha = 0.92f)
        }
    AppleMusicIconControl(
        onClick = onClick,
        contentDescription = contentDescription,
        selected = active,
        visualSize = metrics.dockButtonSize,
        modifier =
            modifier
                .then(if (active && chrome) Modifier.vibrantChrome(true) else Modifier)
                .clip(CircleShape)
                .background(if (active) activeColor else Color.Transparent),
    ) {
        Box(
            modifier =
                Modifier
                    .size(28.dp)
                    .then(
                        if (hasAnyBadge) {
                            Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        } else {
                            Modifier
                        },
                    ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = SimpIcons.QueueMusic,
                contentDescription = null,
                tint =
                    when {
                        active -> activeContentColor
                        chrome -> brightRowInk()
                        else -> Color.White.copy(alpha = 0.85f)
                    },
                modifier = Modifier.size(metrics.dockGlyphSize).then(if (!active) Modifier.brightRowChrome(chrome) else Modifier),
            )
            if (badgeIcon != null) {
                QueueCornerBadge(
                    icon = badgeIcon,
                    presence = repeatBadgePresence,
                    ink = badgeInk,
                    bottom = false,
                    modifier = Modifier.matchParentSize(),
                )
            }
            if (autoplayEnabled) {
                QueueCornerBadge(
                    icon = AppleMusicInfinityIcon,
                    presence = autoplayBadgePresence,
                    ink = badgeInk,
                    bottom = true,
                    modifier = Modifier.matchParentSize(),
                )
            }
        }
    }
}

@Composable
internal fun rememberQueueBadgePresence(
    showBadge: Boolean,
    label: String,
): State<Float> {
    val reduceMotion = LocalReduceMotion.current
    val target = if (showBadge) 1f else 0f
    if (reduceMotion) return rememberUpdatedState(target)
    return animateFloatAsState(
        targetValue = target,
        animationSpec = tween(durationMillis = QUEUE_BADGE_ANIM_MS, easing = FastOutSlowInEasing),
        label = label,
    )
}

@Composable
private fun QueueCornerBadge(
    icon: ImageVector,
    presence: State<Float>,
    ink: Color,
    bottom: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .queueCornerCutout(presence = presence, bottom = bottom)
                .absolutePadding(
                    top = if (bottom) 0.dp else QueueBadgeInset,
                    bottom = if (bottom) QueueBadgeInset else 0.dp,
                    right = QueueBadgeInset,
                ),
        contentAlignment = if (bottom) AbsoluteAlignment.BottomRight else AbsoluteAlignment.TopRight,
    ) {
        Box(
            modifier =
                Modifier
                    .size(QueueBadgeSize)
                    .graphicsLayer {
                        val shown = presence.value
                        alpha = shown
                        val s = queueBadgeScale(shown)
                        scaleX = s
                        scaleY = s
                    },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = ink,
                modifier = Modifier.size(10.dp),
            )
        }
    }
}

private fun Modifier.queueCornerCutout(
    presence: State<Float>,
    bottom: Boolean,
): Modifier =
    drawWithCache {
        val radius = QueueBadgeSize.toPx() / 2f + 1.5.dp.toPx()
        val inset = QueueBadgeInset.toPx()
        val badgeRadius = QueueBadgeSize.toPx() / 2f
        val center =
            Offset(
                x = size.width - inset - badgeRadius,
                y = if (bottom) size.height - inset - badgeRadius else inset + badgeRadius,
            )
        onDrawBehind {
            val shown = presence.value
            if (shown > 0f) {
                scale(queueBadgeScale(shown), pivot = center) {
                    drawCircle(
                        color = Color.Black,
                        radius = radius,
                        center = center,
                        alpha = shown,
                        blendMode = BlendMode.DstOut,
                    )
                }
            }
        }
    }

private const val QUEUE_BADGE_ANIM_MS = 180
private val QueueBadgeInset = 0.dp
private val QueueBadgeSize = 13.dp

private fun queueBadgeScale(shown: Float): Float = 0.8f + 0.2f * shown

private val AppleMusicInfinityIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "apple_music_infinity",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2.2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(12f, 12f)
            curveTo(10.1f, 9.1f, 8.7f, 8f, 7.1f, 8f)
            arcToRelative(4f, 4f, 0f, isMoreThanHalf = false, isPositiveArc = false, 0f, 8f)
            curveTo(8.7f, 16f, 10.1f, 14.9f, 12f, 12f)
            curveTo(13.9f, 9.1f, 15.3f, 8f, 16.9f, 8f)
            arcToRelative(4f, 4f, 0f, isMoreThanHalf = false, isPositiveArc = true, 0f, 8f)
            curveTo(15.3f, 16f, 13.9f, 14.9f, 12f, 12f)
        }
    }.build()
}

/**
 * One segment of the capsule. Its highlight fills the segment edge to edge — a circle sized to the
 * glyph, as the dock buttons use, would stop the join reading as one object. The glyph swells on
 * press like every other control in this style; the segment itself cannot, or it would spill past
 * the capsule's rounded ends.
 */
@Composable
private fun AppleMusicCapsuleSegment(
    icon: ImageVector,
    width: Dp,
    highlighted: Boolean,
    accessibilityLabel: String?,
    onClick: () -> Unit,
    showPresenceDot: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val glyphScale by animateFloatAsState(
        targetValue = if (pressed) 1.25f else 1f,
        animationSpec = spring(dampingRatio = 0.45f, stiffness = 380f),
        label = "appleMusicCapsuleGlyph",
    )
    val background by animateColorAsState(
        targetValue = if (highlighted) Color.White.copy(alpha = 0.22f) else Color.Transparent,
        animationSpec = tween(180),
        label = "appleMusicCapsuleHighlight",
    )
    val chrome = LocalPlayerChrome.current
    Box(
        modifier =
            Modifier
                .width(width)
                .fillMaxHeight()
                .expandTouchTarget(minSize = 48.dp)
                .brightRowChrome(chrome)
                .background(background)
                .semantics {
                    if (accessibilityLabel != null) contentDescription = accessibilityLabel
                    role = Role.Button
                }.clickable(
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    onClick = onClick,
                ),
        contentAlignment = Alignment.Center,
    ) {
        val glyphTint =
            if (chrome) {
                brightRowInk()
            } else if (highlighted) {
                Color.White
            } else {
                Color.White.copy(alpha = 0.72f)
            }
        com.maxrave.simpmusic.ui.screen.player.content.OutputGlyphWithPresenceDot(
            icon = icon,
            tint = glyphTint,
            showPresenceDot = showPresenceDot,
            dotColor = MaterialTheme.colorScheme.primary,
            dotCutoutColor = Color.Black.copy(alpha = 0.45f),
            iconSize = LocalAppleMusicMetrics.current.dockGlyphSize,
            modifier =
                Modifier.graphicsLayer {
                    scaleX = glyphScale
                    scaleY = glyphScale
                },
        )
    }
}

private val CAPSULE_SEGMENT_WIDTH = 64.dp

/**
 * Progress bar + times + transport — the playback half of [AppleMusicBottomCluster], shared with
 * the fullscreen lyrics landscape layout. Emits straight into the caller's Column; the horizontal
 * gutter belongs to that Column, as it does in the cluster.
 */
@Composable
internal fun ColumnScope.AppleMusicPlaybackControls(
    state: NowPlayingContentState,
    actions: NowPlayingContentActions,
    typography: AppleMusicTypography,
    showShuffleAndRepeat: Boolean = false,
    onScrubActiveChanged: (Boolean) -> Unit = {},
) = LeftToRight {
    val metrics = LocalAppleMusicMetrics.current
    val progressState =
        com.maxrave.simpmusic.ui.screen.player.content.rememberTimelineProgressState(
            timelineFlow = state.timelineFlow,
            onSeekCommit = { actions.onUIEvent(UIEvent.UpdateProgress(it)) },
        )
    val sliderInk = sliderInk()
    val trackColor =
        com.maxrave.simpmusic.ui.screen.player.content.rememberCrossfadeTrackColor(
            isCrossfading = progressState.timeline.isCrossfading,
            defaultColor = sliderInk?.active ?: AppleMusicTrackActive,
        )
    // Fixed 48dp touch shell (absorbing 15dp from surrounding vertical rhythm so the visual
    // track stays pinned in place without relayout jumps when the track swells on press).
    Box(modifier = Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
        AppleMusicThinSlider(
            value = progressState.sliderValue / 100f,
            activeColor = trackColor,
            inactiveColor = sliderInk?.inactive ?: AppleMusicTrackInactive,
            onValueChange = { progressState.onValueChange(it * 100f) },
            vibrant = isSliderChromeVibrant(sliderInk, progressState.timeline.isCrossfading),
            loading = state.mediaVersionSwitchState.isScrubberLoading,
            onValueChangeFinished = progressState.onValueChangeFinished,
            onActiveChanged = onScrubActiveChanged,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    val timeLabelState =
        com.maxrave.simpmusic.ui.screen.player.content.rememberTimelineProgressState(
            timelineFlow = state.timelineFlow,
            quantizeToSeconds = true,
        )
    AppleMusicTimesRow(
        state = state,
        timeline = timeLabelState.timeline,
        sliderValue = timeLabelState.sliderValue,
        typography = typography,
        modifier = Modifier,
    )
    Spacer(modifier = Modifier.height((metrics.gapTimesToTransport - 7.dp).coerceAtLeast(0.dp)))
    AppleMusicTransportRow(
        controllerState = state.controllerState,
        onUIEvent = actions.onUIEvent,
        showShuffleAndRepeat = showShuffleAndRepeat,
    )
}

/**
 * Progress bar + times + transport + volume + action row + output caption — the fixed block every
 * Apple Music body (MAIN, LYRICS, QUEUE) renders at the bottom, identically. Embedded playback
 * controls are gated on [AppleMusicMetrics.showEmbeddedTransport] (layout ownership, not OS
 * identity), so shells with an external transport bar omit the duplicate controls.
 *
 * [outputName] names the device the sound leaves by ("maxrave's Phone", a Bluetooth headset, a
 * Cast receiver); the slot keeps its height while it is unknown, so nothing above it moves.
 */
@Composable
internal fun AppleMusicBottomCluster(
    state: NowPlayingContentState,
    actions: NowPlayingContentActions,
    typography: AppleMusicTypography,
    viewState: AppleMusicView,
    onSelectView: (AppleMusicView) -> Unit,
    activePillContainer: Color,
    activePillContent: Color,
    deviceVolumeController: DeviceVolumeController?,
    outputName: String?,
    onOpenOutput: () -> Unit,
    modifier: Modifier = Modifier,
    topPadding: Dp = 8.dp,
    autoplayEnabled: Boolean = false,
    queueBadgesVisible: Boolean = false,
    onScrubActiveChanged: (Boolean) -> Unit = {},
    onVolumeDraggingChanged: (Boolean) -> Unit = {},
) {
    val localDensity = LocalDensity.current
    val metrics = LocalAppleMusicMetrics.current
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = topPadding)) {
        if (metrics.showEmbeddedTransport) {
            AppleMusicPlaybackControls(
                state = state,
                actions = actions,
                typography = typography,
                onScrubActiveChanged = onScrubActiveChanged,
            )
            // Absorb 15dp from the 48dp volume slider shell so visual spacing matches metrics.
            Spacer(modifier = Modifier.height((metrics.gapTransportToVolume - 15.dp).coerceAtLeast(0.dp)))
            deviceVolumeController?.let { controller ->
                AppleMusicVolumeRow(
                    controller = controller,
                    onDraggingChanged = onVolumeDraggingChanged,
                )
                Spacer(modifier = Modifier.height((metrics.gapVolumeToDock - 15.dp).coerceAtLeast(0.dp)))
            }
        } else {
            Spacer(modifier = Modifier.height(16.dp))
        }
        AppleMusicActionRow(
            viewState = viewState,
            onSelectView = onSelectView,
            lyricsAvailable = state.screenData.lyricsData != null,
            activeColor = activePillContainer,
            activeContentColor = activePillContent,
            onOpenOutput = onOpenOutput,
            onOpenListenTogether = actions.onOpenListenTogether,
            onOpenComments = actions.onShowComments,
            activeOutput = state.activeOutput,
            shuffleEnabled = state.controllerState.isShuffle,
            repeatState = state.controllerState.repeatState,
            autoplayEnabled = autoplayEnabled,
            queueBadgesVisible = queueBadgesVisible,
        )
        Spacer(modifier = Modifier.height(metrics.gapDockToCaption))
        // Crossfaded, since it changes on its own — a headset connecting renames the line under the
        // user's thumb. Tappable: it names the output, so it opens the output sheet.
        Crossfade(
            targetState = outputName.orEmpty(),
            animationSpec = tween(300),
            label = "appleMusicOutputCaption",
            modifier = Modifier.fillMaxWidth(),
        ) { name ->
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    text = name,
                    style = typography.footer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier =
                        Modifier
                            .fillMaxWidth(0.65f)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onOpenOutput,
                            ),
                )
            }
        }
        Spacer(
            modifier =
                Modifier.height(
                    // Room under the caption, above the gesture bar — the owner asked for the whole
                    // block to sit higher than the bare inset put it.
                    with(localDensity) { WindowInsets.systemBars.getBottom(localDensity).toDp() } + metrics.bottomReserve,
                ),
        )
    }
}
