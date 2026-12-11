package com.maxrave.simpmusic.ui.screen.home.calibration

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import org.jetbrains.compose.ui.tooling.preview.Preview
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.simpmusic.ui.screen.home.TasteCalibrationContent
import com.maxrave.simpmusic.ui.theme.AppTheme
import com.maxrave.simpmusic.ui.theme.AppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.ForceDarkContent
import com.maxrave.simpmusic.ui.theme.LocalAppWindowSizeClass
import com.maxrave.simpmusic.viewModel.CalibrationArtistOption
import com.maxrave.simpmusic.viewModel.CalibrationStarterCatalog
import com.maxrave.simpmusic.viewModel.CalibrationStep
import com.maxrave.simpmusic.viewModel.TasteCalibrationUiState
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.GenreId

@Composable
private fun PreviewCalibrationHost(
    state: TasteCalibrationUiState,
    windowSize: AppWindowSizeClass = AppWindowSizeClass.Compact,
    themeMode: String = DataStoreManager.THEME_MODE_DARK,
) {
    AppTheme(
        themeMode = themeMode,
        liquidGlassEnabled = false,
    ) {
        ForceDarkContent {
            CompositionLocalProvider(LocalAppWindowSizeClass provides windowSize) {
                TasteCalibrationContent(
                    state = state,
                    onIntent = {},
                    onDismiss = if (state.isEditMode) ({}) else null,
                )
            }
        }
    }
}

private fun sampleArtists(): List<CalibrationArtistOption> =
    listOf(
        CalibrationArtistOption(ArtistId("UC_1"), "AURORA", genres = listOf(GenreId("indie"))),
        CalibrationArtistOption(ArtistId("UC_2"), "The Weeknd", genres = listOf(GenreId("r&b"), GenreId("pop"))),
        CalibrationArtistOption(
            artistId = ArtistId("UC_3"),
            name = "M83",
            genres = listOf(GenreId("synthwave")),
            chainedFromArtist = "AURORA",
        ),
        CalibrationArtistOption(ArtistId("UC_4"), "Arijit Singh", genres = listOf(GenreId("bollywood"))),
        CalibrationArtistOption(ArtistId("UC_5"), "Kendrick Lamar", genres = listOf(GenreId("hip-hop"))),
        CalibrationArtistOption(ArtistId("UC_6"), "Daft Punk", genres = listOf(GenreId("electronic"))),
    )

@Preview(name = "Narrow 320dp - Empty Artists", widthDp = 320, heightDp = 640, showBackground = true)
@Composable
private fun PreviewCalibrationNarrowEmpty() {
    PreviewCalibrationHost(
        state = TasteCalibrationUiState(
            step = CalibrationStep.ARTISTS,
            artistPool = sampleArtists(),
        ),
    )
}

@Preview(name = "Compact - Selected & Chained Spotlight", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun PreviewCalibrationSelectedChained() {
    val pool = sampleArtists()
    PreviewCalibrationHost(
        state = TasteCalibrationUiState(
            step = CalibrationStep.ARTISTS,
            artistPool = pool,
            selectedArtists = listOf(pool.first()),
            lastAddedAnchorId = pool.first().artistId,
        ),
    )
}

@Preview(name = "Compact - Genres Suggested & Saving", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun PreviewCalibrationGenresSaving() {
    val pool = sampleArtists()
    val genres = CalibrationStarterCatalog.genres.mapIndexed { idx, genre ->
        genre.copy(isSuggested = idx < 4)
    }
    PreviewCalibrationHost(
        state = TasteCalibrationUiState(
            step = CalibrationStep.GENRES,
            artistPool = pool,
            selectedArtists = pool.take(5),
            genrePool = genres,
            selectedGenres = genres.take(5).map { it.id },
            isSaving = true,
        ),
    )
}

@Preview(name = "Compact - Empty Search & Error", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun PreviewCalibrationEmptySearchAndError() {
    PreviewCalibrationHost(
        state = TasteCalibrationUiState(
            step = CalibrationStep.ARTISTS,
            artistPool = emptyList(),
            searchQuery = "zzznonexistent",
            errorMessage = "Unable to save your calibration. Check storage and try again.",
        ),
    )
}

@Preview(name = "Expanded Desktop - Edit Mode (Light Theme Fallback)", widthDp = 960, heightDp = 720, showBackground = true)
@Composable
private fun PreviewCalibrationExpandedEditMode() {
    val pool = sampleArtists()
    PreviewCalibrationHost(
        state = TasteCalibrationUiState(
            step = CalibrationStep.ARTISTS,
            artistPool = pool,
            selectedArtists = pool.take(5),
            isEditMode = true,
        ),
        windowSize = AppWindowSizeClass.Expanded,
        themeMode = DataStoreManager.THEME_MODE_LIGHT,
    )
}
