package com.maxrave.simpmusic.viewModel

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.viewModelScope
import com.maxrave.simpmusic.ui.theme.NativePlayheadClock
import com.maxrave.common.AppIdentity
import com.maxrave.common.Config
import com.maxrave.common.Config.ALBUM_CLICK
import com.maxrave.common.Config.DOWNLOAD_CACHE
import com.maxrave.common.Config.PLAYLIST_CLICK
import com.maxrave.common.Config.RECOVER_TRACK_QUEUE
import com.maxrave.common.Config.SHARE
import com.maxrave.common.Config.SONG_CLICK
import com.maxrave.common.Config.VIDEO_CLICK
import com.maxrave.common.LibraryChipType
import com.maxrave.common.SELECTED_LANGUAGE
import com.maxrave.common.STATUS_DONE
import com.maxrave.domain.data.entities.AlbumEntity
import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.entities.LyricsEntity
import com.maxrave.domain.data.entities.NewFormatEntity
import com.maxrave.domain.data.entities.PlaylistEntity
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.entities.SongInfoEntity
import com.maxrave.domain.data.entities.TranslatedLyricsEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.canvas.CanvasResult
import com.maxrave.domain.data.model.download.DownloadProgress
import com.maxrave.domain.data.model.intent.GenericIntent
import com.maxrave.domain.data.model.metadata.Lyrics
import com.maxrave.domain.data.model.promo.Promo
import com.maxrave.domain.data.model.streams.TimeLine
import com.maxrave.domain.data.model.update.UpdateData
import com.maxrave.domain.data.player.GenericCastState
import com.maxrave.domain.data.player.LiveStreamRegistry
import com.maxrave.domain.extension.decodeHtmlEntities
import com.maxrave.domain.extension.isSong
import com.maxrave.domain.extension.isVideo
import com.maxrave.domain.extension.toGenericMediaItem
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.data.model.lyrics.RomanizationLanguage
import com.maxrave.domain.data.model.metadata.Line
import com.maxrave.domain.manager.DataStoreManager.Values.FALSE
import com.maxrave.domain.manager.DataStoreManager.Values.TRUE
import com.maxrave.common.MERGING_DATA_TYPE
import com.maxrave.common.MediaStreamKey
import com.maxrave.common.MediaVersion
import com.maxrave.common.StreamLeg
import com.maxrave.domain.mediaservice.arbiter.PlaybackCommandArbiter
import com.maxrave.domain.mediaservice.handler.ControlState
import com.maxrave.domain.mediaservice.version.LivePlaybackSnapshot
import com.maxrave.domain.mediaservice.version.MediaVersionMode
import com.maxrave.domain.mediaservice.version.MediaVersionSwitchCoordinator
import com.maxrave.domain.mediaservice.version.MediaVersionSwitchState
import com.maxrave.domain.mediaservice.version.TrackMediaModeOverride
import com.maxrave.domain.mediaservice.version.VideoCompanionController
import com.maxrave.domain.mediaservice.version.VideoCompanionEvent
import com.maxrave.domain.mediaservice.version.VideoQualityPreference
import com.maxrave.domain.mediaservice.version.VideoQualityState
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.mediaservice.handler.NowPlayingTrackState
import com.maxrave.domain.mediaservice.handler.PlayerEvent
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.mediaservice.handler.RepeatState
import com.maxrave.domain.mediaservice.handler.SimpleMediaState
import com.maxrave.domain.mediaservice.handler.SleepTimerState
import com.maxrave.domain.mediaservice.handler.addToQueueBlock
import com.maxrave.domain.repository.ActivePlaybackQuality
import com.maxrave.domain.repository.AlbumRepository
import com.maxrave.domain.repository.CacheRepository
import com.maxrave.domain.repository.DiscordRepository
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.LyricsCanvasRepository
import com.maxrave.domain.repository.PlaylistRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.repository.StreamRepository
import com.maxrave.domain.repository.UpdateRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.utils.YouTubeLikeStatus
import com.maxrave.domain.utils.isEndlessQueueId
import com.maxrave.domain.utils.toListName
import com.maxrave.domain.utils.toLyrics
import com.maxrave.domain.utils.toLyricsEntity
import com.maxrave.domain.utils.toSongEntity
import com.maxrave.domain.utils.toSyncedLyrics
import com.maxrave.domain.utils.toTrack
import com.maxrave.logger.LogLevel
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.data.lyrics.LyricLine
import com.maxrave.simpmusic.data.lyrics.LyricsFetcher
import com.maxrave.simpmusic.data.lyrics.LyricsLadderSettingsStore
import com.maxrave.simpmusic.data.lyrics.LyricsLadderSettings
import com.maxrave.simpmusic.data.lyrics.LyricsMapper
import com.maxrave.simpmusic.data.lyrics.LyricsProviderState
import com.maxrave.simpmusic.data.lyrics.LyricsQuery
import com.maxrave.simpmusic.data.lyrics.LyricsRepository
import com.maxrave.simpmusic.data.lyrics.LyricsSource
import com.maxrave.simpmusic.data.lyrics.ProviderHit
import com.maxrave.simpmusic.expect.getDownloadFolderPath
import com.maxrave.simpmusic.expect.isOnUnmeteredNetwork
import com.maxrave.simpmusic.expect.ui.toByteArray
import com.maxrave.simpmusic.getPlatform
import com.maxrave.simpmusic.utils.LyricsPromo
import com.maxrave.simpmusic.utils.VersionManager
import com.maxrave.simpmusic.utils.decodeLyricsPromos
import com.maxrave.simpmusic.utils.decodePromos
import com.maxrave.simpmusic.utils.shownPromoIds
import com.maxrave.simpmusic.utils.withShownPromo
import com.maxrave.simpmusic.ui.component.toLyricLines
import com.maxrave.simpmusic.ui.screen.player.content.stripRichSyncTimestamps
import com.maxrave.simpmusic.viewModel.base.BaseViewModel
import com.streamify.amazon.catalog.AmazonCatalogApi
import com.streamify.brain.adapter.createPlatformBrainSegmentWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.cancellable
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getString
import org.koin.core.component.inject
import org.simpmusic.lastfm.completeLogin
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.added_local_playlist
import simpmusic.composeapp.generated.resources.added_to_queue
import simpmusic.composeapp.generated.resources.added_to_youtube_liked
import simpmusic.composeapp.generated.resources.disliked
import simpmusic.composeapp.generated.resources.error
import simpmusic.composeapp.generated.resources.discord_login_failed
import simpmusic.composeapp.generated.resources.lastfm_login_failed
import simpmusic.composeapp.generated.resources.login_success
import simpmusic.composeapp.generated.resources.play_next
import simpmusic.composeapp.generated.resources.removed_from_youtube_liked
import simpmusic.composeapp.generated.resources.shared
import simpmusic.composeapp.generated.resources.updated
import simpmusic.composeapp.generated.resources.vote_submitted
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.reflect.KClass
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

// DataStore key for the kotlin-footguns star prompt. Cleared on every version bump,
// so the ask comes back after an update - same policy as OPEN_APP_TIME.
const val FOOTGUNS_STAR_KEY = "footguns_starred"

@OptIn(ExperimentalCoroutinesApi::class)
class SharedViewModel(
    private val dataStoreManager: DataStoreManager,
    private val streamRepository: StreamRepository,
    private val updateRepository: UpdateRepository,
    private val songRepository: SongRepository,
    private val albumRepository: AlbumRepository,
    private val localPlaylistRepository: LocalPlaylistRepository,
    private val playlistRepository: PlaylistRepository,
    private val lyricsCanvasRepository: LyricsCanvasRepository,
    private val cacheRepository: CacheRepository,
    private val discordRepository: DiscordRepository,
    private val videoCompanionController: VideoCompanionController? = null,
) : BaseViewModel() {
    private var isFirstLiked: Boolean = false
    private var isFirstMiniplayer: Boolean = false
    private var isFirstSuggestions: Boolean = false
    var showedUpdateDialog: Boolean = false
        private set

    fun setShowedUpdateDialog(showed: Boolean) {
        showedUpdateDialog = showed
    }

    private val appIdentity: AppIdentity by inject()
    private val amazonCatalog: AmazonCatalogApi by inject()
    private val playbackBrainObserver: com.streamify.brain.adapter.PlaybackBrainObserver? by lazy {
        getKoin().getOrNull()
    }
    private val blendPlaylistRegistry: com.streamify.brain.adapter.BlendPlaylistRegistry? by lazy {
        getKoin().getOrNull()
    }
    private val telemetrySpine: com.streamify.telemetry.ListeningTelemetrySpine? by lazy {
        getKoin().getOrNull()
    }
    private val originGate: com.streamify.playback.PlaybackOriginGate by lazy {
        getKoin().getOrNull() ?: com.streamify.playback.PlaybackOriginGate.shared
    }
    private val vaultApi: com.streamify.vault.api.VaultApi? by lazy {
        getKoin().getOrNull()
    }
    private val commandArbiter: PlaybackCommandArbiter by inject()
    private val companionEventsJob: Job? =
        videoCompanionController?.events?.let { events ->
            viewModelScope.launch {
                events.collect { event ->
                    when (event) {
                        is VideoCompanionEvent.FirstFrame -> {
                            mediaVersionSwitchCoordinator.onVideoFirstFrameRendered(
                                queueItemId = event.trackId,
                                switchGeneration = event.epoch,
                            )
                        }

                        is VideoCompanionEvent.AlignmentChanged -> {
                            mediaVersionSwitchCoordinator.onAlignmentChanged(
                                queueItemId = event.trackId,
                                alignment = event.alignment,
                                switchGeneration = event.epoch,
                            )
                        }

                        is VideoCompanionEvent.ClientRejected -> {
                            mediaVersionSwitchCoordinator.onClientRejected(
                                queueItemId = event.trackId,
                                httpStatus = event.httpStatus,
                                clientProfile = event.clientProfile,
                                switchGeneration = event.epoch,
                            )
                        }

                        is VideoCompanionEvent.TransferProgress -> {
                            mediaVersionSwitchCoordinator.onTransferProgress(
                                queueItemId = event.trackId,
                                bytesTransferred = event.bytesTransferred,
                                switchGeneration = event.epoch,
                            )
                        }

                        is VideoCompanionEvent.Failed -> {
                            mediaVersionSwitchCoordinator.onVideoStreamFailed(
                                queueItemId = event.trackId,
                                reason = event.reason,
                                switchGeneration = event.epoch,
                            )
                        }
                    }
                }
            }
        }
    val mediaVersionSwitchCoordinator: MediaVersionSwitchCoordinator by lazy {
        MediaVersionSwitchCoordinator(
            scope = viewModelScope,
            arbiter = commandArbiter,
            resolveMediaItem = { queueItemId, targetMode ->
                val currentItem = mediaPlayerHandler.nowPlayingState.value.mediaItem
                val cleanId = currentItem.mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO)
                val isLocalUri =
                    currentItem.uri?.startsWith("file://") == true ||
                        currentItem.uri?.startsWith("content://") == true
                if (cleanId.isBlank() || cleanId != queueItemId || isLocalUri) {
                    null
                } else {
                    val targetVersion =
                        if (targetMode == MediaVersionMode.VIDEO) {
                            MediaVersion.AUDIO_VIDEO
                        } else {
                            MediaVersion.AUDIO_ONLY
                        }
                    val audioKey = MediaStreamKey.forLeg(cleanId, StreamLeg.AUDIO)
                    val legKey =
                        MediaStreamKey.forLeg(
                            rawId = cleanId,
                            leg = if (targetVersion == MediaVersion.AUDIO_VIDEO) StreamLeg.VIDEO else StreamLeg.AUDIO,
                        )
                    currentItem.copy(
                        mediaId = audioKey.cleanId,
                        uri = legKey.streamUri,
                        customCacheKey = audioKey.cacheKey,
                        metadata =
                            currentItem.metadata.copy(
                                description =
                                    if (targetVersion == MediaVersion.AUDIO_VIDEO) {
                                        MERGING_DATA_TYPE.VIDEO
                                    } else {
                                        MERGING_DATA_TYPE.SONG
                                    },
                            ),
                        mediaVersion = targetVersion,
                        switchGeneration = mediaVersionSwitchCoordinator.state.value.switchEpoch,
                    )
                }
            },
            sampleLivePlayback = {
                LivePlaybackSnapshot(
                    positionMs = mediaPlayerHandler.player.currentPosition.coerceAtLeast(0L),
                    playWhenReady = mediaPlayerHandler.player.playWhenReady,
                )
            },
            commitSwap = { command ->
                mediaPlayerHandler.player.replaceCurrentMediaItem(
                    mediaItem = command.mediaItem,
                    startPositionMs = command.startPositionMs,
                    playWhenReady = command.playWhenReady,
                )
            },
            onToast = { message -> makeToast(message) },
            companionController = videoCompanionController,
            onAudioSyncOverrideChanged = { trackId, useYouTubeAudio ->
                viewModelScope.launch {
                    val currentItem = mediaPlayerHandler.nowPlayingState.value.mediaItem
                    val cleanId = currentItem.mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO)
                    if (cleanId != trackId) return@launch
                    val isLocalUri =
                        currentItem.uri?.startsWith("file://") == true ||
                            currentItem.uri?.startsWith("content://") == true
                    if (isLocalUri) return@launch

                    val audioKey = MediaStreamKey.forLeg(cleanId, StreamLeg.AUDIO)
                    val targetUri =
                        if (useYouTubeAudio) {
                            streamRepository.getYouTubeStreamOnly(dataStoreManager, trackId) ?: return@launch
                        } else {
                            audioKey.streamUri
                        }

                    // Re-check identity & override state after the suspend call so rapid skips never race.
                    val liveItem = mediaPlayerHandler.nowPlayingState.value.mediaItem
                    val liveCleanId = liveItem.mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO)
                    if (liveCleanId != trackId) return@launch
                    if (mediaVersionSwitchState.value.isAudioSyncOverrideActive != useYouTubeAudio) return@launch

                    val positionMs = mediaPlayerHandler.player.currentPosition.coerceAtLeast(0L)
                    val playWhenReady = mediaPlayerHandler.player.playWhenReady
                    mediaPlayerHandler.player.replaceCurrentMediaItem(
                        mediaItem =
                            liveItem.copy(
                                mediaId = audioKey.cleanId,
                                uri = targetUri,
                                customCacheKey = audioKey.cacheKey,
                                mediaVersion = MediaVersion.AUDIO_ONLY,
                            ),
                        startPositionMs = positionMs,
                        playWhenReady = playWhenReady,
                    )
                }
            },
        )
    }
    val videoQualityState: StateFlow<VideoQualityState> =
        videoCompanionController?.qualityState ?: MutableStateFlow(VideoQualityState())

    fun setVideoQuality(preference: VideoQualityPreference) {
        videoCompanionController?.setQuality(preference)
    }

    fun requestSyncAudioToVideo() {
        val currentId = mediaVersionSwitchState.value.queueItemId ?: return
        mediaVersionSwitchCoordinator.requestSyncAudioOverride(currentId)
    }
    val mediaVersionSwitchState: StateFlow<MediaVersionSwitchState>
        get() = mediaVersionSwitchCoordinator.state
    val mediaVersionOverride: StateFlow<TrackMediaModeOverride?>
        get() = mediaVersionSwitchCoordinator.override

    fun toggleCurrentTrackMediaVersion() {
        mediaVersionSwitchCoordinator.toggleForCurrentTrack(globalWatchVideo = _getVideo.value)
    }

    fun onVideoFirstFrameRendered() {
        val currentItem = mediaPlayerHandler.nowPlayingState.value.mediaItem
        val currentId =
            currentItem.mediaId
                .removePrefix(MERGING_DATA_TYPE.VIDEO)
                .takeIf { it.isNotBlank() }
                ?: return
        val generation = currentItem.switchGeneration.takeIf { it > 0L }
        mediaVersionSwitchCoordinator.onVideoFirstFrameRendered(
            queueItemId = currentId,
            switchGeneration = generation,
        )
    }
    private val vaultQuarantineCoordinator: com.streamify.vault.bridge.VaultPlaybackQuarantineCoordinator? by lazy {
        getKoin().getOrNull()
    }
    private val playbackSurfaceRouter: com.streamify.continuity.router.PlaybackSurfaceRouter? by lazy {
        getKoin().getOrNull()
    }
    val playbackSurface: StateFlow<com.streamify.continuity.router.PlaybackSurfaceState> by lazy {
        playbackSurfaceRouter?.state ?: MutableStateFlow(com.streamify.continuity.router.PlaybackSurfaceState()).asStateFlow()
    }
    private val _isConnectSheetVisible = MutableStateFlow(false)
    val isConnectSheetVisible: StateFlow<Boolean> = _isConnectSheetVisible.asStateFlow()

    private val _remoteEnrichedSong = MutableStateFlow<SongEntity?>(null)
    private val _remoteLyricsData = MutableStateFlow<NowPlayingScreenData.LyricsData?>(null)

    init {
        viewModelScope.launch {
            playbackSurface
                .map { (it.isRemoteControlling || it.isDormant) to it.remoteTrack?.trackId }
                .distinctUntilChanged()
                .collect { (isRemoteOrDormant, trackId) ->
                    if (!isRemoteOrDormant || trackId == null) {
                        _remoteEnrichedSong.value = null
                        _remoteLyricsData.value = null
                    } else {
                        val enriched =
                            try {
                                songRepository.getSongById(trackId).firstOrNull()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Throwable) {
                                null
                            }
                        _remoteEnrichedSong.value = enriched
                        val remoteTrack = playbackSurface.value.remoteTrack
                        val title = remoteTrack?.title?.ifBlank { enriched?.title.orEmpty() } ?: enriched?.title.orEmpty()
                        val artist = remoteTrack?.artist?.ifBlank {
                            enriched?.artistName?.joinToString(", ").orEmpty()
                        } ?: enriched?.artistName?.joinToString(", ").orEmpty()
                        val durationMs = remoteTrack?.durationMs?.takeIf { it > 0L }
                            ?: ((enriched?.durationSeconds ?: 0) * 1000L)
                        if (title.isNotBlank()) {
                            val settings = lyricsLadderSettings.value
                            // Cancellation stays cancellation: a lookup that
                            // died with its caller is not an honest miss.
                            val res =
                                try {
                                    lyricsLadderRepository.lyrics(
                                        videoId = trackId,
                                        title = title,
                                        artist = artist,
                                        durationMs = durationMs,
                                        album = enriched?.albumName,
                                        artists = enriched?.artistName,
                                        sources = settings.enabledSources,
                                        order = settings.order,
                                        prioritizeSyllableSync = settings.prioritizeSyllableSync,
                                    )
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Throwable) {
                                    null
                                }
                            _remoteLyricsData.value = res?.let { hit ->
                                NowPlayingScreenData.LyricsData(
                                    lyrics = LyricsMapper.toDomain(hit),
                                    lyricsProvider = ladderLyricsProvider(hit.source),
                                    lyricLines = hit.lines,
                                )
                            }
                        } else {
                            _remoteLyricsData.value = null
                        }
                    }
                }
        }
    }

    fun openConnectSheet() {
        _isConnectSheetVisible.value = true
    }

    fun dismissConnectSheet() {
        _isConnectSheetVisible.value = false
    }
    private val artUpgradeResolver by lazy { AmazonArtUpgradeResolver(amazonCatalog) }
    private val lyricsLadderStore by lazy {
        LyricsLadderSettingsStore(runCatching { createPlatformBrainSegmentWriter() }.getOrNull())
    }
    private val lyricsLadderRepository by lazy {
        LyricsRepository(
            extraFetchers =
                mapOf(
                    LyricsSource.YOUTUBE_MUSIC to LyricsFetcher { query, _, _ -> fetchCaptionHit(query.videoId) },
                ),
        )
    }
    private val _lyricsLadderSource = MutableStateFlow<LyricsSource?>(null)
    val lyricsLadderSource: StateFlow<LyricsSource?> = _lyricsLadderSource.asStateFlow()
    private val _lyricsProviderStates = MutableStateFlow<Map<LyricsSource, LyricsProviderState>>(emptyMap())
    val lyricsProviderStates: StateFlow<Map<LyricsSource, LyricsProviderState>> = _lyricsProviderStates.asStateFlow()
    private val _ladderResults = MutableStateFlow<Map<LyricsSource, LyricsRepository.Result>>(emptyMap())

    /** Ladder order/enablement/priority, persisted in the segment snapshot (Phase 3 UI). */
    val lyricsLadderSettings: StateFlow<LyricsLadderSettings> get() = lyricsLadderStore.settings

    fun loadLyricsLadderSettings() {
        viewModelScope.launch { lyricsLadderStore.ensureLoaded() }
    }

    fun saveLyricsLadderSettings(settings: LyricsLadderSettings) {
        viewModelScope.launch { lyricsLadderStore.save(settings) }
    }

    private val ladderGeneration = MutableStateFlow(0L)
    private val ladderQuery = MutableStateFlow<LyricsQuery?>(null)
    private val selectedLadderSource = MutableStateFlow<LyricsSource?>(null)
    private var ladderManualFetchJob: Job? = null
    private var ladderJob: Job? = null
    private var artUpgradeJob: Job? = null

    private val _autoInstallCountdownSeconds = MutableStateFlow<Int?>(null)
    val autoInstallCountdownSeconds: StateFlow<Int?> = _autoInstallCountdownSeconds.asStateFlow()

    fun cancelPendingAutoInstall() {
        autoInstallJob?.cancel()
        autoInstallJob = null
        _autoInstallCountdownSeconds.value = null
    }

    private fun scheduleAutoInstallIfEnabled(
        fallbackUrl: String,
        hasVerifiedSha: Boolean,
    ) {
        if (!com.maxrave.simpmusic.data.update.UpdateStateHolder.autoInstallEnabled) return
        if (!com.maxrave.simpmusic.data.update.PlatformUpdater.canAutoInstall()) return
        if (!com.maxrave.simpmusic.data.update.UpdateStateHolder.isPolicyVerified && !hasVerifiedSha) return

        autoInstallJob?.cancel()
        autoInstallJob = viewModelScope.launch {
            try {
                val terminal = com.maxrave.simpmusic.data.update.PlatformUpdater.state.first { state ->
                    state is com.maxrave.simpmusic.data.update.UpdateDownloadState.Ready ||
                        state is com.maxrave.simpmusic.data.update.UpdateDownloadState.Error
                }
                if (terminal !is com.maxrave.simpmusic.data.update.UpdateDownloadState.Ready) return@launch
                val initialMediaId =
                    nowPlayingState.value?.let { it.mediaItem?.mediaId ?: it.songEntity?.videoId }
                // Trigger silent install when playback pauses/stops OR when the player/user shifts to the next track.
                combine(nowPlayingState, controllerState) { trackState, ctrlState ->
                    val currentMediaId = trackState?.let { it.mediaItem?.mediaId ?: it.songEntity?.videoId }
                    com.maxrave.simpmusic.data.update.shouldTriggerAutoInstall(
                        initialMediaId = initialMediaId,
                        currentMediaId = currentMediaId,
                        isPlaying = ctrlState.isPlaying,
                    )
                }.first { it }
                if (!com.maxrave.simpmusic.data.update.UpdateStateHolder.autoInstallEnabled) return@launch
                for (sec in 3 downTo 1) {
                    _autoInstallCountdownSeconds.value = sec
                    kotlinx.coroutines.delay(1_000L)
                    if (!com.maxrave.simpmusic.data.update.UpdateStateHolder.autoInstallEnabled) return@launch
                }
                _autoInstallCountdownSeconds.value = 0
                com.maxrave.simpmusic.data.update.PlatformUpdater.installOrApply(
                    onFallbackOpenUrl = {},
                    fallbackUrl = fallbackUrl,
                )
                kotlinx.coroutines.delay(2_000L)
            } finally {
                _autoInstallCountdownSeconds.value = null
            }
        }
    }

    private val _isCheckingUpdate = MutableStateFlow(false)
    val isCheckingUpdate: StateFlow<Boolean> = _isCheckingUpdate

    private val _liked: MutableStateFlow<Boolean> = MutableStateFlow(false)
    val liked: StateFlow<Boolean> = _liked.asStateFlow()

    var isServiceRunning: Boolean = false
        private set

    fun setServiceRunning(running: Boolean) {
        isServiceRunning = running
    }

    private var _sleepTimerState = MutableStateFlow(SleepTimerState(false, 0))
    val sleepTimerState: StateFlow<SleepTimerState> = _sleepTimerState

    private var regionCode: String? = null
    private var language: String? = null

    private val _format: MutableStateFlow<NewFormatEntity?> = MutableStateFlow(null)
    val format: StateFlow<NewFormatEntity?> = _format.asStateFlow()

    /**
     * Which extractor and cipher decoder produced the current track's URLs, shown in the info sheet.
     *
     * Read alongside the format rather than stored with it: the format row is cached and reused,
     * while this describes the extraction that happened in this run of the app.
     */
    private val _extractSource: MutableStateFlow<String?> = MutableStateFlow(null)
    val extractSource: StateFlow<String?> = _extractSource.asStateFlow()

    /**
     * The quality of the audio actually playing (ADR-028): delegated straight
     * to the playback engine's single authority — the badge never derives from
     * the catalog format row or the repository racing set again.
     */
    val activePlaybackQuality: StateFlow<ActivePlaybackQuality?>
        get() = mediaPlayerHandler.player.activePlaybackQuality

    private var _canvas: MutableStateFlow<CanvasResult?> = MutableStateFlow(null)
    val canvas: StateFlow<CanvasResult?> = _canvas

    private var canvasJob: Job? = null

    private val _intent: MutableStateFlow<GenericIntent?> = MutableStateFlow(null)
    val intent: StateFlow<GenericIntent?> = _intent

    private val _intentSeq = MutableStateFlow(0L)
    val intentSeq: StateFlow<Long> = _intentSeq

    private val _showNotificationPermissionDialog = MutableStateFlow(false)
    val showNotificationPermissionDialog: StateFlow<Boolean> = _showNotificationPermissionDialog

    private val _isOfficialBuild = MutableStateFlow(true)
    val isOfficialBuild: StateFlow<Boolean> = _isOfficialBuild

    // One-shot: the Desktop capsule asks the Now Playing panel, which hosts the page, to open
    // full-screen lyrics. The panel consumes it once shown.
    private val _fullscreenLyricsRequest = MutableStateFlow(false)
    val fullscreenLyricsRequest: StateFlow<Boolean> = _fullscreenLyricsRequest

    fun requestFullscreenLyrics() {
        _fullscreenLyricsRequest.value = true
    }

    fun consumeFullscreenLyricsRequest() {
        _fullscreenLyricsRequest.value = false
    }

    private var getFormatFlowJob: Job? = null

    private val _playlistId: MutableStateFlow<String?> = MutableStateFlow(null)
    val playlistId: StateFlow<String?> = _playlistId.asStateFlow()

    fun setPlaylistId(id: String?) {
        _playlistId.value = id
    }

    var isFullScreen: Boolean = false
        private set

    fun setFullScreen(fullScreen: Boolean) {
        isFullScreen = fullScreen
    }

    private var _nowPlayingState = MutableStateFlow<NowPlayingTrackState?>(null)
    val nowPlayingState: StateFlow<NowPlayingTrackState?> = _nowPlayingState

    fun getQueueDataState() = mediaPlayerHandler.queueData

    val castState: StateFlow<GenericCastState> get() = mediaPlayerHandler.castState

    private var _controllerState =
        MutableStateFlow<ControlState>(
            ControlState(
                isPlaying = false,
                isShuffle = false,
                repeatState = RepeatState.None,
                isLiked = false,
                isNextAvailable = false,
                isPreviousAvailable = false,
                isCrossfading = false,
                volume = 1f,
            ),
        )
    val controllerState: StateFlow<ControlState> = _controllerState
    private val _getVideo: MutableStateFlow<Boolean> = MutableStateFlow(false)
    val getVideo: StateFlow<Boolean> = _getVideo

    val playheadClock = NativePlayheadClock()

    private var _timeline =
        MutableStateFlow<TimeLine>(
            TimeLine(
                current = -1L,
                total = -1L,
                bufferedPercent = 0,
                loading = true,
            ),
        )
    val timeline: StateFlow<TimeLine> = _timeline

    private var _nowPlayingScreenData =
        MutableStateFlow<NowPlayingScreenData>(
            NowPlayingScreenData.initial(),
        )
    val nowPlayingScreenData: StateFlow<NowPlayingScreenData> by lazy {
        combine(_nowPlayingScreenData, playbackSurface, _remoteEnrichedSong, _remoteLyricsData) { local, surface, enriched, remoteLyrics ->
            if ((!surface.isRemoteControlling && !surface.isDormant) || surface.remoteTrack == null) {
                local
            } else {
                val track = surface.remoteTrack!!
                NowPlayingScreenData(
                    playlistName = local.playlistName,
                    isRadioQueue = false,
                    nowPlayingTitle = track.title.ifBlank { enriched?.title ?: "Remote Playback" },
                    artistName = track.artist.ifBlank { enriched?.artistName?.joinToString(", ").orEmpty() },
                    isVideo = false,
                    isExplicit = enriched?.isExplicit ?: false,
                    thumbnailURL = track.artworkUrl ?: enriched?.thumbnails,
                    canvasData = null,
                    lyricsData = remoteLyrics,
                    songInfoData = null,
                )
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), _nowPlayingScreenData.value)
    }

    val surfaceScreenData: StateFlow<NowPlayingScreenData>
        get() = nowPlayingScreenData

    val surfaceTimeline: StateFlow<TimeLine> by lazy {
        combine(_timeline, playbackSurface) { local, surface ->
            if (!surface.isRemoteControlling && !surface.isDormant) {
                local
            } else {
                TimeLine(
                    current = surface.playheadMs,
                    total = surface.durationMs,
                    bufferedPercent = 100,
                    loading = false,
                )
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), _timeline.value)
    }

    val surfaceControllerState: StateFlow<ControlState> by lazy {
        combine(_controllerState, playbackSurface, _remoteEnrichedSong) { local, surface, enriched ->
            if (!surface.isRemoteControlling && !surface.isDormant) {
                local
            } else {
                ControlState(
                    isPlaying = surface.isPlaying,
                    isShuffle = surface.shuffleEnabled,
                    repeatState = when (surface.repeatMode) {
                        com.streamify.continuity.protocol.ConnectRepeatMode.OFF -> RepeatState.None
                        com.streamify.continuity.protocol.ConnectRepeatMode.ALL -> RepeatState.All
                        com.streamify.continuity.protocol.ConnectRepeatMode.ONE -> RepeatState.One
                    },
                    isLiked = enriched?.liked ?: false,
                    isNextAvailable = !surface.isDormant,
                    isPreviousAvailable = !surface.isDormant,
                    isCrossfading = false,
                    volume = surface.volumePct / 100f,
                )
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), _controllerState.value)
    }

    private var lastComputedLyricLineIndex = -1
    val currentLyricLineIndex: StateFlow<Int> =
        combine(
            surfaceTimeline,
            surfaceScreenData,
            getLyricsOffsetMs(),
            com.streamify.lyrics.slyr.BluetoothLatencyTracker.dynamicDelayMs,
        ) { timeline, screenData, lyricsOffsetMs, autoBtDelayMs ->
            val nextIdx = computeActiveLyricLineIndex(
                positionMs = timeline.current,
                lyrics = screenData.lyricsData?.lyrics,
                offsetMs = lyricsOffsetMs + autoBtDelayMs,
                previousIndex = lastComputedLyricLineIndex,
            )
            lastComputedLyricLineIndex = nextIdx
            nextIdx
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), -1)

    private var _likeStatus = MutableStateFlow(YouTubeLikeStatus.INDIFFERENT)
    val likeStatus: StateFlow<YouTubeLikeStatus> = _likeStatus
    private var likeStatusJob: Job? = null

    // The track whose dislike request is still waiting for YouTube. An id rather than a flag, so the
    // pending state belongs to that track only and the next one starts out dislikeable.
    private val _dislikingVideoId = MutableStateFlow<String?>(null)
    val isDislikePending: StateFlow<Boolean> =
        combine(_dislikingVideoId, mediaPlayerHandler.nowPlaying) { pending, now ->
            pending != null && pending == now?.mediaId
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /**
     * Which body of the Apple Music player was open last — held by ENUM NAME so this class stays
     * ignorant of the UI enum, which is internal to the player package.
     *
     * It cannot live in the composable: that player is inside a ModalBottomSheet, so dismissing
     * the sheet disposes the whole tree and takes any rememberSaveable with it — the tab snapped
     * back to the artwork every single time it was reopened. This class is a Koin `single`, so it
     * outlives the sheet while still resetting on app restart, which is the right lifetime for
     * "where I was a moment ago".
     */
    private val _lastPlayerViewTab = MutableStateFlow<String?>(null)
    val lastPlayerViewTab: StateFlow<String?> = _lastPlayerViewTab

    fun setLastPlayerViewTab(tabName: String) {
        _lastPlayerViewTab.value = tabName
    }

    val openAppTime: StateFlow<Int> = dataStoreManager.openAppTime.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), 0)
    private val _shareSavedLyrics: MutableStateFlow<Boolean> = MutableStateFlow(true)
    val shareSavedLyrics: StateFlow<Boolean> get() = _shareSavedLyrics

    init {
        // One-time purge of pre-JioSaavn YouTube format rows (#551): gated inside
        // the repository (enabled + not yet purged), so this is a no-op after the
        // first successful run and whenever JioSaavn is off.
        viewModelScope.launch {
            streamRepository.purgeStaleYouTubeFormatsOnce(dataStoreManager)
        }
        viewModelScope.launch {
            getKoin().getOrNull<com.maxrave.domain.repository.ListenTogetherRepository>()?.room?.collect { room ->
                val peers = room.members.map { it.userId }.filter { it.isNotBlank() && it != room.selfUserId }
                val role = when {
                    !room.inRoom -> com.streamify.telemetry.JamRole.NONE
                    room.isHost -> com.streamify.telemetry.JamRole.HOST
                    else -> com.streamify.telemetry.JamRole.GUEST
                }
                telemetrySpine?.contextTracker?.updateJamState(
                    roomId = room.roomCode,
                    peerIds = peers,
                    role = role,
                )
            }
        }
        viewModelScope.launch {
            log("SharedViewModel init")
            if (dataStoreManager.appVersion.first() != VersionManager.getVersionName()) {
                dataStoreManager.resetOpenAppTime()
                dataStoreManager.setAppVersion(
                    VersionManager.getVersionName(),
                )
            }
            dataStoreManager.openApp()
            val timeLineJob =
                launch {
                    nowPlayingState
                        .filterNotNull()
                        .flatMapLatest { nowPlayingState ->
                            timeline.map { timeLine ->
                                Pair(timeLine, nowPlayingState)
                            }
                        }.distinctUntilChanged { old, new ->
                            // A live stream's "total" is the seek window mpv reports, and it grows with
                            // every new segment — not a new length, so it must not re-run what a new
                            // length triggers (this fired every few seconds for as long as one played).
                            val sameLiveStream = old.first.isLive && new.first.isLive
                            (old.first.total.toString() + old.second.songEntity?.videoId).hashCode() ==
                                (new.first.total.toString() + new.second.songEntity?.videoId).hashCode() ||
                                (sameLiveStream && old.second.songEntity?.videoId == new.second.songEntity?.videoId)
                        }.collectLatest {
                            val nowPlaying = it.second
                            val timeline = it.first
                            // Lyrics and canvas both key off the track's length, which a live stream has none of.
                            if (timeline.isLive) return@collectLatest
                            log("Timeline job ${(it.first.total.toString() + it.second.songEntity?.videoId).hashCode()}")
                            if (timeline.total > 0 && nowPlaying.songEntity != null) {
                                if (nowPlaying.mediaItem.isSong() && _nowPlayingScreenData.value.canvasData == null) {
                                    Logger.w(tag, "Duration is ${timeline.total}")
                                    Logger.w(tag, "MediaId is ${nowPlaying.mediaItem.mediaId}")
                                    getCanvas(nowPlaying.mediaItem.mediaId, (timeline.total / 1000).toInt())
                                }
                                nowPlaying.songEntity?.let { song ->
                                    if (_nowPlayingScreenData.value.lyricsData == null) {
                                        Logger.w(tag, "Get lyrics from format")
                                        getLyricsFromFormat(nowPlaying.mediaItem.isVideo(), song, (timeline.total / 1000).toInt())
                                    }
                                }
                            }
                        }
                }
            val checkGetVideoJob =
                launch {
                    dataStoreManager.watchVideoInsteadOfPlayingAudio.collectLatest {
                        _getVideo.value = it == TRUE
                    }
                }
            val shareSavedLyricsJob =
                launch {
                    dataStoreManager.helpBuildLyricsDatabase.distinctUntilChanged().collectLatest {
                        _shareSavedLyrics.value = it == TRUE
                    }
                }
//            val controllerStateJob =
//                launch {
//                    controllerState.map { it.isLiked }.distinctUntilChanged().collectLatest {
//                        if (dataStoreManager.combineLocalAndYouTubeLiked.first() == TRUE) {
//                            nowPlayingState.value?.mediaItem?.mediaId?.let {
//                                getLikeStatus(it)
//                            }
//                        }
//                    }
//                }
            timeLineJob.join()
            checkGetVideoJob.join()
            shareSavedLyricsJob.join()
//            controllerStateJob.join()
        }

        viewModelScope.launch {
            vaultQuarantineCoordinator?.performColdStartHygiene()
            val api = vaultApi ?: return@launch
            api.lockEvents.collect {
                vaultQuarantineCoordinator?.stopAndClearVaultPlayback(
                    mediaPlayerHandler = mediaPlayerHandler,
                    onUiStateCleared = {
                        _nowPlayingScreenData.value = NowPlayingScreenData.initial()
                        _nowPlayingState.value = null
                    },
                )
            }
        }

        viewModelScope.launch {
            dataStoreManager.getString("miniplayer_guide").first().let {
                isFirstMiniplayer = it != STATUS_DONE
            }
            dataStoreManager.getString("suggest_guide").first().let {
                isFirstSuggestions = it != STATUS_DONE
            }
            dataStoreManager.getString("liked_guide").first().let {
                isFirstLiked = it != STATUS_DONE
            }
        }
        viewModelScope.launch {
            mediaPlayerHandler.nowPlayingState
                .distinctUntilChangedBy { state ->
                    Triple(
                        state.songEntity?.videoId,
                        state.mediaItem.mediaVersion,
                        state.mediaItem.switchGeneration,
                    )
                }.collectLatest { state ->
                    canvasJob?.cancel()
                    _nowPlayingState.value = state
                    val cleanTrackId =
                        state.mediaItem.mediaId
                            .removePrefix(MERGING_DATA_TYPE.VIDEO)
                            .takeIf { it.isNotBlank() }
                    val isLocalTrack =
                        state.mediaItem.uri?.startsWith("file://") == true ||
                            state.mediaItem.uri?.startsWith("content://") == true
                    mediaVersionSwitchCoordinator.onQueueItemChanged(
                        newQueueItemId = cleanTrackId,
                        globalWatchVideo = _getVideo.value,
                        isVideoAvailable = cleanTrackId != null && !isLocalTrack,
                    )

                    // Seed the timeline from METADATA as soon as the track is known, instead of
                    // waiting for the player. SimpleMediaState.Ready carries a duration and only
                    // fires once the container is parsed; after a queue restore nothing plays, the
                    // position poll never starts (it runs only while isPlaying), and so nothing
                    // ever reports a length — which is why a restored queue showed no times at all.
                    // SongEntity has known the length since the song was first seen.
                    //
                    // Written on EVERY track change, not just when missing: leaving the old value
                    // in place would show the previous track's length over the new one.
                    // Order matters: metadata first because it is available immediately, then the
                    // player's own duration, and only -1 ("not known yet") when neither has one.
                    //
                    // Writing -1 whenever metadata is missing — which this did at first — makes
                    // every radio track and every first-time track flash NA:NA on the clock until
                    // the container is parsed, because those rows have no durationSeconds stored.
                    // Asking the player before giving up covers exactly that case: on a normal
                    // track change it usually already knows.
                    val metadataDurationMs = (state.songEntity?.durationSeconds ?: 0).toLong() * 1000L
                    val seededTotal =
                        metadataDurationMs.takeIf { it > 0L }
                            ?: mediaPlayerHandler.getPlayerDuration().takeIf { it > 0L }
                            ?: -1L
                    _timeline.update { it.copy(total = seededTotal) }
                    state.songEntity?.let { track ->
                        val isVaultPrivate = originGate.isVaultPrivateMedia(track.videoId)
                        if (!isVaultPrivate) {
                            com.streamify.sync.StreamifySyncEngine.onPlaybackTrackChanged(
                                trackId = track.videoId,
                                title = track.title,
                                artistName = track.artistName?.joinToString(", ") ?: "",
                                albumId = track.albumId ?: "",
                                albumName = track.albumName ?: "",
                                durationSec = track.durationSeconds,
                            )
                            val activeQueuePlaylistId = mediaPlayerHandler.queueData.value?.data?.playlistId
                            playbackBrainObserver?.onTrackChanged(
                                videoId = track.videoId,
                                artistIds = track.artistId.orEmpty(),
                                albumId = track.albumId,
                                durationSeconds = track.durationSeconds,
                                origin = blendPlaylistRegistry?.resolveOrigin(activeQueuePlaylistId)
                                    ?: com.streamify.brain.api.PlaybackOriginContext.SOLO,
                            )
                            launch {
                                runCatching {
                                    com.streamify.supabase.SupabaseFriendSync.reportPlayback(
                                        trackId = track.videoId,
                                        title = track.title,
                                        artist = track.artistName?.joinToString(", ") ?: "",
                                        coverUrl = track.thumbnails ?: "",
                                        durationSec = track.durationSeconds,
                                        positionMs = 0L,
                                        isPlaying = true,
                                    )
                                }.onFailure { e ->
                                    Logger.w(tag, "Supabase friend sync reportPlayback failed: ${e.message}")
                                }
                            }
                        }
                        _nowPlayingScreenData.value =
                            NowPlayingScreenData(
                                nowPlayingTitle = track.title,
                                artistName =
                                    track
                                        .artistName
                                        ?.joinToString(", ") ?: "",
                                isVideo = false,
                                thumbnailURL = null,
                                canvasData = null,
                                lyricsData = null,
                                songInfoData = null,
                                playlistName =
                                    mediaPlayerHandler.queueData.value
                                        ?.data
                                        ?.playlistName ?: "",
                                isRadioQueue =
                                    mediaPlayerHandler.queueData.value
                                        ?.data
                                        ?.playlistId
                                        ?.isEndlessQueueId() == true,
                            )
                    }
                    state.mediaItem.let { now ->
                        _canvas.value = null
                        artUpgradeJob?.cancel()
                        getLikeStatus(now.mediaId)
                        getSongInfo(now.mediaId)
                        getFormat(now.mediaId)
                        _nowPlayingScreenData.update {
                            it.copy(
                                thumbnailURL = now.metadata.artworkUri,
                                isVideo = now.isVideo(),
                            )
                        }
                        if (artUpgradeResolver.needsArtUpgrade(now.metadata.artworkUri, now.isVideo())) {
                            val targetVideoId = now.mediaId
                            val rawTitle = state.songEntity?.title ?: now.metadata.title ?: ""
                            val rawArtist =
                                state.songEntity?.artistName?.firstOrNull()
                                    ?: now.metadata.artist
                                    ?: ""
                            val durationSec = state.songEntity?.durationSeconds ?: 0
                            val artworkUri = now.metadata.artworkUri
                            val isVideo = now.isVideo()
                            artUpgradeJob =
                                viewModelScope.launch {
                                    val upgraded =
                                        kotlinx.coroutines.withContext(Dispatchers.IO) {
                                            artUpgradeResolver.resolve(
                                                videoId = targetVideoId,
                                                title = rawTitle,
                                                artist = rawArtist,
                                                durationSeconds = durationSec,
                                                currentArtworkUrl = artworkUri,
                                                isVideo = isVideo,
                                            )
                                        }
                                    if (upgraded != null &&
                                        mediaPlayerHandler.nowPlayingState.value.mediaItem.mediaId == targetVideoId
                                    ) {
                                        _nowPlayingScreenData.update { current ->
                                            current.copy(thumbnailURL = upgraded)
                                        }
                                    }
                                }
                        }
                    }
                    state.songEntity?.let { song ->
                        _liked.value = song.liked == true
                        _nowPlayingScreenData.update {
                            it.copy(
                                isExplicit = song.isExplicit,
                            )
                        }
                    }
                }
        }
        viewModelScope.launch {
            val job1 =
                launch {
                    mediaPlayerHandler.simpleMediaState.collect { mediaState ->
                        when (mediaState) {
                            is SimpleMediaState.Buffering -> {
                                _timeline.update {
                                    it.copy(
                                        loading = true,
                                    )
                                }
                                playheadClock.update(
                                    positionMs = _timeline.value.current,
                                    durationMs = _timeline.value.total,
                                    isPlaying = controllerState.value.isPlaying,
                                    isBuffering = true,
                                )
                            }

                            SimpleMediaState.Initial -> {
                                _timeline.update { it.copy(loading = true) }
                                playheadClock.update(
                                    positionMs = 0L,
                                    durationMs = _timeline.value.total,
                                    isPlaying = false,
                                    isBuffering = true,
                                )
                            }

                            SimpleMediaState.Ended -> {
                                val activeId = nowPlayingState.value?.let { it.mediaItem?.mediaId ?: it.songEntity?.videoId }
                                if (!originGate.isVaultPrivateMedia(activeId)) {
                                    com.streamify.sync.StreamifySyncEngine.flushActivePlaybackSession()
                                    playbackBrainObserver?.onPlaybackEnded()
                                } else {
                                    // Natural end of private playback: drop the eviction
                                    // lease (lock/stop/catalog-play also release it) so the
                                    // offline copy can be evicted again.
                                    originGate.currentVaultFileId()?.let { vaultFileId ->
                                        vaultApi?.releasePlaybackLease(vaultFileId)
                                        originGate.enterCatalog()
                                    }
                                }
                                val endPos = _timeline.value.total.coerceAtLeast(0L)
                                _timeline.update {
                                    it.copy(
                                        current = endPos,
                                        bufferedPercent = 0,
                                        loading = false,
                                    )
                                }
                                playheadClock.update(
                                    positionMs = endPos,
                                    durationMs = _timeline.value.total,
                                    isPlaying = false,
                                    isBuffering = false,
                                )
                            }

                            is SimpleMediaState.Progress -> {
                                val resolvedDuration =
                                    mediaPlayerHandler.getPlayerDuration().takeIf { d -> d > 0L } ?: _timeline.value.total
                                playheadClock.update(
                                    positionMs = mediaState.progress,
                                    durationMs = resolvedDuration,
                                    isPlaying = controllerState.value.isPlaying,
                                    isBuffering = false,
                                )
                                if (mediaState.progress >= 0L && mediaState.progress != _timeline.value.current) {
                                    nowPlayingState.value?.songEntity?.let { activeTrack ->
                                        if (controllerState.value.isPlaying && !originGate.isVaultPrivateMedia(activeTrack.videoId)) {
                                            com.streamify.sync.StreamifySyncEngine.onPlaybackProgressTick(
                                                trackId = activeTrack.videoId,
                                                title = activeTrack.title,
                                                artistName = activeTrack.artistName?.joinToString(", ") ?: "",
                                                albumId = activeTrack.albumId ?: "",
                                                albumName = activeTrack.albumName ?: "",
                                                durationSec = activeTrack.durationSeconds,
                                            )
                                            playbackBrainObserver?.onProgressTick(
                                                videoId = activeTrack.videoId,
                                                artistIds = activeTrack.artistId.orEmpty(),
                                                albumId = activeTrack.albumId,
                                                durationSeconds = activeTrack.durationSeconds,
                                            )
                                        }
                                    }
                                    // A live stream never reports a length (ExoPlayer: C.TIME_UNSET), so
                                    // a missing one means "loading" for everything except a live stream.
                                    if (_timeline.value.total > 0L || _timeline.value.isLive) {
                                        _timeline.update {
                                            it.copy(
                                                total = resolvedDuration,
                                                current = mediaState.progress,
                                                loading = false,
                                            )
                                        }
                                    } else {
                                        _timeline.update {
                                            it.copy(
                                                current = mediaState.progress,
                                                loading = true,
                                                total = resolvedDuration,
                                            )
                                        }
                                    }
                                }
                                // When progress hasn't changed (same value polled again) or is negative,
                                // don't modify loading state. The loading flag is already managed by
                                // Buffering/Ready/Loading state events. Setting loading=true here would
                                // cause rapid flickering whenever the same value arrives twice,
                                // which it can: the handler's ticker and the adapter's position
                                // poll both run at 50ms and are not in step, so a poll is sometimes
                                // read twice. A repeat is not evidence of a stall, and the loading
                                // flag belongs to the Buffering/Ready events rather than to a
                                // guess made here.
                            }

                            is SimpleMediaState.Loading -> {
                                _timeline.update {
                                    it.copy(
                                        bufferedPercent = mediaState.bufferedPercentage,
                                        total = mediaState.duration,
                                        loading = true,
                                    )
                                }
                            }

                            is SimpleMediaState.Ready -> {
                                _timeline.update {
                                    it.copy(
                                        current = mediaPlayerHandler.getProgress(),
                                        loading = false,
                                        // The player's own duration wins, but ONLY when it has one.
                                        // ExoPlayer answers C.TIME_UNSET (a large negative, not
                                        // null) until it has parsed the container, and Ready is
                                        // also published from onIsLoadingChanged — which fires
                                        // before STATE_READY. Writing that would throw away the
                                        // metadata duration seeded on the track change above.
                                        total = mediaState.duration.takeIf { d -> d > 0L } ?: it.total,
                                    )
                                }
                            }
                        }
                    }
                }
            val controllerJob =
                launch {
                    Logger.w(tag, "ControllerJob is running")
                    mediaPlayerHandler.controlState.collectLatest {
                        Logger.w(tag, "ControlState is $it")
                        _controllerState.value = it
                        com.streamify.sync.StreamifySyncEngine.setPlaybackActive(it.isPlaying)
                        // Propagate crossfade state to timeline so UI can react
                        _timeline.update { timeline ->
                            timeline.copy(isCrossfading = it.isCrossfading)
                        }
                    }
                }
            val sleepTimerJob =
                launch {
                    mediaPlayerHandler.sleepTimerState.collectLatest {
                        _sleepTimerState.value = it
                    }
                }
            val playlistNameJob =
                launch {
                    mediaPlayerHandler.queueData.collectLatest { queue ->
                        _nowPlayingScreenData.update {
                            it.copy(
                                playlistName = queue?.data?.playlistName ?: "",
                                isRadioQueue = queue?.data?.playlistId?.isEndlessQueueId() == true,
                            )
                        }
                    }
                }
            val liveStreamJob =
                launch {
                    // A track is only known to be live once its stream has been resolved, so this
                    // follows the registry as well as the track itself.
                    combine(mediaPlayerHandler.nowPlayingState, LiveStreamRegistry.liveVideoIds) { state, liveVideoIds ->
                        state.mediaItem.mediaId in liveVideoIds
                    }.distinctUntilChanged()
                        .collect { isLive -> _timeline.update { it.copy(isLive = isLive) } }
                }
            job1.join()
            controllerJob.join()
            sleepTimerJob.join()
            playlistNameJob.join()
            liveStreamJob.join()
        }
        // Reset downloading songs & playlists to not downloaded (deferred past splash exit)
        viewModelScope.launch {
            if (com.maxrave.simpmusic.startup.ColdStartGate.stage.value != com.maxrave.simpmusic.startup.BootStage.PRE_COMPOSE &&
                com.maxrave.simpmusic.startup.ColdStartGate.stage.value != com.maxrave.simpmusic.startup.BootStage.INTERACTIVE_READY
            ) {
                com.maxrave.simpmusic.startup.ColdStartGate.stage.first {
                    it == com.maxrave.simpmusic.startup.BootStage.INTERACTIVE_READY
                }
            }
            checkAllDownloadingSongs()
            checkAllDownloadingPlaylists()
            checkAllDownloadingLocalPlaylists()
        }
    }

    fun setIntent(intent: GenericIntent?) {
        _intent.value = intent
        if (intent != null) {
            _intentSeq.value = _intentSeq.value + 1L
        }
    }

    /**
     * Finishes a Last.fm login from the `wordbyword://lastfm-auth` callback.
     *
     * It lands here, and not on the login screen, because the callback arrives at the app rather
     * than at any one screen: the user left for their browser, and the screen they left from may
     * not even exist any more if the process was killed. Routing the token onwards through
     * navigation would push a second copy of the login screen on top of the one already open.
     *
     * The screen learns it succeeded by watching the stored session key, not by being told.
     */
    fun completeLastfmLogin(token: String) {
        if (token.isEmpty()) return
        viewModelScope.launch {
            val session = completeLogin(token)
            if (session != null) {
                dataStoreManager.setLastfmSession(
                    sessionKey = session.sessionKey,
                    username = session.username,
                )
                makeToast(getString(Res.string.login_success))
            } else {
                makeToast(getString(Res.string.lastfm_login_failed))
            }
        }
    }

    /**
     * Finishes a Discord login from the `simpmusic://discord-auth` redirect (Full builds). Like the
     * Last.fm callback, the login screen is already open and closes itself once a login is stored.
     */
    fun completeDiscordLogin(callbackUrl: String) {
        viewModelScope.launch {
            if (discordRepository.completeLogin(callbackUrl)) {
                makeToast(getString(Res.string.login_success))
            } else {
                makeToast(getString(Res.string.discord_login_failed))
            }
        }
    }

    fun showNotificationPermissionDialog() {
        _showNotificationPermissionDialog.value = true
    }

    fun dismissNotificationPermissionDialog(doNotShowAgain: Boolean) {
        _showNotificationPermissionDialog.value = false
        if (doNotShowAgain) {
            putString("notification_permission_do_not_ask", "true")
        }
    }

    private fun getLikeStatus(videoId: String?) {
        // Only the latest track may write: a slower reply for the previous track would otherwise
        // land on this one.
        likeStatusJob?.cancel()
        likeStatusJob =
            viewModelScope.launch {
                if (videoId != null) {
                    _likeStatus.value = YouTubeLikeStatus.INDIFFERENT
                    songRepository.getLikeStatus(videoId).collectLatest { status ->
                        _likeStatus.value = status
                    }
                }
            }
    }

    private fun getCanvas(
        videoId: String,
        duration: Int,
    ) {
        Logger.w(tag, "Start getCanvas: $videoId $duration")
//        canvasJob?.cancel()
        viewModelScope.launch {
            // Both sources fill the same slot, so they are tried in order rather than raced:
            // animated artwork first, and a Spotify canvas only if that found nothing AND the user
            // has that switch on too. Neither switch touches the other — a track with no animated
            // artwork still gets its canvas, and turning Spotify off still means no canvas at all.
            val sources =
                buildList {
                    if (dataStoreManager.amAnimatedArtwork.first() == TRUE) {
                        add(lyricsCanvasRepository.getAMAnimatedArtwork(videoId))
                    }
                    if (dataStoreManager.spotifyCanvas.first() == TRUE) {
                        add(lyricsCanvasRepository.getCanvas(dataStoreManager, videoId, duration))
                    }
                }
            if (sources.isEmpty()) return@launch

            var resolved = false
            for (source in sources) {
                if (resolved) break
                source.cancellable().collect { response ->
                    val data = response.data
                    if (response is Resource.Success && data != null && nowPlayingState.value?.mediaItem?.mediaId == videoId) {
                        resolved = true
                        _canvas.value = data
                        _nowPlayingScreenData.update {
                            it.copy(
                                canvasData =
                                    NowPlayingScreenData.CanvasData(
                                        isVideo = data.isVideo,
                                        url = data.canvasUrl,
                                        thumbUrl = data.canvasThumbUrl,
                                    ),
                            )
                        }
                        // Save canvas video url
                        if (data.isVideo) lyricsCanvasRepository.updateCanvasUrl(videoId, data.canvasUrl)
                        // Save canvas thumb url
                        data.canvasThumbUrl?.let { lyricsCanvasRepository.updateCanvasThumbUrl(videoId, it) }
                    } else {
                        log("Get canvas miss from a source: ${response.message}")
                    }
                }
            }

            if (!resolved) {
                nowPlayingState.value?.songEntity?.canvasUrl?.let { url ->
                    _nowPlayingScreenData.update {
                        it.copy(
                            canvasData =
                                NowPlayingScreenData.CanvasData(
                                    isVideo = url.isCanvasVideoUrl(),
                                    url = url,
                                    thumbUrl = nowPlayingState.value?.songEntity?.canvasThumbUrl,
                                ),
                        )
                    }
                }
            }
        }
    }

    fun getString(key: String): String? = runBlocking { dataStoreManager.getString(key).first() }

    /**
     * The `promos` block the last config fetch saved, as it changes. Every DataStore write re-emits
     * the whole settings file (the playback position is saved every few seconds), so only a change
     * to this block's own text gets through.
     */
    fun cachedPromos(): Flow<List<Promo>> =
        dataStoreManager
            .getString(Promo.cacheKey(appIdentity.isDevBuild))
            .distinctUntilChanged()
            .map(::decodePromos)

    /** The same block's entries placed under the lyrics, as it changes. */
    fun cachedLyricsPromos(): Flow<List<LyricsPromo>> =
        dataStoreManager
            .getString(Promo.cacheKey(appIdentity.isDevBuild))
            .distinctUntilChanged()
            .map(::decodeLyricsPromos)

    /** The ids of the launch banners this app version has already shown. */
    suspend fun shownPromos(): Set<String> = shownPromosFlow().first()

    /** The same ids as they change: the lyrics line stays on screen, and on two pages at once. */
    fun shownPromosFlow(): Flow<Set<String>> =
        dataStoreManager
            .getString(Promo.shownKey(appIdentity.isDevBuild))
            .distinctUntilChanged()
            .map { shownPromoIds(stored = it, appVersion = VersionManager.getVersionName()) }

    /** Each banner once per app version, however it was closed. */
    fun markPromoShown(id: String) {
        viewModelScope.launch {
            val key = Promo.shownKey(appIdentity.isDevBuild)
            dataStoreManager.putString(
                key,
                withShownPromo(dataStoreManager.getString(key).first(), VersionManager.getVersionName(), id),
            )
        }
    }

    // A Library tab asked for from outside the Library screen (a deep link); the screen selects it
    // the next time it composes and clears the request.
    private val _libraryTabRequest = MutableStateFlow<LibraryChipType?>(null)
    val libraryTabRequest: StateFlow<LibraryChipType?> = _libraryTabRequest.asStateFlow()

    fun requestLibraryTab(tab: LibraryChipType?) {
        _libraryTabRequest.value = tab
    }

    // The song recognition sheet asked for from outside Search (simpmusic://recognize, the Quick
    // Settings tile); Search opens it the next time it composes and clears the request.
    private val _songRecognitionRequest = MutableStateFlow(false)
    val songRecognitionRequest: StateFlow<Boolean> = _songRecognitionRequest.asStateFlow()

    fun requestSongRecognition(requested: Boolean) {
        _songRecognitionRequest.value = requested
    }

    fun putString(
        key: String,
        value: String,
    ) {
        viewModelScope.launch {
            dataStoreManager.putString(key, value)
            com.streamify.sync.StreamifySyncEngine.recordSettingChange(key, value)
        }
    }

    fun setSleepTimer(minutes: Int) {
        mediaPlayerHandler.sleepStart(minutes)
    }

    fun stopSleepTimer() {
        mediaPlayerHandler.sleepStop()
    }

    private var _downloadState: MutableStateFlow<DownloadHandler.Download?> = MutableStateFlow(null)
    var downloadState: StateFlow<DownloadHandler.Download?> = _downloadState.asStateFlow()

    fun checkIsRestoring() {
        viewModelScope.launch {
            val downloadedCacheKeys = cacheRepository.getAllCacheKeys(DOWNLOAD_CACHE)
            songRepository.getDownloadedSongs().first().let { songs ->
                songs?.forEach { song ->
                    if (!downloadedCacheKeys.contains(song.videoId)) {
                        songRepository.updateDownloadState(
                            song.videoId,
                            DownloadState.STATE_NOT_DOWNLOADED,
                        )
                    }
                }
            }
            playlistRepository.getAllDownloadedPlaylist().first().let { list ->
                for (data in list) {
                    when (data) {
                        is AlbumEntity -> {
                            val tracks = data.tracks ?: emptyList()
                            if (tracks.isEmpty() ||
                                (
                                    !downloadedCacheKeys.containsAll(
                                        tracks,
                                    )
                                )
                            ) {
                                albumRepository.updateAlbumDownloadState(
                                    data.browseId,
                                    DownloadState.STATE_NOT_DOWNLOADED,
                                )
                            }
                        }

                        is PlaylistEntity -> {
                            val tracks = data.tracks ?: emptyList()
                            if (tracks.isEmpty() ||
                                (
                                    !downloadedCacheKeys.containsAll(
                                        tracks,
                                    )
                                )
                            ) {
                                playlistRepository.updatePlaylistDownloadState(
                                    data.id,
                                    DownloadState.STATE_NOT_DOWNLOADED,
                                )
                            }
                        }

                        is LocalPlaylistEntity -> {
                            val tracks = data.tracks ?: emptyList()
                            if (tracks.isEmpty() ||
                                (
                                    !downloadedCacheKeys.containsAll(
                                        tracks,
                                    )
                                )
                            ) {
                                localPlaylistRepository.updateLocalPlaylistDownloadState(
                                    DownloadState.STATE_NOT_DOWNLOADED,
                                    data.id,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    fun insertLyrics(lyrics: LyricsEntity) {
        viewModelScope.launch {
            lyricsCanvasRepository.insertLyrics(lyrics)
        }
    }

    /**
     * Lyrics typed into Add lyrics take the offline lyrics' path: [updateLyrics] caches and shows
     * them, and contributes them when Help build lyrics database is on. The cache write of its own
     * keeps them for a song that ended while they were being typed, which [updateLyrics] skips.
     */
    fun saveUserLyrics(
        videoId: String,
        lyrics: Lyrics,
    ) {
        updateLyrics(videoId, (timeline.value.total / 1000).toInt(), lyrics, false, LyricsProvider.OFFLINE)
        insertLyrics(lyrics.toLyricsEntity(videoId))
        viewModelScope.launch { getAITranslationLyrics(videoId, lyrics) }
    }

    fun loadSharedMediaItem(videoId: String) {
        viewModelScope.launch {
            val localSong = songRepository.getSongById(videoId).firstOrNull()
            if (localSong != null) {
                val track = localSong.toTrack()
                mediaPlayerHandler.setQueueData(
                    QueueData.Data(
                        listTracks = arrayListOf(track),
                        firstPlayedTrack = track,
                        playlistId = "RDAMVM$videoId",
                        playlistName = getString(Res.string.shared),
                        playlistType = PlaylistType.RADIO,
                        continuation = null,
                    ),
                )
                loadMediaItemFromTrack(track, SONG_CLICK)
            } else {
                streamRepository.getFullMetadata(videoId).collectLatest { response ->
                    val track = response.data
                    when (response) {
                        is Resource.Success if (track != null) -> {
                            mediaPlayerHandler.setQueueData(
                                QueueData.Data(
                                    listTracks = arrayListOf(track),
                                    firstPlayedTrack = track,
                                    playlistId = "RDAMVM$videoId",
                                    playlistName = getString(Res.string.shared),
                                    playlistType = PlaylistType.RADIO,
                                    continuation = null,
                                ),
                            )
                            loadMediaItemFromTrack(track, SONG_CLICK)
                        }

                        else -> {
                            log("Load shared media item error: ${response.message}", LogLevel.WARN)
                            makeToast("${getString(Res.string.error)}: ${response.message}")
                        }
                    }
                }
            }
        }
    }

    fun playVaultPrivateFile(file: com.streamify.vault.api.VaultFile) {
        viewModelScope.launch {
            val coordinator = vaultQuarantineCoordinator
            if (coordinator == null) {
                makeToast("Vault playback unavailable")
                return@launch
            }
            coordinator
                .launchVaultPrivateMedia(file, mediaPlayerHandler)
                .onFailure { err ->
                    log("Vault private playback failed: ${err.message}", LogLevel.WARN)
                    makeToast("${getString(Res.string.error)}: ${err.message ?: "Unable to play vault file"}")
                }
        }
    }

    fun stopVaultPrivatePlayback() {
        viewModelScope.launch {
            vaultQuarantineCoordinator?.stopAndClearVaultPlayback(
                mediaPlayerHandler = mediaPlayerHandler,
                onUiStateCleared = {
                    _nowPlayingScreenData.value = NowPlayingScreenData.initial()
                    _nowPlayingState.value = null
                },
            )
        }
    }

    fun loadMediaItemFromTrack(
        track: Track,
        type: String,
        index: Int? = null,
    ) {
        viewModelScope.launch {
            val previousVaultId = originGate.currentVaultFileId()
            if (previousVaultId != null) {
                runCatching { vaultApi?.releasePlaybackLease(previousVaultId) }
            }
            originGate.enterCatalog()
            if (type != RECOVER_TRACK_QUEUE) {
                val summary = com.streamify.continuity.protocol.ConnectQueueWindowItem(
                    queueItemId = track.videoId,
                    sortKey = com.streamify.continuity.queue.FractionalQueueEngine.keyBetween(null, null),
                    trackId = track.videoId,
                    title = track.title,
                    artist = track.artists?.joinToString(", ") { it.name }.orEmpty(),
                    artworkUrl = track.thumbnails?.lastOrNull()?.url,
                    durationMs = (track.durationSeconds ?: 0) * 1000L,
                )
                if (playbackSurfaceRouter?.onPlayTrackRequested(track.videoId, summary) == true) {
                    return@launch
                }
            }
            if (type != RECOVER_TRACK_QUEUE) {
                val surface = when {
                    type.contains("ALBUM", ignoreCase = true) -> com.streamify.telemetry.SourceSurface.ALBUM
                    type.contains("PLAYLIST", ignoreCase = true) -> com.streamify.telemetry.SourceSurface.PLAYLIST
                    type.contains("RADIO", ignoreCase = true) -> com.streamify.telemetry.SourceSurface.RADIO
                    type.contains("DOWNLOAD", ignoreCase = true) -> com.streamify.telemetry.SourceSurface.DOWNLOADS
                    type.contains("SEARCH", ignoreCase = true) -> com.streamify.telemetry.SourceSurface.SEARCH
                    type == SONG_CLICK || type == VIDEO_CLICK -> com.streamify.telemetry.SourceSurface.HOME_QUICK_PICKS
                    else -> com.streamify.telemetry.SourceSurface.LIBRARY
                }
                telemetrySpine?.contextTracker?.markUserInitiatedPlay(track.videoId, surface)
            }
            if (type != RECOVER_TRACK_QUEUE &&
                com.maxrave.simpmusic.data.update.UpdateStateHolder.isOnlineStreamingBlocked
            ) {
                val localSong = songRepository.getSongById(track.videoId).firstOrNull()
                if (localSong?.downloadState != com.maxrave.domain.data.entities.DownloadState.STATE_DOWNLOADED) {
                    log("Blocked online playback for ${track.videoId}: enforced signed update required", LogLevel.WARN)
                    showedUpdateDialog = true
                    return@launch
                }
            }
            mediaPlayerHandler.clearMediaItems()
            songRepository.insertSong(track.toSongEntity()).lastOrNull()?.let {
                println("insertSong: $it")
                songRepository
                    .getSongById(track.videoId)
                    .collect { songEntity ->
                        if (songEntity != null) {
                            Logger.w("Check like", "loadMediaItemFromTrack ${songEntity.liked}")
                            _liked.value = songEntity.liked
                        }
                    }
            }
            track.durationSeconds?.let {
                songRepository.updateDurationSeconds(
                    it,
                    track.videoId,
                )
            }
            mediaPlayerHandler.addMediaItem(track.toGenericMediaItem(), playWhenReady = type != RECOVER_TRACK_QUEUE)

            when (type) {
                SONG_CLICK -> {
                    mediaPlayerHandler.getRelated(track.videoId)
                }

                VIDEO_CLICK -> {
                    mediaPlayerHandler.getRelated(track.videoId)
                }

                SHARE -> {
                    mediaPlayerHandler.getRelated(track.videoId)
                }

                PLAYLIST_CLICK -> {
                    if (index == null) {
//                                        fetchSourceFromQueue(downloaded = downloaded ?: 0)
                        loadPlaylistOrAlbum(index = 0)
                    } else {
//                                        fetchSourceFromQueue(index!!, downloaded = downloaded ?: 0)
                        loadPlaylistOrAlbum(index = index)
                    }
                }

                ALBUM_CLICK -> {
                    if (index == null) {
//                                        fetchSourceFromQueue(downloaded = downloaded ?: 0)
                        loadPlaylistOrAlbum(index = 0)
                    } else {
//                                        fetchSourceFromQueue(index!!, downloaded = downloaded ?: 0)
                        loadPlaylistOrAlbum(index = index)
                    }
                }
            }
        }
    }

    /**
     * Records seek telemetry for a [newProgress] percent jump and forwards it to the player.
     * Shared by the percent-based [UIEvent.UpdateProgress] (seek bars) and the absolute
     * [UIEvent.SeekToPositionMs] (Best Part pill), so both seek paths observe identically.
     */
    private suspend fun applyProgressPercent(newProgress: Float) {
        val prev = _timeline.value
        if (prev.total > 0L) {
            val targetMs = (newProgress / 100f * prev.total).toLong()
            if (prev.current - targetMs >= 5_000L) {
                _nowPlayingState.value?.songEntity?.let { track ->
                    playbackBrainObserver?.onSeekBackward(track.videoId, targetMs)
                }
                telemetrySpine?.contextTracker?.recordSeek(forward = false)
            } else if (targetMs - prev.current >= 5_000L) {
                telemetrySpine?.contextTracker?.recordSeek(forward = true)
            }
        }
        mediaPlayerHandler.onPlayerEvent(
            PlayerEvent.UpdateProgress(
                newProgress,
            ),
        )
    }

    fun onUIEvent(uiEvent: UIEvent) =
        viewModelScope.launch {
            when (uiEvent) {
                UIEvent.Backward -> {
                    val surface = playbackSurface.value
                    if (surface.isRemoteControlling) {
                        val target = (surface.playheadMs - 10_000L).coerceAtLeast(0L)
                        if (playbackSurfaceRouter?.onSeekTo(target) == true) return@launch
                    }
                    _nowPlayingState.value?.songEntity?.let { track ->
                        playbackBrainObserver?.onSeekBackward(track.videoId, _timeline.value.current)
                    }
                    telemetrySpine?.contextTracker?.recordSeek(forward = false)
                    mediaPlayerHandler.onPlayerEvent(
                        PlayerEvent.Backward,
                    )
                }

                UIEvent.Forward -> {
                    val surface = playbackSurface.value
                    if (surface.isRemoteControlling) {
                        val dur = surface.durationMs
                        val rawTarget = surface.playheadMs + 10_000L
                        val target = if (dur > 0L) rawTarget.coerceAtMost(dur) else rawTarget
                        if (playbackSurfaceRouter?.onSeekTo(target) == true) return@launch
                    }
                    telemetrySpine?.contextTracker?.recordSeek(forward = true)
                    mediaPlayerHandler.onPlayerEvent(PlayerEvent.Forward)
                }

                UIEvent.PlayPause -> {
                    if (playbackSurfaceRouter?.onPlayPause() == true) return@launch
                    val activeId = nowPlayingState.value?.let { it.mediaItem?.mediaId ?: it.songEntity?.videoId }
                    if (controllerState.value.isPlaying && !originGate.isVaultPrivateMedia(activeId)) {
                        playbackBrainObserver?.onPlaybackPaused()
                    }
                    mediaPlayerHandler.onPlayerEvent(
                        PlayerEvent.PlayPause,
                    )
                }

                UIEvent.Next -> {
                    if (playbackSurfaceRouter?.onSkipNext() == true) return@launch
                    mediaPlayerHandler.onPlayerEvent(PlayerEvent.Next)
                }

                UIEvent.Previous -> {
                    if (playbackSurfaceRouter?.onSkipPrevious() == true) return@launch
                    mediaPlayerHandler.onPlayerEvent(
                        PlayerEvent.Previous,
                    )
                }

                UIEvent.SkipToPrevious -> {
                    if (playbackSurfaceRouter?.onSkipPrevious() == true) return@launch
                    mediaPlayerHandler.onPlayerEvent(
                        PlayerEvent.SkipToPrevious,
                    )
                }

                UIEvent.Stop -> {
                    mediaPlayerHandler.onPlayerEvent(PlayerEvent.Stop)
                }

                is UIEvent.UpdateProgress -> {
                    val surface = playbackSurface.value
                    if (surface.isRemoteControlling && surface.durationMs > 0L) {
                        val targetMs = ((uiEvent.newProgress.coerceIn(0f, 100f) / 100f) * surface.durationMs).toLong()
                        if (playbackSurfaceRouter?.onSeekTo(targetMs) == true) return@launch
                    }
                    applyProgressPercent(uiEvent.newProgress)
                }

                is UIEvent.SeekToPositionMs -> {
                    if (playbackSurfaceRouter?.onSeekTo(uiEvent.positionMs) == true) return@launch
                    val total = _timeline.value.total
                    if (total > 0L) {
                        applyProgressPercent(
                            (uiEvent.positionMs * 100f / total).coerceIn(0f, 100f),
                        )
                    }
                }

                UIEvent.Repeat -> {
                    if (playbackSurfaceRouter?.onCycleRepeat() == true) return@launch
                    mediaPlayerHandler.onPlayerEvent(PlayerEvent.Repeat)
                }

                UIEvent.Shuffle -> {
                    if (playbackSurfaceRouter?.onToggleShuffle() == true) return@launch
                    mediaPlayerHandler.onPlayerEvent(PlayerEvent.Shuffle)
                }

                UIEvent.ToggleLike -> {
                    val surface = playbackSurface.value
                    if (surface.isRemoteControlling) {
                        val remoteTrackId = surface.remoteTrack?.trackId ?: return@launch
                        val currentLiked = _remoteEnrichedSong.value?.liked ?: false
                        val newLiked = !currentLiked
                        songRepository.updateLikeStatus(remoteTrackId, if (newLiked) 1 else 0)
                        _remoteEnrichedSong.value = _remoteEnrichedSong.value?.copy(liked = newLiked)
                        return@launch
                    }
                    Logger.w(tag, "ToggleLike")
                    mediaPlayerHandler.onPlayerEvent(PlayerEvent.ToggleLike)
                    _nowPlayingState.value?.songEntity?.let { track ->
                        val newLiked = !track.liked
                        playbackBrainObserver?.onTrackLiked(
                            videoId = track.videoId,
                            artistIds = track.artistId.orEmpty(),
                            isLiked = newLiked,
                        )
                        viewModelScope.launch {
                            telemetrySpine?.recordInteraction(
                                videoId = track.videoId,
                                kind = if (newLiked) {
                                    com.streamify.telemetry.InteractionKind.LIKED
                                } else {
                                    com.streamify.telemetry.InteractionKind.UNLIKED
                                },
                            )
                        }
                        viewModelScope.launch {
                            com.streamify.supabase.SupabaseLibrarySync.syncLike(
                                trackId = track.videoId,
                                title = track.title,
                                artist = track.artistName?.joinToString(", ") ?: "",
                                album = track.albumName,
                                coverUrl = track.thumbnails,
                                durationSec = track.durationSeconds,
                                isLiked = newLiked,
                            )
                        }
                    }
                }

                is UIEvent.UpdateVolume -> {
                    val newVolume = uiEvent.newVolume
                    if (playbackSurfaceRouter?.onSetVolume((newVolume * 100f).toInt().coerceIn(0, 100)) == true) {
                        return@launch
                    }
                    playbackBrainObserver?.onVolumeChanged(newVolume)
                    // Apply to the player first: persisting to DataStore is a suspending disk write
                    // and must not sit between the user's gesture and the audible change.
                    mediaPlayerHandler.onPlayerEvent(PlayerEvent.UpdateVolume(newVolume))
                    dataStoreManager.setPlayerVolume(newVolume)
                }
            }
        }

    override fun onCleared() {
        super.onCleared()
        Logger.w("Check onCleared", "onCleared")
    }

    fun getLocation() {
        viewModelScope.launch {
            val currentLoc = dataStoreManager.location.first()
            if (currentLoc.isEmpty() || currentLoc == "VN") {
                dataStoreManager.setLocation("IN")
                dataStoreManager.setChartKey("IN")
            }
            regionCode = dataStoreManager.location.first()
            language = dataStoreManager.getString(SELECTED_LANGUAGE).first()
        }
    }

    private fun checkAllDownloadingLocalPlaylists() {
        viewModelScope.launch {
            localPlaylistRepository.getAllDownloadingLocalPlaylists().collectLatest { playlists ->
                playlists.forEach { playlist ->
                    localPlaylistRepository.updateDownloadState(playlist.id, 0, successMessage = resolveString(Res.string.updated)).lastOrNull()
                }
            }
        }
    }

    private fun checkAllDownloadingPlaylists() {
        viewModelScope.launch {
            playlistRepository.getAllDownloadingPlaylist().collectLatest { list ->
                list.forEach { data ->
                    when (data) {
                        is AlbumEntity -> {
                            albumRepository.updateAlbumDownloadState(data.browseId, 0)
                        }

                        is PlaylistEntity -> {
                            playlistRepository.updatePlaylistDownloadState(data.id, 0)
                        }

                        else -> {
                            // Skip
                        }
                    }
                }
            }
        }
    }

    private fun checkAllDownloadingSongs() {
        viewModelScope.launch {
            songRepository.getDownloadingSongs().collect { songs ->
                songs?.forEach { song ->
                    songRepository.updateDownloadState(
                        song.videoId,
                        DownloadState.STATE_NOT_DOWNLOADED,
                    )
                }
            }
            songRepository.getPreparingSongs().collect { songs ->
                songs.forEach { song ->
                    songRepository.updateDownloadState(
                        song.videoId,
                        DownloadState.STATE_NOT_DOWNLOADED,
                    )
                }
            }
        }
    }

    private var smartDownloadsJob: Job? = null

    /**
     * Smart downloads, asked for by MainActivity.onStart: every time the app comes onto the screen,
     * the only moment Android lets it start the download service. Not from init: the Glance widgets
     * create this ViewModel with the app in the background. Opening the app many times a day stays
     * cheap: three settings are read, the pass itself runs at most once a day (the run is stamped
     * before it starts), and never twice at once.
     */
    fun runSmartDownloadsIfDue() {
        if (getPlatform() != Platform.Android) return
        if (smartDownloadsJob?.isActive == true) return
        smartDownloadsJob =
            viewModelScope.launch {
                if (dataStoreManager.smartDownloadsEnabled.first() != TRUE) return@launch
                if (dataStoreManager.localTrackingEnabled.first() != TRUE) return@launch
                val nowMillis = Clock.System.now().toEpochMilliseconds()
                val sinceLastRun = nowMillis - dataStoreManager.smartDownloadsLastRun.first()
                // A last run stamped in the future (the clock was moved back) does not block the pass.
                if (sinceLastRun in 0 until 1.days.inWholeMilliseconds) return@launch
                if (!isOnUnmeteredNetwork()) return@launch
                // Stamped first: a pass that fails is not retried at every launch, and a call arriving
                // while this one runs finds the day already done.
                dataStoreManager.setSmartDownloadsLastRun(nowMillis)
                songRepository.runSmartDownloads(dataStoreManager.smartDownloadsCount.first())
            }
    }

    private fun getFormat(mediaId: String?) {
        if (mediaId != _format.value?.videoId && !mediaId.isNullOrEmpty()) {
            _format.value = null
            _extractSource.value = streamRepository.getExtractSource(mediaId)
            getFormatFlowJob?.cancel()
            getFormatFlowJob =
                viewModelScope.launch {
                    streamRepository.getFormatFlow(mediaId).cancellable().collectLatest { f ->
                        Logger.d(tag, "Get format for $mediaId: itag ${f?.itag}, expires ${f?.expiredTime}")
                        if (f != null) {
                            _format.value = f
                        } else {
                            _format.value = null
                        }
                        // Re-read on every emission: the first one usually lands before the
                        // extractor has finished, so the source is only known on a later pass.
                        // A cached serve in a fresh process never re-extracts, so the
                        // in-memory source stays null — fall back to what the cached row
                        // itself proves (#551) instead of showing "Unknown".
                        _extractSource.value = streamRepository.getExtractSource(mediaId) ?: deriveExtractSource(f)
                    }
                }
        }
    }

    private var songInfoJob: Job? = null

    fun getSongInfo(mediaId: String?) {
        songInfoJob?.cancel()
        songInfoJob =
            viewModelScope.launch {
                if (mediaId != null) {
                    songRepository.getSongInfo(mediaId).collect { song ->
                        _nowPlayingScreenData.update {
                            it.copy(
                                songInfoData = song,
                            )
                        }
                    }
                }
            }
    }

    private var _updateResponse = MutableStateFlow<UpdateData?>(null)
    val updateResponse: StateFlow<UpdateData?> = _updateResponse

    private var autoInstallJob: kotlinx.coroutines.Job? = null

    fun checkForUpdate(force: Boolean = false) {
        viewModelScope.launch {
            if (!force && dataStoreManager.autoCheckForUpdates.first() != TRUE) {
                return@launch
            }
            val nightlyPref = dataStoreManager.getString(com.maxrave.simpmusic.data.update.UpdatePreferences.KEY_NIGHTLY_ENABLED).first()
            com.maxrave.simpmusic.data.update.UpdateStateHolder.nightlyEnabled = nightlyPref == TRUE
            val autoInstallPref = dataStoreManager.getString(com.maxrave.simpmusic.data.update.UpdatePreferences.KEY_AUTO_INSTALL_ENABLED).first()
            com.maxrave.simpmusic.data.update.UpdateStateHolder.autoInstallEnabled = autoInstallPref != FALSE
            // Raised before the coroutine starts, so Home's launch banner, which reads it right after
            // startup, can never miss a check that is already under way but not yet marked.
            _isCheckingUpdate.value = true
            val updateChannel = dataStoreManager.updateChannel.first()
            dataStoreManager.putString(
                "CheckForUpdateAt",
                System.currentTimeMillis().toString(),
            )
            if (updateChannel == DataStoreManager.GITHUB) {
                updateRepository.checkForGithubReleaseUpdate().collectLatest { response ->
                    val data = response.data
                    when (response) {
                        is Resource.Success if (data != null) -> {
                            val nowMs = System.currentTimeMillis()
                            val manifest = com.maxrave.simpmusic.data.update.UpdateStateHolder.latestManifest
                            val seenVer = dataStoreManager.getString("UPDATE_FIRST_SEEN_VERSION").first()
                            val seenAtStr = dataStoreManager.getString("UPDATE_FIRST_SEEN_AT_MS").first()
                            val firstSeenAtMs = if (seenVer == data.tagName && !seenAtStr.isNullOrBlank()) {
                                seenAtStr.toLongOrNull() ?: nowMs
                            } else {
                                dataStoreManager.putString("UPDATE_FIRST_SEEN_VERSION", data.tagName)
                                dataStoreManager.putString("UPDATE_FIRST_SEEN_AT_MS", nowMs.toString())
                                nowMs
                            }
                            val graceHours = manifest?.graceHours ?: 48
                            val isBreaking = com.maxrave.simpmusic.data.update.UpdateStateHolder.isBreaking
                            val urgency =
                                com.maxrave.simpmusic.data.update.computeUpdateUrgency(firstSeenAtMs, nowMs, graceHours, isBreaking)
                            val remainingHours =
                                com.maxrave.simpmusic.data.update.remainingGraceHours(firstSeenAtMs, nowMs, graceHours)
                            com.maxrave.simpmusic.data.update.UpdateStateHolder.update(
                                com.maxrave.simpmusic.data.update.UpdateStateHolder.state.value.copy(
                                    urgency = urgency,
                                    remainingHours = remainingHours,
                                ),
                            )

                            // Network-bound background pre-fetch (resumable via HTTP Range)
                            val binary = com.maxrave.simpmusic.data.update.resolveDeviceBinary(
                                tag = data.tagName,
                                artifacts = manifest?.artifacts ?: emptyMap(),
                            )
                            val sha = manifest?.artifacts?.values?.firstOrNull { it.url == binary.downloadUrl }?.sha256.orEmpty()
                            com.maxrave.simpmusic.data.update.PlatformUpdater.startDownload(
                                tag = data.tagName,
                                url = binary.downloadUrl,
                                expectedSha256 = sha,
                            )
                            scheduleAutoInstallIfEnabled(
                                fallbackUrl = binary.downloadUrl,
                                hasVerifiedSha = sha.isNotBlank(),
                            )

                            _updateResponse.value = data
                            showedUpdateDialog = true
                        }

                        else -> {
                            log("Check for update error: ${response.message}", LogLevel.WARN)
                        }
                    }
                    _isCheckingUpdate.value = false
                }
            } else if (updateChannel == DataStoreManager.FDROID) {
                updateRepository.checkForFdroidUpdate().collectLatest { response ->
                    val data = response.data
                    when (response) {
                        is Resource.Success if (data != null) -> {
                            val nowMs = System.currentTimeMillis()
                            val manifest = com.maxrave.simpmusic.data.update.UpdateStateHolder.latestManifest
                            val seenVer = dataStoreManager.getString("UPDATE_FIRST_SEEN_VERSION").first()
                            val seenAtStr = dataStoreManager.getString("UPDATE_FIRST_SEEN_AT_MS").first()
                            val firstSeenAtMs = if (seenVer == data.tagName && !seenAtStr.isNullOrBlank()) {
                                seenAtStr.toLongOrNull() ?: nowMs
                            } else {
                                dataStoreManager.putString("UPDATE_FIRST_SEEN_VERSION", data.tagName)
                                dataStoreManager.putString("UPDATE_FIRST_SEEN_AT_MS", nowMs.toString())
                                nowMs
                            }
                            val graceHours = manifest?.graceHours ?: 48
                            val isBreaking = com.maxrave.simpmusic.data.update.UpdateStateHolder.isBreaking
                            val urgency =
                                com.maxrave.simpmusic.data.update.computeUpdateUrgency(firstSeenAtMs, nowMs, graceHours, isBreaking)
                            val remainingHours =
                                com.maxrave.simpmusic.data.update.remainingGraceHours(firstSeenAtMs, nowMs, graceHours)
                            com.maxrave.simpmusic.data.update.UpdateStateHolder.update(
                                com.maxrave.simpmusic.data.update.UpdateStateHolder.state.value.copy(
                                    urgency = urgency,
                                    remainingHours = remainingHours,
                                ),
                            )

                            // Network-bound background pre-fetch (resumable via HTTP Range)
                            val binary = com.maxrave.simpmusic.data.update.resolveDeviceBinary(
                                tag = data.tagName,
                                artifacts = manifest?.artifacts ?: emptyMap(),
                            )
                            val sha = manifest?.artifacts?.values?.firstOrNull { it.url == binary.downloadUrl }?.sha256.orEmpty()
                            com.maxrave.simpmusic.data.update.PlatformUpdater.startDownload(
                                tag = data.tagName,
                                url = binary.downloadUrl,
                                expectedSha256 = sha,
                            )
                            scheduleAutoInstallIfEnabled(
                                fallbackUrl = binary.downloadUrl,
                                hasVerifiedSha = sha.isNotBlank(),
                            )

                            _updateResponse.value = data
                            showedUpdateDialog = true
                        }

                        else -> {
                            log("Check for update error: ${response.message}", LogLevel.WARN)
                        }
                    }
                    _isCheckingUpdate.value = false
                }
            }
        }.invokeOnCompletion {
            // Also for a channel neither branch handles, and for a check that throws: the launch
            // banner waits for this flag, so it must never stay raised.
            _isCheckingUpdate.value = false
        }
    }

    /**
     * [signingCerts]: SHA-256 hex of each certificate this APK is signed with. A failed fetch leaves
     * the app usable — it plays offline, and an unknown answer must not lock out our own users.
     */
    fun checkOfficialBuild(
        packageName: String,
        signingCerts: List<String>,
    ) {
        // Streamify: official build check is always true
        _isOfficialBuild.value = true
    }

    fun stopPlayer() {
        _nowPlayingScreenData.value = NowPlayingScreenData.initial()
        _nowPlayingState.value = null
        mediaPlayerHandler.resetSongAndQueue()
        onUIEvent(UIEvent.Stop)
    }

    fun createLocalPlaylist(
        title: String,
        isCollaborative: Boolean = false,
    ) {
        viewModelScope.launch {
            val syncId = com.streamify.sync.HybridLogicalClock.randomUuid()
            localPlaylistRepository
                .insertLocalPlaylist(
                    LocalPlaylistEntity(
                        title = title,
                        syncId = syncId,
                        isCollaborative = isCollaborative,
                        collabRole = "owner",
                    ),
                    getString(Res.string.added_local_playlist),
                ).lastOrNull()
            makeToast(getString(Res.string.added_local_playlist))
        }
    }

    private fun loadPlaylistOrAlbum(index: Int? = null) {
        mediaPlayerHandler.loadPlaylistOrAlbum(index)
    }

    private fun updateLyrics(
        videoId: String,
        duration: Int, // 0 if translated lyrics
        inputLyrics: Lyrics?,
        isTranslatedLyrics: Boolean,
        lyricsProvider: LyricsProvider = LyricsProvider.YTM_ATV,
        // Ladder path only: the raw full-fidelity lines, bypassing the
        // lossy domain conversion every other path goes through.
        lyricLinesOverride: List<LyricLine>? = null,
        // True for explicit user provider switches so Room reflects their choice.
        forcePersist: Boolean = false,
    ) {
        if (inputLyrics == null) {
            _nowPlayingScreenData.update {
                it.copy(
                    lyricsData = null,
                )
            }
            return
        }

        val lyrics =
            inputLyrics.copy(
                lines =
                    inputLyrics.lines?.map { line ->
                        line.copy(
                            words = decodeHtmlEntities(line.words),
                        )
                    },
            )

        if (isTranslatedLyrics && lyricsProvider != LyricsProvider.AI) {
            // Skip sync validation for AI translations — timestamps are copied programmatically
            val originalLyrics = _nowPlayingScreenData.value.lyricsData?.lyrics
            val originalLines = originalLyrics?.lines
            val lyricsLines = lyrics.lines
            if (originalLyrics != null && originalLines != null && lyricsLines != null) {
                var timeSyncErrorCount = 0
                val totalLines = originalLines.size

                if (originalLines.size == lyricsLines.size) {
                    // Line counts match: compare by index (1:1 mapping)
                    originalLines.forEachIndexed { index, originalLine ->
                        val originalTime = originalLine.startTimeMs.toLongOrNull() ?: 0L
                        val translatedLine = lyricsLines[index]
                        val translatedTime = translatedLine.startTimeMs.toLongOrNull() ?: 0L
                        val timeDiff = abs(originalTime - translatedTime)

                        if (timeDiff > 1000L) {
                            timeSyncErrorCount++
                        }
                    }
                } else {
                    // Line count mismatch: use timestamp-based matching with used-line tracking
                    val usedIndices = mutableSetOf<Int>()
                    originalLines.forEach { originalLine ->
                        val originalTime = originalLine.startTimeMs.toLongOrNull() ?: 0L
                        var bestIndex = -1
                        var bestDiff = Long.MAX_VALUE
                        lyricsLines.forEachIndexed { index, line ->
                            if (index !in usedIndices) {
                                val diff = abs((line.startTimeMs.toLongOrNull() ?: 0L) - originalTime)
                                if (diff < bestDiff) {
                                    bestDiff = diff
                                    bestIndex = index
                                }
                            }
                        }
                        if (bestIndex >= 0) {
                            usedIndices.add(bestIndex)
                            if (bestDiff > 1000L) {
                                timeSyncErrorCount++
                            }
                        } else {
                            timeSyncErrorCount++
                        }
                    }
                }

                // Use percentage-based threshold: reject if >25% of lines are out of sync
                val syncErrorRatio = if (totalLines > 0) timeSyncErrorCount.toFloat() / totalLines else 0f
                if (syncErrorRatio > 0.25f || (totalLines > 0 && timeSyncErrorCount > totalLines / 2)) {
                    Logger.w(
                        tag,
                        "Translated lyrics out of sync: $timeSyncErrorCount/$totalLines lines with time diff > 1s (${(syncErrorRatio * 100).toInt()}%)",
                    )

                    _nowPlayingScreenData.update {
                        it.copy(
                            lyricsData =
                                it.lyricsData?.copy(
                                    translatedLyrics = null,
                                ),
                        )
                    }

                    viewModelScope.launch {
                        lyricsCanvasRepository.removeTranslatedLyrics(
                            videoId,
                            dataStoreManager.translationLanguage.first(),
                        )
                        log("Removed out-of-sync translated lyrics for $videoId")
                        val simpMusicLyricsId = lyrics.simpMusicLyrics?.id
                        if (lyricsProvider == LyricsProvider.SIMPMUSIC && !simpMusicLyricsId.isNullOrEmpty()) {
                            lyricsCanvasRepository
                                .voteSimpMusicTranslatedLyrics(
                                    translatedLyricsId = simpMusicLyricsId,
                                    false,
                                ).collectLatest {
                                    when (it) {
                                        is Resource.Error -> {
                                            Logger.w(tag, "Vote SimpMusic Translated Lyrics Error ${it.message}")
                                        }

                                        is Resource.Success -> {
                                            Logger.d(tag, "Vote SimpMusic Translated Lyrics Success")
                                        }
                                    }
                                }
                        }
                        _nowPlayingScreenData.value.lyricsData?.lyrics?.let {
                            getAITranslationLyrics(
                                videoId,
                                it,
                            )
                        }
                    }
                    return
                }
            }
        }

        if (_nowPlayingState.value?.songEntity?.videoId == videoId) {
            val track = _nowPlayingState.value?.track
            when (isTranslatedLyrics) {
                true -> {
                    if (lyricsProvider == LyricsProvider.SIMPMUSIC) {
                        _translatedVoteState.value =
                            VoteData(
                                id = lyrics.simpMusicLyrics?.id ?: "",
                                vote = lyrics.simpMusicLyrics?.vote ?: 0,
                                state = VoteState.Idle,
                            )
                    }
                    _nowPlayingScreenData.update {
                        it.copy(
                            lyricsData =
                                it.lyricsData?.copy(
                                    translatedLyrics = lyrics to lyricsProvider,
                                ),
                        )
                    }
                    if (lyricsProvider != LyricsProvider.SIMPMUSIC && track != null) {
                        viewModelScope.launch {
                            val shouldSendLyricsToSimpMusic = dataStoreManager.helpBuildLyricsDatabase.first() == TRUE
                            if (shouldSendLyricsToSimpMusic) {
                                lyricsCanvasRepository
                                    .insertSimpMusicTranslatedLyrics(
                                        dataStoreManager,
                                        track,
                                        lyrics,
                                        dataStoreManager.translationLanguage.first(),
                                    ).collect {
                                        when (it) {
                                            is Resource.Error -> {
                                                log("Insert SimpMusic Translated Lyrics Error ${it.message}", LogLevel.WARN)
                                            }

                                            is Resource.Success -> {
                                                log("Insert SimpMusic Translated Lyrics Success")
                                            }
                                        }
                                    }
                            }
                        }
                    }
                }

                false -> {
                    if (lyricsProvider == LyricsProvider.SIMPMUSIC) {
                        _lyricsVoteState.value =
                            VoteData(
                                id = lyrics.simpMusicLyrics?.id ?: "",
                                vote = lyrics.simpMusicLyrics?.vote ?: 0,
                                state = VoteState.Idle,
                            )
                    }
                    _nowPlayingScreenData.update {
                        it.copy(
                            lyricsData =
                                NowPlayingScreenData.LyricsData(
                                    lyrics = lyrics,
                                    lyricsProvider = lyricsProvider,
                                    lyricLines =
                                        lyricLinesOverride
                                            ?: lyrics.toLyricLines(
                                                trackDurationMs =
                                                    duration.takeIf { it > 0 }?.let { it * 1000L },
                                            ),
                                ),
                        )
                    }
                    // Save lyrics to database, but never downgrade a cached word-synced
                    // sheet to a line-synced one: a later line-only provider answer must
                    // not erase timings an earlier run already found. A second word-synced
                    // emission and a byte-identical rewrite are skipped too — every skip
                    // is one less needless Room write.
                    viewModelScope.launch {
                        val existing = savedLyricsOrNull(videoId)
                        if (!shouldPersistLyrics(existing, lyrics.syncType, lyrics.lines, forcePersist)) {
                            return@launch
                        }
                        // A lookup cancelled between the read and the write
                        // leaves the cache alone.
                        currentCoroutineContext().ensureActive()
                        lyricsCanvasRepository.insertLyrics(
                            LyricsEntity(
                                videoId = videoId,
                                error = false,
                                lines = lyrics.lines,
                                syncType = lyrics.syncType,
                            ),
                        )
                    }
                    if (lyricsProvider != LyricsProvider.SIMPMUSIC && track != null) {
                        viewModelScope.launch {
                            val shouldSendLyricsToSimpMusic = dataStoreManager.helpBuildLyricsDatabase.first() == TRUE
                            if (shouldSendLyricsToSimpMusic) {
                                lyricsCanvasRepository
                                    .insertSimpMusicLyrics(
                                        dataStoreManager,
                                        track,
                                        duration,
                                        lyrics,
                                    ).collect {
                                        when (it) {
                                            is Resource.Error -> {
                                                Logger.w(tag, "Insert SimpMusic Lyrics Error ${it.message}")
                                            }

                                            is Resource.Success -> {
                                                Logger.d(tag, "Insert SimpMusic Lyrics Success")
                                            }
                                        }
                                    }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun getLyricsFromFormat(
        isVideo: Boolean,
        song: SongEntity,
        duration: Int,
    ) {
        // A live broadcast has nothing to sync lyrics to — the "duration" mpv reports for it is only
        // its seek window — so no provider is asked. Every caller comes through here.
        if (LiveStreamRegistry.isLive(song.videoId)) return
        // A fetch in flight is not "no lyrics": switching the provider re-fetches the same song, and
        // Add lyrics offered meanwhile could be saved over the lyrics the new provider finds.
        _nowPlayingScreenData.update { it.copy(lyricsNotFound = false) }
        ladderJob?.cancel()
        ladderJob =
            viewModelScope.launch {
                val videoId = song.videoId
                log("Get Lyrics From Format for $videoId", LogLevel.WARN)
                val artistName = song.artistName
                val artist =
                    if (artistName?.firstOrNull() != null &&
                        artistName
                            .firstOrNull()
                            ?.contains("Various Artists") == false
                    ) {
                        artistName.firstOrNull()
                    } else {
                        mediaPlayerHandler.nowPlaying
                            .first()
                            ?.metadata
                            ?.artist
                            ?: ""
                    }
                resetLyricsVoteState()
                // The ladder is the default path now: every enabled source races live, and any
                // stored legacy provider key (including ytm_atv) simply maps to its default order.
                // Room-saved lyrics only win when the ladder finds nothing. The per-provider
                // fetchers below stay for targeted sheet fetches and their internal fallbacks.
                runLadderLyrics(song, (artist ?: ""), duration)
            }
    }

    // ── Lyrics ladder ────────────────────────────────────────────────────────

    private fun nextLadderGeneration(): Long = ladderGeneration.updateAndGet { it + 1 }

    private suspend fun runLadderLyrics(
        song: SongEntity,
        artist: String,
        durationSeconds: Int,
    ) {
        val videoId = song.videoId
        val generation = nextLadderGeneration()
        lyricsLadderStore.ensureLoaded()
        val settings = lyricsLadderStore.settings.value

        ladderQuery.value =
            LyricsQuery(
                videoId = videoId,
                title = song.title,
                artist = artist,
                durationMs = durationSeconds.coerceAtLeast(0) * 1000L,
                album = song.albumName,
                artists = song.artistName.orEmpty().ifEmpty { listOf(artist) },
            )
        selectedLadderSource.value = null
        ladderManualFetchJob?.cancel()
        _ladderResults.value = emptyMap()
        _lyricsLadderSource.value = null
        _lyricsProviderStates.value = settings.sequence.associateWith { LyricsProviderState.NOT_FETCHED }

        val result =
            lyricsLadderRepository.lyrics(
                videoId = videoId,
                title = song.title,
                artist = artist,
                durationMs = durationSeconds.coerceAtLeast(0) * 1000L,
                // All credited artists and the album: providers keyed on them
                // (LRCLIB search, TTML catalogues) get the full recording name,
                // while `artist` stays the primary for single-name endpoints.
                artists = song.artistName,
                album = song.albumName,
                sources = settings.enabledSources,
                order = settings.order,
                prioritizeSyllableSync = settings.prioritizeSyllableSync,
                onSourceStarted = { providerStarted(generation, it) },
                onSourceResult = { source, found -> providerFinished(generation, source, found) },
                onSourceCancelled = { providerCancelled(generation, it) },
            )
        if (generation != ladderGeneration.value) return
        // A manual pick made while this race was running wins over its automatic outcome.
        if (selectedLadderSource.value != null) return
        if (result != null) {
            applyLadderResult(result, durationSeconds)
        } else {
            applySavedLyricsFallback(videoId, durationSeconds)
        }
    }

    private fun providerStarted(
        generation: Long,
        source: LyricsSource,
    ) {
        if (generation != ladderGeneration.value) return
        _lyricsProviderStates.update { it + (source to LyricsProviderState.FETCHING) }
    }

    private fun providerFinished(
        generation: Long,
        source: LyricsSource,
        result: LyricsRepository.Result?,
    ) {
        if (generation != ladderGeneration.value) return
        if (result == null) {
            _lyricsProviderStates.update { it + (source to LyricsProviderState.NOT_FOUND) }
            return
        }
        _ladderResults.update { it + (source to result) }
        _lyricsProviderStates.update { it + (source to LyricsProviderState.FOUND) }
        // A targeted fetch the user picked applies itself; the initial race applies on return.
        if (selectedLadderSource.value == source) {
            val seconds = (ladderQuery.value?.durationMs ?: 0L) / 1000L
            applyLadderResult(result, seconds.toInt(), forcePersist = true)
        }
    }

    private fun providerCancelled(
        generation: Long,
        source: LyricsSource,
    ) {
        if (generation != ladderGeneration.value) return
        _lyricsProviderStates.update { states ->
            if (states[source] == LyricsProviderState.FETCHING) {
                states + (source to LyricsProviderState.NOT_FETCHED)
            } else {
                states
            }
        }
        // The user tapped this provider and then lost it as a race loser: fetch it on its own.
        if (selectedLadderSource.value == source) {
            fetchLyricsProvider(source, generation)
        }
    }

    /**
     * Selects [source] as the showing provider: instant from the in-memory
     * cache when it already answered, toast-free targeted fetch otherwise.
     */
    fun selectLyricsProvider(source: LyricsSource) {
        selectedLadderSource.value = source
        val cached = _ladderResults.value[source]
        val seconds = ((ladderQuery.value?.durationMs ?: 0L) / 1000L).toInt()
        when {
            cached != null -> applyLadderResult(cached, seconds, forcePersist = true)
            _lyricsProviderStates.value[source] == LyricsProviderState.FETCHING -> Unit
            else -> fetchLyricsProvider(source, ladderGeneration.value)
        }
    }

    private fun fetchLyricsProvider(
        source: LyricsSource,
        generation: Long,
    ) {
        val query = ladderQuery.value ?: return
        // Latest tap wins: a still-running targeted fetch for another source is superseded.
        ladderManualFetchJob?.cancel()
        ladderManualFetchJob =
            viewModelScope.launch {
                lyricsLadderRepository.lyrics(
                    videoId = query.videoId,
                    title = query.title,
                    artist = query.artist,
                    durationMs = query.durationMs,
                    album = query.album,
                    artists = query.artists,
                    sources = setOf(source),
                    order = listOf(source),
                    prioritizeSyllableSync = false,
                    isrc = query.isrc,
                    onSourceStarted = { providerStarted(generation, it) },
                    onSourceResult = { foundSource, found -> providerFinished(generation, foundSource, found) },
                    onSourceCancelled = { providerCancelled(generation, it) },
                )
            }
    }

    private fun applyLadderResult(
        result: LyricsRepository.Result,
        durationSeconds: Int,
        forcePersist: Boolean = false,
    ) {
        val query = ladderQuery.value ?: return
        val currentId =
            _nowPlayingState.value?.songEntity?.videoId
                ?: _nowPlayingState.value?.mediaItem?.mediaId
                ?: return
        if (currentId != query.videoId) return
        val domain = LyricsMapper.toDomain(result)
        _lyricsLadderSource.value = result.source
        updateLyrics(
            query.videoId,
            durationSeconds,
            domain,
            false,
            ladderLyricsProvider(result.source),
            lyricLinesOverride = result.lines,
            forcePersist = forcePersist,
        )
        viewModelScope.launch { getAITranslationLyrics(query.videoId, domain) }
    }

    /** The ladder found nothing: the Room-saved sheet (or Add lyrics) is the last word. */
    private suspend fun applySavedLyricsFallback(
        videoId: String,
        durationSeconds: Int,
    ) {
        val entity = savedLyricsOrNull(videoId)
        if (entity != null) {
            val domain = entity.toLyrics()
            updateLyrics(videoId, durationSeconds, domain, false, LyricsProvider.OFFLINE)
            getAITranslationLyrics(videoId, domain)
        } else if (_nowPlayingState.value?.songEntity?.videoId == videoId) {
            _nowPlayingScreenData.update { it.copy(lyricsNotFound = true) }
        }
    }

    /**
     * The saved sheet for [videoId], or null. Room read errors are a miss, but
     * a cancelled caller stays cancelled: CancellationException is never
     * swallowed into "no saved lyrics", which used to reach `lyricsNotFound`.
     */
    private suspend fun savedLyricsOrNull(videoId: String): LyricsEntity? =
        try {
            lyricsCanvasRepository.getSavedLyrics(videoId).first()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

    /** The ladder's YouTube Music entry, backed by the existing caption fetch. */
    private suspend fun fetchCaptionHit(videoId: String): ProviderHit? {
        val response =
            lyricsCanvasRepository
                .getYouTubeCaption(dataStoreManager.youtubeSubtitleLanguage.first(), videoId)
                .first()
        val data = (response as? Resource.Success)?.data ?: return null
        val lines =
            data.first.lines.orEmpty().mapNotNull { line ->
                val start = line.startTimeMs.toLongOrNull() ?: return@mapNotNull null
                LyricLine(
                    timeMs = start,
                    text = line.words.stripRichSyncTimestamps(),
                    sungUntilMs = line.endTimeMs.toLongOrNull()?.takeIf { it > start },
                )
            }
        return ProviderHit(lines).takeIf { it.lines.isNotEmpty() }
    }

    private fun ladderLyricsProvider(source: LyricsSource): LyricsProvider =
        when (source) {
            LyricsSource.SIMP_MUSIC -> LyricsProvider.SIMPMUSIC
            LyricsSource.YOUTUBE_MUSIC, LyricsSource.YOUTUBE_TRANSCRIPT -> LyricsProvider.YOUTUBE
            LyricsSource.BETTER_LYRICS, LyricsSource.BETTER_LYRICS_PORTATO -> LyricsProvider.BETTER_LYRICS
            LyricsSource.LRCLIB -> LyricsProvider.LRCLIB
            else -> LyricsProvider.YTM_ATV
        }

    private suspend fun getAITranslationLyrics(
        videoId: String,
        lyrics: Lyrics,
    ) {
        Logger.d(tag, "Get AI Translation Lyrics for $videoId")
        if (dataStoreManager.useAITranslation.first() == TRUE &&
            dataStoreManager.aiApiKey.first().isNotEmpty() &&
            dataStoreManager.enableTranslateLyric.first() == FALSE
        ) {
            val savedTranslatedLyrics =
                lyricsCanvasRepository
                    .getSavedTranslatedLyrics(
                        videoId,
                        dataStoreManager.translationLanguage.first(),
                    ).firstOrNull()
            if (savedTranslatedLyrics != null) {
                Logger.d(tag, "Get Saved Translated Lyrics")
                updateLyrics(
                    videoId,
                    0,
                    savedTranslatedLyrics.toLyrics(),
                    true,
                    LyricsProvider.AI,
                )
            } else {
                // Convert RICH_SYNCED to LINE_SYNCED before sending to AI
                // AI should only work with line-level or plain lyrics
                val lyricsForAi =
                    if (lyrics.syncType == "RICH_SYNCED") {
                        lyrics.toSyncedLyrics()
                    } else {
                        lyrics
                    }
                lyricsCanvasRepository
                    .getAITranslationLyrics(
                        lyricsForAi,
                        dataStoreManager.translationLanguage.first(),
                    ).cancellable()
                    .collectLatest {
                        val data = it.data
                        when (it) {
                            is Resource.Success if (data != null) -> {
                                Logger.d(tag, "Get AI Translate Lyrics Success")
                                lyricsCanvasRepository.insertTranslatedLyrics(
                                    TranslatedLyricsEntity(
                                        videoId = videoId,
                                        language = dataStoreManager.translationLanguage.first(),
                                        error = false,
                                        lines = data.lines,
                                        syncType = data.syncType,
                                    ),
                                )
                                updateLyrics(
                                    videoId,
                                    0,
                                    data,
                                    true,
                                    LyricsProvider.AI,
                                )
                            }

                            else -> {
                                Logger.w(tag, "Get AI Translate Lyrics Error: ${it.message}")
                            }
                        }
                    }
            }
        }
    }

    private var _recreateActivity: MutableStateFlow<Boolean> = MutableStateFlow(false)
    val recreateActivity: StateFlow<Boolean> = _recreateActivity

    fun activityRecreate() {
        _recreateActivity.value = true
    }

    fun activityRecreateDone() {
        _recreateActivity.value = false
    }

    fun playMediaItemInMediaSource(
        index: Int,
        debounced: Boolean = false,
    ) {
        viewModelScope.launch {
            val gateway = playbackGateway
            if (gateway != null) {
                gateway.playMediaItemInMediaSource(index = index, debounced = debounced)
            } else {
                mediaPlayerHandler.playMediaItemInMediaSource(index)
            }
        }
    }

    fun swapQueueItems(from: Int, to: Int) {
        viewModelScope.launch {
            val gateway = playbackGateway
            if (gateway != null) {
                gateway.swap(from, to)
            } else {
                mediaPlayerHandler.swap(from, to)
            }
        }
    }

    fun moveQueueItemUp(index: Int) {
        viewModelScope.launch {
            val gateway = playbackGateway
            if (gateway != null) {
                gateway.moveItemUp(index)
            } else {
                mediaPlayerHandler.moveItemUp(index)
            }
        }
    }

    fun moveQueueItemDown(index: Int) {
        viewModelScope.launch {
            val gateway = playbackGateway
            if (gateway != null) {
                gateway.moveItemDown(index)
            } else {
                mediaPlayerHandler.moveItemDown(index)
            }
        }
    }

    fun moveQueueItemToPlayNext(index: Int) {
        viewModelScope.launch {
            val gateway = playbackGateway
            if (gateway != null) {
                gateway.moveItemToPlayNext(index)
            } else {
                mediaPlayerHandler.moveItemToPlayNext(index)
            }
        }
    }

    fun removeQueueItem(index: Int) {
        viewModelScope.launch {
            val gateway = playbackGateway
            if (gateway != null) {
                gateway.removeMediaItem(index)
            } else {
                mediaPlayerHandler.removeMediaItem(index)
            }
        }
    }

    fun addListToQueue(listTrack: ArrayList<Track>) {
        viewModelScope.launch {
            // A radio, a mix or an Endless queue has no end to append to, so a single song (the swipe
            // on a song row) goes right after the current one instead.
            val endlessQueue = dataStoreManager.endlessQueue.first() == TRUE
            val gateway = playbackGateway
            if (listTrack.size == 1 && mediaPlayerHandler.queueData.value.addToQueueBlock(endlessQueue) != null) {
                if (gateway != null) {
                    gateway.playNext(listTrack.first())
                } else {
                    mediaPlayerHandler.playNext(listTrack.first())
                }
                makeToast(getString(Res.string.play_next))
            } else {
                if (gateway != null) {
                    gateway.addToQueue(listTrack)
                } else {
                    mediaPlayerHandler.loadMoreCatalog(listTrack)
                }
                makeToast(getString(Res.string.added_to_queue))
            }
        }
    }

    fun addToYouTubeLiked() {
        viewModelScope.launch {
            val videoId = mediaPlayerHandler.nowPlaying.first()?.mediaId
            if (videoId != null) {
                val like = likeStatus.value == YouTubeLikeStatus.LIKE
                if (!like) {
                    songRepository
                        .addToYouTubeLiked(
                            mediaPlayerHandler.nowPlaying.first()?.mediaId,
                        ).collect { response ->
                            if (response == 200) {
                                makeToast(getString(Res.string.added_to_youtube_liked))
                                getLikeStatus(videoId)
                            } else {
                                makeToast(getString(Res.string.error))
                            }
                        }
                } else {
                    songRepository
                        .removeFromYouTubeLiked(
                            mediaPlayerHandler.nowPlaying.first()?.mediaId,
                        ).collect {
                            if (it == 200) {
                                makeToast(getString(Res.string.removed_from_youtube_liked))
                                getLikeStatus(videoId)
                            } else {
                                makeToast(getString(Res.string.error))
                            }
                        }
                }
            }
        }
    }

    /**
     * Dislikes [videoId], the track the sheet was opened for. While the request is out the action
     * reads "Disliking…" and cannot be pressed again; a failure puts it back as it was.
     */
    fun addToYouTubeDisliked(videoId: String) {
        if (videoId.isEmpty() || _dislikingVideoId.value == videoId) return
        _dislikingVideoId.value = videoId
        viewModelScope.launch {
            try {
                songRepository.addToYouTubeDisliked(videoId).collect { response ->
                    if (response == 200) {
                        // The reply can arrive after the player moved on; it belongs to the
                        // track it was sent for, so it only shows if that track is still playing.
                        if (mediaPlayerHandler.nowPlaying.value?.mediaId == videoId) {
                            _likeStatus.value = YouTubeLikeStatus.DISLIKE
                        }
                        makeToast(getString(Res.string.disliked))
                    } else {
                        makeToast(getString(Res.string.error))
                    }
                }
            } finally {
                _dislikingVideoId.compareAndSet(videoId, null)
            }
        }
    }

    fun getEnableLiquidGlass() = dataStoreManager.enableLiquidGlass

    fun getLocalTrackingEnabled() = dataStoreManager.localTrackingEnabled

    // Drives the Mix for you tab: YouTube hands an anonymous session no mixes at all.
    fun getYouTubeLoggedIn() = dataStoreManager.loggedIn

    fun getThemeMode() = dataStoreManager.themeMode

    fun getThemeColorSource() = dataStoreManager.themeColorSource

    fun getCustomThemeColor() = dataStoreManager.customThemeColor

    fun getNowPlayingStyle() = dataStoreManager.nowPlayingStyle

    fun getLyricsStyle() = dataStoreManager.lyricsStyle

    fun getLyricsOffsetMs() = dataStoreManager.lyricsOffsetMs

    fun setLyricsOffsetMs(offsetMs: Int) {
        viewModelScope.launch {
            dataStoreManager.setLyricsOffsetMs(offsetMs)
            com.streamify.sync.StreamifySyncEngine.recordSettingChange("lyrics_offset_ms", offsetMs.toString())
        }
    }

    fun setThemeMode(mode: String) {
        viewModelScope.launch {
            dataStoreManager.setThemeMode(mode)
            com.streamify.sync.StreamifySyncEngine.recordSettingChange("theme_mode", mode)
        }
    }

    fun setThemeColorSource(source: String) {
        viewModelScope.launch {
            dataStoreManager.setThemeColorSource(source)
            com.streamify.sync.StreamifySyncEngine.recordSettingChange("theme_color_source", source)
        }
    }

    fun setCustomThemeColor(argbHex: String) {
        viewModelScope.launch {
            dataStoreManager.setCustomThemeColor(argbHex)
            com.streamify.sync.StreamifySyncEngine.recordSettingChange("custom_theme_color", argbHex)
        }
    }

    fun setNowPlayingStyle(style: String) {
        viewModelScope.launch {
            dataStoreManager.setNowPlayingStyle(style)
            com.streamify.sync.StreamifySyncEngine.recordSettingChange("now_playing_style", style)
        }
    }

    fun setLyricsStyle(style: String) {
        viewModelScope.launch {
            dataStoreManager.setLyricsStyle(style)
            com.streamify.sync.StreamifySyncEngine.recordSettingChange("lyrics_style", style)
        }
    }

    fun getRomanizationLanguages() = dataStoreManager.romanizationLanguages

    fun setRomanizationLanguages(languages: Set<RomanizationLanguage>) {
        viewModelScope.launch {
            // Sorted by name so the stored string is stable: an unsorted Set writes a different
            // value for the same selection depending on iteration order, which makes the DataStore
            // flow emit on a change that did not happen.
            dataStoreManager.setRomanizationLanguages(languages.map { it.name }.sorted().joinToString(","))
        }
    }

    private val _reloadDestination: MutableStateFlow<KClass<*>?> = MutableStateFlow(null)
    val reloadDestination: StateFlow<KClass<*>?> = _reloadDestination.asStateFlow()

    fun reloadDestination(destination: KClass<*>) {
        _reloadDestination.value = destination
    }

    fun reloadDestinationDone() {
        _reloadDestination.value = null
    }

    suspend fun shouldCheckForUpdate(): Boolean = dataStoreManager.autoCheckForUpdates.first() == TRUE

    private var _downloadFileProgress = MutableStateFlow<DownloadProgress>(DownloadProgress.INIT)
    val downloadFileProgress: StateFlow<DownloadProgress> get() = _downloadFileProgress

    fun downloadFile(bitmap: ImageBitmap) {
        val fileName =
            "${nowPlayingScreenData.value.nowPlayingTitle} - ${nowPlayingScreenData.value.artistName}"
                .replace(Regex("""[|\\?*<":>]"""), "")
                .replace(" ", "_")
        val path =
            "${getDownloadFolderPath()}/$fileName"
        viewModelScope.launch {
            nowPlayingState.value?.track?.let { track ->
                val bytesArray = bitmap.toByteArray()
                try {
                    val fileOutputStream = FileOutputStream("$path.jpg")
                    fileOutputStream.write(bytesArray)
                    fileOutputStream.close()
                    Logger.d(tag, "Thumbnail saved to $path.jpg")
                } catch (e: Exception) {
                    throw RuntimeException(e)
                }
                songRepository
                    .downloadToFile(
                        track = track,
                        videoId = track.videoId,
                        path = path,
                        isVideo = nowPlayingScreenData.value.isVideo && getVideo.value,
                    ).collectLatest {
                        _downloadFileProgress.value = it
                    }
            }
        }
    }

    fun downloadFileDone() {
        _downloadFileProgress.value = DownloadProgress.INIT
    }

    fun onDoneReview(isDismissOnly: Boolean = true) {
        viewModelScope.launch {
            if (!isDismissOnly) {
                dataStoreManager.doneOpenAppTime()
            } else {
                dataStoreManager.openApp()
            }
        }
    }

    fun onDoneRequestingShareLyrics(contributor: Pair<String, String>? = null) {
        viewModelScope.launch {
            dataStoreManager.setHelpBuildLyricsDatabase(true)
            dataStoreManager.setContributorLyricsDatabase(
                contributor,
            )
        }
    }

    private var lastBitmapTrackKey: String? = null

    fun setBitmap(bitmap: ImageBitmap?) {
        _nowPlayingScreenData.update { current ->
            val trackKey = "${current.nowPlayingTitle}|${current.thumbnailURL.orEmpty()}"
            if (current.bitmap === bitmap) return@update current
            if (bitmap != null && current.bitmap != null && trackKey == lastBitmapTrackKey && trackKey != "|") {
                return@update current
            }
            lastBitmapTrackKey = if (bitmap != null) trackKey else null
            current.copy(bitmap = bitmap)
        }
    }

    // Vote state for translated lyrics
    private val _translatedVoteState = MutableStateFlow<VoteData?>(null)
    val translatedVoteState: StateFlow<VoteData?> = _translatedVoteState.asStateFlow()

    // Vote state for original lyrics
    private val _lyricsVoteState = MutableStateFlow<VoteData?>(null)
    val lyricsVoteState: StateFlow<VoteData?> = _lyricsVoteState.asStateFlow()

    /**
     * Vote for SimpMusic original lyrics (upvote or downvote)
     * @param upvote true for upvote, false for downvote
     */
    fun voteLyrics(upvote: Boolean) {
        val lyricsData = _nowPlayingScreenData.value.lyricsData
        val lyricsProvider = lyricsData?.lyricsProvider
        val simpMusicLyricsId = lyricsData?.lyrics?.simpMusicLyrics?.id ?: return

        if (lyricsProvider != LyricsProvider.SIMPMUSIC || simpMusicLyricsId.isEmpty()) {
            Logger.w(tag, "Cannot vote: not a SimpMusic lyrics or missing ID")
            return
        }

        viewModelScope.launch {
            _lyricsVoteState.update {
                it?.copy(
                    state = VoteState.Loading,
                )
            }
            lyricsCanvasRepository
                .voteSimpMusicLyrics(
                    lyricsId = simpMusicLyricsId,
                    upvote = upvote,
                ).collectLatest { result ->
                    when (result) {
                        is Resource.Error -> {
                            Logger.w(tag, "Vote SimpMusic Lyrics Error ${result.message}")
                            _lyricsVoteState.update {
                                it?.copy(
                                    state = VoteState.Error(result.message ?: "Unknown error"),
                                )
                            }
                        }

                        is Resource.Success -> {
                            Logger.d(tag, "Vote SimpMusic Lyrics Success")
                            _lyricsVoteState.update {
                                it?.copy(
                                    state = VoteState.Success(upvote),
                                    vote = it.vote + if (upvote) 1 else -1,
                                )
                            }
                            makeToast(getString(Res.string.vote_submitted))
                        }
                    }
                }
        }
    }

    private fun resetLyricsVoteState() {
        _lyricsVoteState.value = null
        _translatedVoteState.value = null
    }

    /**
     * Vote for SimpMusic translated lyrics (upvote or downvote)
     * @param upvote true for upvote, false for downvote
     */
    fun voteTranslatedLyrics(upvote: Boolean) {
        val translatedLyrics = _nowPlayingScreenData.value.lyricsData?.translatedLyrics
        val lyricsProvider = translatedLyrics?.second
        val simpMusicLyricsId = translatedLyrics?.first?.simpMusicLyrics?.id ?: return

        if (lyricsProvider != LyricsProvider.SIMPMUSIC || simpMusicLyricsId.isEmpty()) {
            Logger.w(tag, "Cannot vote: not a SimpMusic translated lyrics or missing ID")
            return
        }

        viewModelScope.launch {
            _translatedVoteState.update {
                it?.copy(
                    state = VoteState.Loading,
                )
            }
            lyricsCanvasRepository
                .voteSimpMusicTranslatedLyrics(
                    translatedLyricsId = simpMusicLyricsId,
                    upvote = upvote,
                ).collectLatest { result ->
                    when (result) {
                        is Resource.Error -> {
                            Logger.w(tag, "Vote SimpMusic Translated Lyrics Error ${result.message}")
                            _translatedVoteState.update {
                                it?.copy(
                                    state = VoteState.Error(result.message ?: "Unknown error"),
                                )
                            }
                        }

                        is Resource.Success -> {
                            Logger.d(tag, "Vote SimpMusic Translated Lyrics Success")
                            _translatedVoteState.update {
                                it?.copy(
                                    state = VoteState.Success(upvote),
                                    vote = it.vote + if (upvote) 1 else -1,
                                )
                            }
                            makeToast(getString(Res.string.vote_submitted))
                        }
                    }
                }
        }
    }

    // killServiceOnExit has exactly one persisted owner (DataStore) and one hot mirror
    // (PlaybackPreferencesCache); no UI-side copy is kept here.

    // Flow-based variant of [isUserLoggedIn] so composables can collect login state once
    // instead of calling runBlocking inside composition (used by NowPlayingScreenContent).
    fun isUserLoggedInFlow(): Flow<Boolean> = dataStoreManager.cookie.map { it.isNotEmpty() }
}

sealed class UIEvent {
    data object PlayPause : UIEvent()

    data object Backward : UIEvent()

    data object Forward : UIEvent()

    data object Next : UIEvent()

    data object Previous : UIEvent()

    /**
     * Always advances to the previous track — bypasses the 3-second
     * "seek to start of current track" rule used by [Previous]. Used by the
     * NowPlaying artwork pager swipe.
     */
    data object SkipToPrevious : UIEvent()

    data object Stop : UIEvent()

    data object Shuffle : UIEvent()

    data object Repeat : UIEvent()

    data class UpdateProgress(
        val newProgress: Float,
    ) : UIEvent()

    /** Absolute seek in ms (Best Part pill); translated to a progress percent against the timeline total. */
    data class SeekToPositionMs(
        val positionMs: Long,
    ) : UIEvent()

    data class UpdateVolume(
        val newVolume: Float,
    ) : UIEvent()

    data object ToggleLike : UIEvent()
}

enum class LyricsProvider {
    SIMPMUSIC,
    YOUTUBE,
    YTM_ATV,
    SPOTIFY,
    LRCLIB,
    BETTER_LYRICS,
    AI,
    OFFLINE,
}

data class NowPlayingScreenData(
    val playlistName: String,
    /** The queue plays from a radio or mix id, so the top bar says Radio/Mix instead of Now Playing. */
    val isRadioQueue: Boolean = false,
    val nowPlayingTitle: String,
    val artistName: String,
    val isVideo: Boolean,
    val isExplicit: Boolean = false,
    val thumbnailURL: String?,
    val canvasData: CanvasData? = null,
    val lyricsData: LyricsData? = null,
    /** Every provider and the offline cache came back empty for this song; offers Add lyrics. */
    val lyricsNotFound: Boolean = false,
    val songInfoData: SongInfoEntity? = null,
    val bitmap: ImageBitmap? = null,
) {
    data class CanvasData(
        val isVideo: Boolean,
        val url: String,
        // A still of the clip at the clip's own size — Apple Music's animated artwork sends one.
        // The Apple Music player shows it under the clip while that loads, and reads the clip's
        // proportions off it, so the frame is the right shape before the first video frame arrives.
        val thumbUrl: String? = null,
    )

    data class LyricsData(
        val lyrics: Lyrics,
        val translatedLyrics: Pair<Lyrics, LyricsProvider>? = null,
        val lyricsProvider: LyricsProvider,
        /**
         * Panel render model (#538 P3): full-fidelity ladder lines when the
         * ladder produced this sheet, else converted from [lyrics] at apply
         * time. The domain [lyrics] stays authoritative for Room/AI/share;
         * the lyric strip prefers this render model (backing vocals nested
         * inside their lead, so they can never become strip-current) and
         * falls back to the domain-indexed picker only when it is absent.
         */
        val lyricLines: List<LyricLine>? = null,
    )

    companion object {
        fun initial(): NowPlayingScreenData =
            NowPlayingScreenData(
                nowPlayingTitle = "",
                artistName = "",
                isVideo = false,
                thumbnailURL = null,
                canvasData = null,
                lyricsData = null,
                songInfoData = null,
                playlistName = "",
            )
    }
}

/** The rank `syncTierRank` gives a word-synced (`RICH_SYNCED`) sheet. */
private const val WORD_SYNC_RANK = 2

/** How much timing a `syncType` string carries: word > line > none. */
private fun String?.syncTierRank(): Int =
    when (this) {
        "RICH_SYNCED" -> WORD_SYNC_RANK
        "LINE_SYNCED" -> 1
        else -> 0
    }

/**
 * Decides whether a lyrics sheet should overwrite the Room entry:
 * byte-identical rewrites are always skipped; automatic writes refuse to
 * downgrade or clobber an existing `RICH_SYNCED` sheet; explicit manual
 * selections ([forcePersist] = true) bypass the tier guard.
 */
internal fun shouldPersistLyrics(
    existing: LyricsEntity?,
    incomingSyncType: String?,
    incomingLines: List<Line>?,
    forcePersist: Boolean,
): Boolean {
    if (existing == null) return true
    if (existing.syncType == incomingSyncType && existing.lines == incomingLines) return false
    if (forcePersist) return true
    val existingTier = existing.syncType.syncTierRank()
    val incomingTier = incomingSyncType.syncTierRank()
    val downgrade = existingTier > incomingTier
    val clobbersWordSync = existingTier == WORD_SYNC_RANK && incomingTier == WORD_SYNC_RANK
    return !downgrade && !clobbersWordSync
}

data class VoteData(
    val id: String,
    val vote: Int,
    val state: VoteState,
)

sealed class VoteState {
    data object Idle : VoteState()

    data object Loading : VoteState()

    data class Success(
        val upvote: Boolean,
    ) : VoteState()

    data class Error(
        val message: String,
    ) : VoteState()
}

/**
 * Whether a stored canvas url points at something a player should open rather than an image.
 *
 * The column holds whatever the active source wrote: a Spotify canvas is an `.mp4`, while AM
 * animated artwork is an HLS `.m3u8` master playlist. Testing only for `.mp4` — as this did before
 * AM existed — sends every AM artwork down the still-image branch, and because the branch that
 * reads this is the one that restores a *cached* url, the failure only appears from the second play
 * of a track onwards.
 */
private fun String.isCanvasVideoUrl(): Boolean = contains(".mp4") || contains(".m3u8")

/**
 * Computes the active lyric line index for [positionMs] with [offsetMs] audio-delay correction,
 * using a fast-path window check on [previousIndex] followed by binary search.
 */
internal fun computeActiveLyricLineIndex(
    positionMs: Long,
    lyrics: Lyrics?,
    offsetMs: Int,
    previousIndex: Int = -1,
): Int {
    if (lyrics == null || lyrics.syncType == "UNSYNCED" || lyrics.syncType == null) return -1
    val lines = lyrics.lines
    if (lines.isNullOrEmpty()) return -1

    val nowMs = positionMs - offsetMs
    if (nowMs <= 0L) return -1
    val firstStart = lines[0].startTimeMs.toLongOrNull() ?: 0L
    if (nowMs < firstStart) return -1

    if (previousIndex in lines.indices) {
        val curStart = lines[previousIndex].startTimeMs.toLongOrNull() ?: 0L
        val curEnd = if (previousIndex < lines.size - 1) {
            lines[previousIndex + 1].startTimeMs.toLongOrNull() ?: 0L
        } else {
            curStart + 60_000L
        }
        if (nowMs in curStart..curEnd) return previousIndex
    }

    var low = 0
    var high = lines.size - 1
    var bestIdx = -1
    while (low <= high) {
        val mid = (low + high).ushr(1)
        val midStart = lines[mid].startTimeMs.toLongOrNull() ?: 0L
        if (midStart <= nowMs) {
            bestIdx = mid
            low = mid + 1
        } else {
            high = mid - 1
        }
    }

    if (bestIdx !in lines.indices) return -1
    val startMs = lines[bestIdx].startTimeMs.toLongOrNull() ?: 0L
    val endMs = if (bestIdx < lines.size - 1) {
        lines[bestIdx + 1].startTimeMs.toLongOrNull() ?: 0L
    } else {
        startMs + 60_000L
    }
    return if (nowMs in startMs..endMs) bestIdx else -1
}

/**
 * Source label derived from a cached format row when the in-memory extract
 * source is unknown (#551): a fresh process serving a cached row never ran
 * the extractor, so [com.maxrave.domain.repository.StreamRepository.getExtractSource]
 * stays null while the row itself still proves where the stream came from —
 * itag 0 (or a saavncdn URL) is a JioSaavn row, any positive itag is YouTube.
 * The bitrate is only claimed when the row carries one (#551 stopped the
 * 320 kbps guess at the source).
 */
internal fun deriveExtractSource(format: NewFormatEntity?): String? {
    val row = format ?: return null
    val isSaavn = row.itag == 0 || row.audioUrl?.contains("saavncdn", ignoreCase = true) == true
    val kbps = row.bitrate?.takeIf { it > 0 }?.let { (it / 1000.0).roundToInt() }
    return when {
        isSaavn -> if (kbps != null) "JioSaavn \u00b7 $kbps kbps AAC" else "JioSaavn \u00b7 AAC"
        row.itag > 0 -> "YouTube"
        else -> null
    }
}