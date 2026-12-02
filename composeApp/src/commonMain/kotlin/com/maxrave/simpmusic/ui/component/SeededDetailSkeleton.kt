package com.maxrave.simpmusic.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.maxrave.simpmusic.extension.artworkScrimBrush
import com.maxrave.simpmusic.extension.getScreenSizeInfo
import com.maxrave.simpmusic.extension.rgbFactor
import com.maxrave.simpmusic.extension.shimmer
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.theme.LocalAppColors
import com.maxrave.simpmusic.ui.theme.typo
import com.streamify.navigation.DestinationSeed
import com.streamify.navigation.sharedHero

/**
 * Computes the Frame-0 page background color from an optional [DestinationSeed.dominantColorArgb]
 * so seeded loading headers and hydrated detail screens share the same base tone.
 */
fun seededBackgroundColor(
    seed: DestinationSeed?,
    isDark: Boolean,
    fallback: Color,
): Color {
    val argb = seed?.dominantColorArgb ?: return fallback
    val base = Color(argb)
    return if (isDark) base.rgbFactor(0.24f) else lerp(base, Color.White, 0.86f)
}

/**
 * Header-first seeded loading layout for detail screens (Album, Playlist) so Frame 0
 * renders the tapped artwork, title, and dominant tint instead of a bare spinner.
 */
@Composable
fun SeededDetailLoadingSkeleton(
    seed: DestinationSeed?,
    isDark: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    enableSharedHero: Boolean = true,
) {
    val fallbackBg = if (isDark) Color.Black else Color(0xFFFAFAFA)
    val pageBg = remember(seed?.entityId, seed?.dominantColorArgb, isDark, fallbackBg) {
        seededBackgroundColor(seed, isDark, fallbackBg)
    }
    val screenInfo = getScreenSizeInfo()
    val headerHeight = (screenInfo.hDP * 0.42f).coerceIn(240f, 380f).dp
    val shimmerColor = LocalAppColors.current.shimmerBackground
    val contentColor = if (isDark) Color.White else MaterialTheme.colorScheme.onBackground

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(pageBg),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(headerHeight),
        ) {
            if (!seed?.artworkUrl.isNullOrBlank()) {
                val context = LocalPlatformContext.current
                val request = remember(seed?.artworkUrl, seed?.artworkCacheKey, context) {
                    ImageRequest
                        .Builder(context)
                        .data(seed?.artworkUrl)
                        .apply {
                            seed?.artworkCacheKey?.let { placeholderMemoryCacheKey(it) }
                        }
                        .diskCachePolicy(CachePolicy.ENABLED)
                        .memoryCachePolicy(CachePolicy.ENABLED)
                        .build()
                }
                val heroModifier = if (enableSharedHero) {
                    seed?.heroKey?.let { Modifier.sharedHero(it) } ?: Modifier
                } else {
                    Modifier
                }
                if (seed?.isCircularArtwork == true) {
                    AsyncImage(
                        model = request,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size((headerHeight * 0.62f).coerceIn(136.dp, 220.dp))
                            .align(Alignment.Center)
                            .clip(CircleShape)
                            .then(heroModifier),
                    )
                } else {
                    AsyncImage(
                        model = request,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .then(heroModifier),
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(shimmerColor.copy(alpha = 0.35f))
                        .shimmer(),
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(headerHeight * 0.55f)
                    .align(Alignment.BottomCenter)
                    .background(artworkScrimBrush(pageBg)),
            )

            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(start = 12.dp, top = 8.dp)
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.36f)),
            ) {
                Icon(
                    imageVector = SimpIcons.ArrowBackIosNew,
                    contentDescription = "Back",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                if (!seed?.title.isNullOrBlank()) {
                    Text(
                        text = seed?.title.orEmpty(),
                        style = typo().headlineMedium,
                        color = contentColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.65f)
                            .height(26.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(shimmerColor)
                            .shimmer(),
                    )
                }
                if (!seed?.subtitle.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = seed?.subtitle.orEmpty(),
                        style = typo().bodyMedium,
                        color = contentColor.copy(alpha = 0.72f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        SeededListLoadingSkeleton(
            rowCount = 7,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

/**
 * Calm tracklist/grid skeleton used below seeded headers or inside list screens like MoodScreen.
 */
@Composable
fun SeededListLoadingSkeleton(
    rowCount: Int = 8,
    modifier: Modifier = Modifier,
) {
    val shimmerColor = LocalAppColors.current.shimmerBackground
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        repeat(rowCount) { index ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(shimmerColor)
                        .shimmer(),
                )
                Spacer(Modifier.width(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(if (index % 2 == 0) 0.68f else 0.54f)
                            .height(14.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(shimmerColor)
                            .shimmer(),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.4f)
                            .height(12.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(shimmerColor.copy(alpha = 0.75f))
                            .shimmer(),
                    )
                }
            }
        }
    }
}
