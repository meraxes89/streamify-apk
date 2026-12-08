@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.maxrave.simpmusic.ui.screen.home.wrapped

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.maxrave.simpmusic.ui.icon.Share
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.screen.home.analytics.formatChartDay
import com.maxrave.simpmusic.ui.screen.home.analytics.formatListeningTime
import com.maxrave.simpmusic.ui.screen.home.analytics.monthShortName
import com.maxrave.simpmusic.ui.screen.home.analytics.weekdayFullName
import com.maxrave.simpmusic.viewModel.WrappedArchetype
import com.maxrave.simpmusic.viewModel.WrappedCard
import com.maxrave.simpmusic.viewModel.WrappedYear
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import org.jetbrains.compose.resources.stringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.wrapped_archetype_deep_diver
import simpmusic.composeapp.generated.resources.wrapped_archetype_deep_diver_desc
import simpmusic.composeapp.generated.resources.wrapped_archetype_devotee
import simpmusic.composeapp.generated.resources.wrapped_archetype_devotee_desc
import simpmusic.composeapp.generated.resources.wrapped_archetype_explorer
import simpmusic.composeapp.generated.resources.wrapped_archetype_explorer_desc
import simpmusic.composeapp.generated.resources.wrapped_archetype_omnivore
import simpmusic.composeapp.generated.resources.wrapped_archetype_omnivore_desc
import simpmusic.composeapp.generated.resources.wrapped_archetype_regular
import simpmusic.composeapp.generated.resources.wrapped_archetype_regular_desc
import simpmusic.composeapp.generated.resources.wrapped_artist_mix
import simpmusic.composeapp.generated.resources.wrapped_biggest_day
import simpmusic.composeapp.generated.resources.wrapped_clock_peak_hour
import simpmusic.composeapp.generated.resources.wrapped_cover_heading
import simpmusic.composeapp.generated.resources.wrapped_decades_caption
import simpmusic.composeapp.generated.resources.wrapped_decades_title
import simpmusic.composeapp.generated.resources.wrapped_listening_age_detail
import simpmusic.composeapp.generated.resources.wrapped_listening_age_eyebrow
import simpmusic.composeapp.generated.resources.wrapped_listening_age_headline
import simpmusic.composeapp.generated.resources.wrapped_longest_session
import simpmusic.composeapp.generated.resources.wrapped_longest_streak
import simpmusic.composeapp.generated.resources.wrapped_minutes_unit
import simpmusic.composeapp.generated.resources.wrapped_n_albums
import simpmusic.composeapp.generated.resources.wrapped_n_artists
import simpmusic.composeapp.generated.resources.wrapped_n_days
import simpmusic.composeapp.generated.resources.wrapped_n_songs
import simpmusic.composeapp.generated.resources.wrapped_plays
import simpmusic.composeapp.generated.resources.wrapped_save
import simpmusic.composeapp.generated.resources.wrapped_share
import simpmusic.composeapp.generated.resources.wrapped_summary
import simpmusic.composeapp.generated.resources.wrapped_time_coverage
import simpmusic.composeapp.generated.resources.wrapped_time_heading
import simpmusic.composeapp.generated.resources.wrapped_top_album
import simpmusic.composeapp.generated.resources.wrapped_top_artist
import simpmusic.composeapp.generated.resources.wrapped_top_song
import simpmusic.composeapp.generated.resources.wrapped_year
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private data class WrappedLeaderItem(
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val circular: Boolean,
)

@Composable
internal fun WrappedChapterContent(
    card: WrappedCard,
    wrapped: WrappedYear,
    palette: WrappedPalette,
    visible: Boolean,
    motionEnabled: Boolean,
    spin: () -> Float,
    onSave: () -> Unit,
    onShare: () -> Unit,
    posterModifier: Modifier = Modifier,
    modifier: Modifier = Modifier,
) {
    CompositionLocalProvider(LocalContentColor provides palette.ink) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically)) {
            when (card) {
                WrappedCard.OPENING -> WrappedCover(wrapped, palette, visible, motionEnabled, spin)
                WrappedCard.MINUTES -> WrappedTime(wrapped, palette, visible, motionEnabled, spin)
                WrappedCard.CLOCK -> WrappedHours(wrapped, palette, visible, motionEnabled, spin)
                WrappedCard.PATTERNS -> WrappedStreak(wrapped, palette, visible, motionEnabled, spin)
                WrappedCard.BIGGEST_DAY -> WrappedBiggestDay(wrapped, palette, visible, motionEnabled, spin)
                WrappedCard.ARTIST_MIX -> WrappedMix(wrapped, palette, visible, motionEnabled, spin)
                WrappedCard.TOP_TRACKS,
                WrappedCard.TOP_ARTISTS,
                WrappedCard.TOP_ALBUMS,
                -> WrappedLeaders(card, wrapped, palette, visible, motionEnabled, spin)
                WrappedCard.TYPE -> WrappedListeningType(wrapped, palette, visible, motionEnabled, spin)
                WrappedCard.DECADES -> WrappedDecadesPoster(wrapped, palette, visible, motionEnabled, spin)
                WrappedCard.SHARE -> WrappedSummary(wrapped, palette, visible, motionEnabled, spin, onSave, onShare, posterModifier)
            }
        }
    }
}

@Composable
private fun WrappedStage(
    pattern: WrappedPattern,
    palette: WrappedPalette,
    motionEnabled: Boolean,
    spin: () -> Float,
    bottomBleed: Dp = 56.dp,
    content: @Composable BoxScope.(side: Dp) -> Unit,
) {
    val stage = LocalWrappedStage.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val side = minOf(maxWidth, stage)
        Box(
            Modifier.fillMaxWidth().height(side).wrappedPattern(pattern, palette, motionEnabled, spin, bottomBleed = bottomBleed),
            contentAlignment = Alignment.Center,
        ) { content(side) }
    }
}

private fun Modifier.wrappedCard(
    palette: WrappedPalette,
    shape: Shape,
): Modifier = background(palette.background, shape).border(4.dp, palette.ink, shape)

@Composable
private fun WrappedCover(
    wrapped: WrappedYear,
    palette: WrappedPalette,
    visible: Boolean,
    motionEnabled: Boolean,
    spin: () -> Float,
) {
    val urls = wrapped.topTracks.take(3).map { it.song.thumbnails }
    WrappedStage(WrappedPattern.RAYS, palette, motionEnabled, spin) { side ->
        urls.getOrNull(1)?.let { url ->
            WrappedShapedArtwork(
                thumbnailUrl = url,
                polygon = MaterialShapes.Clover4Leaf,
                visible = visible,
                motionEnabled = motionEnabled,
                modifier = Modifier.size(side * 0.32f).align(Alignment.TopStart),
                delayMillis = 140,
                turnMillis = 18_000,
                tilt = -10f,
            )
        }
        urls.getOrNull(2)?.let { url ->
            WrappedShapedArtwork(
                thumbnailUrl = url,
                polygon = MaterialShapes.Cookie6Sided,
                visible = visible,
                motionEnabled = motionEnabled,
                modifier = Modifier.size(side * 0.28f).align(Alignment.BottomEnd),
                delayMillis = 220,
                turnMillis = 22_000,
                tilt = 8f,
            )
        }
        urls.firstOrNull()?.let { url ->
            WrappedShapedArtwork(
                thumbnailUrl = url,
                polygon = MaterialShapes.Sunny,
                visible = visible,
                motionEnabled = motionEnabled,
                modifier = Modifier.size(side * 0.6f),
                turnMillis = 30_000,
            )
        }
    }
    WrappedSticker(stringResource(Res.string.wrapped_cover_heading), palette, visible, motionEnabled)
    WrappedHeadline(
        text = wrapped.year.toString(),
        palette = palette,
        modifier = Modifier.fillMaxWidth().wrappedEntrance(visible, motionEnabled, 1),
        maxFontSize = 168.sp,
        maxLines = 1,
        visible = visible,
        motionEnabled = motionEnabled,
    )
    WrappedPills(
        labels =
            listOf(
                stringResource(Res.string.wrapped_plays, formatCount(wrapped.stats.plays)),
                stringResource(Res.string.wrapped_n_artists, formatCount(wrapped.stats.distinctArtists)),
                stringResource(Res.string.wrapped_n_albums, formatCount(wrapped.stats.distinctAlbums)),
            ),
        palette = palette,
        visible = visible,
        motionEnabled = motionEnabled,
    )
}

@Composable
private fun WrappedTime(
    wrapped: WrappedYear,
    palette: WrappedPalette,
    visible: Boolean,
    motionEnabled: Boolean,
    spin: () -> Float,
) {
    val minutes = wholeMinutes(wrapped.stats.listenedSeconds)
    val totalPlays = wrapped.snapshot?.totalPlayCount ?: wrapped.stats.plays.toInt()
    val measuredPlays = wrapped.snapshot?.coverage?.measuredPlayCount ?: totalPlays
    WrappedStage(WrappedPattern.DIAL, palette, motionEnabled, spin, bottomBleed = 0.dp) { side ->
        WrappedFigure(
            value = minutes,
            format = { groupCount(it) },
            palette = palette,
            visible = visible,
            motionEnabled = motionEnabled,
            modifier = Modifier.width(side * 0.6f),
            maxFontSize = 88.sp,
            textAlign = TextAlign.Center,
        )
    }
    Text(
        text = stringResource(Res.string.wrapped_minutes_unit),
        modifier = Modifier.fillMaxWidth(),
        style = wrappedLabelStyle(),
        textAlign = TextAlign.Center,
    )
    WrappedSticker(stringResource(Res.string.wrapped_time_heading), palette, visible, motionEnabled)
    WrappedPills(listOf(formatListeningTime(wrapped.stats.listenedSeconds)), palette, visible, motionEnabled)
    val coverage = (measuredPlays.toFloat() / totalPlays.coerceAtLeast(1)).coerceIn(0f, 1f)
    val fill = rememberWrappedReveal(visible, motionEnabled, 500, Spring.StiffnessVeryLow, 0.9f)
    val stroke = Stroke(with(LocalDensity.current) { 8.dp.toPx() }, cap = StrokeCap.Round)
    LinearWavyProgressIndicator(
        progress = { coverage * fill.value.coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth().height(20.dp),
        color = palette.ink,
        trackColor = palette.ink.copy(alpha = 0.2f),
        stroke = stroke,
        trackStroke = stroke,
    )
    Text(
        text = stringResource(Res.string.wrapped_time_coverage, formatCount(measuredPlays), formatCount(totalPlays)),
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun WrappedHours(
    wrapped: WrappedYear,
    palette: WrappedPalette,
    visible: Boolean,
    motionEnabled: Boolean,
    spin: () -> Float,
) {
    val counts =
        remember(wrapped) {
            val source = wrapped.snapshot?.patterns?.playsByHour ?: wrapped.stats.playsByHour
            IntArray(24) { hour -> source.getOrElse(hour) { 0 } }
        }
    val peak = counts.indices.maxByOrNull { counts[it] } ?: wrapped.clock.peakHour
    val hours = remember(counts) { computeListeningWindow(counts) }
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelMedium
    val density = LocalDensity.current
    val widest =
        remember(hours, labelStyle, density) {
            with(density) { hours.maxOf { measurer.measure(hourLabel(it, false), labelStyle).size.width }.toDp() }
        }
    val grow = rememberWrappedReveal(visible, motionEnabled, 120, Spring.StiffnessLow, 0.6f)
    WrappedStage(WrappedPattern.WAVES, palette, motionEnabled, spin) { side ->
        val edge = maxOf(24.dp, widest / 2)
        val slot = maxOf(1.dp, (side * 0.86f - edge * 2 + 3.dp) / hours.size.coerceAtLeast(1))
        val step = kotlin.math.ceil((widest + 8.dp) / slot).toInt().coerceAtLeast(2)
        Column(
            Modifier
                .width(side * 0.86f)
                .height(side * 0.62f)
                .wrappedCard(palette, RoundedCornerShape(28.dp))
                .clearAndSetSemantics {}
                .padding(horizontal = edge, vertical = 20.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().weight(1f).drawBehind {
                    val dash = 6.dp.toPx()
                    drawLine(
                        palette.ink.copy(alpha = 0.45f),
                        Offset.Zero,
                        Offset(size.width, 0f),
                        2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash)),
                    )
                    drawLine(palette.ink, Offset(0f, size.height), Offset(size.width, size.height), 3.dp.toPx())
                },
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                val most = counts[peak].coerceAtLeast(1)
                hours.forEach { hour ->
                    val count = counts[hour]
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight(if (count > 0) max(count.toFloat() / most, 0.04f) else 0f)
                            .graphicsLayer {
                                scaleY = grow.value.coerceAtLeast(0f)
                                transformOrigin = TransformOrigin(0.5f, 1f)
                            }.background(palette.ink.copy(alpha = if (hour == peak) 1f else 0.4f)),
                    )
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                hours.forEachIndexed { index, hour ->
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        if (index % step == 0) {
                            Text(
                                hourLabel(hour, false),
                                Modifier.wrapContentWidth(unbounded = true),
                                color = palette.ink,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
    WrappedSticker(stringResource(Res.string.wrapped_clock_peak_hour), palette, visible, motionEnabled, Modifier.semantics { heading() })
    WrappedHeadline(
        text = hourLabel(peak, false),
        palette = palette,
        modifier = Modifier.fillMaxWidth().wrappedEntrance(visible, motionEnabled, 1),
        maxLines = 1,
        visible = visible,
        motionEnabled = motionEnabled,
    )
    WrappedPills(
        listOf(stringResource(Res.string.wrapped_plays, formatCount(counts[peak]))),
        palette,
        visible,
        motionEnabled,
    )
}

internal fun computeListeningWindow(counts: IntArray): List<Int> {
    if (counts.size != 24) return (0 until 24).toList()
    var gapStart = 0
    var gap = 0
    for (start in 0 until 24) {
        if (counts[start] > 0 || counts[(start + 23) % 24] == 0) continue
        var length = 0
        while (length < 24 && counts[(start + length) % 24] == 0) length++
        if (length > gap) {
            gapStart = start
            gap = length
        }
    }
    if (gap < 2) return (0 until 24).map { (gapStart + gap + it) % 24 }
    val margin = ((9 - (24 - gap) + 1) / 2).coerceIn(1, gap / 2)
    val first = gapStart + gap - margin
    return (0 until 24 - gap + margin * 2).map { (first + it) % 24 }
}

@Composable
private fun WrappedStreak(
    wrapped: WrappedYear,
    palette: WrappedPalette,
    visible: Boolean,
    motionEnabled: Boolean,
    spin: () -> Float,
) {
    val patterns = wrapped.snapshot?.patterns ?: return
    val plays = patterns.playsByDay
    val most = (plays.values.maxOrNull() ?: 1).coerceAtLeast(1)
    val first = patterns.streakStartDate
    val last = patterns.streakEndDate
    val streakDays =
        if (first != null && last != null) {
            first.daysUntil(last) + 1
        } else {
            patterns.longestDayStreak.coerceAtLeast(1)
        }
    val pop = rememberWrappedReveal(visible, motionEnabled, 120, Spring.StiffnessLow, 0.6f)
    WrappedStage(WrappedPattern.CHEVRONS, palette, motionEnabled, spin) { side ->
        Canvas(Modifier.size(side * 0.86f).wrappedCard(palette, RoundedCornerShape(28.dp))) {
            val pad = size.width * 0.07f
            val monthWidth = (size.width - pad * 2) / 3
            val monthHeight = (size.height - pad * 2) / 4
            val cell = min(monthWidth / 8, monthHeight / 6)
            for (month in 1..12) {
                val start = LocalDate(wrapped.year, month, 1)
                val left = pad + (month - 1) % 3 * monthWidth + (monthWidth - cell * 7) / 2
                val top = pad + (month - 1) / 3 * monthHeight + (monthHeight - cell * 5) / 2
                repeat(start.daysUntil(start.plus(1, DateTimeUnit.MONTH))) { index ->
                    val day = start.plus(index, DateTimeUnit.DAY)
                    val count = plays[day] ?: 0
                    val inStreak = first != null && last != null && day in first..last
                    val x = left + (index % 7 + 0.5f) * cell
                    drawCircle(
                        color =
                            palette.ink.copy(
                                alpha =
                                    when {
                                        inStreak -> 1f
                                        count > 0 -> 0.35f + 0.4f * count / most
                                        else -> 0.16f
                                    },
                            ),
                        radius = cell * (if (inStreak) 0.46f else 0.34f) * pop.value.coerceAtLeast(0f),
                        center = Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - x else x, top + (index / 7 + 0.5f) * cell),
                    )
                }
            }
        }
    }
    WrappedSticker(stringResource(Res.string.wrapped_longest_streak), palette, visible, motionEnabled, Modifier.semantics { heading() })
    WrappedHeadline(
        text = stringResource(Res.string.wrapped_n_days, streakDays),
        palette = palette,
        modifier = Modifier.fillMaxWidth().wrappedEntrance(visible, motionEnabled, 1),
        maxLines = 1,
        visible = visible,
        motionEnabled = motionEnabled,
    )
    if (first != null && last != null) {
        val rangeText = if (first == last) formatChartDay(first) else "${formatChartDay(first)} – ${formatChartDay(last)}"
        WrappedPills(listOf(rangeText), palette, visible, motionEnabled)
    }
    if (patterns.longestSessionMs > 0L) {
        WrappedSticker(stringResource(Res.string.wrapped_longest_session), palette, visible, motionEnabled, tilt = 2f, delayMillis = 520)
        WrappedHeadline(
            text = formatListeningTime(patterns.longestSessionMs / 1000L),
            palette = palette,
            modifier = Modifier.fillMaxWidth().wrappedEntrance(visible, motionEnabled, 4),
            maxFontSize = 72.sp,
            maxLines = 1,
            visible = visible,
            motionEnabled = motionEnabled,
        )
        val sessionPills =
            listOfNotNull(
                stringResource(Res.string.wrapped_plays, formatCount(patterns.longestSessionTrackCount)),
                patterns.longestSessionDate?.let { formatChartDay(it) },
            )
        WrappedPills(sessionPills, palette, visible, motionEnabled, delayMillis = 640)
    }
}

@Composable
private fun WrappedBiggestDay(
    wrapped: WrappedYear,
    palette: WrappedPalette,
    visible: Boolean,
    motionEnabled: Boolean,
    spin: () -> Float,
) {
    val day = wrapped.biggestDay?.date ?: wrapped.snapshot?.patterns?.busiestDay ?: return
    val plays = wrapped.biggestDay?.plays ?: wrapped.snapshot?.patterns?.busiestDayPlays ?: 0
    val drop = rememberWrappedReveal(visible, motionEnabled, 80, Spring.StiffnessLow, 0.45f)
    WrappedStage(WrappedPattern.RAYS, palette, motionEnabled, spin) { side ->
        val page = side * 0.58f
        Column(
            Modifier
                .size(page)
                .graphicsLayer {
                    rotationZ = -6f * drop.value
                    scaleX = 0.6f + 0.4f * drop.value
                    scaleY = scaleX
                    alpha = (drop.value * 3f).coerceIn(0f, 1f)
                }.wrappedCard(palette, RoundedCornerShape(page * 0.14f))
                .clearAndSetSemantics {},
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(monthShortName(day.month), style = wrappedLabelStyle(), maxLines = 1)
            Text(
                day.day.toString(),
                style = wrappedNumberStyle().copy(fontSize = with(LocalDensity.current) { (page * 0.48f).toSp() }, lineHeight = 1.0.em),
                maxLines = 1,
            )
        }
    }
    WrappedSticker(stringResource(Res.string.wrapped_biggest_day), palette, visible, motionEnabled, Modifier.semantics { heading() })
    WrappedHeadline(
        text = formatChartDay(day),
        palette = palette,
        modifier = Modifier.fillMaxWidth().wrappedEntrance(visible, motionEnabled, 1),
        visible = visible,
        motionEnabled = motionEnabled,
    )
    WrappedPills(
        listOf(stringResource(Res.string.wrapped_plays, formatCount(plays)), weekdayFullName(day.dayOfWeek)),
        palette,
        visible,
        motionEnabled,
    )
}

@Composable
private fun WrappedLeaders(
    card: WrappedCard,
    wrapped: WrappedYear,
    palette: WrappedPalette,
    visible: Boolean,
    motionEnabled: Boolean,
    spin: () -> Float,
) {
    val items: List<WrappedLeaderItem> =
        when (card) {
            WrappedCard.TOP_TRACKS ->
                wrapped.topTracks.map {
                    WrappedLeaderItem(
                        title = it.song.title,
                        subtitle = it.song.artistName?.firstOrNull().orEmpty(),
                        thumbnailUrl = it.song.thumbnails,
                        circular = false,
                    )
                }
            WrappedCard.TOP_ARTISTS ->
                wrapped.topArtists.map {
                    WrappedLeaderItem(
                        title = it.artist.name,
                        subtitle = stringResource(Res.string.wrapped_plays, formatCount(it.playCount)),
                        thumbnailUrl = it.artist.thumbnails,
                        circular = true,
                    )
                }
            else ->
                wrapped.topAlbums.map {
                    WrappedLeaderItem(
                        title = it.album.title,
                        subtitle = it.album.artistName?.firstOrNull().orEmpty(),
                        thumbnailUrl = it.album.thumbnails,
                        circular = false,
                    )
                }
        }
    val lead = items.firstOrNull() ?: return
    val (plays, timeSeconds) =
        when (card) {
            WrappedCard.TOP_TRACKS -> wrapped.topTracks.first().let { it.playCount to it.listenedSeconds }
            WrappedCard.TOP_ARTISTS -> wrapped.topArtists.first().let { it.playCount to it.listenedSeconds }
            else -> wrapped.topAlbums.first().let { it.playCount to 0L }
        }
    val sticker =
        stringResource(
            when (card) {
                WrappedCard.TOP_TRACKS -> Res.string.wrapped_top_song
                WrappedCard.TOP_ARTISTS -> Res.string.wrapped_top_artist
                else -> Res.string.wrapped_top_album
            },
        )
    val headline = @Composable {
        WrappedHeadline(
            text = lead.title,
            palette = palette,
            modifier = Modifier.fillMaxWidth().wrappedEntrance(visible, motionEnabled, 2),
            visible = visible,
            motionEnabled = motionEnabled,
        )
    }
    if (card == WrappedCard.TOP_ARTISTS) {
        WrappedSticker(sticker, palette, visible, motionEnabled, Modifier.semantics { heading() }, tilt = 3f, delayMillis = 80)
        headline()
    }
    WrappedStage(
        pattern =
            when (card) {
                WrappedCard.TOP_TRACKS -> WrappedPattern.GROOVES
                WrappedCard.TOP_ARTISTS -> WrappedPattern.RINGS
                else -> WrappedPattern.STRIPES
            },
        palette = palette,
        motionEnabled = motionEnabled,
        spin = spin,
        bottomBleed = if (card == WrappedCard.TOP_TRACKS) 0.dp else 56.dp,
    ) { side ->
        when (card) {
            WrappedCard.TOP_TRACKS ->
                WrappedShapedArtwork(
                    thumbnailUrl = lead.thumbnailUrl,
                    polygon = MaterialShapes.Cookie12Sided,
                    visible = visible,
                    motionEnabled = motionEnabled,
                    modifier = Modifier.size(side * 0.46f),
                    turnMillis = 9_000,
                )
            WrappedCard.TOP_ARTISTS ->
                WrappedShapedArtwork(
                    thumbnailUrl = lead.thumbnailUrl,
                    polygon = MaterialShapes.Cookie9Sided,
                    visible = visible,
                    motionEnabled = motionEnabled,
                    modifier = Modifier.size(side * 0.66f),
                    turnMillis = 24_000,
                )
            else -> WrappedRecordSleeve(lead.thumbnailUrl, palette, visible, motionEnabled, side)
        }
        WrappedRankBadge("1", palette, visible, motionEnabled, Modifier.size(side * 0.22f).align(Alignment.TopEnd))
    }
    if (card != WrappedCard.TOP_ARTISTS) {
        WrappedSticker(sticker, palette, visible, motionEnabled, Modifier.semantics { heading() })
        headline()
    }
    WrappedPills(
        labels =
            listOfNotNull(
                lead.subtitle.takeIf { it.isNotBlank() && card != WrappedCard.TOP_ARTISTS },
                stringResource(Res.string.wrapped_plays, formatCount(plays)),
                formatListeningTime(timeSeconds).takeIf { timeSeconds > 0L },
            ),
        palette = palette,
        visible = visible,
        motionEnabled = motionEnabled,
    )
    WrappedRankings(items.drop(1).take(4), 2, palette, visible, motionEnabled)
}

@Composable
private fun BoxScope.WrappedRecordSleeve(
    thumbnailUrl: String?,
    palette: WrappedPalette,
    visible: Boolean,
    motionEnabled: Boolean,
    side: Dp,
) {
    BoxWithConstraints(Modifier.matchParentSize()) {
        val sleeve = minOf(side * 0.84f, maxWidth * 0.6f)
        val travel = sleeve * 0.4f
        val start = (maxWidth - sleeve - travel) / 2
        val reveal = rememberWrappedReveal(visible, motionEnabled, 120, Spring.StiffnessLow, 0.6f)
        val slide = rememberWrappedReveal(visible, motionEnabled, 520, Spring.StiffnessVeryLow, 0.7f)
        val turn: State<Float>? =
            if (motionEnabled) {
                rememberInfiniteTransition(label = "VinylTurn").animateFloat(
                    0f,
                    360f,
                    infiniteRepeatable(tween(4_000, easing = LinearEasing)),
                    label = "VinylTurn",
                )
            } else {
                null
            }
        val disc = sleeve * 0.94f
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .offset { IntOffset(((start + (sleeve - disc) / 2 + travel * slide.value).toPx()).roundToInt(), 0) }
                .size(disc)
                .graphicsLayer {
                    rotationZ = turn?.value ?: 0f
                    alpha = slide.value.coerceIn(0f, 1f)
                }.drawBehind {
                    drawCircle(palette.vinyl)
                    var r = size.minDimension * 0.22f
                    while (r < size.minDimension / 2f - 3.dp.toPx()) {
                        drawCircle(palette.background.copy(alpha = 0.18f), r, style = Stroke(1.dp.toPx()))
                        r += 4.dp.toPx()
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            WrappedPosterArtwork(thumbnailUrl, Modifier.size(disc * 0.36f), CircleShape)
        }
        WrappedPosterArtwork(
            thumbnailUrl,
            Modifier
                .align(Alignment.CenterStart)
                .offset { IntOffset(start.roundToPx(), 0) }
                .size(sleeve)
                .graphicsLayer {
                    val v = reveal.value
                    scaleX = 0.4f + 0.6f * v
                    scaleY = scaleX
                    rotationZ = -3f - 20f * (1f - v)
                    alpha = (v * 3f).coerceIn(0f, 1f)
                },
            RoundedCornerShape(6.dp),
        )
    }
}

private val WrappedMixShapes =
    listOf(
        MaterialShapes.Cookie9Sided,
        MaterialShapes.Sunny,
        MaterialShapes.Clover4Leaf,
        MaterialShapes.Cookie6Sided,
        MaterialShapes.Puffy,
        MaterialShapes.Cookie4Sided,
        MaterialShapes.Clover8Leaf,
        MaterialShapes.Cookie12Sided,
        MaterialShapes.Bun,
        MaterialShapes.Cookie7Sided,
        MaterialShapes.SoftBurst,
        MaterialShapes.Circle,
    )

@Composable
private fun WrappedMix(
    wrapped: WrappedYear,
    palette: WrappedPalette,
    visible: Boolean,
    motionEnabled: Boolean,
    spin: () -> Float,
) {
    val artistUrls =
        remember(wrapped) {
            val snap = wrapped.snapshot?.topArtists.orEmpty().map { it.thumbUrl }
            val fallback = wrapped.topArtists.map { it.artist.thumbnails }
            (snap.ifEmpty { fallback }).take(12)
        }
    val columns = 4
    val rows = ((artistUrls.size + columns - 1) / columns).coerceAtLeast(1)
    WrappedStage(WrappedPattern.CHEVRONS, palette, motionEnabled, spin) { side ->
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val drop = if (artistUrls.size > 1) 0.5f else 0f
            val cell = minOf(maxWidth / columns, side / (rows + drop))
            val left = (maxWidth - cell * columns) / 2
            val top = (side - cell * (rows + drop)) / 2
            artistUrls.forEachIndexed { index, url ->
                val column = index % columns
                val row = index / columns
                val scale = 1f - 0.22f * index / artistUrls.size.coerceAtLeast(1)
                val size = cell * scale
                WrappedShapedArtwork(
                    thumbnailUrl = url,
                    polygon = WrappedMixShapes[index % WrappedMixShapes.size],
                    visible = visible,
                    motionEnabled = motionEnabled,
                    modifier =
                        Modifier
                            .offset(
                                x = left + cell * column + (cell - size) / 2,
                                y = top + cell * (row + if (column % 2 == 1) drop else 0f) + (cell - size) / 2,
                            ).size(size)
                            .padding(3.dp),
                    delayMillis = index * 55L,
                    turnMillis = 12_000 + (index % 5) * 3_000,
                    tilt = ((index % 3) - 1) * 9f,
                )
            }
        }
    }
    WrappedSticker(stringResource(Res.string.wrapped_artist_mix), palette, visible, motionEnabled, Modifier.semantics { heading() })
    WrappedHeadline(
        text = stringResource(Res.string.wrapped_n_artists, formatCount(wrapped.stats.distinctArtists)),
        palette = palette,
        modifier = Modifier.fillMaxWidth().wrappedEntrance(visible, motionEnabled, 1),
        maxLines = 1,
        visible = visible,
        motionEnabled = motionEnabled,
    )
    WrappedPills(
        labels =
            listOf(
                stringResource(Res.string.wrapped_n_songs, formatCount(wrapped.stats.distinctTracks)),
                stringResource(Res.string.wrapped_n_albums, formatCount(wrapped.stats.distinctAlbums)),
            ),
        palette = palette,
        visible = visible,
        motionEnabled = motionEnabled,
    )
}

@Composable
private fun WrappedRankings(
    items: List<WrappedLeaderItem>,
    startRank: Int,
    palette: WrappedPalette,
    visible: Boolean,
    motionEnabled: Boolean,
) {
    Column {
        items.forEachIndexed { index, item ->
            Row(
                Modifier.fillMaxWidth().wrappedEntrance(visible, motionEnabled, index + 5).padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = (startRank + index).toString(),
                    modifier = Modifier.widthIn(min = 32.dp),
                    style = wrappedNumberStyle().copy(fontSize = 28.sp),
                )
                WrappedPosterArtwork(
                    thumbnailUrl = item.thumbnailUrl,
                    modifier = Modifier.size(52.dp),
                    shape = if (item.circular) WrappedMixShapes[(startRank + index) % WrappedMixShapes.size].toShape() else RoundedCornerShape(10.dp),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        item.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (item.subtitle.isNotBlank()) {
                        Text(item.subtitle, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (index < items.lastIndex) HorizontalDivider(thickness = 2.dp, color = palette.ink.copy(alpha = 0.18f))
        }
    }
}

@Composable
private fun WrappedListeningType(
    wrapped: WrappedYear,
    palette: WrappedPalette,
    visible: Boolean,
    motionEnabled: Boolean,
    spin: () -> Float,
) {
    val avgYear = wrapped.snapshot?.averageReleaseYear
    val age = avgYear?.let { (wrapped.year - it).coerceAtLeast(1) }
    val decade = avgYear?.let { (it / 10) * 10 }
    val archetypeTitle =
        stringResource(
            when (wrapped.archetype) {
                WrappedArchetype.THE_REGULAR -> Res.string.wrapped_archetype_regular
                WrappedArchetype.THE_EXPLORER -> Res.string.wrapped_archetype_explorer
                WrappedArchetype.THE_OMNIVORE -> Res.string.wrapped_archetype_omnivore
                WrappedArchetype.THE_DEVOTEE -> Res.string.wrapped_archetype_devotee
                WrappedArchetype.THE_DEEP_DIVER -> Res.string.wrapped_archetype_deep_diver
            },
        )
    val fp = wrapped.stats.fingerprint
    val archetypeDesc =
        when (wrapped.archetype) {
            WrappedArchetype.THE_REGULAR -> stringResource(Res.string.wrapped_archetype_regular_desc, formatPercent(fp.consistency))
            WrappedArchetype.THE_EXPLORER -> stringResource(Res.string.wrapped_archetype_explorer_desc, formatPercent(fp.discovery))
            WrappedArchetype.THE_OMNIVORE -> stringResource(Res.string.wrapped_archetype_omnivore_desc, formatCount(wrapped.stats.distinctArtists))
            WrappedArchetype.THE_DEVOTEE -> stringResource(Res.string.wrapped_archetype_devotee_desc, formatPercent(fp.concentration))
            WrappedArchetype.THE_DEEP_DIVER -> stringResource(Res.string.wrapped_archetype_deep_diver_desc, formatPercent(fp.replay))
        }

    WrappedSticker(
        text = stringResource(if (age != null) Res.string.wrapped_listening_age_eyebrow else Res.string.wrapped_year, wrapped.year.toString()),
        palette = palette,
        visible = visible,
        motionEnabled = motionEnabled,
        modifier = Modifier.semantics { heading() },
        tilt = -2.5f,
        delayMillis = 80,
    )
    WrappedStage(WrappedPattern.RINGS, palette, motionEnabled, spin, bottomBleed = 24.dp) { side ->
        Surface(
            modifier = Modifier.size(side * 0.44f).wrappedEntrance(visible, motionEnabled, 1),
            shape = CircleShape,
            color = palette.sticker,
            contentColor = palette.onSticker,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = age?.toString() ?: wrapped.year.toString().takeLast(2),
                    style = MaterialTheme.typography.displayLarge,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
    WrappedHeadline(
        text = if (age != null) stringResource(Res.string.wrapped_listening_age_headline, age) else archetypeTitle,
        palette = palette,
        modifier = Modifier.fillMaxWidth().wrappedEntrance(visible, motionEnabled, 2),
        visible = visible,
        motionEnabled = motionEnabled,
    )
    Text(
        text = if (avgYear != null && decade != null) stringResource(Res.string.wrapped_listening_age_detail, avgYear, decade) else archetypeDesc,
        modifier = Modifier.fillMaxWidth().wrappedEntrance(visible, motionEnabled, 3),
        style = MaterialTheme.typography.bodyLarge,
        color = palette.ink,
    )
    if (age != null) {
        WrappedPills(listOf(archetypeTitle), palette, visible, motionEnabled)
    }
}

@Composable
private fun WrappedDecadesPoster(
    wrapped: WrappedYear,
    palette: WrappedPalette,
    visible: Boolean,
    motionEnabled: Boolean,
    spin: () -> Float,
) {
    val top = wrapped.decades.firstOrNull()
    val reveal = rememberWrappedReveal(visible, motionEnabled, 120, Spring.StiffnessLow, 0.6f)
    WrappedStage(WrappedPattern.STRIPES, palette, motionEnabled, spin) { side ->
        Column(
            modifier =
                Modifier
                    .width(side * 0.86f)
                    .wrappedCard(palette, RoundedCornerShape(28.dp))
                    .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            wrapped.decades.take(5).forEach { entry ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${entry.decade}s", style = wrappedNumberStyle())
                        Text(formatPercent(entry.share), style = wrappedNumberStyle())
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(10.dp)
                            .background(palette.ink.copy(alpha = 0.16f), CircleShape),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth((entry.share * reveal.value).coerceIn(0.04f, 1f))
                                .fillMaxHeight()
                                .background(palette.ink, CircleShape),
                        )
                    }
                }
            }
        }
    }
    WrappedSticker(stringResource(Res.string.wrapped_decades_title), palette, visible, motionEnabled, Modifier.semantics { heading() })
    if (top != null) {
        WrappedHeadline(
            text = "${top.decade}s",
            palette = palette,
            modifier = Modifier.fillMaxWidth().wrappedEntrance(visible, motionEnabled, 1),
            maxLines = 1,
            visible = visible,
            motionEnabled = motionEnabled,
        )
    }
    Text(
        text = stringResource(Res.string.wrapped_decades_caption, formatPercent(wrapped.decadeCoverage)),
        style = MaterialTheme.typography.bodyMedium,
        color = palette.ink,
    )
}

@Composable
private fun WrappedSummary(
    wrapped: WrappedYear,
    palette: WrappedPalette,
    visible: Boolean,
    motionEnabled: Boolean,
    spin: () -> Float,
    onSave: () -> Unit,
    onShare: () -> Unit,
    posterModifier: Modifier,
) {
    val trio =
        listOfNotNull(
            wrapped.topArtists.firstOrNull()?.let { Triple(it.artist.thumbnails, it.artist.name, MaterialShapes.Cookie9Sided) },
            wrapped.topTracks.firstOrNull()?.let { Triple(it.song.thumbnails, it.song.title, MaterialShapes.Sunny) },
            wrapped.topAlbums.firstOrNull()?.let { Triple(it.album.thumbnails, it.album.title, MaterialShapes.Cookie4Sided) },
        )
    Column(posterModifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        WrappedStage(WrappedPattern.WAVES, palette, motionEnabled, spin, bottomBleed = 0.dp) { side ->
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val art = minOf((maxWidth - 24.dp) / 3, side * 0.62f)
                Row(
                    Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    trio.forEachIndexed { index, (url, _, shape) ->
                        WrappedShapedArtwork(
                            thumbnailUrl = url,
                            polygon = shape,
                            visible = visible,
                            motionEnabled = motionEnabled,
                            modifier = Modifier.size(art),
                            delayMillis = index * 90L,
                            turnMillis = 20_000 + index * 4_000,
                            tilt = (index - 1) * 8f,
                        )
                    }
                }
            }
        }
        WrappedSticker(stringResource(Res.string.wrapped_summary), palette, visible, motionEnabled, Modifier.semantics { heading() })
        WrappedHeadline(
            text = stringResource(Res.string.wrapped_year, wrapped.year.toString()),
            palette = palette,
            modifier = Modifier.fillMaxWidth().wrappedEntrance(visible, motionEnabled, 1),
            maxFontSize = 72.sp,
            visible = visible,
            motionEnabled = motionEnabled,
        )
        Column {
            WrappedFigure(wrapped.stats.plays, { groupCount(it) }, palette, visible, motionEnabled, maxFontSize = 72.sp)
            Text(stringResource(Res.string.wrapped_plays, formatCount(wrapped.stats.plays)), style = wrappedLabelStyle(), maxLines = 1)
        }
        val summaryPills =
            listOfNotNull(
                formatListeningTime(wrapped.stats.listenedSeconds).takeIf { wrapped.stats.listenedSeconds > 0L },
                wrapped.snapshot?.coverage?.compactBadgeText?.takeIf { it.isNotBlank() },
            ) + trio.map { it.second }
        WrappedPills(summaryPills, palette, visible, motionEnabled)
    }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(
            onClick = onShare,
            modifier = Modifier.weight(1f).heightIn(min = 60.dp),
            shapes = ButtonDefaults.shapes(),
            colors = ButtonDefaults.buttonColors(containerColor = palette.ink, contentColor = palette.background),
        ) {
            Icon(SimpIcons.Share, null)
            Spacer(Modifier.width(10.dp))
            Text(stringResource(Res.string.wrapped_share), style = wrappedLabelStyle(), maxLines = 1)
        }
        OutlinedButton(
            onClick = onSave,
            modifier = Modifier.heightIn(min = 60.dp),
            shapes = ButtonDefaults.shapes(),
        ) {
            Text(stringResource(Res.string.wrapped_save), style = wrappedLabelStyle(), maxLines = 1)
        }
    }
}

private fun groupCount(value: Long): String {
    val digits = value.toString()
    if (digits.length <= 4) return digits
    return digits.reversed().chunked(3).joinToString(",").reversed()
}
