package com.maxrave.simpmusic.ui.screen.home.calibration

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.Check
import com.maxrave.simpmusic.ui.icon.Close
import com.maxrave.simpmusic.ui.icon.Search
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.CalibrationArtistOption
import com.maxrave.simpmusic.viewModel.CalibrationGenreOption
import com.maxrave.simpmusic.viewModel.CalibrationStep
import kotlin.math.abs

@Composable
fun PrismaticCalibrationBackdrop(
    modifier: Modifier = Modifier,
) {
    val theme = LocalCalibrationTheme.current
    val transition = rememberInfiniteTransition(label = "calibration_backdrop")
    val drift by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "calibration_drift",
    )

    Box(modifier = modifier.background(theme.backdropBase)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        theme.haloPrimary.copy(alpha = 0.16f + 0.04f * drift),
                        Color.Transparent,
                    ),
                    center = Offset(size.width * (0.22f + 0.08f * drift), size.height * 0.16f),
                    radius = size.maxDimension * 0.55f,
                ),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        theme.haloSecondary.copy(alpha = 0.11f + 0.03f * (1f - drift)),
                        Color.Transparent,
                    ),
                    center = Offset(size.width * (0.82f - 0.06f * drift), size.height * 0.34f),
                    radius = size.maxDimension * 0.48f,
                ),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        theme.haloTertiary.copy(alpha = 0.08f),
                        Color.Transparent,
                    ),
                    center = Offset(size.width * 0.50f, size.height * 0.88f),
                    radius = size.maxDimension * 0.50f,
                ),
            )
        }
    }
}

@Composable
fun CalibrationTopHeader(
    step: CalibrationStep,
    selectedCount: Int,
    targetMinCount: Int,
    isEditMode: Boolean,
    onDismiss: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val theme = LocalCalibrationTheme.current
    val stepIndex = if (step == CalibrationStep.ARTISTS) 1 else 2
    val progressTarget = when (step) {
        CalibrationStep.ARTISTS -> (selectedCount.toFloat() / targetMinCount.coerceAtLeast(1)).coerceIn(0f, 1f) * 0.5f
        CalibrationStep.GENRES -> 0.5f + (selectedCount.toFloat() / targetMinCount.coerceAtLeast(1)).coerceIn(0f, 1f) * 0.5f
    }
    val animatedProgress by animateFloatAsState(
        targetValue = progressTarget.coerceIn(0.08f, 1f),
        animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        label = "calibration_progress",
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isEditMode && onDismiss != null) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = SimpIcons.ArrowBackIosNew,
                            contentDescription = "Back",
                            tint = theme.textPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = theme.tileSurface,
                    border = BorderStroke(1.dp, theme.tileBorder),
                ) {
                    Text(
                        text = "STEP $stepIndex OF 2",
                        style = typo().bodySmall.copy(
                            fontSize = 11.sp,
                            letterSpacing = 1.1.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = theme.tileSelectedRing,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
            }

            Text(
                text = if (selectedCount >= targetMinCount) {
                    "$selectedCount selected · Ready"
                } else {
                    "$selectedCount / $targetMinCount minimum"
                },
                style = typo().bodySmall.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                color = if (selectedCount >= targetMinCount) theme.tileSelectedRing else theme.textSecondary,
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(50))
                .background(theme.progressTrack),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animatedProgress)
                    .height(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(
                        Brush.horizontalGradient(
                            listOf(theme.haloPrimary, theme.haloSecondary),
                        ),
                    ),
            )
        }

        Spacer(modifier = Modifier.height(18.dp))

        Text(
            text = if (step == CalibrationStep.ARTISTS) {
                "Choose artists you love"
            } else {
                "Pick your core sounds"
            },
            style = typo().titleLarge.copy(
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.3).sp,
            ),
            color = theme.textPrimary,
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = if (step == CalibrationStep.ARTISTS) {
                "Select at least $targetMinCount artists. Tap an artist to reveal similar voices."
            } else {
                "Select $targetMinCount or more genres to calibrate your daily Quick Picks."
            },
            style = typo().bodyMedium.copy(fontSize = 14.sp),
            color = theme.textSecondary,
        )
    }
}

@Composable
fun CalibrationSearchField(
    query: String,
    isSearching: Boolean,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val theme = LocalCalibrationTheme.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = theme.searchFieldBg,
        border = BorderStroke(1.dp, theme.searchFieldBorder),
        modifier = modifier
            .fillMaxWidth()
            .height(50.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp),
        ) {
            Icon(
                imageVector = SimpIcons.Search,
                contentDescription = null,
                tint = theme.textMuted,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier.weight(1f),
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = "Search any artist...",
                        style = typo().bodyMedium,
                        color = theme.textMuted,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = typo().bodyMedium.copy(color = theme.textPrimary),
                    cursorBrush = SolidColor(theme.tileSelectedRing),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (isSearching) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    color = theme.tileSelectedRing,
                    modifier = Modifier.size(18.dp),
                )
            } else if (query.isNotEmpty()) {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = SimpIcons.Close,
                        contentDescription = "Clear search",
                        tint = theme.textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun SelectedArtistChipsRow(
    selectedArtists: List<CalibrationArtistOption>,
    onRemove: (CalibrationArtistOption) -> Unit,
    modifier: Modifier = Modifier,
) {
    val theme = LocalCalibrationTheme.current
    if (selectedArtists.isEmpty()) return
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 2.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        items(selectedArtists, key = { it.artistId.value }) { artist ->
            Surface(
                shape = RoundedCornerShape(50),
                color = theme.tileSelectedGlow,
                border = BorderStroke(1.dp, theme.tileSelectedRing.copy(alpha = 0.65f)),
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable { onRemove(artist) },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                ) {
                    Text(
                        text = artist.name,
                        style = typo().bodySmall.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                        color = theme.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = SimpIcons.Close,
                        contentDescription = "Remove ${artist.name}",
                        tint = theme.textSecondary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun ArtistCircleTile(
    artist: CalibrationArtistOption,
    isSelected: Boolean,
    circleSize: Dp,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val theme = LocalCalibrationTheme.current
    val scale by animateFloatAsState(
        targetValue = if (isSelected) theme.selectionScaleSelected else 1.0f,
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "artist_tile_scale",
    )
    val ringColor by animateColorAsState(
        targetValue = if (isSelected) theme.tileSelectedRing else theme.tileBorder,
        animationSpec = tween(durationMillis = 180),
        label = "artist_ring_color",
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .semantics {
                role = Role.Checkbox
                selected = isSelected
                contentDescription = artist.name
            }
            .clickable(onClick = onToggle)
            .padding(vertical = 6.dp, horizontal = 4.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(circleSize)
                .scale(scale),
        ) {
            var imageFailed by remember(artist.thumbnailUrl) { mutableStateOf(false) }
            val fallbackColor = remember(artist.artistId.value) {
                CalibrationMonogramPalette[abs(artist.artistId.value.hashCode()) % CalibrationMonogramPalette.size]
            }
            val initials = remember(artist.name) {
                artist.name
                    .trim()
                    .split(" ")
                    .filter { it.isNotEmpty() }
                    .take(2)
                    .joinToString("") { it.first().uppercaseChar().toString() }
                    .ifEmpty { "♪" }
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(fallbackColor.copy(alpha = 0.28f))
                    .border(
                        width = if (isSelected) 2.5.dp else 1.dp,
                        color = ringColor,
                        shape = CircleShape,
                    ),
            ) {
                if (!artist.thumbnailUrl.isNullOrBlank() && !imageFailed) {
                    AsyncImage(
                        model = artist.thumbnailUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        onError = { imageFailed = true },
                        modifier = Modifier.fillMaxSize().clip(CircleShape),
                    )
                } else {
                    Text(
                        text = initials,
                        style = typo().titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp,
                        ),
                        color = theme.textPrimary,
                    )
                }
            }

            if (isSelected) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(theme.badgeBg)
                        .border(2.dp, theme.backdropBase, CircleShape),
                ) {
                    Icon(
                        imageVector = SimpIcons.Check,
                        contentDescription = null,
                        tint = theme.badgeIcon,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = artist.name,
            style = typo().bodySmall.copy(
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (isSelected) theme.textPrimary else theme.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )

        val subLabel = artist.chainedFromArtist?.let { "Similar to $it" }
        if (subLabel != null) {
            Text(
                text = subLabel,
                style = typo().bodySmall.copy(fontSize = 10.sp),
                color = theme.tileSelectedRing.copy(alpha = 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
fun GenrePillChip(
    genre: CalibrationGenreOption,
    isSelected: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val theme = LocalCalibrationTheme.current
    val bgColor by animateColorAsState(
        targetValue = if (isSelected) theme.pillSelectedBg else theme.pillDefaultBg,
        animationSpec = tween(durationMillis = 180),
        label = "genre_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            isSelected -> theme.pillSelectedBorder
            genre.isSuggested -> theme.pillSuggestedBorder
            else -> theme.pillDefaultBorder
        },
        animationSpec = tween(durationMillis = 180),
        label = "genre_border",
    )

    Surface(
        shape = RoundedCornerShape(50),
        color = bgColor,
        border = BorderStroke(if (isSelected || genre.isSuggested) 1.25.dp else 1.dp, borderColor),
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .semantics {
                role = Role.Checkbox
                selected = isSelected
                contentDescription = genre.label
            }
            .clickable(onClick = onToggle),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            if (isSelected) {
                Icon(
                    imageVector = SimpIcons.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
            } else if (genre.isSuggested) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(theme.haloSecondary),
                )
                Spacer(modifier = Modifier.width(7.dp))
            }

            Text(
                text = genre.label,
                style = typo().bodyMedium.copy(
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (isSelected) Color.White else theme.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun CalibrationFloatingFooter(
    step: CalibrationStep,
    selectedArtistCount: Int,
    minArtists: Int,
    selectedGenreCount: Int,
    minGenres: Int,
    canContinue: Boolean,
    canFinish: Boolean,
    isSaving: Boolean,
    onBackStep: () -> Unit,
    onContinue: () -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val theme = LocalCalibrationTheme.current
    Surface(
        color = theme.footerBg,
        border = BorderStroke(1.dp, theme.footerBorder),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
        ) {
            if (step == CalibrationStep.GENRES) {
                OutlinedButton(
                    onClick = onBackStep,
                    enabled = !isSaving,
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, theme.tileBorder),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                ) {
                    Text(
                        text = "Back",
                        style = typo().titleSmall.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                        color = theme.textPrimary,
                    )
                }
            } else {
                Column(modifier = Modifier.weight(1f)) {
                    val remaining = (minArtists - selectedArtistCount).coerceAtLeast(0)
                    Text(
                        text = if (remaining > 0) {
                            "Pick $remaining more artist${if (remaining == 1) "" else "s"}"
                        } else {
                            "$selectedArtistCount artists selected"
                        },
                        style = typo().titleSmall.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                        color = theme.textPrimary,
                    )
                    Text(
                        text = "No limit — pick as many as you like",
                        style = typo().bodySmall.copy(fontSize = 11.sp),
                        color = theme.textMuted,
                    )
                }
            }

            if (step == CalibrationStep.GENRES) {
                val remainingG = (minGenres - selectedGenreCount).coerceAtLeast(0)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (remainingG > 0) {
                            "Pick $remainingG more genre${if (remainingG == 1) "" else "s"}"
                        } else {
                            "$selectedGenreCount genres selected"
                        },
                        style = typo().titleSmall.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                        color = theme.textPrimary,
                    )
                    Text(
                        text = "Pink dots mark smart matches",
                        style = typo().bodySmall.copy(fontSize = 11.sp),
                        color = theme.textMuted,
                    )
                }
            }

            val ctaEnabled = if (step == CalibrationStep.ARTISTS) canContinue else canFinish
            Button(
                onClick = if (step == CalibrationStep.ARTISTS) onContinue else onFinish,
                enabled = ctaEnabled,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = theme.ctaActiveBg,
                    contentColor = theme.ctaActiveContent,
                    disabledContainerColor = theme.ctaDisabledBg,
                    disabledContentColor = theme.ctaDisabledContent,
                ),
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
            ) {
                if (isSaving) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = theme.ctaActiveContent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(
                    text = when {
                        isSaving -> "Tuning…"
                        step == CalibrationStep.ARTISTS -> "Continue"
                        else -> "Build my feed"
                    },
                    style = typo().titleSmall.copy(fontSize = 14.sp, fontWeight = FontWeight.Bold),
                )
            }
        }
    }
}
