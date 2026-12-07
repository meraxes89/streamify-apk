package com.maxrave.simpmusic.ui.screen.home.wrapped.cards

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maxrave.simpmusic.ui.component.ExpressiveCornerBackdrop
import com.maxrave.simpmusic.ui.screen.home.wrapped.WrappedTokens
import com.maxrave.simpmusic.ui.screen.home.wrapped.formatCount
import com.maxrave.simpmusic.viewModel.WrappedYear

/**
 * Listening patterns chapter: longest consecutive day streak, longest marathon session,
 * and peak local hour. Uses Streamify's `MaterialTheme` roles and draw-phase
 * [ExpressiveCornerBackdrop] with zero full-screen blur FBOs.
 */
@Composable
fun WrappedPatternsCard(
    wrapped: WrappedYear,
    modifier: Modifier = Modifier,
) {
    val patterns = wrapped.snapshot?.patterns
    val streak = patterns?.longestDayStreak ?: 0
    val sessionMinutes = ((patterns?.longestSessionMs ?: 0L) / 60_000L).toInt()
    val sessionTracks = patterns?.longestSessionTrackCount ?: 0
    val peakHour = patterns?.peakHourLocal ?: wrapped.clock.peakHour

    Box(modifier = modifier.fillMaxSize()) {
        ExpressiveCornerBackdrop(
            accentColor = MaterialTheme.colorScheme.primary,
            isDark = true,
            modifier = Modifier.fillMaxSize(),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = WrappedTokens.ScreenPadding, vertical = 24.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            WrappedEyebrow(text = "LISTENING RHYTHM")
            Spacer(Modifier.height(14.dp))
            Text(
                text = if (streak > 1) "${formatCount(streak)} days in a row" else "${formatCount(sessionMinutes)} min marathon",
                style = MaterialTheme.typography.displayLarge.copy(
                    fontSize = 44.sp,
                    lineHeight = 48.sp,
                    fontWeight = FontWeight.Bold,
                ),
            )
            Spacer(Modifier.height(28.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PatternMetricTile(
                    label = "LONGEST SESSION",
                    value = "${formatCount(sessionMinutes)} min",
                    detail = if (sessionTracks > 0) "$sessionTracks tracks straight" else "",
                    modifier = Modifier.weight(1f),
                )
                PatternMetricTile(
                    label = "PEAK HOUR",
                    value = formatHour24(peakHour),
                    detail = "${formatCount(patterns?.activeDays ?: wrapped.stats.activeDays)} active days",
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun PatternMetricTile(
    label: String,
    value: String,
    detail: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.clip(RoundedCornerShape(24.dp)),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            WrappedEyebrow(text = label)
            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
            )
            if (detail.isNotBlank()) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun formatHour24(hour: Int): String =
    "${hour.coerceIn(0, 23).toString().padStart(2, '0')}:00"
