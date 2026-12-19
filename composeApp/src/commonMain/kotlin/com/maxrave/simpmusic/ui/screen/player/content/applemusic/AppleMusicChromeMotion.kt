package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

internal const val APPLE_MUSIC_COLLAPSE_MS = 420
internal const val APPLE_MUSIC_CLOSE_MS = 380
internal const val APPLE_MUSIC_PANEL_REVEAL_MS = 200
internal const val APPLE_MUSIC_PANEL_EXIT_MS = 110
internal const val APPLE_MUSIC_PANEL_SWAP_MS = 160
internal const val APPLE_MUSIC_PANEL_MOUNT_THRESHOLD = 0.72f
internal const val APPLE_MUSIC_DECK_SHOW_MS = 220
internal const val APPLE_MUSIC_DECK_HIDE_MS = 260
internal const val APPLE_MUSIC_LYRICS_IDLE_MS = 5_000L
internal val APPLE_MUSIC_COMPACT_ART_SIZE = 52.dp
internal val APPLE_MUSIC_COMPACT_ART_GAP = 12.dp
internal val APPLE_MUSIC_COMPACT_ART_CORNER = 8.dp
internal val APPLE_MUSIC_HEADER_HORIZONTAL_PADDING = 20.dp
internal val APPLE_MUSIC_QUEUE_GLIDE_DP = 26.dp

internal enum class AppleMusicPanel { MAIN, LYRICS, QUEUE }

internal fun AppleMusicView.toPanel(): AppleMusicPanel =
    when (this) {
        AppleMusicView.MAIN -> AppleMusicPanel.MAIN
        AppleMusicView.LYRICS -> AppleMusicPanel.LYRICS
        AppleMusicView.QUEUE -> AppleMusicPanel.QUEUE
    }

internal fun AppleMusicPanel.toView(): AppleMusicView =
    when (this) {
        AppleMusicPanel.MAIN -> AppleMusicView.MAIN
        AppleMusicPanel.LYRICS -> AppleMusicView.LYRICS
        AppleMusicPanel.QUEUE -> AppleMusicView.QUEUE
    }

/**
 * Deterministic geometry for the Unified Chrome Shell morph.
 *
 * Computed purely from `BoxWithConstraints` dimensions so frame 0 is exact on cold launch
 * (zero `onGloballyPositioned` lag, zero `Rect.Zero` pop).
 */
internal data class AppleMusicMorphGeometry(
    val fullArtSizePx: Float,
    val fullArtTopPx: Float,
    val fullArtLeftPx: Float,
    val compactArtSizePx: Float,
    val compactArtTopPx: Float,
    val compactArtLeftPx: Float,
    val titleMainTopPx: Float,
    val titleCompactTopPx: Float,
    val titleCompactShiftXPx: Float,
    val compactTextScale: Float,
    val dragTravelPx: Float,
)

internal fun computeMorphGeometry(
    usableWidthPx: Float,
    artTitleGapPx: Float,
    compactArtSizePx: Float,
    compactTitleGapPx: Float,
    actionsWidthPx: Float,
    fullArtSizePx: Float,
    fullArtTopPx: Float,
    fullArtLeftPx: Float,
    compactArtTopPx: Float,
    compactArtLeftPx: Float,
    titleBlockHeightPx: Float,
    titleMainTopOverridePx: Float? = null,
    minDragTravelPx: Float = 240f,
): AppleMusicMorphGeometry {
    val mainTextWidth = (usableWidthPx - actionsWidthPx).coerceAtLeast(1f)
    val compactTextWidth =
        (usableWidthPx - compactArtSizePx - compactTitleGapPx - actionsWidthPx)
            .coerceAtLeast(1f)
    // Dynamic scale prevents the collapsed title from ever colliding with Star/More on narrow phones
    // (320–360 dp) while avoiding any per-frame text re-measurement.
    val safeCompactScale = (compactTextWidth / mainTextWidth).coerceAtMost(0.82f).coerceIn(0.55f, 0.82f)
    val titleMainTop = titleMainTopOverridePx ?: (fullArtTopPx + fullArtSizePx + artTitleGapPx)
    val titleCompactTop = compactArtTopPx + (compactArtSizePx - titleBlockHeightPx) / 2f
    val dragTravel = (fullArtTopPx + fullArtSizePx - compactArtTopPx).coerceAtLeast(minDragTravelPx)

    return AppleMusicMorphGeometry(
        fullArtSizePx = fullArtSizePx,
        fullArtTopPx = fullArtTopPx,
        fullArtLeftPx = fullArtLeftPx,
        compactArtSizePx = compactArtSizePx,
        compactArtTopPx = compactArtTopPx,
        compactArtLeftPx = compactArtLeftPx,
        titleMainTopPx = titleMainTop,
        titleCompactTopPx = titleCompactTop,
        titleCompactShiftXPx = compactArtSizePx + compactTitleGapPx,
        compactTextScale = safeCompactScale,
        dragTravelPx = dragTravel,
    )
}

/**
 * Pure directional hysteresis + velocity settle rule for interactive queue drag release.
 */
internal fun shouldSettleQueueOpen(
    currentSlide: Float,
    velocityYPxPerSec: Float,
    flickThresholdPxPerSec: Float,
    startedInQueue: Boolean,
): Boolean =
    when {
        velocityYPxPerSec < -flickThresholdPxPerSec -> true
        velocityYPxPerSec <= flickThresholdPxPerSec ->
            currentSlide >= if (startedInQueue) 0.65f else 0.35f
        else -> false
    }

/**
 * Single-writer motion state machine unifying:
 * - `queueSlide` (0f MAIN .. 1f QUEUE — shared by tap & interactive drag)
 * - `lyricsCollapse` (0f MAIN .. 1f LYRICS)
 * - `tapPanelReveal` (0f..1f — 200 ms deferred reveal on tap, zero-pop handoff on drag release)
 * - `deckVisibility` (0f hidden .. 1f visible — overlay `SlidingPlayerDeck`)
 *
 * Read [collapseProgress], [queueBodyAlpha], and [queueBodyTranslationYPx] strictly inside
 * placement/draw lambdas (`.layout {}`, `.offset {}`, `.graphicsLayer {}`) for zero per-frame
 * recomposition.
 */
internal class AppleMusicMotionState(
    initialPanel: AppleMusicPanel = AppleMusicPanel.MAIN,
) {
    var activePanel by mutableStateOf(initialPanel)
        private set
    var lastPanel by mutableStateOf(
        if (initialPanel == AppleMusicPanel.MAIN) AppleMusicPanel.LYRICS else initialPanel,
    )
        private set
    var isQueueDragging by mutableStateOf(false)
        private set
    var deckRequestedVisible by mutableStateOf(true)
        private set

    val queueSlide = Animatable(if (initialPanel == AppleMusicPanel.QUEUE) 1f else 0f)
    val lyricsCollapse = Animatable(if (initialPanel == AppleMusicPanel.LYRICS) 1f else 0f)
    val tapPanelReveal = Animatable(if (initialPanel == AppleMusicPanel.MAIN) 0f else 1f)
    val deckVisibility = Animatable(1f)

    private var transitionJob: Job? = null
    private var dragJob: Job? = null
    private var deckJob: Job? = null

    /** Single placement/draw-phase lambda driving Artwork, Title/Artist, and Star/More. */
    fun collapseProgress(): Float =
        when {
            activePanel == AppleMusicPanel.LYRICS && !isQueueDragging -> lyricsCollapse.value
            activePanel == AppleMusicPanel.QUEUE || isQueueDragging || queueSlide.value > 0.001f -> queueSlide.value
            else -> maxOf(lyricsCollapse.value, queueSlide.value)
        }

    /** Unified queue body alpha: tracks finger during drag; uses 200 ms reveal on tap. */
    fun queueBodyAlpha(): Float =
        if (isQueueDragging) {
            ((queueSlide.value - 0.45f) / 0.55f).coerceIn(0f, 1f)
        } else {
            tapPanelReveal.value
        }

    /** Unified queue body Y-glide (`maxGlidePx` -> `0f`). */
    fun queueBodyTranslationYPx(maxGlidePx: Float): Float {
        val progress = if (isQueueDragging) queueSlide.value else tapPanelReveal.value
        return (1f - progress) * maxGlidePx
    }

    /** Mount gate: immediate on drag (>0.02f); deferred on tap (>=0.72f) for jank-free peak flight. */
    val shouldMountQueueBody: Boolean
        get() =
            when {
                activePanel == AppleMusicPanel.QUEUE ->
                    isQueueDragging || collapseProgress() >= APPLE_MUSIC_PANEL_MOUNT_THRESHOLD || tapPanelReveal.value > 0f
                isQueueDragging -> queueSlide.value > 0.02f
                else -> queueSlide.value > 0.001f && tapPanelReveal.value > 0f
            }

    val shouldMountLyricsBody: Boolean
        get() =
            when {
                activePanel == AppleMusicPanel.LYRICS ->
                    collapseProgress() >= APPLE_MUSIC_PANEL_MOUNT_THRESHOLD || tapPanelReveal.value > 0f
                else -> lyricsCollapse.value > 0.001f && tapPanelReveal.value > 0f
            }

    fun selectPanel(
        target: AppleMusicPanel,
        scope: CoroutineScope,
        reduceMotion: Boolean,
    ) {
        if (target == activePanel && !isQueueDragging) return
        val previous = activePanel
        if (target != AppleMusicPanel.MAIN) lastPanel = target
        isQueueDragging = false
        transitionJob?.cancel()
        dragJob?.cancel()

        // Deck always returns immediately when navigating to MAIN or switching panels.
        setDeckVisible(visible = true, scope = scope, reduceMotion = reduceMotion)

        if (reduceMotion) {
            activePanel = target
            transitionJob =
                scope.launch {
                    queueSlide.snapTo(if (target == AppleMusicPanel.QUEUE) 1f else 0f)
                    lyricsCollapse.snapTo(if (target == AppleMusicPanel.LYRICS) 1f else 0f)
                    tapPanelReveal.snapTo(if (target == AppleMusicPanel.MAIN) 0f else 1f)
                }
            return
        }

        // Direct LYRICS <-> QUEUE bounce: pin incoming axis to 1f BEFORE swapping so
        // collapseProgress() never dips by a single frame.
        if (previous == AppleMusicPanel.LYRICS && target == AppleMusicPanel.QUEUE) {
            transitionJob =
                scope.launch {
                    queueSlide.snapTo(1f)
                    activePanel = AppleMusicPanel.QUEUE
                    lyricsCollapse.snapTo(0f)
                    tapPanelReveal.snapTo(0f)
                    tapPanelReveal.animateTo(1f, tween(APPLE_MUSIC_PANEL_SWAP_MS, easing = FastOutSlowInEasing))
                }
            return
        }
        if (previous == AppleMusicPanel.QUEUE && target == AppleMusicPanel.LYRICS) {
            transitionJob =
                scope.launch {
                    lyricsCollapse.snapTo(1f)
                    activePanel = AppleMusicPanel.LYRICS
                    queueSlide.snapTo(0f)
                    tapPanelReveal.snapTo(0f)
                    tapPanelReveal.animateTo(1f, tween(APPLE_MUSIC_PANEL_SWAP_MS, easing = FastOutSlowInEasing))
                }
            return
        }

        activePanel = target
        transitionJob =
            scope.launch {
                when (target) {
                    AppleMusicPanel.QUEUE -> {
                        val openingAnim = if (queueSlide.value < 1f) queueSlide else null
                        coroutineScope {
                            if (openingAnim != null) {
                                launch {
                                    openingAnim.animateTo(
                                        targetValue = 1f,
                                        animationSpec = tween(APPLE_MUSIC_COLLAPSE_MS, easing = FastOutSlowInEasing),
                                    )
                                }
                            }
                            if (lyricsCollapse.value > 0f) {
                                launch { lyricsCollapse.snapTo(0f) }
                            }
                            launch {
                                // Wait until the sleeve clears peak velocity before fading the body in.
                                snapshotFlow { queueSlide.value >= APPLE_MUSIC_PANEL_MOUNT_THRESHOLD }.first { it }
                                tapPanelReveal.animateTo(
                                    targetValue = 1f,
                                    animationSpec = tween(APPLE_MUSIC_PANEL_REVEAL_MS, easing = FastOutSlowInEasing),
                                )
                            }
                        }
                    }

                    AppleMusicPanel.LYRICS -> {
                        coroutineScope {
                            launch {
                                lyricsCollapse.animateTo(
                                    targetValue = 1f,
                                    animationSpec = tween(APPLE_MUSIC_COLLAPSE_MS, easing = FastOutSlowInEasing),
                                )
                            }
                            if (queueSlide.value > 0f) {
                                launch { queueSlide.snapTo(0f) }
                            }
                            launch {
                                snapshotFlow { lyricsCollapse.value >= APPLE_MUSIC_PANEL_MOUNT_THRESHOLD }.first { it }
                                tapPanelReveal.animateTo(
                                    targetValue = 1f,
                                    animationSpec = tween(APPLE_MUSIC_PANEL_REVEAL_MS, easing = FastOutSlowInEasing),
                                )
                            }
                        }
                    }

                    AppleMusicPanel.MAIN -> {
                        coroutineScope {
                            launch {
                                tapPanelReveal.animateTo(
                                    targetValue = 0f,
                                    animationSpec = tween(APPLE_MUSIC_PANEL_EXIT_MS, easing = LinearOutSlowInEasing),
                                )
                            }
                            if (queueSlide.value > 0f) {
                                launch {
                                    queueSlide.animateTo(
                                        targetValue = 0f,
                                        animationSpec = tween(APPLE_MUSIC_CLOSE_MS, easing = FastOutSlowInEasing),
                                    )
                                }
                            }
                            if (lyricsCollapse.value > 0f) {
                                launch {
                                    lyricsCollapse.animateTo(
                                        targetValue = 0f,
                                        animationSpec = tween(APPLE_MUSIC_CLOSE_MS, easing = FastOutSlowInEasing),
                                    )
                                }
                            }
                        }
                    }
                }
            }
    }

    fun beginQueueDrag() {
        transitionJob?.cancel()
        dragJob?.cancel()
        if (!isQueueDragging) {
            isQueueDragging = true
            lastPanel = AppleMusicPanel.QUEUE
        }
    }

    fun scrubQueueDrag(
        nextSlide: Float,
        scope: CoroutineScope,
    ) {
        val clamped = nextSlide.coerceIn(0f, 1f)
        dragJob?.cancel()
        dragJob =
            scope.launch {
                queueSlide.snapTo(clamped)
                if (clamped < 0.85f && !deckRequestedVisible) {
                    setDeckVisible(visible = true, scope = scope, reduceMotion = false)
                }
            }
    }

    fun settleQueueDrag(
        velocityYPxPerSec: Float,
        dragTravelPx: Float,
        flickThresholdPxPerSec: Float,
        startedInQueue: Boolean,
        scope: CoroutineScope,
        reduceMotion: Boolean,
    ) {
        dragJob?.cancel()
        val open =
            shouldSettleQueueOpen(
                currentSlide = queueSlide.value,
                velocityYPxPerSec = velocityYPxPerSec,
                flickThresholdPxPerSec = flickThresholdPxPerSec,
                startedInQueue = startedInQueue,
            )
        val currentAlpha = queueBodyAlpha()
        val target = if (open) 1f else 0f
        activePanel = if (open) AppleMusicPanel.QUEUE else AppleMusicPanel.MAIN
        if (open) lastPanel = AppleMusicPanel.QUEUE

        transitionJob?.cancel()
        transitionJob =
            scope.launch {
                // Zero-pop handoff: snapshot the finger-driven alpha before releasing isQueueDragging.
                tapPanelReveal.snapTo(currentAlpha)
                isQueueDragging = false
                if (reduceMotion) {
                    queueSlide.snapTo(target)
                    tapPanelReveal.snapTo(target)
                    return@launch
                }
                val initialVelocity = (-velocityYPxPerSec / dragTravelPx.coerceAtLeast(1f))
                coroutineScope {
                    launch {
                        queueSlide.animateTo(
                            targetValue = target,
                            animationSpec =
                                spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMediumLow,
                                ),
                            initialVelocity = initialVelocity,
                        )
                    }
                    launch {
                        tapPanelReveal.animateTo(
                            targetValue = target,
                            animationSpec =
                                tween(
                                    durationMillis = if (open) APPLE_MUSIC_PANEL_REVEAL_MS else APPLE_MUSIC_PANEL_EXIT_MS,
                                    easing = if (open) FastOutSlowInEasing else LinearOutSlowInEasing,
                                ),
                        )
                    }
                }
            }
        if (!open) {
            setDeckVisible(visible = true, scope = scope, reduceMotion = reduceMotion)
        }
    }

    fun setDeckVisible(
        visible: Boolean,
        scope: CoroutineScope,
        reduceMotion: Boolean,
    ) {
        if (deckRequestedVisible == visible && deckVisibility.value == (if (visible) 1f else 0f)) return
        deckRequestedVisible = visible
        deckJob?.cancel()
        val target = if (visible) 1f else 0f
        deckJob =
            scope.launch {
                if (reduceMotion) {
                    deckVisibility.snapTo(target)
                } else {
                    deckVisibility.animateTo(
                        targetValue = target,
                        animationSpec =
                            tween(
                                durationMillis = if (visible) APPLE_MUSIC_DECK_SHOW_MS else APPLE_MUSIC_DECK_HIDE_MS,
                                easing = FastOutSlowInEasing,
                            ),
                    )
                }
            }
    }
}
