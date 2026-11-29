package com.maxrave.simpmusic.ui.screen.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.simpmusic.expect.ui.PlatformBackdrop
import com.maxrave.simpmusic.expect.ui.layerBackdrop
import com.maxrave.simpmusic.expect.ui.rememberBackdrop
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.TipsAndUpdates
import com.maxrave.simpmusic.ui.screen.home.calibration.ArtistCircleTile
import com.maxrave.simpmusic.ui.screen.home.calibration.CalibrationErrorBanner
import com.maxrave.simpmusic.ui.screen.home.calibration.CalibrationFloatingFooter
import com.maxrave.simpmusic.ui.screen.home.calibration.CalibrationSearchField
import com.maxrave.simpmusic.ui.screen.home.calibration.CalibrationTokens
import com.maxrave.simpmusic.ui.screen.home.calibration.CalibrationTopHeader
import com.maxrave.simpmusic.ui.screen.home.calibration.GenrePillChip
import com.maxrave.simpmusic.ui.screen.home.calibration.ReactiveCalibrationBackdrop
import com.maxrave.simpmusic.ui.screen.home.calibration.SelectedArtistChipsRow
import com.maxrave.simpmusic.ui.screen.home.calibration.calibrationPageBackground
import com.maxrave.simpmusic.ui.theme.AppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.LocalAppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.CalibrationGenreOption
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
import simpmusic.composeapp.generated.resources.calibration_empty_pool
import simpmusic.composeapp.generated.resources.calibration_empty_search_hint
import simpmusic.composeapp.generated.resources.calibration_empty_search_title
import simpmusic.composeapp.generated.resources.calibration_more_genres_title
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
                .layerBackdrop(chromeBackdrop),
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
    val isCompact = windowSize == AppWindowSizeClass.Compact
    val horizontalPadding = if (isCompact) {
        CalibrationTokens.ScreenPaddingCompact
    } else {
        CalibrationTokens.ScreenPaddingExpanded
    }

    Column(modifier = modifier) {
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
            selectedArtists = state.selectedArtists,
            selectedGenreCount = state.selectedGenres.size,
            modifier = Modifier.padding(
                start = horizontalPadding,
                end = horizontalPadding,
                top = 18.dp,
            ),
        )

        if (!state.errorMessage.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(10.dp))
            CalibrationErrorBanner(
                message = state.errorMessage,
                onDismiss = { onIntent(TasteCalibrationIntent.ClearError) },
                modifier = Modifier.padding(horizontal = horizontalPadding),
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            AnimatedContent(
                targetState = state.step,
                transitionSpec = {
                    val forward = targetState == CalibrationStep.GENRES
                    (slideInHorizontally { width -> if (forward) width / 4 else -width / 4 } + fadeIn())
                        .togetherWith(slideOutHorizontally { width -> if (forward) -width / 4 else width / 4 } + fadeOut())
                },
                label = "calibration_step_transition",
            ) { step ->
                when (step) {
                    CalibrationStep.ARTISTS -> ArtistsStepBody(
                        state = state,
                        windowSize = windowSize,
                        horizontalPadding = horizontalPadding,
                        onIntent = onIntent,
                    )
                    CalibrationStep.GENRES -> GenresStepBody(
                        state = state,
                        horizontalPadding = horizontalPadding,
                        onIntent = onIntent,
                    )
                }
            }
        }

        CalibrationFloatingFooter(
            step = state.step,
            selectedArtistCount = state.selectedArtists.size,
            minArtists = state.minArtists,
            selectedGenreCount = state.selectedGenres.size,
            minGenres = state.minGenres,
            canContinue = state.canContinueToGenres,
            canFinish = state.canFinish,
            isSaving = state.isSaving,
            isCompactWidth = isCompact,
            backdrop = backdrop,
            onBackStep = { onIntent(TasteCalibrationIntent.PreviousStep) },
            onContinue = { onIntent(TasteCalibrationIntent.NextStep) },
            onFinish = { onIntent(TasteCalibrationIntent.Submit) },
        )
    }
}

@Composable
private fun ArtistsStepBody(
    state: TasteCalibrationUiState,
    windowSize: AppWindowSizeClass,
    horizontalPadding: Dp,
    onIntent: (TasteCalibrationIntent) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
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

    Column(modifier = Modifier.fillMaxSize()) {
        CalibrationSearchField(
            query = state.searchQuery,
            isSearching = state.isSearching,
            onQueryChange = { onIntent(TasteCalibrationIntent.UpdateSearchQuery(it)) },
            modifier = Modifier.padding(horizontal = horizontalPadding),
        )

        if (state.selectedArtists.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            SelectedArtistChipsRow(
                selectedArtists = state.selectedArtists,
                onRemove = { onIntent(TasteCalibrationIntent.ToggleArtist(it)) },
                modifier = Modifier.padding(horizontal = horizontalPadding),
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (displayed.isEmpty() && !state.isSearching) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = horizontalPadding),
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
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = minTileWidth),
                contentPadding = PaddingValues(
                    start = horizontalPadding,
                    end = horizontalPadding,
                    top = 4.dp,
                    bottom = 20.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalArrangement = Arrangement.spacedBy(spacing),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(displayed, key = { it.artistId.value }) { artist ->
                    val isSelected = artist.artistId in selectedIds
                    ArtistCircleTile(
                        artist = artist,
                        isSelected = isSelected,
                        circleMaxSize = circleMaxSize,
                        onToggle = {
                            performSelectionHaptic(
                                haptics = haptics,
                                currentlySelected = isSelected,
                                currentCount = state.selectedArtists.size,
                                targetMin = state.minArtists,
                            )
                            onIntent(TasteCalibrationIntent.ToggleArtist(artist))
                        },
                        modifier = Modifier.animateItem(),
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
    onIntent: (TasteCalibrationIntent) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val selectedIds = state.selectedGenreIds
    val fallbackCategory = stringResource(Res.string.calibration_more_genres_title)
    val suggested = remember(state.genrePool) { state.genrePool.filter { it.isSuggested } }
    val categorized = remember(state.genrePool, fallbackCategory) {
        state.genrePool
            .filterNot { it.isSuggested }
            .groupBy { it.category?.takeIf { cat -> cat.isNotBlank() } ?: fallbackCategory }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = horizontalPadding, vertical = 4.dp),
    ) {
        if (suggested.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { heading() },
            ) {
                Icon(
                    imageVector = SimpIcons.TipsAndUpdates,
                    contentDescription = null,
                    tint = colorScheme.secondary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(Res.string.calibration_suggested_genres_title),
                    style = typo().titleMedium,
                    color = colorScheme.onBackground,
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            GenreSectionFlowRow(
                genres = suggested,
                selectedIds = selectedIds,
                onToggle = { id, isSelected ->
                    performSelectionHaptic(
                        haptics = haptics,
                        currentlySelected = isSelected,
                        currentCount = state.selectedGenres.size,
                        targetMin = state.minGenres,
                    )
                    onIntent(TasteCalibrationIntent.ToggleGenre(id))
                },
            )
            Spacer(modifier = Modifier.height(CalibrationTokens.SectionGap))
        }

        categorized.forEach { (categoryTitle, genres) ->
            Text(
                text = categoryTitle,
                style = typo().titleSmall,
                color = colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(modifier = Modifier.height(10.dp))
            GenreSectionFlowRow(
                genres = genres,
                selectedIds = selectedIds,
                onToggle = { id, isSelected ->
                    performSelectionHaptic(
                        haptics = haptics,
                        currentlySelected = isSelected,
                        currentCount = state.selectedGenres.size,
                        targetMin = state.minGenres,
                    )
                    onIntent(TasteCalibrationIntent.ToggleGenre(id))
                },
            )
            Spacer(modifier = Modifier.height(CalibrationTokens.SectionGap))
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GenreSectionFlowRow(
    genres: List<CalibrationGenreOption>,
    selectedIds: Set<GenreId>,
    onToggle: (GenreId, Boolean) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        genres.forEach { genre ->
            val normalizedId = GenreId(genre.id.value.trim().lowercase())
            val isSelected = normalizedId in selectedIds
            GenrePillChip(
                genre = genre,
                isSelected = isSelected,
                onToggle = { onToggle(genre.id, isSelected) },
            )
        }
    }
}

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
