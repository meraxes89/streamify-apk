package com.maxrave.simpmusic.ui.screen.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.simpmusic.ui.screen.home.calibration.ArtistCircleTile
import com.maxrave.simpmusic.ui.screen.home.calibration.CalibrationFloatingFooter
import com.maxrave.simpmusic.ui.screen.home.calibration.CalibrationSearchField
import com.maxrave.simpmusic.ui.screen.home.calibration.CalibrationTopHeader
import com.maxrave.simpmusic.ui.screen.home.calibration.GenrePillChip
import com.maxrave.simpmusic.ui.screen.home.calibration.LocalCalibrationTheme
import com.maxrave.simpmusic.ui.screen.home.calibration.PrismaticCalibrationBackdrop
import com.maxrave.simpmusic.ui.screen.home.calibration.SelectedArtistChipsRow
import com.maxrave.simpmusic.ui.theme.AppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.LocalAppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.CalibrationStep
import com.maxrave.simpmusic.viewModel.TasteCalibrationEffect
import com.maxrave.simpmusic.viewModel.TasteCalibrationIntent
import com.maxrave.simpmusic.viewModel.TasteCalibrationUiState
import com.maxrave.simpmusic.viewModel.TasteCalibrationViewModel
import com.streamify.brain.api.GenreId
import org.koin.compose.viewmodel.koinViewModel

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
 * Adapts smoothly across Compact (full-bleed 3-col), Medium (floating glass 4-col),
 * and Expanded (floating glass 5-col) viewports.
 */
@Composable
fun TasteCalibrationContent(
    state: TasteCalibrationUiState,
    onIntent: (TasteCalibrationIntent) -> Unit,
    onDismiss: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val theme = LocalCalibrationTheme.current
    val windowSize = LocalAppWindowSizeClass.current
    val isCompact = windowSize == AppWindowSizeClass.Compact

    Box(modifier = modifier.fillMaxSize()) {
        PrismaticCalibrationBackdrop(modifier = Modifier.fillMaxSize())

        if (isCompact) {
            CalibrationScaffoldBody(
                state = state,
                windowSize = windowSize,
                onIntent = onIntent,
                onDismiss = onDismiss,
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding(),
            )
        } else {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 20.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(theme.expandedCardRadius),
                    color = theme.glassContainerBg,
                    border = BorderStroke(1.dp, theme.glassContainerBorder),
                    modifier = Modifier
                        .widthIn(max = theme.expandedCardMaxWidth)
                        .fillMaxWidth()
                        .fillMaxHeight(0.92f)
                        .clip(RoundedCornerShape(theme.expandedCardRadius)),
                ) {
                    CalibrationScaffoldBody(
                        state = state,
                        windowSize = windowSize,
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
    onIntent: (TasteCalibrationIntent) -> Unit,
    onDismiss: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val theme = LocalCalibrationTheme.current
    val horizontalPadding = if (windowSize == AppWindowSizeClass.Compact) 20.dp else 28.dp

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
            onDismiss = onDismiss,
            modifier = Modifier.padding(
                start = horizontalPadding,
                end = horizontalPadding,
                top = 18.dp,
            ),
        )

        if (!state.errorMessage.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = theme.errorBg,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = horizontalPadding)
                    .clickable { onIntent(TasteCalibrationIntent.ClearError) },
            ) {
                Text(
                    text = state.errorMessage,
                    style = typo().bodySmall.copy(fontSize = 12.sp),
                    color = theme.errorText,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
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
    val theme = LocalCalibrationTheme.current
    val columns = when (windowSize) {
        AppWindowSizeClass.Compact -> 3
        AppWindowSizeClass.Medium -> 4
        AppWindowSizeClass.Expanded -> 5
    }
    val circleSize = if (windowSize == AppWindowSizeClass.Compact) {
        theme.artistTileSizeCompact
    } else {
        theme.artistTileSizeExpanded
    }
    val spacing = if (windowSize == AppWindowSizeClass.Compact) {
        theme.gridSpacingCompact
    } else {
        theme.gridSpacingExpanded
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
            Spacer(modifier = Modifier.height(10.dp))
            SelectedArtistChipsRow(
                selectedArtists = state.selectedArtists,
                onRemove = { onIntent(TasteCalibrationIntent.ToggleArtist(it)) },
                modifier = Modifier.padding(horizontal = horizontalPadding),
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (displayed.isEmpty() && !state.isSearching) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = horizontalPadding),
            ) {
                Text(
                    text = "No matching artists found. Try another name.",
                    style = typo().bodyMedium,
                    color = theme.textSecondary,
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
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
                    ArtistCircleTile(
                        artist = artist,
                        isSelected = artist.artistId in selectedIds,
                        circleSize = circleSize,
                        onToggle = { onIntent(TasteCalibrationIntent.ToggleArtist(artist)) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GenresStepBody(
    state: TasteCalibrationUiState,
    horizontalPadding: Dp,
    onIntent: (TasteCalibrationIntent) -> Unit,
) {
    val theme = LocalCalibrationTheme.current
    val selectedIds = state.selectedGenreIds
    val suggested = state.genrePool.filter { it.isSuggested }
    val explore = state.genrePool.filterNot { it.isSuggested }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = horizontalPadding, vertical = 4.dp),
    ) {
        if (suggested.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Suggested from your artists",
                    style = typo().titleSmall.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                    color = theme.textPrimary,
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                suggested.forEach { genre ->
                    val normalizedId = GenreId(genre.id.value.trim().lowercase())
                    GenrePillChip(
                        genre = genre,
                        isSelected = normalizedId in selectedIds,
                        onToggle = { onIntent(TasteCalibrationIntent.ToggleGenre(genre.id)) },
                    )
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
        }

        if (explore.isNotEmpty()) {
            Text(
                text = if (suggested.isNotEmpty()) "More genres & moods" else "All genres & moods",
                style = typo().titleSmall.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                color = theme.textSecondary,
            )
            Spacer(modifier = Modifier.height(12.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                explore.forEach { genre ->
                    val normalizedId = GenreId(genre.id.value.trim().lowercase())
                    GenrePillChip(
                        genre = genre,
                        isSelected = normalizedId in selectedIds,
                        onToggle = { onIntent(TasteCalibrationIntent.ToggleGenre(genre.id)) },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}
