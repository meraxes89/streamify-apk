package com.maxrave.simpmusic.ui.screen.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.items as rowItems
import androidx.compose.foundation.lazy.itemsIndexed as columnItemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.simpmusic.expect.ui.PlatformBackdrop
import com.maxrave.simpmusic.expect.ui.layerBackdrop
import com.maxrave.simpmusic.ui.theme.LocalLiquidGlassEnabled
import com.maxrave.simpmusic.expect.ui.rememberBackdrop
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.TipsAndUpdates
import com.maxrave.simpmusic.ui.screen.home.calibration.ArtistCircleTile
import com.maxrave.simpmusic.ui.screen.home.calibration.CalibrationErrorBanner
import com.maxrave.simpmusic.ui.screen.home.calibration.CalibrationFloatingFooter
import com.maxrave.simpmusic.ui.screen.home.calibration.CalibrationHeroIntro
import com.maxrave.simpmusic.ui.screen.home.calibration.CalibrationSearchField
import com.maxrave.simpmusic.ui.screen.home.calibration.CalibrationTokens
import com.maxrave.simpmusic.ui.screen.home.calibration.CalibrationTopHeader
import com.maxrave.simpmusic.ui.screen.home.calibration.GenreCategoryFilterBar
import com.maxrave.simpmusic.ui.screen.home.calibration.GenrePillChip
import com.maxrave.simpmusic.ui.screen.home.calibration.ReactiveCalibrationBackdrop
import com.maxrave.simpmusic.ui.screen.home.calibration.calibrationPageBackground
import com.maxrave.simpmusic.ui.theme.AppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.LocalAppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.LocalReduceMotion
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.CalibrationSelectionEngine
import com.maxrave.simpmusic.viewModel.CalibrationStep
import com.maxrave.simpmusic.viewModel.TasteCalibrationEffect
import com.maxrave.simpmusic.viewModel.TasteCalibrationIntent
import com.maxrave.simpmusic.viewModel.TasteCalibrationUiState
import com.maxrave.simpmusic.viewModel.TasteCalibrationViewModel
import com.streamify.brain.api.GenreId
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.calibration_clear_search
import simpmusic.composeapp.generated.resources.calibration_empty_genre_filter
import simpmusic.composeapp.generated.resources.calibration_empty_pool
import simpmusic.composeapp.generated.resources.calibration_empty_search_hint
import simpmusic.composeapp.generated.resources.calibration_empty_search_title
import simpmusic.composeapp.generated.resources.calibration_more_genres_title
import simpmusic.composeapp.generated.resources.calibration_save_failed
import simpmusic.composeapp.generated.resources.calibration_suggested_genres_title

@Composable
fun TasteCalibrationScreen(
    isEditMode: Boolean = false,
    onCompleted: () -> Unit,
    onDismiss: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    viewModel: TasteCalibrationViewModel = koinViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(isEditMode) {
        viewModel.initialize(isEditMode)
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                TasteCalibrationEffect.CalibrationSaved -> onCompleted()
            }
        }
    }

    TasteCalibrationContent(
        state = uiState,
        onIntent = viewModel::onIntent,
        onDismiss = onDismiss,
        modifier = modifier,
    )
}

/**
 * Pure stateless UI for Taste Calibration.
 * Adapts smoothly across narrow phones (320dp+), standard phones, tablets, and Desktop windows.
 */
@Composable
fun TasteCalibrationContent(
    state: TasteCalibrationUiState,
    onIntent: (TasteCalibrationIntent) -> Unit,
    onDismiss: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val windowSize = LocalAppWindowSizeClass.current
    val isCompact = windowSize == AppWindowSizeClass.Compact
    val latestArtworkUrl = state.selectedArtists.lastOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
    // Sibling architecture: the ambient glow feeds chromeBackdrop so glass chrome refracts live tint without render loops.
    val chromeBackdrop = rememberBackdrop(calibrationPageBackground())

    Box(modifier = modifier.fillMaxSize()) {
        ReactiveCalibrationBackdrop(
            latestArtworkUrl = latestArtworkUrl,
            modifier = Modifier
                .fillMaxSize()
                .then(if (LocalLiquidGlassEnabled.current) Modifier.layerBackdrop(chromeBackdrop) else Modifier),
        )

        if (isCompact) {
            CalibrationScaffoldBody(
                state = state,
                windowSize = windowSize,
                backdrop = chromeBackdrop,
                onIntent = onIntent,
                onDismiss = onDismiss,
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .imePadding(),
            )
        } else {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .imePadding()
                    .padding(horizontal = 24.dp, vertical = 20.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(CalibrationTokens.ExpandedCardRadius),
                    color = colorScheme.surfaceContainerLow.copy(alpha = 0.92f),
                    border = BorderStroke(1.dp, colorScheme.outlineVariant),
                    modifier = Modifier
                        .widthIn(max = CalibrationTokens.ExpandedCardMaxWidth)
                        .fillMaxWidth()
                        .fillMaxHeight(0.92f)
                        .clip(RoundedCornerShape(CalibrationTokens.ExpandedCardRadius)),
                ) {
                    CalibrationScaffoldBody(
                        state = state,
                        windowSize = windowSize,
                        backdrop = chromeBackdrop,
                        onIntent = onIntent,
                        onDismiss = onDismiss,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

@Composable
private fun CalibrationScaffoldBody(
    state: TasteCalibrationUiState,
    windowSize: AppWindowSizeClass,
    backdrop: PlatformBackdrop,
    onIntent: (TasteCalibrationIntent) -> Unit,
    onDismiss: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val pageBackground = calibrationPageBackground()
    val isCompact = windowSize == AppWindowSizeClass.Compact
    val horizontalPadding = if (isCompact) {
        CalibrationTokens.ScreenPaddingCompact
    } else {
        CalibrationTokens.ScreenPaddingExpanded
    }
    val fallbackCategory = stringResource(Res.string.calibration_more_genres_title)
    val filterCategories = remember(state.genrePool, fallbackCategory) {
        CalibrationSelectionEngine.extractGenreFilterCategories(state.genrePool, fallbackCategory)
    }
    val hasSuggestedGenres = remember(state.genrePool) { state.genrePool.any { it.isSuggested } }

    var topChromeHeightPx by remember { mutableIntStateOf(0) }
    var dockHeightPx by remember { mutableIntStateOf(0) }
    val topOverlayPadding = if (topChromeHeightPx > 0) {
        with(density) { topChromeHeightPx.toDp() }
    } else {
        132.dp
    }
    val bottomOverlayPadding = if (dockHeightPx > 0) {
        with(density) { dockHeightPx.toDp() }
    } else {
        104.dp
    }

    val reduceMotion = LocalReduceMotion.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    // Content bleeds full-height beneath translucent floating header & detached glass mix dock.
    // Traversal indices restore top-to-bottom accessibility focus order without altering z-order.
    Box(
        modifier = modifier
            .fillMaxSize()
            .semantics { isTraversalGroup = true },
    ) {
        AnimatedContent(
            targetState = state.step,
            transitionSpec = {
                if (reduceMotion) {
                    fadeIn(snap()).togetherWith(fadeOut(snap()))
                } else {
                    val forward = targetState == CalibrationStep.GENRES
                    val sign = calibrationStepSlideSign(forward = forward, isRtl = isRtl)
                    (slideInHorizontally { width -> sign * (width / 4) } + fadeIn())
                        .togetherWith(slideOutHorizontally { width -> -sign * (width / 4) } + fadeOut())
                }
            },
            label = "calibration_step_transition",
            modifier = Modifier
                .fillMaxSize()
                .semantics {
                    isTraversalGroup = true
                    traversalIndex = 1f
                },
        ) { step ->
            when (step) {
                CalibrationStep.ARTISTS -> ArtistsStepBody(
                    state = state,
                    windowSize = windowSize,
                    horizontalPadding = horizontalPadding,
                    topContentPadding = topOverlayPadding,
                    bottomContentPadding = bottomOverlayPadding,
                    onIntent = onIntent,
                )
                CalibrationStep.GENRES -> GenresStepBody(
                    state = state,
                    horizontalPadding = horizontalPadding,
                    topContentPadding = topOverlayPadding,
                    bottomContentPadding = bottomOverlayPadding,
                    onIntent = onIntent,
                )
            }
        }

        // Top floating chrome (step badge + progress + search or category filter) over subtle fade scrim.
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .semantics {
                    isTraversalGroup = true
                    traversalIndex = 0f
                }
                .background(
                    Brush.verticalGradient(
                        0f to pageBackground.copy(alpha = 0.94f),
                        0.72f to pageBackground.copy(alpha = 0.72f),
                        1f to Color.Transparent,
                    ),
                )
                .onSizeChanged { topChromeHeightPx = it.height }
                .padding(top = 14.dp, bottom = 12.dp),
        ) {
            CalibrationTopHeader(
                step = state.step,
                selectedCount = if (state.step == CalibrationStep.ARTISTS) {
                    state.selectedArtists.size
                } else {
                    state.selectedGenres.size
                },
                targetMinCount = if (state.step == CalibrationStep.ARTISTS) {
                    state.minArtists
                } else {
                    state.minGenres
                },
                isEditMode = state.isEditMode,
                backdrop = backdrop,
                onDismiss = onDismiss,
                modifier = Modifier.padding(horizontal = horizontalPadding),
            )

            val bannerError = state.errorMessage?.takeIf { it.isNotBlank() }
                ?: if (state.hasGenericSaveError) stringResource(Res.string.calibration_save_failed) else null
            if (bannerError != null) {
                Spacer(modifier = Modifier.height(10.dp))
                CalibrationErrorBanner(
                    message = bannerError,
                    onDismiss = { onIntent(TasteCalibrationIntent.ClearError) },
                    modifier = Modifier.padding(horizontal = horizontalPadding),
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (state.step == CalibrationStep.ARTISTS) {
                CalibrationSearchField(
                    query = state.searchQuery,
                    isSearching = state.isSearching,
                    backdrop = backdrop,
                    onQueryChange = { onIntent(TasteCalibrationIntent.UpdateSearchQuery(it)) },
                    modifier = Modifier.padding(horizontal = horizontalPadding),
                )
            } else {
                GenreCategoryFilterBar(
                    categories = filterCategories,
                    hasSuggested = hasSuggestedGenres,
                    activeCategory = state.activeGenreCategory,
                    onSelectCategory = { onIntent(TasteCalibrationIntent.SelectGenreCategory(it)) },
                    contentPadding = PaddingValues(horizontal = horizontalPadding),
                )
            }
        }

        // Bottom detached Liquid Glass mix dock + soft fade scrim.
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .semantics {
                    isTraversalGroup = true
                    traversalIndex = 2f
                }
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.38f to pageBackground.copy(alpha = 0.78f),
                        1f to pageBackground.copy(alpha = 0.96f),
                    ),
                )
                .onSizeChanged { dockHeightPx = it.height },
        ) {
            CalibrationFloatingFooter(
                step = state.step,
                selectedArtists = state.selectedArtists,
                minArtists = state.minArtists,
                selectedGenreCount = state.selectedGenres.size,
                minGenres = state.minGenres,
                canContinue = state.canContinueToGenres,
                canFinish = state.canFinish,
                isSaving = state.isSaving,
                isCompactWidth = isCompact,
                backdrop = backdrop,
                onRemoveArtist = { onIntent(TasteCalibrationIntent.ToggleArtist(it)) },
                onBackStep = { onIntent(TasteCalibrationIntent.PreviousStep) },
                onContinue = { onIntent(TasteCalibrationIntent.NextStep) },
                onFinish = { onIntent(TasteCalibrationIntent.Submit) },
            )
        }
    }
}

@Composable
private fun ArtistsStepBody(
    state: TasteCalibrationUiState,
    windowSize: AppWindowSizeClass,
    horizontalPadding: Dp,
    topContentPadding: Dp,
    bottomContentPadding: Dp,
    onIntent: (TasteCalibrationIntent) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val reduceMotion = LocalReduceMotion.current
    val isCompact = windowSize == AppWindowSizeClass.Compact
    val minTileWidth = if (isCompact) {
        CalibrationTokens.ArtistMinTileCompact
    } else {
        CalibrationTokens.ArtistMinTileExpanded
    }
    val circleMaxSize = if (isCompact) {
        CalibrationTokens.ArtistCircleMaxCompact
    } else {
        CalibrationTokens.ArtistCircleMaxExpanded
    }
    val spacing = if (isCompact) {
        CalibrationTokens.GridSpacingCompact
    } else {
        CalibrationTokens.GridSpacingExpanded
    }

    val selectedIds = state.selectedArtistIds
    val displayed = state.displayedArtists
    val spotlightAnchorName = remember(state.lastAddedAnchorId, state.selectedArtists) {
        state.selectedArtists.firstOrNull { it.artistId == state.lastAddedAnchorId }?.name
    }

    if (displayed.isEmpty() && !state.isSearching) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = horizontalPadding,
                    end = horizontalPadding,
                    top = topContentPadding,
                    bottom = bottomContentPadding,
                ),
        ) {
            val trimmedQuery = state.searchQuery.trim()
            if (trimmedQuery.isNotEmpty()) {
                Text(
                    text = stringResource(Res.string.calibration_empty_search_title, trimmedQuery),
                    style = typo().titleMedium,
                    color = colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(Res.string.calibration_empty_search_hint),
                    style = typo().bodyMedium,
                    color = colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(12.dp))
                TextButton(
                    onClick = { onIntent(TasteCalibrationIntent.UpdateSearchQuery("")) },
                ) {
                    Text(
                        text = stringResource(Res.string.calibration_clear_search),
                        style = typo().titleSmall,
                        color = colorScheme.primary,
                    )
                }
            } else {
                Text(
                    text = stringResource(Res.string.calibration_empty_pool),
                    style = typo().bodyMedium,
                    color = colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    } else {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val availableWidth = (maxWidth - horizontalPadding * 2).coerceAtLeast(minTileWidth)
            val columnCount = (((availableWidth + spacing) / (minTileWidth + spacing)).toInt()).coerceAtLeast(2)

            LazyVerticalGrid(
                columns = GridCells.Fixed(columnCount),
                contentPadding = PaddingValues(
                    start = horizontalPadding,
                    end = horizontalPadding,
                    top = topContentPadding + 4.dp,
                    bottom = bottomContentPadding + 20.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalArrangement = Arrangement.spacedBy(spacing),
                modifier = Modifier.fillMaxSize(),
            ) {
                item(
                    key = "artists_hero",
                    span = { GridItemSpan(columnCount) },
                ) {
                    CalibrationHeroIntro(
                        step = CalibrationStep.ARTISTS,
                        targetMinCount = state.minArtists,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }

                gridItemsIndexed(displayed, key = { _, item -> item.artistId.value }) { idx, artist ->
                    val isSelected = artist.artistId in selectedIds
                    val stagger = CalibrationSelectionEngine.artistStaggerOffsetDp(idx, columnCount).dp
                    val inverseStagger = (CalibrationTokens.ArtistStaggerOffset - stagger).coerceAtLeast(0.dp)
                    val isSpotlighted = !isSelected &&
                        spotlightAnchorName != null &&
                        artist.chainedFromArtist == spotlightAnchorName

                    ArtistCircleTile(
                        artist = artist,
                        isSelected = isSelected,
                        circleMaxSize = circleMaxSize,
                        isSpotlighted = isSpotlighted,
                        onToggle = {
                            performSelectionHaptic(
                                haptics = haptics,
                                currentlySelected = isSelected,
                                currentCount = state.selectedArtists.size,
                                targetMin = state.minArtists,
                            )
                            onIntent(TasteCalibrationIntent.ToggleArtist(artist))
                        },
                        modifier = Modifier
                            .then(if (reduceMotion) Modifier else Modifier.animateItem())
                            .padding(top = stagger, bottom = inverseStagger),
                    )
                }
            }
        }
    }
}

@Composable
private fun GenresStepBody(
    state: TasteCalibrationUiState,
    horizontalPadding: Dp,
    topContentPadding: Dp,
    bottomContentPadding: Dp,
    onIntent: (TasteCalibrationIntent) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val reduceMotion = LocalReduceMotion.current
    val selectedIds = state.selectedGenreIds
    val suggestedTitle = stringResource(Res.string.calibration_suggested_genres_title)
    val fallbackCategory = stringResource(Res.string.calibration_more_genres_title)
    val lanes = remember(state.genrePool, state.activeGenreCategory, suggestedTitle, fallbackCategory) {
        CalibrationSelectionEngine.buildGenreSwimlanes(
            genres = state.genrePool,
            suggestedTitle = suggestedTitle,
            fallbackCategory = fallbackCategory,
            activeCategory = state.activeGenreCategory,
        )
    }

    if (lanes.isEmpty()) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = horizontalPadding,
                    end = horizontalPadding,
                    top = topContentPadding,
                    bottom = bottomContentPadding,
                ),
        ) {
            Text(
                text = stringResource(Res.string.calibration_empty_genre_filter),
                style = typo().bodyMedium,
                color = colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    } else {
        LazyColumn(
            contentPadding = PaddingValues(
                top = topContentPadding + 4.dp,
                bottom = bottomContentPadding + 20.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(CalibrationTokens.SectionGap),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = "genres_hero") {
                CalibrationHeroIntro(
                    step = CalibrationStep.GENRES,
                    targetMinCount = state.minGenres,
                    modifier = Modifier.padding(horizontal = horizontalPadding),
                )
            }

            columnItemsIndexed(lanes, key = { _, lane -> lane.id }) { laneIdx, lane ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = horizontalPadding)
                            .semantics(mergeDescendants = true) { heading() },
                    ) {
                        if (lane.isSuggestedLane) {
                            Icon(
                                imageVector = SimpIcons.TipsAndUpdates,
                                contentDescription = null,
                                tint = colorScheme.secondary,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(
                            text = lane.title,
                            style = if (lane.isSuggestedLane) typo().titleMedium else typo().titleSmall,
                            color = if (lane.isSuggestedLane) colorScheme.onBackground else colorScheme.onSurfaceVariant,
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    val startStagger = horizontalPadding + if (laneIdx % 2 == 1) {
                        CalibrationTokens.ArtistStaggerOffset
                    } else {
                        0.dp
                    }

                    LazyRow(
                        contentPadding = PaddingValues(
                            start = startStagger,
                            end = horizontalPadding + CalibrationTokens.GenreLaneEndPadding,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        rowItems(
                            items = lane.genres,
                            key = { "${lane.id}_${it.id.value.trim().lowercase()}" },
                        ) { genre ->
                            val normalizedId = GenreId(genre.id.value.trim().lowercase())
                            val isSelected = normalizedId in selectedIds
                            GenrePillChip(
                                genre = genre,
                                isSelected = isSelected,
                                onToggle = {
                                    performSelectionHaptic(
                                        haptics = haptics,
                                        currentlySelected = isSelected,
                                        currentCount = state.selectedGenres.size,
                                        targetMin = state.minGenres,
                                    )
                                    onIntent(TasteCalibrationIntent.ToggleGenre(genre.id))
                                },
                                modifier = if (reduceMotion) Modifier else Modifier.animateItem(),
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun calibrationStepSlideSign(
    forward: Boolean,
    isRtl: Boolean,
): Int = (if (forward) 1 else -1) * (if (isRtl) -1 else 1)

private fun performSelectionHaptic(
    haptics: HapticFeedback,
    currentlySelected: Boolean,
    currentCount: Int,
    targetMin: Int,
) {
    val type = when {
        currentlySelected -> HapticFeedbackType.ToggleOff
        currentCount + 1 == targetMin -> HapticFeedbackType.Confirm
        else -> HapticFeedbackType.ToggleOn
    }
    haptics.performHapticFeedback(type)
}
