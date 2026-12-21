package com.maxrave.simpmusic.di

import com.maxrave.simpmusic.viewModel.AdminListenerDetailViewModel
import com.maxrave.simpmusic.viewModel.AdminViewModel
import com.maxrave.simpmusic.viewModel.AlbumViewModel
import com.maxrave.simpmusic.utils.VersionManager
import com.maxrave.simpmusic.viewModel.AnalyticsViewModel
import com.maxrave.simpmusic.viewModel.ConnectViewModel
import com.maxrave.simpmusic.viewModel.ListenTogetherSettingsViewModel
import com.maxrave.simpmusic.viewModel.ListenTogetherViewModel
import com.maxrave.simpmusic.viewModel.vault.VaultGateViewModel
import com.maxrave.simpmusic.viewModel.vault.VaultPreviewViewModel
import com.maxrave.simpmusic.viewModel.vault.VaultWorkspaceViewModel
import com.maxrave.simpmusic.viewModel.ArtistAllSongsViewModel
import com.maxrave.simpmusic.viewModel.ArtistViewModel
import com.maxrave.simpmusic.viewModel.BrowseViewModel
import com.maxrave.simpmusic.viewModel.BrowserLoginViewModel
import com.maxrave.simpmusic.viewModel.CommentsViewModel
import com.maxrave.simpmusic.viewModel.SoundCloudPlayerViewModel
import com.maxrave.simpmusic.viewModel.HomeViewModel
import com.maxrave.simpmusic.viewModel.ImportViewModel
import com.maxrave.simpmusic.viewModel.LibraryDynamicPlaylistViewModel
import com.maxrave.simpmusic.viewModel.LibrarySidebarViewModel
import com.maxrave.simpmusic.viewModel.LibraryViewModel
import com.maxrave.simpmusic.viewModel.LocalPlaylistViewModel
import com.maxrave.simpmusic.viewModel.LibrarySyncHostViewModel
import com.maxrave.simpmusic.viewModel.LibrarySyncPhoneViewModel
import com.maxrave.simpmusic.viewModel.LogInViewModel
import com.maxrave.simpmusic.viewModel.LoginSyncHostViewModel
import com.maxrave.simpmusic.viewModel.LoginSyncSenderViewModel
import com.maxrave.simpmusic.viewModel.MoodViewModel
import com.maxrave.simpmusic.viewModel.MoreAlbumsViewModel
import com.maxrave.simpmusic.viewModel.NotificationViewModel
import com.maxrave.simpmusic.viewModel.NowPlayingBottomSheetViewModel
import com.maxrave.simpmusic.viewModel.PlaylistCollaborationViewModel
import com.maxrave.simpmusic.viewModel.PlaylistViewModel
import com.maxrave.simpmusic.viewModel.PodcastViewModel
import com.maxrave.simpmusic.viewModel.SearchViewModel
import com.maxrave.simpmusic.viewModel.AutoEqViewModel
import com.maxrave.simpmusic.viewModel.SettingsViewModel
import com.maxrave.simpmusic.viewModel.SharedViewModel
import com.maxrave.simpmusic.viewModel.SongSelectionViewModel
import com.streamify.brain.di.HOME_BRAIN_COMPUTE_DISPATCHER
import com.streamify.brain.di.HOME_BRAIN_SCOPE
import com.maxrave.domain.repository.UpdateRepository
import com.maxrave.simpmusic.data.StreamifyUpdateRepositoryImpl
import com.maxrave.simpmusic.data.scraper.ExternalPlaylistScraper
import com.maxrave.simpmusic.data.scraper.PlaylistImportManager
import com.maxrave.simpmusic.viewModel.TasteCalibrationViewModel
import com.maxrave.simpmusic.viewModel.TasteViewModel
import com.maxrave.simpmusic.viewModel.WrappedViewModel
import com.maxrave.simpmusic.data.discography.ArtistDiscographyCache
import com.maxrave.simpmusic.data.discography.ArtistDiscographyEngine
import com.streamify.brain.adapter.createPlatformBrainSegmentWriter
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val viewModelModule =
    module {
        single {
            com.maxrave.simpmusic.ui.theme.SovereignGraphicsBetaController(
                dataStoreManager = getOrNull(),
            )
        }
        includes(com.streamify.notifications.notificationModule)
        includes(com.streamify.sdui.sduiModule)
        single<com.streamify.sync.SyncOutboxRepository> {
            com.streamify.sync.createPlatformSyncOutboxRepository()
        }
        single<UpdateRepository> {
            StreamifyUpdateRepositoryImpl()
        }
        single {
            ExternalPlaylistScraper(amazonCatalog = get())
        }
        single {
            PlaylistImportManager(
                externalScraper = get(),
                playlistRepository = get(),
                searchRepository = get(),
                songRepository = get(),
                localPlaylistRepository = get(),
            )
        }
        single {
            com.streamify.announcements.AnnouncementInboxRepository(get())
        }
        single {
            com.streamify.announcements.AnnouncementEngine(get(), inboxRepository = get())
        }
        single {
            SharedViewModel(
                get(),
                get(),
                get<UpdateRepository>(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                getOrNull(),
            )
        }
        single {
            com.maxrave.simpmusic.data.search.SearchQueryCache()
        }
        single {
            com.maxrave.simpmusic.data.search.UnfilteredYtMusicSearchSource()
        }
        single {
            com.maxrave.simpmusic.data.search.ElasticSearchRepository(
                delegate = get(),
                unfilteredSource = getOrNull(),
                cache = get(),
            )
        }
        single<com.streamify.search.LocalSearchEngine> {
            com.streamify.search.InMemoryLocalSearchEngine()
        }
        single {
            com.maxrave.simpmusic.data.search.SearchCorpusHarvester(
                engine = get(),
                songRepository = getOrNull(),
                artistRepository = getOrNull(),
                albumRepository = getOrNull(),
                searchRepository = getOrNull(),
                homeBrain = getOrNull(),
            )
        }
        single {
            SearchViewModel(
                get(),
                get(),
                get(),
                getOrNull(),
                getOrNull(),
                getOrNull(),
                getOrNull(),
            )
        }
        viewModel {
            SongSelectionViewModel(
                get(),
                get(),
            )
        }
        // Only one of these resolves on a given platform: Desktop binds the host repository, Android the
        // sender. Koin resolves dependencies when a ViewModel is created, not when it is declared.
        viewModel { LoginSyncHostViewModel(get()) }
        viewModel { LoginSyncSenderViewModel(get(), get()) }
        viewModel { LibrarySyncHostViewModel(get()) }
        viewModel { LibrarySyncPhoneViewModel(get()) }
        viewModel { BrowserLoginViewModel(get()) }
        viewModel { CommentsViewModel(get(), get()) }
        viewModel { SoundCloudPlayerViewModel(get()) }
        viewModel {
            NowPlayingBottomSheetViewModel(
                get(),
                get(),
                get(),
                get(),
                get(),
            )
        }
        single {
            LibraryViewModel(
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            LibraryDynamicPlaylistViewModel(
                get(),
                get(),
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            ImportViewModel(
                get(),
            )
        }
        viewModel {
            AlbumViewModel(
                get(),
                get(),
            )
        }
        single {
            HomeViewModel(
                dataStoreManager = get(),
                homeRepository = get(),
                homeBrain = get(),
                exposureStore = getOrNull(),
                flushScope = getOrNull(HOME_BRAIN_SCOPE),
                brainComputeDispatcher = getOrNull(HOME_BRAIN_COMPUTE_DISPATCHER) ?: kotlinx.coroutines.Dispatchers.Default,
                homeSingleFlight = getOrNull(),
            )
        }
        viewModel {
            TasteCalibrationViewModel(
                homeBrain = get(),
                catalogPort = get(),
                libraryPort = get(),
                configSource = get(),
                refreshScope = getOrNull(HOME_BRAIN_SCOPE),
            )
        }
        viewModel {
            AutoEqViewModel(
                get(),
                get(),
            )
        }
        viewModel {
            SettingsViewModel(
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            ArtistViewModel(
                get(),
                get(),
                get(),
            )
        }
        single {
            ArtistDiscographyCache(createPlatformBrainSegmentWriter())
        }
        factory {
            ArtistDiscographyEngine(
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            ArtistAllSongsViewModel(
                get(),
                get(),
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            PlaylistViewModel(
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            LogInViewModel(
                get(),
                get(),
            )
        }
        viewModel {
            PodcastViewModel(
                get(),
            )
        }
        viewModel {
            MoreAlbumsViewModel(
                get(),
            )
        }
        viewModel {
            BrowseViewModel(
                get(),
            )
        }
        viewModel {
            LibrarySidebarViewModel(
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            LocalPlaylistViewModel(
                get(),
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            NotificationViewModel(
                get(),
            )
        }
        viewModel {
            MoodViewModel(
                get(),
                get(),
            )
        }
        single {
            AnalyticsViewModel(
                get(),
                get(),
                get(),
                get(),
                get(),
                getOrNull(),
                getOrNull(),
                getOrNull(),
            )
        }
        viewModel {
            AdminViewModel(
                planeF = get(),
                homeBrain = getOrNull(),
                sduiCollector = getOrNull(),
                sduiCoordinator = getOrNull(),
            )
        }
        viewModel { AdminListenerDetailViewModel(planeF = get()) }
        viewModel {
            WrappedViewModel(
                get(),
                get(),
                get(),
                get(),
                getOrNull(),
                getOrNull(),
                getOrNull(),
                getOrNull(),
            )
        }
        factory<com.streamify.wrapped.audio.WrappedSoundtrackEngine> {
            com.streamify.wrapped.audio.WrappedSoundtrackCoordinator.createDefault(
                mediaPlayerHandler = get(),
                streamRepository = get(),
                dataStoreManager = get(),
                arbiter = getOrNull(),
            )
        }
        viewModel {
            TasteViewModel(
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            ListenTogetherSettingsViewModel(get())
        }
        viewModel {
            ListenTogetherViewModel(
                repository = get(),
                dataStore = get(),
                bridge = get(),
            )
        }
        viewModel {
            VaultGateViewModel(vaultApi = get())
        }
        viewModel {
            VaultWorkspaceViewModel(vaultApi = get())
        }
        viewModel {
            VaultPreviewViewModel(vaultApi = get())
        }
        viewModel {
            ConnectViewModel(bridge = get(), realtimeClient = get())
        }
        viewModel {
            PlaylistCollaborationViewModel(
                client = get(),
                syncEngine = get(),
                blendClient = getOrNull(),
                blendOverlayStore = getOrNull(),
                blendAssemblyCoordinator = getOrNull(),
                capsuleExportCoordinator = getOrNull(),
                homeBrain = getOrNull(),
            )
        }

    }
