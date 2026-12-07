package com.maxrave.simpmusic.ui.screen.home.wrapped.cards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maxrave.simpmusic.ui.component.ExpressiveCornerBackdrop
import com.maxrave.simpmusic.ui.screen.home.wrapped.WrappedTokens
import com.maxrave.simpmusic.viewModel.WrappedYear

/**
 * Top-12 Artist Mix collage chapter using [WrappedArtwork] scanlines and draw-phase
 * [ExpressiveCornerBackdrop].
 */
@Composable
fun WrappedArtistMixCard(
    wrapped: WrappedYear,
    modifier: Modifier = Modifier,
) {
    val mixArtists = wrapped.snapshot?.topArtists?.take(12)
        ?: wrapped.topArtists.map {
            com.streamify.wrapped.WrappedArtistStat(
                rank = it.rank,
                canonicalKey = it.artist.channelId,
                channelId = it.artist.channelId,
                name = it.artist.name,
                thumbUrl = it.artist.thumbnails,
                measuredPlayCount = it.playCount,
                unmeasuredPlayCount = 0,
                measuredPlayTimeMs = it.listenedSeconds * 1000L,
            )
        }

    Box(modifier = modifier.fillMaxSize()) {
        ExpressiveCornerBackdrop(
            accentColor = MaterialTheme.colorScheme.tertiary,
            isDark = true,
            modifier = Modifier.fillMaxSize(),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = WrappedTokens.ScreenPadding, vertical = 24.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            WrappedEyebrow(text = "YOUR ARTIST MIX")
            Spacer(Modifier.height(10.dp))
            Text(
                text = "${mixArtists.size} voices shaped ${wrapped.year}",
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                ),
            )
            Spacer(Modifier.height(18.dp))
            val rows = mixArtists.chunked(3)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rows.forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        rowItems.forEach { artist ->
                            Column(
                                modifier = Modifier.weight(1f),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                WrappedArtwork(
                                    url = artist.thumbUrl,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f)
                                        .clip(RoundedCornerShape(18.dp)),
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = artist.name,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        repeat(3 - rowItems.size) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}
