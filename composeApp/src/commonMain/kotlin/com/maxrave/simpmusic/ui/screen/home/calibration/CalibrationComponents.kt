package com.maxrave.simpmusic.ui.screen.home.calibration

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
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
import com.maxrave.simpmusic.ui.component.taste.ArtistStack
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.Check
import com.maxrave.simpmusic.ui.icon.Close
import com.maxrave.simpmusic.ui.icon.Error
import com.maxrave.simpmusic.ui.icon.Search
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.theme.desktopPanelDark
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.CalibrationArtistOption
import com.maxrave.simpmusic.viewModel.CalibrationGenreOption
import com.maxrave.simpmusic.viewModel.CalibrationStep
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.calibration_artist_deselect
import simpmusic.composeapp.generated.resources.calibration_artist_select
import simpmusic.composeapp.generated.resources.calibration_artists_hint
import simpmusic.composeapp.generated.resources.calibration_artists_selected
import simpmusic.composeapp.generated.resources.calibration_artists_subtitle
import simpmusic.composeapp.generated.resources.calibration_artists_title
import simpmusic.composeapp.generated.resources.calibration_back
import simpmusic.composeapp.generated.resources.calibration_clear_search
import simpmusic.composeapp.generated.resources.calibration_continue
import simpmusic.composeapp.generated.resources.calibration_count_minimum
import simpmusic.composeapp.generated.resources.calibration_count_ready
import simpmusic.composeapp.generated.resources.calibration_dismiss_error
import simpmusic.composeapp.generated.resources.calibration_finish
import simpmusic.composeapp.generated.resources.calibration_genre_deselect
import simpmusic.composeapp.generated.resources.calibration_genre_select
import simpmusic.composeapp.generated.resources.calibration_genre_suggested
import simpmusic.composeapp.generated.resources.calibration_genres_hint
import simpmusic.composeapp.generated.resources.calibration_genres_selected
import simpmusic.composeapp.generated.resources.calibration_genres_subtitle
import simpmusic.composeapp.generated.resources.calibration_genres_title
import simpmusic.composeapp.generated.resources.calibration_live_mix_genres
import simpmusic.composeapp.generated.resources.calibration_live_mix_label
import simpmusic.composeapp.generated.resources.calibration_pick_more_artists
import simpmusic.composeapp.generated.resources.calibration_pick_more_genres
import simpmusic.composeapp.generated.resources.calibration_progress_cd
import simpmusic.composeapp.generated.resources.calibration_remove_artist
import simpmusic.composeapp.generated.resources.calibration_saving
import simpmusic.composeapp.generated.resources.calibration_search_label
import simpmusic.composeapp.generated.resources.calibration_search_placeholder
import simpmusic.composeapp.generated.resources.calibration_similar_to
import simpmusic.composeapp.generated.resources.calibration_state_not_selected
import simpmusic.composeapp.generated.resources.calibration_state_selected
import simpmusic.composeapp.generated.resources.calibration_step_badge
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
    selectedArtists: List<CalibrationArtistOption> = emptyList(),
    selectedGenreCount: Int = 0,
) {
    val colorScheme = MaterialTheme.colorScheme
    val pageBackground = calibrationPageBackground()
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
    val backLabel = stringResource(Res.string.calibration_back)
    val progressDesc = stringResource(Res.string.calibration_progress_cd, stepIndex)
    val stackImages = remember(selectedArtists) {
        selectedArtists
            .asReversed()
            .mapNotNull { it.thumbnailUrl?.takeIf { url -> url.isNotBlank() } }
            .take(5)
    }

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
                        modifier = Modifier
                            .size(CalibrationTokens.MinTouchTarget)
                            .semantics(mergeDescendants = true) {
                                contentDescription = backLabel
                            },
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
                        text = stringResource(Res.string.calibration_step_badge, stepIndex).toUpperCase(Locale.current),
                        style = typo().labelSmall,
                        color = colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            Text(
                text = if (selectedCount >= targetMinCount) {
                    stringResource(Res.string.calibration_count_ready, selectedCount)
                } else {
                    stringResource(Res.string.calibration_count_minimum, selectedCount, targetMinCount)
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
                .background(colorScheme.surfaceContainerHighest)
                .semantics {
                    contentDescription = progressDesc
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = animatedProgress,
                        range = 0f..1f,
                    )
                },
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

        AnimatedVisibility(
            visible = selectedArtists.isNotEmpty(),
            enter = fadeIn(tween(CalibrationTokens.SELECTION_COLOR_MS)) + expandVertically(),
            exit = fadeOut(tween(140)) + shrinkVertically(),
        ) {
            Surface(
                shape = RoundedCornerShape(50),
                color = colorScheme.surfaceContainerHigh.copy(alpha = 0.78f),
                border = BorderStroke(1.dp, colorScheme.outlineVariant),
                modifier = Modifier.padding(top = 12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    if (stackImages.isNotEmpty()) {
                        ArtistStack(
                            images = stackImages,
                            size = 24.dp,
                            overlap = 7.dp,
                            ring = pageBackground,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(
                        text = stringResource(Res.string.calibration_live_mix_label),
                        style = typo().labelSmall,
                        color = colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (selectedGenreCount > 0) {
                        Text(
                            text = " · " + pluralStringResource(
                                Res.plurals.calibration_live_mix_genres,
                                selectedGenreCount,
                                selectedGenreCount,
                            ),
                            style = typo().bodySmall,
                            color = colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = stringResource(
                if (step == CalibrationStep.ARTISTS) {
                    Res.string.calibration_artists_title
                } else {
                    Res.string.calibration_genres_title
                },
            ),
            style = typo().titleLarge,
            color = colorScheme.onBackground,
            modifier = Modifier.semantics { heading() },
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = stringResource(
                if (step == CalibrationStep.ARTISTS) {
                    Res.string.calibration_artists_subtitle
                } else {
                    Res.string.calibration_genres_subtitle
                },
                targetMinCount,
            ),
            style = typo().bodyMedium,
            color = colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun CalibrationErrorBanner(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colorScheme.errorContainer,
        border = BorderStroke(1.dp, colorScheme.error.copy(alpha = 0.4f)),
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                liveRegion = LiveRegionMode.Assertive
            },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        ) {
            Icon(
                imageVector = SimpIcons.Error,
                contentDescription = null,
                tint = colorScheme.onErrorContainer,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = message,
                style = typo().bodyMedium,
                color = colorScheme.onErrorContainer,
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(CalibrationTokens.MinTouchTarget),
            ) {
                Icon(
                    imageVector = SimpIcons.Close,
                    contentDescription = stringResource(Res.string.calibration_dismiss_error),
                    tint = colorScheme.onErrorContainer,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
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
    val focusManager = LocalFocusManager.current
    val searchLabel = stringResource(Res.string.calibration_search_label)

    Surface(
        shape = RoundedCornerShape(CalibrationTokens.SearchRadius),
        color = colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = CalibrationTokens.MinTouchTarget),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = if (query.isNotEmpty() && !isSearching) 4.dp else 16.dp),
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
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = CalibrationTokens.MinTouchTarget),
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = stringResource(Res.string.calibration_search_placeholder),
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
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = searchLabel },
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
                    modifier = Modifier.size(CalibrationTokens.MinTouchTarget),
                ) {
                    Icon(
                        imageVector = SimpIcons.Close,
                        contentDescription = stringResource(Res.string.calibration_clear_search),
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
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
    val haptics = LocalHapticFeedback.current

    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        items(selectedArtists, key = { it.artistId.value }) { artist ->
            val removeLabel = stringResource(Res.string.calibration_remove_artist, artist.name)
            // Keep the visual pill compact while reserving a 48dp touch height around it.
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .heightIn(min = CalibrationTokens.MinTouchTarget)
                    .clip(RoundedCornerShape(50))
                    .clickable(onClickLabel = removeLabel) {
                        haptics.performHapticFeedback(HapticFeedbackType.ToggleOff)
                        onRemove(artist)
                    },
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = colorScheme.primaryContainer,
                    border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.6f)),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 12.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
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
                            contentDescription = null,
                            tint = colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberPressScale(interactionSource: MutableInteractionSource): Float {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) CalibrationTokens.PRESS_SCALE_DOWN else 1f,
        animationSpec = tween(durationMillis = CalibrationTokens.PRESS_SCALE_MS, easing = FastOutSlowInEasing),
        label = "calibration_press_scale",
    )
    return scale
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
    val interactionSource = remember { MutableInteractionSource() }
    val pressScale = rememberPressScale(interactionSource)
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
    val stateLabel = stringResource(
        if (isSelected) Res.string.calibration_state_selected else Res.string.calibration_state_not_selected,
    )
    val clickLabel = stringResource(
        if (isSelected) Res.string.calibration_artist_deselect else Res.string.calibration_artist_select,
        artist.name,
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .defaultMinSize(minWidth = CalibrationTokens.MinTouchTarget, minHeight = CalibrationTokens.MinTouchTarget)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(RoundedCornerShape(CalibrationTokens.GenreTileRadius))
            .semantics(mergeDescendants = true) {
                role = Role.Checkbox
                selected = isSelected
                stateDescription = stateLabel
            }
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClickLabel = clickLabel,
                onClick = onToggle,
            )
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

        val subLabel = artist.chainedFromArtist?.let {
            stringResource(Res.string.calibration_similar_to, it)
        }
        if (subLabel != null) {
            Spacer(modifier = Modifier.height(3.dp))
            Surface(
                shape = RoundedCornerShape(50),
                color = colorScheme.secondaryContainer.copy(alpha = 0.7f),
            ) {
                Text(
                    text = subLabel,
                    style = typo().bodySmall,
                    color = colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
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
    val interactionSource = remember { MutableInteractionSource() }
    val pressScale = rememberPressScale(interactionSource)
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
    val stateLabel = when {
        isSelected -> stringResource(Res.string.calibration_state_selected)
        genre.isSuggested -> stringResource(Res.string.calibration_genre_suggested)
        else -> stringResource(Res.string.calibration_state_not_selected)
    }
    val clickLabel = stringResource(
        if (isSelected) Res.string.calibration_genre_deselect else Res.string.calibration_genre_select,
        genre.label,
    )

    Surface(
        shape = RoundedCornerShape(CalibrationTokens.GenreTileRadius),
        color = bgColor,
        border = BorderStroke(if (isSelected || genre.isSuggested) 1.5.dp else 1.dp, borderColor),
        modifier = modifier
            .heightIn(min = CalibrationTokens.MinTouchTarget)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(RoundedCornerShape(CalibrationTokens.GenreTileRadius))
            .semantics(mergeDescendants = true) {
                role = Role.Checkbox
                selected = isSelected
                stateDescription = stateLabel
            }
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClickLabel = clickLabel,
                onClick = onToggle,
            ),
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
    isCompactWidth: Boolean,
    backdrop: PlatformBackdrop,
    onBackStep: () -> Unit,
    onContinue: () -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)

    val remainingArtists = (minArtists - selectedArtistCount).coerceAtLeast(0)
    val remainingGenres = (minGenres - selectedGenreCount).coerceAtLeast(0)
    val statusTitle = if (step == CalibrationStep.ARTISTS) {
        if (remainingArtists > 0) {
            pluralStringResource(Res.plurals.calibration_pick_more_artists, remainingArtists, remainingArtists)
        } else {
            pluralStringResource(Res.plurals.calibration_artists_selected, selectedArtistCount, selectedArtistCount)
        }
    } else {
        if (remainingGenres > 0) {
            pluralStringResource(Res.plurals.calibration_pick_more_genres, remainingGenres, remainingGenres)
        } else {
            pluralStringResource(Res.plurals.calibration_genres_selected, selectedGenreCount, selectedGenreCount)
        }
    }
    val statusHint = stringResource(
        if (step == CalibrationStep.ARTISTS) {
            Res.string.calibration_artists_hint
        } else {
            Res.string.calibration_genres_hint
        },
    )
    val ctaEnabled = if (step == CalibrationStep.ARTISTS) canContinue else canFinish
    val ctaLabel = when {
        isSaving -> stringResource(Res.string.calibration_saving)
        step == CalibrationStep.ARTISTS && remainingArtists > 0 ->
            pluralStringResource(Res.plurals.calibration_pick_more_artists, remainingArtists, remainingArtists)
        step == CalibrationStep.ARTISTS -> stringResource(Res.string.calibration_continue)
        remainingGenres > 0 ->
            pluralStringResource(Res.plurals.calibration_pick_more_genres, remainingGenres, remainingGenres)
        else -> stringResource(Res.string.calibration_finish)
    }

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
        val stackButtons = isCompactWidth && step == CalibrationStep.GENRES
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
        ) {
            if (stackButtons) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(text = statusTitle, style = typo().titleSmall, color = colorScheme.onSurface)
                    Text(text = statusHint, style = typo().bodySmall, color = colorScheme.onSurfaceVariant)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            onBackStep()
                        },
                        enabled = !isSaving,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, colorScheme.outlineVariant),
                        modifier = Modifier.heightIn(min = CalibrationTokens.MinTouchTarget),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                    ) {
                        Text(
                            text = stringResource(Res.string.calibration_back),
                            style = typo().titleSmall,
                            color = colorScheme.onSurface,
                        )
                    }
                    CalibrationPrimaryCta(
                        ctaLabel = ctaLabel,
                        statusTitle = statusTitle,
                        ctaEnabled = ctaEnabled,
                        isSaving = isSaving,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                            onFinish()
                        },
                    )
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (step == CalibrationStep.GENRES) {
                        OutlinedButton(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                onBackStep()
                            },
                            enabled = !isSaving,
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, colorScheme.outlineVariant),
                            modifier = Modifier.heightIn(min = CalibrationTokens.MinTouchTarget),
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                        ) {
                            Text(
                                text = stringResource(Res.string.calibration_back),
                                style = typo().titleSmall,
                                color = colorScheme.onSurface,
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = statusTitle,
                            style = typo().titleSmall,
                            color = colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = statusHint,
                            style = typo().bodySmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    CalibrationPrimaryCta(
                        ctaLabel = ctaLabel,
                        statusTitle = statusTitle,
                        ctaEnabled = ctaEnabled,
                        isSaving = isSaving,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                            if (step == CalibrationStep.ARTISTS) onContinue() else onFinish()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CalibrationPrimaryCta(
    ctaLabel: String,
    statusTitle: String,
    ctaEnabled: Boolean,
    isSaving: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Button(
        onClick = onClick,
        enabled = ctaEnabled,
        shape = RoundedCornerShape(50),
        colors = ButtonDefaults.buttonColors(
            containerColor = colorScheme.primary,
            contentColor = colorScheme.onPrimary,
            disabledContainerColor = colorScheme.surfaceContainerHighest,
            disabledContentColor = colorScheme.onSurfaceVariant,
        ),
        modifier = modifier
            .heightIn(min = CalibrationTokens.MinTouchTarget)
            .semantics {
                if (!ctaEnabled) stateDescription = statusTitle
            },
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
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
            text = ctaLabel,
            style = typo().titleSmall.copy(fontWeight = FontWeight.Bold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
