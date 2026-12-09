package com.maxrave.simpmusic.ui.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.maxrave.simpmusic.data.lyrics.CharGrowth
import com.maxrave.simpmusic.data.lyrics.GrowingWord
import com.maxrave.simpmusic.data.lyrics.LyricLine
import com.maxrave.simpmusic.data.lyrics.LyricWord
import com.maxrave.simpmusic.expect.ui.isLiveRenderEffectBlurSupported
import com.maxrave.simpmusic.extension.ParsedRichSyncLine
import com.maxrave.simpmusic.ui.theme.typo

// Draw-phase sweep constants, ported from BitChord's PlayerLyrics (#538 P3).
private val SWEEP_GLOW_RADIUS = 6.dp
private val WIPE_FEATHER = 30.dp
private val WORD_RISE = 2.dp
private const val GROW_HEADROOM = 3f

/** Whether [text] should align to the right end of its box. */
internal fun alignsRight(
    text: String,
    alignEnd: Boolean,
    laneLocked: Boolean,
): Boolean = if (laneLocked) alignEnd else isRtlText(text)

/** Per-voice style with absolute physical alignment from the voice's own text. */
internal fun voiceStyle(
    base: TextStyle,
    text: String,
    alignEnd: Boolean,
    laneLocked: Boolean,
): TextStyle =
    base.copy(
        textAlign = if (alignsRight(text, alignEnd, laneLocked)) TextAlign.Right else TextAlign.Left,
        textDirection = if (isRtlText(text)) TextDirection.Rtl else TextDirection.Ltr,
    )

/**
 * Majority-direction RTL detection over Unicode strong-RTL blocks (Hebrew
 * presentation forms short-circuit, as in BitChord). Common-safe stand-in
 * for `java.text.Character.getDirectionality`, which commonMain cannot use.
 */
internal fun isRtlText(text: String): Boolean {
    var rtlCount = 0
    var ltrCount = 0
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        val code = ch.code
        if (code in 0xFB1D..0xFB4F) return true
        if (ch.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
            val cp = 0x10000 + ((code - 0xD800) shl 10) + (text[i + 1].code - 0xDC00)
            if (cp in 0x1E900..0x1E95F) rtlCount++ // Adlam
            i += 2
            continue
        }
        val strongRtl =
            code in 0x0590..0x05FF || // Hebrew
                code in 0x0600..0x06FF || // Arabic
                code in 0x0700..0x074F || // Syriac
                code in 0x0750..0x077F || // Arabic Supplement
                code in 0x0780..0x07BF || // Thaana
                code in 0x07C0..0x07FF || // Nko
                code in 0x0800..0x083F || // Samaritan
                code in 0x0840..0x085F || // Mandaic
                code in 0x08A0..0x08FF || // Arabic Extended-A
                code in 0xFB50..0xFDFF || // Arabic Presentation Forms-A
                code in 0xFE70..0xFEFF // Arabic Presentation Forms-B
        when {
            strongRtl -> rtlCount++
            ch.isLetter() -> ltrCount++
        }
        i++
    }
    return rtlCount > ltrCount
}

/**
 * One word-synced line, swept in the draw phase (#538 P3; technique and
 * constants ported from BitChord's `SweptLyricLine`, maintainer-directed
 * kang). Three stacked copies of the same laid-out text share one
 * `TextLayoutResult`:
 *
 * 1. **Dim** — the tail colour; [dimAlpha] is the unsung amount, animated by
 *    the caller (`PanelVoice` tail), so sung words blend into the lit copy.
 * 2. **Glow** (optional) — blurred copy masked per held letter to its own
 *    bloom, so the halo bleeds off carried notes only.
 * 3. **Lit** — clipped to [LyricLine.revealedChars] with a feathered leading
 *    edge while this line is the active one.
 *
 * The [clock] is read only inside draw-phase lambdas and one derived phase:
 * before [LyricLine.animatesFromMs] and after [LyricLine.animatesUntilMs]
 * the line draws a frozen picture and never redraws per frame. Word lift
 * (rise + letter-by-letter growth for held words) replays the content at
 * word/letter boundaries inside `drawWithContent` — no per-word composables,
 * no `FlowRow`, shaping/kerning/RTL all come from the single `Text` layout.
 *
 * Deviations from BitChord (no Streamify counterpart): no particle layer
 * (`lyricParticles`) and no glow-layer outset — the glow copy uses a plain
 * alpha layer; [clipShiftedDown] is the common clip+translate form.
 *
 * API 26–30 depth of field (#538 P4): when [dofBlur] is positive and live
 * blur is unavailable, the laid-out line is painted once into the
 * [LyricsLineBlurCache] (0.25×, plain box blur) and crossfaded in over
 * 300 ms — draw cost stays ~0.05 ms/frame with no `Modifier.blur` no-op.
 * The held-letter glow takes the same pre-blurred route (masked per letter
 * exactly as the live path masks its blurred copy).
 */
@Composable
internal fun SweptLyricLine(
    line: LyricLine,
    clock: State<Long>,
    style: TextStyle,
    dimAlpha: Float,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    glowAlpha: Float = 0f,
    glowRadius: Dp = SWEEP_GLOW_RADIUS,
    glowRoom: Dp = 0.dp,
    dofBlur: Dp = 0.dp,
    feather: Boolean = false,
    rise: Boolean = true,
    alignEnd: Boolean = false,
    laneLocked: Boolean = false,
    color: Color = Color.White,
) {
    var layout by remember(line) { mutableStateOf<TextLayoutResult?>(null) }

    // Filled in and read back a letter at a time inside the draw lambdas, and
    // shared by all three copies of the line — they draw one after another on
    // the same thread, so there is only ever one letter in hand. Held here
    // rather than allocated per frame.
    val growth = remember { CharGrowth() }

    // API 26-30 pre-blurred depth of field (#538 P4): paint the measured line
    // once at 0.25x, blur it in the cache, crossfade GPU alpha over 300ms.
    // Colours are embedded in the Text styles below (not the `color` param)
    // so the cached paint is exactly what the copies draw.
    val liveBlur = isLiveRenderEffectBlurSupported()
    val density = LocalDensity.current
    val wantsDof = dofBlur > 0.dp && !liveBlur
    var dofBitmap by remember(line) { mutableStateOf<ImageBitmap?>(null) }
    var dofRadiusPx by remember(line) { mutableIntStateOf(0) }
    LaunchedEffect(layout, wantsDof, dofBlur) {
        val measured = layout ?: return@LaunchedEffect
        if (wantsDof) {
            val radius = bitmapBlurRadiusPx(with(density) { dofBlur.toPx() })
            dofRadiusPx = radius
            dofBitmap = LyricsLineBlurCache.getOrBlurText(measured, radius)
        }
        // !wantsDof keeps the last bitmap: dofCross fades it out over 300ms
        // and the clear effect below drops it once fully transparent.
    }
    var glowBitmap by remember(line) { mutableStateOf<ImageBitmap?>(null) }
    var glowRadiusPx by remember(line) { mutableIntStateOf(0) }
    val wantsGlowBitmap = glowAlpha > 0.01f && !liveBlur
    LaunchedEffect(layout, wantsGlowBitmap, glowRadius) {
        val measured = layout ?: return@LaunchedEffect
        if (wantsGlowBitmap) {
            val radius = bitmapBlurRadiusPx(with(density) { glowRadius.toPx() })
            glowRadiusPx = radius
            glowBitmap = LyricsLineBlurCache.getOrBlurText(measured, radius)
        }
    }
    val dofCross by
        animateFloatAsState(
            targetValue = if (wantsDof && dofBitmap != null) 1f else 0f,
            animationSpec = tween(300),
            label = "lyricDofCross",
        )
    LaunchedEffect(dofCross) {
        if (dofCross == 0f) {
            dofBitmap = null
            dofRadiusPx = 0
        }
    }
    val textSizeDp =
        layout?.let {
            with(density) {
                androidx.compose.ui.unit
                    .DpSize(it.size.width.toDp(), it.size.height.toDp())
            }
        }

    // Where this line is in its own animation — not started, moving, or done.
    // The draw passes read the clock only while it says moving; on either
    // side they draw a position that looks identical to any other there, so a
    // line nobody is singing never redraws.
    val phase =
        remember(line, clock) {
            derivedStateOf(structuralEqualityPolicy()) {
                lyricLinePhase(line, clock.value)
            }
        }
    val drawnAt: () -> Long = {
        when (phase.value) {
            PHASE_MOVING -> clock.value
            PHASE_BEFORE -> line.animatesFromMs - 1
            else -> line.animatesUntilMs + 1
        }
    }

    // Carried by every copy: identical insets keep them laying out identically,
    // and the inset is what gives the blurred copy's layer somewhere to put
    // the halo. Sits inside the blur and outside the draw lambdas, so
    // text-layout coordinates and draw coordinates still agree.
    val room = if (glowRoom > 0.dp) Modifier.padding(glowRoom) else Modifier

    // Sits outside [room] and outside the sweep, so what it moves is the
    // finished picture of the word rather than one copy sliding out from
    // under another.
    val riseAgainst: (Modifier) -> Modifier = { inner ->
        if (!rise) {
            inner
        } else {
            Modifier
                .drawWithContent {
                    val measured = layout
                    if (measured == null || line.words.isEmpty()) {
                        drawContent()
                    } else {
                        riseWith(
                            layout = measured,
                            line = line,
                            positionMs = drawnAt(),
                            inset = glowRoom.toPx(),
                            peak = WORD_RISE.toPx(),
                            growth = growth,
                        )
                    }
                }.then(inner)
        }
    }

    val sweep =
        Modifier.drawWithContent {
            val position = drawnAt()
            when {
                // Sung and done with: all of it is lit. Checked first so the
                // lines above and below the playing one cost a comparison per
                // frame rather than a walk of their words.
                position >= line.endMs -> {
                    drawContent()
                }
                // Not started: nothing lit, the dim copy is the whole of it.
                position <= line.timeMs -> {
                    Unit
                }
                else -> {
                    layout?.let {
                        sweepTo(it, line.revealedChars(position), line.sweepSpans, feather)
                    }
                }
            }
        }

    val glowMask =
        Modifier.drawWithContent {
            val measured = layout ?: return@drawWithContent
            glowGrown(
                layout = measured,
                line = line,
                positionMs = drawnAt(),
                inset = glowRoom.toPx(),
                peak = WORD_RISE.toPx(),
                growth = growth,
            )
        }

    val right = alignsRight(line.text, alignEnd, laneLocked)
    Box(
        modifier = modifier,
        contentAlignment = if (right) AbsoluteAlignment.TopRight else AbsoluteAlignment.TopLeft,
    ) {
        Text(
            text = line.text,
            style = style.copy(color = color.copy(alpha = dimAlpha)),
            maxLines = maxLines,
            overflow = overflow,
            modifier =
                riseAgainst(room).graphicsLayer { alpha = 1f - dofCross },
        )
        if (glowAlpha > 0.01f) {
            val glowBmp = glowBitmap
            if (!liveBlur && glowBmp != null && textSizeDp != null) {
                // API 26-30: the pre-blurred bitmap takes the glow copy's place,
                // masked per held letter exactly like the live blurred copy.
                // Padded by its blur radius so the halo is not sliced.
                val padDp = with(density) { (glowRadiusPx / 0.25f).toDp() }
                Image(
                    bitmap = glowBmp,
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    modifier =
                        Modifier
                            .graphicsLayer { alpha = glowAlpha }
                            .then(room)
                            .offset(x = -padDp, y = -padDp)
                            .size(textSizeDp.width + padDp * 2, textSizeDp.height + padDp * 2)
                            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                            .then(glowMask),
                )
            } else if (liveBlur) {
                Text(
                    text = line.text,
                    style = style.copy(color = color),
                    maxLines = maxLines,
                    overflow = overflow,
                    modifier =
                        Modifier
                            .graphicsLayer { alpha = glowAlpha }
                            .blur(glowRadius, BlurredEdgeTreatment.Unbounded)
                            .then(room)
                            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                            .then(glowMask),
                )
            }
        }
        Text(
            text = line.text,
            style = style.copy(color = color),
            maxLines = maxLines,
            overflow = overflow,
            onTextLayout = { layout = it },
            // The feather erases into this layer, so the layer has to exist —
            // and only while it is being drawn.
            modifier =
                riseAgainst(
                    Modifier
                        .graphicsLayer {
                            compositingStrategy =
                                if (feather) {
                                    CompositingStrategy.Offscreen
                                } else {
                                    CompositingStrategy.Auto
                                }
                            alpha = 1f - dofCross
                        }.then(room)
                        .then(sweep),
                ),
        )
        val dofBmp = dofBitmap
        if (dofBmp != null && textSizeDp != null) {
            val padDp = with(density) { (dofRadiusPx / 0.25f).toDp() }
            Image(
                bitmap = dofBmp,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier =
                    Modifier
                        .then(room)
                        .offset(x = -padDp, y = -padDp)
                        .size(textSizeDp.width + padDp * 2, textSizeDp.height + padDp * 2)
                        .graphicsLayer { alpha = dofCross },
            )
        }
    }
}

/**
 * Draws this text clipped to the letters of the words being held, each at its
 * own brightness. Nothing at all on a line of ordinary syllables — the words
 * that light up are the ones held long enough to have earned it. Each letter
 * is masked to its own bloom with DstIn inside the caller's offscreen layer;
 * the mask lands before the caller's blur, so what spreads is already the
 * right brightness.
 */
private fun ContentDrawScope.glowGrown(
    layout: TextLayoutResult,
    line: LyricLine,
    positionMs: Long,
    inset: Float,
    peak: Float,
    growth: CharGrowth,
) {
    if (!line.isGrowing(positionMs)) return
    val em =
        layout.layoutInput.style.fontSize
            .toPx()
    val length = layout.layoutInput.text.length
    for (word in line.growingWords) {
        if (positionMs < word.startMs || positionMs > word.restsAtMs) continue
        val span = line.wordSpans[word.index]
        val fall = line.wordFall(word.index, positionMs)
        for (char in span.first..minOf(span.last, length - 1)) {
            word.sampleInto(char - span.first, positionMs, growth)
            if (growth.bloom <= 0.01f) continue
            val visualLine = layout.getLineForOffset(char)
            val from = layout.xOn(char, visualLine, inset)
            val to = layout.xOn(char + 1, visualLine, inset)
            if (to <= from) continue
            val dx = growth.shift * em
            val dy = -growth.rise * peak * fall
            val rowTop = layout.getLineTop(visualLine) + inset
            val bottom = layout.getLineBottom(visualLine) + inset
            val overhang = (to - from) * (growth.scale - 1f) / 2f
            clipRect(
                left = from - overhang + dx,
                top = rowTop - peak * GROW_HEADROOM,
                right = to + overhang + dx,
                bottom = bottom,
            ) {
                translate(left = dx, top = dy) {
                    scale(
                        growth.scale,
                        growth.scale,
                        Offset((from + to) / 2f, (rowTop + bottom) / 2f),
                    ) {
                        this@glowGrown.drawContent()
                    }
                }
                drawRect(
                    color = Color.White.copy(alpha = growth.bloom),
                    blendMode = BlendMode.DstIn,
                )
            }
        }
    }
}

/**
 * Redraws this row with the word being sung lifted off the line, and the ones
 * behind it settling back down. The line is cut at word boundaries and each
 * piece replayed at its own height; pieces on the floor replay as one run.
 * Costs nothing until something is off the floor.
 */
private fun ContentDrawScope.riseWith(
    layout: TextLayoutResult,
    line: LyricLine,
    positionMs: Long,
    inset: Float,
    peak: Float,
    growth: CharGrowth,
) {
    if (!line.isLifted(positionMs)) {
        drawContent()
        return
    }
    val em =
        layout.layoutInput.style.fontSize
            .toPx()
    for (visualLine in 0 until layout.lineCount) {
        val lineStart = layout.getLineStart(visualLine)
        val lineEnd = layout.getLineEnd(visualLine, visibleEnd = true)
        // The row's own box: a band opened upwards would take in the bottom of
        // the row above and draw it a second time.
        val top = layout.getLineTop(visualLine) + inset
        val bottom = layout.getLineBottom(visualLine) + inset
        var at = lineStart
        var edge = layout.getLineLeft(visualLine) + inset
        for (index in line.words.indices) {
            val span = line.wordSpans[index]
            val start = maxOf(span.first, lineStart)
            val end = minOf(span.last + 1, lineEnd)
            if (start >= end) continue
            val held = line.growingAt(index)?.takeIf { positionMs in it.startMs..it.restsAtMs }
            val lift = line.wordLift(index, positionMs)
            if (held == null && lift <= 0.01f) continue
            val from = layout.xOn(start, visualLine, inset)
            val to = layout.xOn(end, visualLine, inset)
            if (to <= from) continue
            if (start > at) sliceRisen(edge, top, from, bottom, 0f)
            if (held != null) {
                growEach(
                    layout,
                    held,
                    line,
                    positionMs,
                    visualLine,
                    start,
                    end,
                    top,
                    bottom,
                    inset,
                    peak,
                    em,
                    growth,
                )
            } else {
                sliceRisen(from, top - peak, to, bottom, -lift * peak)
            }
            at = end
            edge = to
        }
        if (at < lineEnd) {
            sliceRisen(edge, top, layout.getLineRight(visualLine) + inset, bottom, 0f)
        }
    }
}

/**
 * Redraws one held word a letter at a time, each at its own swell and height,
 * clipped to where its letter is going rather than where it sits.
 */
@Suppress("LongParameterList")
private fun ContentDrawScope.growEach(
    layout: TextLayoutResult,
    word: GrowingWord,
    line: LyricLine,
    positionMs: Long,
    visualLine: Int,
    start: Int,
    end: Int,
    top: Float,
    bottom: Float,
    inset: Float,
    peak: Float,
    em: Float,
    growth: CharGrowth,
) {
    val fall = line.wordFall(word.index, positionMs)
    val first = line.wordSpans[word.index].first
    val ceiling = top - peak * GROW_HEADROOM
    val middle = (top + bottom) / 2f
    for (char in start until end) {
        word.sampleInto(char - first, positionMs, growth)
        val from = layout.xOn(char, visualLine, inset)
        val to = layout.xOn(char + 1, visualLine, inset)
        if (to <= from) continue
        val dx = growth.shift * em
        val dy = -growth.rise * peak * fall
        val overhang = (to - from) * (growth.scale - 1f) / 2f
        clipShiftedDown(
            left = from - overhang + dx,
            top = ceiling,
            right = to + overhang + dx,
            bottom = bottom,
            dy = dy,
        ) {
            translate(left = dx) {
                scale(growth.scale, growth.scale, Offset((from + to) / 2f, middle)) {
                    this@growEach.drawContent()
                }
            }
        }
    }
}

/**
 * Where a character offset sits across a visual line, in pixels, row-aware:
 * the offset one past a wrapped row's last character belongs to the next row,
 * so boundary answers clamp to this row's edges (direction-aware).
 */
private fun TextLayoutResult.xOn(
    offset: Int,
    visualLine: Int,
    inset: Float,
): Float {
    val lineStart = getLineStart(visualLine)
    val lineEndVisible = getLineEnd(visualLine, visibleEnd = true)
    val lineLeft = getLineLeft(visualLine) + inset
    val lineRight = getLineRight(visualLine) + inset
    val rtl =
        getParagraphDirection(lineStart.coerceIn(0, (layoutInput.text.length - 1).coerceAtLeast(0))) ==
            ResolvedTextDirection.Rtl
    return when {
        offset <= lineStart -> {
            if (rtl) lineRight else lineLeft
        }
        offset >= lineEndVisible -> {
            if (rtl) lineLeft else lineRight
        }
        else -> {
            (getHorizontalPosition(offset, usePrimaryDirection = true) + inset)
                .coerceIn(lineLeft, lineRight)
        }
    }
}

/** One piece of a line, clipped to its own width and drawn at its own height. */
private fun ContentDrawScope.sliceRisen(
    from: Float,
    top: Float,
    to: Float,
    bottom: Float,
    dy: Float,
) {
    if (to <= from) return
    clipShiftedDown(left = from, top = top, right = to, bottom = bottom, dy = dy) {
        this@sliceRisen.drawContent()
    }
}

/**
 * Common clip+translate slice. BitChord's Android actual is exactly this;
 * its Skia actual adds a sub-pixel saveLayer pass, which commonMain cannot
 * express without per-target Skia code. The 1px vertical expansion keeps
 * fractional translates from shaving glyph edges on Skia targets.
 */
private fun ContentDrawScope.clipShiftedDown(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    dy: Float,
    block: () -> Unit,
) {
    clipRect(left = left, top = top - 1f, right = right, bottom = bottom + 1f) {
        translate(top = dy) {
            block()
        }
    }
}

/**
 * Where a fractional character index sits across a visual line, in pixels.
 * Inside a timed piece wholly on this row, read as a share of the piece's
 * width (constant rate across the syllable/word box); otherwise letter by
 * letter with wrap-spill clamped to this row's far edge.
 */
private fun horizontalAt(
    layout: TextLayoutResult,
    chars: Float,
    visualLine: Int,
    spans: List<IntRange>,
): Float {
    val lineStart = layout.getLineStart(visualLine)
    val lineEndVisible = layout.getLineEnd(visualLine, visibleEnd = true)
    val lineEndAll = layout.getLineEnd(visualLine, visibleEnd = false)
    val word = spans.firstOrNull { chars >= it.first && chars < it.last + 1 }
    if (word != null && word.first >= lineStart && word.last + 1 <= lineEndVisible) {
        val from = layout.xOn(word.first, visualLine, 0f)
        val to = layout.xOn(word.last + 1, visualLine, 0f)
        return from + (to - from) * (chars - word.first) / (word.last + 1 - word.first)
    }
    val index = chars.toInt().coerceIn(lineStart, lineEndAll)
    val here = layout.xOn(index, visualLine, 0f)
    val rawNext = index + 1
    val textLen = layout.layoutInput.text.length
    val spills: Boolean = layout.getLineForOffset(rawNext.coerceIn(0, textLen)) != visualLine
    val next: Float =
        if (spills) {
            if (rawNext > lineEndVisible) {
                val rtl =
                    layout.getParagraphDirection(
                        visualLine.coerceAtMost(lineEndAll).coerceIn(0, textLen - 1),
                    ) == ResolvedTextDirection.Rtl
                if (rtl) layout.getLineLeft(visualLine) else layout.getLineRight(visualLine)
            } else {
                layout.xOn(rawNext.coerceAtMost(lineEndVisible), visualLine, 0f)
            }
        } else {
            layout.xOn(rawNext, visualLine, 0f)
        }
    return here + (next - here) * (chars - index)
}

/**
 * Draws this text clipped to its first [revealedChars] characters, one visual
 * line at a time, with the boundary feathered ahead over [WIPE_FEATHER] when
 * [feather] is set (needs the caller's offscreen layer to erase into).
 */
private fun ContentDrawScope.sweepTo(
    layout: TextLayoutResult,
    revealedChars: Float,
    spans: List<IntRange>,
    feather: Boolean,
) {
    if (revealedChars <= 0f) return
    val textLen = layout.layoutInput.text.length
    if (revealedChars >= textLen) {
        drawContent()
        return
    }
    val offset =
        layout.getLineStart(0).coerceIn(0, (layout.layoutInput.text.length - 1).coerceAtLeast(0))
    val rtl = layout.getParagraphDirection(offset) == ResolvedTextDirection.Rtl

    for (visualLine in 0 until layout.lineCount) {
        val lineStart = layout.getLineStart(visualLine)
        val lineEndAll = layout.getLineEnd(visualLine, visibleEnd = false)
        if (revealedChars <= lineStart) return

        val cut = revealedChars < lineEndAll
        val charPos =
            if (cut) {
                horizontalAt(layout, revealedChars, visualLine, spans)
            } else if (rtl) {
                layout.getLineLeft(visualLine)
            } else {
                layout.getLineRight(visualLine)
            }

        val lineLeft = layout.getLineLeft(visualLine)
        val lineRight = layout.getLineRight(visualLine)
        val safeCharPos = charPos.coerceIn(lineLeft, lineRight)

        // The feather runs ahead of the boundary, into what is still to be
        // sung, grown in over the first WIPE_FEATHER of each row.
        val featherPx =
            if (feather && cut) {
                minOf(
                    WIPE_FEATHER.toPx(),
                    if (rtl) lineRight - safeCharPos else safeCharPos - lineLeft,
                )
            } else {
                0f
            }
        val lead =
            if (rtl) {
                (safeCharPos - featherPx).coerceAtLeast(lineLeft)
            } else {
                (safeCharPos + featherPx).coerceAtMost(lineRight)
            }

        val clipLeft = if (rtl) lead else lineLeft
        val clipRight = if (rtl) lineRight else lead
        if (clipLeft >= clipRight) continue

        val top = layout.getLineTop(visualLine)
        val bottom = layout.getLineBottom(visualLine)
        clipRect(
            left = clipLeft,
            top = top,
            right = clipRight,
            bottom = bottom,
        ) {
            this@sweepTo.drawContent()
        }

        if (featherPx < 0.5f) continue

        clipRect(top = top, bottom = bottom) {
            drawRect(
                brush =
                    Brush.horizontalGradient(
                        0f to Color.White,
                        1f to Color.Transparent,
                        startX = safeCharPos,
                        endX = if (rtl) safeCharPos - featherPx else safeCharPos + featherPx,
                    ),
                blendMode = BlendMode.DstIn,
            )
        }
    }
}

/**
 * Adapter for single-line rich-sync surfaces (desktop mini player, #538 P3):
 * the one line being sung, swept. Replaces the retired
 * `RichSyncLyricsLineItem` call shape these hosts used — same inputs (parsed
 * rich line + tickNow), same look (previous-word pending tone at 0.35 alpha,
 * no glow), with the sweep now draw-phase. Rise is off: a pinned one-liner
 * has nothing to rise away from. End times infer next-piece/line-end, as the
 * retired per-word wipe estimated them.
 */
@Composable
internal fun RichSyncSweepLine(
    parsedLine: ParsedRichSyncLine,
    currentTimeMs: Long,
    fontSize: TextUnit,
    verticalPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val line =
        remember(parsedLine) {
            LyricLine(
                timeMs = parsedLine.lineStartTimeMs,
                text = parsedLine.words.joinToString(" ") { it.text },
                words =
                    parsedLine.words.mapIndexed { index, piece ->
                        LyricWord(
                            startMs = piece.startTimeMs,
                            endMs =
                                parsedLine.words.getOrNull(index + 1)?.startTimeMs
                                    ?: parsedLine.lineEndTimeMs,
                            text = piece.text,
                        )
                    },
            )
        }
    val playhead = rememberSweepPlayhead(rawMs = currentTimeMs, running = true, isPlaying = true)
    Box(modifier = modifier.padding(vertical = verticalPadding)) {
        SweptLyricLine(
            line = line,
            clock = playhead,
            style = typo().headlineLarge.copy(fontSize = fontSize),
            dimAlpha = 0.35f,
            feather = true,
            rise = false,
        )
    }
}