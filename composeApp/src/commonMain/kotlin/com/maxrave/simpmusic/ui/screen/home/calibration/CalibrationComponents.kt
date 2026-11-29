package com.maxrave.simpmusic.ui.screen.home.calibration

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.toUpperCase
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.kmpalette.palette.graphics.Palette
import com.kmpalette.rememberPaletteState
import com.kyant.backdrop.highlight.Highlight
import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.expect.ui.PlatformBackdrop
import com.maxrave.simpmusic.expect.ui.toImageBitmap
import com.maxrave.simpmusic.extension.rememberPaletteColor
import com.maxrave.simpmusic.getPlatform
import com.maxrave.simpmusic.ui.component.AmbientThemeGlow
import com.maxrave.simpmusic.ui.component.LiquidGlassIconButton
import com.maxrave.simpmusic.ui.component.liquidGlass
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.Check
import com.maxrave.simpmusic.ui.icon.Close
import com.maxrave.simpmusic.ui.icon.Search
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.theme.desktopPanelDark
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.CalibrationArtistOption
import com.maxrave.simpmusic.viewModel.CalibrationGenreOption
import com.maxrave.simpmusic.viewModel.CalibrationStep
import kotlin.math.abs

/** Matches [AmbientThemeGlow]'s exact page background so glow and glass backdrop never seam. */
@Composable
internal fun calibrationPageBackground(): Color {
    val backgroundColor = MaterialTheme.colorScheme.background
    val isLight = backgroundColor.luminance() > 0.5f
    return if (getPlatform() == Platform.Desktop) {
        if (isLight) MaterialTheme.colorScheme.surfaceContainer else desktopPanelDark
    } else {
        backgroundColor
    }
}

/**
 * Static theme-derived ambient glow modeled on Analytics / Mix for you: replaces the infinite
 * animated gradient with a calm top wash tinted by the most recently picked artist's artwork
 * (falling back cleanly to [MaterialTheme.colorScheme.primary]).
 */
@Composable
fun ReactiveCalibrationBackdrop(
    latestArtworkUrl: String?,
    modifier: Modifier = Modifier,
) {
    val paletteState = rememberPaletteState()
    var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var paletteUrl by remember { mutableStateOf<String?>(null) }

    // Keyed on bitmap alone (same pattern as AnalyticsScreen) so mid-load URL churn never cancels generation.
    LaunchedEffect(bitmap) {
        val bm = bitmap ?: return@LaunchedEffect
        val url = latestArtworkUrl ?: return@LaunchedEffect
        if (paletteUrl != url) {
            paletteState.generate(bm)
            paletteUrl = url
        }
    }

    val primary = MaterialTheme.colorScheme.primary
    val artworkTint = rememberPaletteColor(
        palette = paletteState.palette,
        isDark = true,
        fallback = primary,
        pick = { p -> p.extractGlowAccent(primary) },
    )
    val tint = if (latestArtworkUrl.isNullOrBlank()) primary else artworkTint

    Box(modifier = modifier.background(calibrationPageBackground())) {
        AmbientThemeGlow(tint = tint, modifier = Modifier.fillMaxWidth())

        if (!latestArtworkUrl.isNullOrBlank()) {
            // Reads the cached 64x64 artist avatar without reserving visual space in the header.
            AsyncImage(
                model = ImageRequest.Builder(LocalPlatformContext.current)
                    .data(latestArtworkUrl)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .diskCacheKey(latestArtworkUrl)
                    .size(64)
                    .build(),
                contentDescription = null,
                onSuccess = { bitmap = it.result.image.toImageBitmap() },
                modifier = Modifier.size(1.dp).alpha(0f),
            )
        }
    }
}

private fun Palette.extractGlowAccent(fallback: Color): Color {
    val rgb =
        getVibrantColor(0).takeIf { it != 0 }
            ?: getDominantColor(0).takeIf { it != 0 }
            ?: getMutedColor(0).takeIf { it != 0 }
            ?: return fallback
    return Color(rgb)
}

@Composable
fun CalibrationTopHeader(
    step: CalibrationStep,
    selectedCount: Int,
    targetMinCount: Int,
    isEditMode: Boolean,
    backdrop: PlatformBackdrop,
    onDismiss: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val stepIndex = if (step == CalibrationStep.ARTISTS) 1 else 2
    val progressTarget = when (step) {
        CalibrationStep.ARTISTS -> (selectedCount.toFloat() / targetMinCount.coerceAtLeast(1)).coerceIn(0f, 1f) * 0.5f
        CalibrationStep.GENRES -> 0.5f + (selectedCount.toFloat() / targetMinCount.coerceAtLeast(1)).coerceIn(0f, 1f) * 0.5f
    }
    val animatedProgress by animateFloatAsState(
        targetValue = progressTarget.coerceIn(0.08f, 1f),
        animationSpec = tween(durationMillis = CalibrationTokens.PROGRESS_ANIM_MS, easing = FastOutSlowInEasing),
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
                    LiquidGlassIconButton(
                        backdrop = backdrop,
                        imageVector = SimpIcons.ArrowBackIosNew,
                        tint = colorScheme.onSurface,
                        highlight = Highlight(width = CalibrationTokens.GlassRimWidth),
                        modifier = Modifier.size(CalibrationTokens.MinTouchTarget),
                        onClick = onDismiss,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, colorScheme.outlineVariant),
                ) {
                    Text(
                        text = "Step $stepIndex of 2".toUpperCase(Locale.current),
                        style = typo().labelSmall,
                        color = colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            Text(
                text = if (selectedCount >= targetMinCount) {
                    "$selectedCount selected · Ready"
                } else {
                    "$selectedCount / $targetMinCount minimum"
                },
                style = typo().labelSmall,
                color = if (selectedCount >= targetMinCount) colorScheme.primary else colorScheme.onSurfaceVariant,
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(50))
                .background(colorScheme.surfaceContainerHighest),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animatedProgress)
                    .height(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(
                        Brush.horizontalGradient(
                            listOf(colorScheme.primary, colorScheme.tertiary),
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
            style = typo().titleLarge,
            color = colorScheme.onBackground,
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = if (step == CalibrationStep.ARTISTS) {
                "Select at least $targetMinCount artists. Tap an artist to reveal similar voices."
            } else {
                "Select $targetMinCount or more genres to calibrate your daily Quick Picks."
            },
            style = typo().bodyMedium,
            color = colorScheme.onSurfaceVariant,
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
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(CalibrationTokens.SearchRadius),
        color = colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .height(50.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
        ) {
            Icon(
                imageVector = SimpIcons.Search,
                contentDescription = null,
                tint = colorScheme.onSurfaceVariant,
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
                        color = colorScheme.onSurfaceVariant,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = typo().bodyMedium.copy(color = colorScheme.onSurface),
                    cursorBrush = SolidColor(colorScheme.primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (isSearching) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    color = colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            } else if (query.isNotEmpty()) {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = SimpIcons.Close,
                        contentDescription = "Clear search",
                        tint = colorScheme.onSurfaceVariant,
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
    if (selectedArtists.isEmpty()) return
    val colorScheme = MaterialTheme.colorScheme
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 2.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        items(selectedArtists, key = { it.artistId.value }) { artist ->
            Surface(
                shape = RoundedCornerShape(50),
                color = colorScheme.primaryContainer,
                border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.6f)),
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
                        style = typo().labelSmall,
                        color = colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = SimpIcons.Close,
                        contentDescription = "Remove ${artist.name}",
                        tint = colorScheme.onPrimaryContainer,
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
    circleMaxSize: Dp,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val pageBackground = calibrationPageBackground()
    val scale by animateFloatAsState(
        targetValue = if (isSelected) CalibrationTokens.SELECTION_SCALE_SELECTED else 1.0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "artist_tile_scale",
    )
    val ringColor by animateColorAsState(
        targetValue = if (isSelected) colorScheme.primary else colorScheme.outlineVariant,
        animationSpec = tween(durationMillis = CalibrationTokens.SELECTION_COLOR_MS),
        label = "artist_ring_color",
    )

    val containerColors = listOf(
        colorScheme.primaryContainer to colorScheme.onPrimaryContainer,
        colorScheme.secondaryContainer to colorScheme.onSecondaryContainer,
        colorScheme.tertiaryContainer to colorScheme.onTertiaryContainer,
        colorScheme.surfaceContainerHighest to colorScheme.onSurface,
    )
    val (fallbackBg, fallbackFg) = remember(artist.artistId.value, colorScheme) {
        containerColors[abs(artist.artistId.value.hashCode()) % containerColors.size]
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(RoundedCornerShape(CalibrationTokens.GenreTileRadius))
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
                .fillMaxWidth()
                .widthIn(max = circleMaxSize)
                .aspectRatio(1f)
                .scale(scale),
        ) {
            var imageFailed by remember(artist.thumbnailUrl) { mutableStateOf(false) }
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
                    .background(fallbackBg)
                    .border(
                        width = if (isSelected) CalibrationTokens.SelectionRingWidth else 1.dp,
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
                        style = typo().titleMedium,
                        color = fallbackFg,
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
                        .background(colorScheme.primary)
                        .border(2.dp, pageBackground, CircleShape),
                ) {
                    Icon(
                        imageVector = SimpIcons.Check,
                        contentDescription = null,
                        tint = colorScheme.onPrimary,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = artist.name,
            style = typo().titleSmall.copy(
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (isSelected) colorScheme.onBackground else colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )

        val subLabel = artist.chainedFromArtist?.let { "Similar to $it" }
        if (subLabel != null) {
            Text(
                text = subLabel,
                style = typo().bodySmall,
                color = colorScheme.primary,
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
    val colorScheme = MaterialTheme.colorScheme
    val bgColor by animateColorAsState(
        targetValue = when {
            isSelected -> colorScheme.primaryContainer
            genre.isSuggested -> colorScheme.secondaryContainer.copy(alpha = 0.55f)
            else -> colorScheme.surfaceContainerHigh
        },
        animationSpec = tween(durationMillis = CalibrationTokens.SELECTION_COLOR_MS),
        label = "genre_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            isSelected -> colorScheme.primary
            genre.isSuggested -> colorScheme.secondary
            else -> colorScheme.outlineVariant
        },
        animationSpec = tween(durationMillis = CalibrationTokens.SELECTION_COLOR_MS),
        label = "genre_border",
    )
    val labelColor = if (isSelected) colorScheme.onPrimaryContainer else colorScheme.onSurface

    Surface(
        shape = RoundedCornerShape(CalibrationTokens.GenreTileRadius),
        color = bgColor,
        border = BorderStroke(if (isSelected || genre.isSuggested) 1.5.dp else 1.dp, borderColor),
        modifier = modifier
            .clip(RoundedCornerShape(CalibrationTokens.GenreTileRadius))
            .semantics {
                role = Role.Checkbox
                selected = isSelected
                contentDescription = genre.label
            }
            .clickable(onClick = onToggle),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            if (isSelected) {
                Icon(
                    imageVector = SimpIcons.Check,
                    contentDescription = null,
                    tint = labelColor,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
            } else if (genre.isSuggested) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(colorScheme.secondary),
                )
                Spacer(modifier = Modifier.width(7.dp))
            }

            Text(
                text = genre.label,
                style = typo().bodyMedium.copy(
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = labelColor,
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
    backdrop: PlatformBackdrop,
    onBackStep: () -> Unit,
    onContinue: () -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    Surface(
        color = Color.Transparent,
        border = BorderStroke(1.dp, colorScheme.outlineVariant),
        shape = shape,
        modifier = modifier
            .fillMaxWidth()
            .liquidGlass(
                backdrop = backdrop,
                shape = shape,
                interactive = false,
                highlight = Highlight(width = CalibrationTokens.GlassRimWidth),
            ),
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
                    border = BorderStroke(1.dp, colorScheme.outlineVariant),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                ) {
                    Text(
                        text = "Back",
                        style = typo().titleSmall,
                        color = colorScheme.onSurface,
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
                        style = typo().titleSmall,
                        color = colorScheme.onSurface,
                    )
                    Text(
                        text = "No limit — pick as many as you like",
                        style = typo().bodySmall,
                        color = colorScheme.onSurfaceVariant,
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
                        style = typo().titleSmall,
                        color = colorScheme.onSurface,
                    )
                    Text(
                        text = "Matched from your selected artists",
                        style = typo().bodySmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
            }

            val ctaEnabled = if (step == CalibrationStep.ARTISTS) canContinue else canFinish
            Button(
                onClick = if (step == CalibrationStep.ARTISTS) onContinue else onFinish,
                enabled = ctaEnabled,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colorScheme.primary,
                    contentColor = colorScheme.onPrimary,
                    disabledContainerColor = colorScheme.surfaceContainerHighest,
                    disabledContentColor = colorScheme.onSurfaceVariant,
                ),
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
            ) {
                if (isSaving) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = colorScheme.onPrimary,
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
                    style = typo().titleSmall.copy(fontWeight = FontWeight.Bold),
                )
            }
        }
    }
}
