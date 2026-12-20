package com.maxrave.simpmusic.ui.component

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.maxrave.simpmusic.data.lyrics.LyricAlignment
import com.maxrave.simpmusic.data.lyrics.LyricLine

//
// Pure panel derivations for the swept lyrics renderer (#538 P3), ported from
// BitChord's `PlayerLyrics`/`LyricFocus` (#538 maintainer-directed kang —
// formulas preserved). Every function here is allocation-free per read and
// safe to call from `derivedStateOf`: the panel derives its rows from the
// frame clock through these, so off-screen lines never touch the clock.
// /

/** Earliest the list starts travelling toward the next line, ms before it lands. */
internal const val SCROLL_LEAD_MIN_MS = 350L

/** Latest the list starts travelling toward the next line, ms before it lands. */
internal const val SCROLL_LEAD_MAX_MS = 500L

/** The line has not started animating at the read position. */
internal const val PHASE_BEFORE = 0

/** The line is mid-animation: sweep, lift and letter growth all live. */
internal const val PHASE_MOVING = 1

/** The line has settled: drawn sung and at rest, identical on every frame. */
internal const val PHASE_AFTER = 2

/** Which stretch of [LyricLine.animatesFromMs]..[LyricLine.animatesUntilMs] [positionMs] is in. */
internal fun lyricLinePhase(
    line: LyricLine,
    positionMs: Long,
): Int =
    when {
        positionMs < line.animatesFromMs -> PHASE_BEFORE
        positionMs > line.animatesUntilMs -> PHASE_AFTER
        else -> PHASE_MOVING
    }

/**
 * How far ahead of the downbeat the list should already be travelling: the
 * gap to the next line's stamp, clamped to [SCROLL_LEAD_MIN_MS]..[SCROLL_LEAD_MAX_MS].
 * A line with a long tail of silence starts the move at the clamp's far end;
 * patter starts it at the near end. Before the first line, always the minimum.
 */
internal fun scrollLead(
    lines: List<LyricLine>,
    positionMs: Long,
): Long {
    val current = lines.indexOfLast { it.timeMs <= positionMs }
    if (current < 0) return SCROLL_LEAD_MIN_MS
    val next = lines.getOrNull(current + 1) ?: return SCROLL_LEAD_MIN_MS
    val gap = next.timeMs - lines[current].endMs
    return gap.coerceIn(SCROLL_LEAD_MIN_MS, SCROLL_LEAD_MAX_MS)
}

/**
 * The rows lit at [positionMs]: the latest started line always, plus any
 * earlier overlapping line still being sung (known end, not a gap). Empty
 * before the first line. The first entry is the brightness/scroll anchor.
 */
internal fun activeLyricRows(
    lines: List<LyricLine>,
    positionMs: Long,
): List<Int> {
    val latest = lines.indexOfLast { it.timeMs <= positionMs }
    if (latest < 0) return emptyList()
    return (0..latest).filter { index ->
        val line = lines[index]
        index == latest ||
            (
                !line.isGap &&
                    (line.hasKnownEnd || line.background?.hasKnownEnd == true) &&
                    line.timeMs <= positionMs &&
                    positionMs < line.endMs
            )
    }
}

/**
 * Suppresses a romanization or translation sub-line when it is identical to the lead line
 * (e.g. an English phrase left unchanged in a translated sheet).
 */
internal fun String.differsFrom(original: String): Boolean = trim().lowercase() != original.trim().lowercase()

/**
 * Wraps a sub-lyric string (romanization or translation) in a [LyricLine] sharing the lead's
 * timing window so [PanelVoice] lights and settles it in lockstep with the lead vocal.
 */
internal fun LyricLine.asSubLyricLine(subText: String): LyricLine =
    LyricLine(
        timeMs = timeMs,
        text = subText,
        sungUntilMs = sungUntilMs,
        alignment = alignment,
    )

/**
 * Opposite-lane duet gutter clearance (`start` to `end`).
 * Primary (`Start`) lines hug the start edge and reserve [inset] on the end;
 * secondary (`End`) lines hug the end edge and reserve [inset] on the start.
 */
internal fun duetLanePadding(
    duet: Boolean,
    alignment: LyricAlignment,
    inset: Dp,
): Pair<Dp, Dp> =
    if (!duet) {
        0.dp to 0.dp
    } else {
        when (alignment) {
            LyricAlignment.Start -> 0.dp to inset
            LyricAlignment.End -> inset to 0.dp
        }
    }

/**
 * Decoupled backing-vocal visibility and animation timings.
 * Opening anticipates the first syllable so the reveal finishes on beat;
 * closing runs without waiting for a list scroll handover delay.
 */
@Immutable
internal data class BackingTimingPolicy(
    val openLeadMs: Long = 350L,
    val openDurationMs: Int = 340,
    val closeGraceMs: Long = 60L,
    val closeDurationMs: Int = 280,
)

@Immutable
internal data class VoicePlaybackState(
    val isVisible: Boolean,
    val isActive: Boolean,
    val isSung: Boolean,
)

internal fun evaluateBackingState(
    playheadMs: Long,
    backing: LyricLine,
    leadActive: Boolean,
    isFocusLine: Boolean,
    synced: Boolean = true,
    policy: BackingTimingPolicy = BackingTimingPolicy(),
): VoicePlaybackState {
    if (!synced) {
        return VoicePlaybackState(isVisible = true, isActive = false, isSung = false)
    }
    if (backing.isWordSynced) {
        val openStart = backing.timeMs - policy.openLeadMs
        val closeStart = backing.endMs + policy.closeGraceMs
        return VoicePlaybackState(
            isVisible = playheadMs in openStart until closeStart,
            isActive = playheadMs in backing.timeMs..backing.endMs,
            isSung = playheadMs > backing.endMs,
        )
    }
    val hasExplicitWindow = backing.endMs > backing.timeMs
    return if (hasExplicitWindow) {
        val openStart = backing.timeMs - policy.openLeadMs
        val closeStart = backing.endMs + policy.closeGraceMs
        VoicePlaybackState(
            isVisible = playheadMs in openStart until closeStart,
            isActive = playheadMs in backing.timeMs..backing.endMs,
            isSung = playheadMs > backing.endMs,
        )
    } else {
        VoicePlaybackState(
            isVisible = leadActive || isFocusLine,
            isActive = leadActive,
            isSung = !leadActive && playheadMs > backing.endMs,
        )
    }
}