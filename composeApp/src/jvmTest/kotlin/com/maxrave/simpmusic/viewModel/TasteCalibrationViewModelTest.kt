package com.maxrave.simpmusic.viewModel

import com.streamify.brain.api.AnchorArtist
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.ArtistNode
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.ChartSummary
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.GenreMixItem
import com.streamify.brain.api.HomeBrain
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.HomeFeedSnapshot
import com.streamify.brain.api.PlayRecord
import com.streamify.brain.api.PlaylistSummary
import com.streamify.brain.api.ProviderOutcome
import com.streamify.brain.api.Signal
import com.streamify.brain.api.TasteCore
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.YtmPassthroughSection
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.spi.CatalogPort
import com.streamify.brain.spi.LibraryPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TasteCalibrationViewModelTest {

    private class FakeHomeBrain(
        private val config: HomeBrainConfig = HomeBrainConfig(),
    ) : HomeBrain {
        val savedCalibrations = ArrayList<Pair<List<AnchorArtist>, List<GenreId>>>()
        var refreshCalls = 0
        var saveFailure: Throwable? = null

        override val feed: StateFlow<HomeFeedSnapshot> = MutableStateFlow(HomeFeedSnapshot.Empty)
        override val tasteCore: TasteCore = object : TasteCore {
            override val snapshot: StateFlow<TasteSnapshot> = MutableStateFlow(
                TasteSnapshot(
                    artistGenres = mapOf(
                        ArtistId("UC_hist_artist") to setOf(GenreId("jazz")),
                    ),
                ),
            )
            override fun scoreArtist(id: ArtistId): Double = 0.0
            override fun scoreGenre(id: GenreId): Double = 0.0
            override fun relatedArtists(limit: Int): List<ArtistId> = emptyList()
            override fun circadianBoost(artistIds: List<ArtistId>, genres: List<GenreId>, hourOfDay: Int): Double = 0.0
            override suspend fun ingest(signal: Signal) = Unit
            override suspend fun syncFromLog() = Unit
            override suspend fun rebuild() = Unit
        }

        override fun currentConfig(): HomeBrainConfig = config
        override fun onEvent(event: HomeEvent) = Unit
        override suspend fun refresh(forceRemote: Boolean) {
            refreshCalls++
        }
        override suspend fun applyStagedRefresh() = Unit
        override suspend fun saveCalibration(artists: List<AnchorArtist>, genres: List<GenreId>) {
            saveFailure?.let { throw it }
            savedCalibrations.add(artists to genres)
        }
        override fun updateConfig(transform: (HomeBrainConfig) -> HomeBrainConfig) = Unit
    }

    private class FakeLibraryPort : LibraryPort {
        var followed: List<ArtistNode> = emptyList()
        var historyRecords: List<PlayRecord> = emptyList()

        override suspend fun favorites(): List<CandidateItem> = emptyList()
        override suspend fun history(limit: Int): List<PlayRecord> = historyRecords
        override suspend fun analyticsTopTracks(limit: Int): List<CandidateItem> = emptyList()
        override suspend fun playlists(): List<PlaylistSummary> = emptyList()
        override suspend fun followedArtists(): List<ArtistNode> = followed
        override suspend fun audioFeatures(trackIds: List<TrackKey>): Map<TrackKey, AudioFeatures> = emptyMap()
    }

    private open class FakeCatalogPort : CatalogPort {
        var remoteGenres: List<GenreMixItem> = emptyList()
        var relatedByArtist: Map<ArtistId, List<ArtistNode>> = emptyMap()

        override suspend fun fetchArtistTopTracks(
            artistId: ArtistId,
            artistName: String,
            limit: Int,
            originTag: com.streamify.brain.api.OriginTag,
        ): ProviderOutcome<List<CandidateItem>> = ProviderOutcome.Ok(emptyList())

        override suspend fun fetchRelatedArtists(
            artistId: ArtistId,
            artistName: String,
            limit: Int,
        ): ProviderOutcome<List<ArtistNode>> = ProviderOutcome.Ok(relatedByArtist[artistId].orEmpty())

        override suspend fun fetchTrackRadio(
            seedTrackIds: List<TrackKey>,
            perSeed: Int,
        ): ProviderOutcome<List<CandidateItem>> = ProviderOutcome.Ok(emptyList())

        override suspend fun fetchGenreMixes(
            preferredGenres: List<GenreId>,
            moodParams: String?,
            limit: Int,
        ): ProviderOutcome<List<GenreMixItem>> = ProviderOutcome.Ok(emptyList())

        override suspend fun fetchRegionalCharts(
            regionCode: String,
            limit: Int,
        ): ProviderOutcome<ChartSummary> = ProviderOutcome.Ok(ChartSummary(regionCode))

        override suspend fun fetchYtmHomeShelves(
            moodParams: String?,
        ): ProviderOutcome<List<YtmPassthroughSection>> = ProviderOutcome.Ok(emptyList())

        override suspend fun searchArtists(query: String): ProviderOutcome<List<ArtistNode>> =
            ProviderOutcome.Ok(emptyList())

        override suspend fun searchGenres(): ProviderOutcome<List<GenreMixItem>> =
            ProviderOutcome.Ok(remoteGenres)
    }

    @Test
    fun preloadPrioritizesFollowedArtistsMergesRemoteGenresAndSuggestsHistoryGenres() = runBlocking {
        val brain = FakeHomeBrain()
        val library = FakeLibraryPort().apply {
            followed = listOf(
                ArtistNode(
                    artistId = ArtistId("UC_followed_one"),
                    name = "Followed One",
                    genres = listOf(GenreId("jazz")),
                ),
            )
            historyRecords = listOf(
                PlayRecord(
                    trackKey = TrackKey("trk_h1"),
                    videoId = "trk_h1",
                    title = "Blue Train",
                    artistIds = listOf(ArtistId("UC_hist_artist")),
                    playedAtEpochMs = 1_000L,
                ),
            )
        }
        val catalog = FakeCatalogPort().apply {
            remoteGenres = listOf(
                GenreMixItem(id = "shoegaze_mix", title = "Shoegaze", subtitle = "Moods & moments"),
            )
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val vm = TasteCalibrationViewModel(
                homeBrain = brain,
                catalogPort = catalog,
                libraryPort = library,
                configSource = null,
                workScope = scope,
                completionSaver = {},
            )

            val state = vm.uiState.value
            assertEquals(ArtistId("UC_followed_one"), state.artistPool.first().artistId)
            val shoegaze = state.genrePool.firstOrNull { it.id == GenreId("shoegaze") }
            assertEquals("Moods & moments", shoegaze?.category)
            val jazz = state.genrePool.firstOrNull { it.id == GenreId("jazz") }
            assertTrue(jazz?.isSuggested == true)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun toggleArtistSplicesRelatedArtistsSetsSpotlightAndDeselectClearsIt() = runBlocking {
        val brain = FakeHomeBrain()
        val anchor = CalibrationStarterCatalog.artists.first()
        val relatedNode = ArtistNode(ArtistId("UC_chained_sim_01"), "Chained Sim")
        val catalog = FakeCatalogPort().apply {
            relatedByArtist = mapOf(anchor.artistId to listOf(relatedNode))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val vm = TasteCalibrationViewModel(
                homeBrain = brain,
                catalogPort = catalog,
                libraryPort = FakeLibraryPort(),
                configSource = null,
                workScope = scope,
                completionSaver = {},
            )

            vm.onIntent(TasteCalibrationIntent.ToggleArtist(anchor))

            val afterSelect = vm.uiState.value
            assertEquals(anchor.artistId, afterSelect.lastAddedAnchorId)
            assertEquals(relatedNode.artistId, afterSelect.artistPool[1].artistId)
            assertEquals(anchor.name, afterSelect.artistPool[1].chainedFromArtist)
            assertTrue(relatedNode.artistId in afterSelect.selectedArtists.first().relatedArtistIds)

            vm.onIntent(TasteCalibrationIntent.ToggleArtist(anchor))
            val afterDeselect = vm.uiState.value
            assertNull(afterDeselect.lastAddedAnchorId)
            assertTrue(afterDeselect.selectedArtists.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun stepGatingCategoryFilterAndSubmitSaveEmitCompletionEffect() = runBlocking {
        val brain = FakeHomeBrain(
            config = HomeBrainConfig(minCalibrationArtists = 2, minCalibrationGenres = 2),
        )
        var completionFlag = false
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val vm = TasteCalibrationViewModel(
                homeBrain = brain,
                catalogPort = FakeCatalogPort(),
                libraryPort = FakeLibraryPort(),
                configSource = null,
                workScope = scope,
                completionSaver = { completionFlag = it },
            )

            val receivedEffects = ArrayList<TasteCalibrationEffect>()
            val collector = launch(Dispatchers.Unconfined) {
                receivedEffects.add(vm.effects.first())
            }

            // Cannot continue before minArtists (2)
            vm.onIntent(TasteCalibrationIntent.ToggleArtist(CalibrationStarterCatalog.artists[0]))
            vm.onIntent(TasteCalibrationIntent.NextStep)
            assertEquals(CalibrationStep.ARTISTS, vm.uiState.value.step)

            vm.onIntent(TasteCalibrationIntent.ToggleArtist(CalibrationStarterCatalog.artists[1]))
            vm.onIntent(TasteCalibrationIntent.NextStep)
            assertEquals(CalibrationStep.GENRES, vm.uiState.value.step)

            // Filter toggles on and clears when tapped again
            vm.onIntent(TasteCalibrationIntent.SelectGenreCategory("Electronic"))
            assertEquals("Electronic", vm.uiState.value.activeGenreCategory)
            vm.onIntent(TasteCalibrationIntent.SelectGenreCategory("Electronic"))
            assertNull(vm.uiState.value.activeGenreCategory)

            vm.onIntent(TasteCalibrationIntent.ToggleGenre(GenreId("pop")))
            vm.onIntent(TasteCalibrationIntent.ToggleGenre(GenreId("indie")))
            assertTrue(vm.uiState.value.canFinish)

            vm.onIntent(TasteCalibrationIntent.Submit)

            assertFalse(vm.uiState.value.isSaving)
            assertTrue(completionFlag)
            assertEquals(1, brain.savedCalibrations.size)
            assertEquals(2, brain.savedCalibrations.first().first.size)
            assertEquals(listOf(GenreId("pop"), GenreId("indie")), brain.savedCalibrations.first().second)
            assertEquals<List<TasteCalibrationEffect>>(listOf(TasteCalibrationEffect.CalibrationSaved), receivedEffects)
            collector.cancel()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun submitFailureStopsLoadingAndPublishesErrorMessage() = runBlocking {
        val brain = FakeHomeBrain(
            config = HomeBrainConfig(minCalibrationArtists = 1, minCalibrationGenres = 1),
        ).apply {
            saveFailure = IllegalStateException("disk full")
        }
        var completionFlag = false
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val vm = TasteCalibrationViewModel(
                homeBrain = brain,
                catalogPort = FakeCatalogPort(),
                libraryPort = FakeLibraryPort(),
                configSource = null,
                workScope = scope,
                completionSaver = { completionFlag = it },
            )

            vm.onIntent(TasteCalibrationIntent.ToggleArtist(CalibrationStarterCatalog.artists.first()))
            vm.onIntent(TasteCalibrationIntent.NextStep)
            vm.onIntent(TasteCalibrationIntent.ToggleGenre(GenreId("pop")))
            vm.onIntent(TasteCalibrationIntent.Submit)

            val state = vm.uiState.value
            assertFalse(state.isSaving)
            assertFalse(completionFlag)
            assertEquals("disk full", state.errorMessage)

            vm.onIntent(TasteCalibrationIntent.ClearError)
            assertNull(vm.uiState.value.errorMessage)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun submitUsesInjectedRefreshScopeInsteadOfDetachedScope() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        var cancelledInRefresh = false
        val suspendingBrain = object : HomeBrain by FakeHomeBrain(
            config = HomeBrainConfig(minCalibrationArtists = 1, minCalibrationGenres = 1),
        ) {
            override suspend fun refresh(forceRemote: Boolean) {
                started.complete(Unit)
                try {
                    gate.await()
                } catch (ce: CancellationException) {
                    cancelledInRefresh = true
                    throw ce
                }
            }
        }
        val workScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val vm = TasteCalibrationViewModel(
                homeBrain = suspendingBrain,
                catalogPort = FakeCatalogPort(),
                libraryPort = FakeLibraryPort(),
                configSource = null,
                workScope = workScope,
                completionSaver = {},
                refreshScope = refreshScope,
            )

            vm.onIntent(TasteCalibrationIntent.ToggleArtist(CalibrationStarterCatalog.artists.first()))
            vm.onIntent(TasteCalibrationIntent.NextStep)
            vm.onIntent(TasteCalibrationIntent.ToggleGenre(GenreId("pop")))
            vm.onIntent(TasteCalibrationIntent.Submit)

            withTimeout(2_000L) { started.await() }
            refreshScope.cancel()
            // Wait briefly for cancellation handler inside suspendingBrain.refresh to run.
            withTimeout(2_000L) {
                while (!cancelledInRefresh) {
                    kotlinx.coroutines.delay(10L)
                }
            }
            assertTrue(cancelledInRefresh, "Calibration post-save refresh must run on injected refreshScope")
        } finally {
            workScope.cancel()
            refreshScope.cancel()
        }
    }

    @Test
    fun searchGenresCancellationPropagatesWithoutCorruptingPreload() = runBlocking {
        val searchStarted = CompletableDeferred<Unit>()
        val searchGate = CompletableDeferred<Unit>()
        var cancellationPropagated = false
        val cancellingCatalog = object : CatalogPort by FakeCatalogPort() {
            override suspend fun searchGenres(): ProviderOutcome<List<GenreMixItem>> {
                searchStarted.complete(Unit)
                try {
                    searchGate.await()
                } catch (ce: CancellationException) {
                    cancellationPropagated = true
                    throw ce
                }
                return ProviderOutcome.Ok(emptyList())
            }
        }
        val workScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val vm = TasteCalibrationViewModel(
                homeBrain = FakeHomeBrain(),
                catalogPort = cancellingCatalog,
                libraryPort = FakeLibraryPort(),
                configSource = null,
                workScope = workScope,
                completionSaver = {},
            )

            withTimeout(2_000L) { searchStarted.await() }
            workScope.cancel()
            withTimeout(2_000L) {
                while (!cancellationPropagated) {
                    kotlinx.coroutines.delay(10L)
                }
            }
            assertTrue(cancellationPropagated, "CancellationException in searchGenres() must propagate cleanly")
            assertNull(vm.uiState.value.errorMessage)
        } finally {
            workScope.cancel()
        }
    }

    @Test
    fun submitFailureWithBlankMessageSetsGenericSaveErrorFlag() = runBlocking {
        val brain = FakeHomeBrain(
            config = HomeBrainConfig(minCalibrationArtists = 1, minCalibrationGenres = 1),
        ).apply {
            saveFailure = IllegalStateException("")
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val vm = TasteCalibrationViewModel(
                homeBrain = brain,
                catalogPort = FakeCatalogPort(),
                libraryPort = FakeLibraryPort(),
                configSource = null,
                workScope = scope,
                completionSaver = {},
            )

            vm.onIntent(TasteCalibrationIntent.ToggleArtist(CalibrationStarterCatalog.artists.first()))
            vm.onIntent(TasteCalibrationIntent.NextStep)
            vm.onIntent(TasteCalibrationIntent.ToggleGenre(GenreId("pop")))
            vm.onIntent(TasteCalibrationIntent.Submit)

            assertNull(vm.uiState.value.errorMessage)
            assertTrue(vm.uiState.value.hasGenericSaveError)

            vm.onIntent(TasteCalibrationIntent.ClearError)
            assertFalse(vm.uiState.value.hasGenericSaveError)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun firstRunCalibrationGateCanBeDismissedForCurrentSession() {
        assertTrue(
            com.maxrave.simpmusic.shouldShowTasteCalibrationGate(
                isAuthenticated = true,
                isEntranceBlocking = false,
                hasCompletedTasteCalibration = false,
                hasDismissedThisSession = false,
            ),
        )
        assertFalse(
            com.maxrave.simpmusic.shouldShowTasteCalibrationGate(
                isAuthenticated = true,
                isEntranceBlocking = false,
                hasCompletedTasteCalibration = false,
                hasDismissedThisSession = true,
            ),
        )
        assertFalse(
            com.maxrave.simpmusic.shouldShowTasteCalibrationGate(
                isAuthenticated = true,
                isEntranceBlocking = false,
                hasCompletedTasteCalibration = true,
                hasDismissedThisSession = false,
            ),
        )
    }

    @Test
    fun submitCalibrationWaitsForPendingRelatedArtistJobsAndSavesLatestAnchors() = runBlocking {
        val relatedGate = CompletableDeferred<Unit>()
        val brain = FakeHomeBrain(
            config = HomeBrainConfig(minCalibrationArtists = 1, minCalibrationGenres = 1),
        )
        val catalog = object : FakeCatalogPort() {
            override suspend fun fetchRelatedArtists(
                artistId: ArtistId,
                artistName: String,
                limit: Int,
            ): ProviderOutcome<List<ArtistNode>> {
                relatedGate.await()
                return ProviderOutcome.Ok(
                    listOf(
                        ArtistNode(
                            artistId = ArtistId("related_1"),
                            name = "Related One",
                        ),
                    ),
                )
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val vm = TasteCalibrationViewModel(
                homeBrain = brain,
                catalogPort = catalog,
                libraryPort = FakeLibraryPort(),
                configSource = null,
                workScope = scope,
                completionSaver = {},
            )

            val artist = CalibrationStarterCatalog.artists.first()
            vm.onIntent(TasteCalibrationIntent.ToggleArtist(artist))
            vm.onIntent(TasteCalibrationIntent.NextStep)
            vm.onIntent(TasteCalibrationIntent.ToggleGenre(GenreId("pop")))
            vm.onIntent(TasteCalibrationIntent.Submit)

            // Unblock related-artist fetch after Submit was already invoked.
            relatedGate.complete(Unit)

            val saved = brain.savedCalibrations.single()
            val savedAnchor = saved.first.single()
            assertTrue(
                ArtistId("related_1") in savedAnchor.relatedArtistIds,
                "Saved anchor must include relatedArtistIds fetched before submit finished",
            )
        } finally {
            scope.cancel()
        }
    }
}
