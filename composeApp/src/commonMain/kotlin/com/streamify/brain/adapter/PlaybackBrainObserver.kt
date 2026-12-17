package com.streamify.brain.adapter

import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.AudioRouteClass
import com.streamify.brain.api.BoundaryReason
import com.streamify.brain.api.DeviceFormFactor
import com.streamify.brain.api.ExitReason
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.HomeBrain
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.LyricsAvailabilityStatus
import com.streamify.brain.api.LyricsInteractionFact
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.OutputRoute
import com.streamify.brain.api.PlaybackContextFact
import com.streamify.brain.api.PlaybackOriginContext
import com.streamify.brain.api.PlaylistId
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.RouteTransitionKind
import com.streamify.brain.api.ScriptFamily
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.TrackSurfaceFacts
import com.streamify.brain.pillar1.ScriptDetector
import com.streamify.brain.spi.BrainClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlin.math.ln
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Observes active playback transitions, accumulated active listening time (immune to seeks),
 * likes, and playlist additions from `SharedViewModel` / UI sheets, forwarding enriched
 * [HomeEvent]s (including cached track genres and shelf origin) into [HomeBrain].
 */
class PlaybackBrainObserver(
    private val homeBrain: HomeBrain,
    private val clock: BrainClock,
) {
    private data class TrackContext(
        val genres: List<GenreId>,
        val sourceOrigin: OriginTag?,
    )

    private data class ActiveSession(
        val videoId: String,
        val artistIds: List<ArtistId>,
        val genres: List<GenreId>,
        val albumId: String?,
        val durationMs: Long,
        val sourceOrigin: OriginTag?,
        val initiationSource: InitiationSource,
        val outputRoute: OutputRoute,
        val startedAtMs: Long,
        val lastTickMs: Long,
        val accumulatedMs: Long = 0L,
        val seekBackCount: Int = 0,
        val pausedAtMs: Long? = null,
        val engagedLyrics: Boolean = false,
        val lyricsEngagedSec: Int = 0,
        val seekBackTargetFraction: Float? = null,
        val stableRouteVolumeDeltaDb: Float? = null,
        val savedOrQueued: Boolean = false,
        val hasRenderedProgress: Boolean = false,
        val endedWithError: Boolean = false,
        val lastMonotonicMs: Long,
        val spaceAtStart: AcousticSpace = AcousticSpace.PRIVATE_BUBBLE,
        val spaceAtEnd: AcousticSpace = AcousticSpace.PRIVATE_BUBBLE,
        val routeTransitionKind: RouteTransitionKind = RouteTransitionKind.NONE,
        val wasAutoResumedOnRouteConnect: Boolean = false,
        val consecutiveSameTrackLoopIndex: Int = 0,
        val lyricsOpenCount: Int = 0,
        val lyricsTotalDwellMs: Long = 0L,
        val lyricsMaxSingleDwellMs: Long = 0L,
        val lyricsFirstOpenAtFraction: Float? = null,
        val lyricsClosedBeforeTrackEnd: Boolean = false,
        val lyricsSeekBackCount: Int = 0,
        val lyricsPauseCount: Int = 0,
        val lyricsScrollCount: Int = 0,
        val lyricsOpenMark: TimeMark? = null,
        val lastLyricsScrollMark: TimeMark? = null,
        val surfaceFacts: TrackSurfaceFacts? = null,
        val taintedPrivate: Boolean = false,
        val origin: PlaybackOriginContext = PlaybackOriginContext.SOLO,
    ) {
        fun isReplayCompleted(): Boolean {
            if (accumulatedMs < MIN_SIGNIFICANT_PLAY_MS) return false
            return if (durationMs > 0L) {
                (accumulatedMs.toDouble() / durationMs.toDouble()) >= PLAY_FINISHED_RATIO
            } else {
                accumulatedMs >= FALLBACK_FULL_PLAY_MS
            }
        }
    }

    private val active = MutableStateFlow<ActiveSession?>(null)
    private val trackContexts = MutableStateFlow<Map<String, TrackContext>>(emptyMap())
    private val pendingInitiations = MutableStateFlow<Map<String, InitiationSource>>(emptyMap())
    private val pendingSurfaceFacts = MutableStateFlow<Map<String, TrackSurfaceFacts>>(emptyMap())
    private var lastCompletedVideoId: String? = null
    private var lastCompletedAtMs: Long = 0L
    private var consecutiveLoopCounter: Int = 0
    private var lastVolume: Float? = null
    private var lastVolumeAtMs: Long = 0L
    private var lastVolumeRoute: OutputRoute? = null

    private var currentAcousticSpace: AcousticSpace = AcousticSpace.PRIVATE_BUBBLE
    private var currentFormFactor: DeviceFormFactor = DeviceFormFactor.PHONE
    private var sleepTimerActive: Boolean = false
    private var screenInteractive: Boolean? = null
    private var lastRouteChangeMark: TimeMark? = null
    private var lastRouteTransition: RouteTransitionKind = RouteTransitionKind.NONE
    private var lastUiTouchMark: TimeMark? = null

    @kotlin.concurrent.Volatile
    var pauseTasteLearning: Boolean = false
        private set

    /** Enables or disables Private Session (pauses all taste-learning signal emission). */
    fun setPrivateSession(enabled: Boolean) {
        val wasPrivate = pauseTasteLearning
        pauseTasteLearning = enabled
        if (enabled) {
            active.value = null
            consecutiveLoopCounter = 0
        } else if (wasPrivate) {
            active.update { s -> s?.copy(taintedPrivate = true) }
        }
    }

    fun onDeviceEnvironmentUpdated(
        formFactor: DeviceFormFactor,
        deviceLocalesIso: List<String>,
    ) {
        currentFormFactor = formFactor
        homeBrain.onEvent(HomeEvent.DeviceEnvironmentUpdated(formFactor, deviceLocalesIso))
    }

    fun onUserUiTouch() {
        lastUiTouchMark = TimeSource.Monotonic.markNow()
    }

    fun onScreenInteractiveChanged(interactive: Boolean) {
        screenInteractive = interactive
        if (!interactive) {
            closeLyricsDwellIfOpen(trackStillPlaying = true)
        }
    }

    fun onAppBackgrounded() {
        closeLyricsDwellIfOpen(trackStillPlaying = true)
        homeBrain.onEvent(
            HomeEvent.SessionBoundaryHint(
                reason = BoundaryReason.APP_BACKGROUND,
                timestampMs = clock.nowEpochMs(),
            ),
        )
    }

    fun onSleepTimerStateChanged(
        active: Boolean,
        remainingMs: Long? = null,
    ) {
        sleepTimerActive = active
        homeBrain.onEvent(
            HomeEvent.SleepTimerStateChanged(
                active = active,
                remainingMs = remainingMs,
                timestampMs = clock.nowEpochMs(),
            ),
        )
    }

    fun onOutputRouteChanged(
        route: OutputRoute,
        resolvedSpace: AcousticSpace = mapOutputRouteToSpace(route),
    ) {
        val prev = currentAcousticSpace
        val transition = classifyTransition(prev, resolvedSpace)
        currentAcousticSpace = resolvedSpace
        lastRouteChangeMark = TimeSource.Monotonic.markNow()
        lastRouteTransition = transition
        active.update { s ->
            s?.copy(
                outputRoute = route,
                spaceAtEnd = resolvedSpace,
                routeTransitionKind = transition,
            )
        }
        homeBrain.onEvent(HomeEvent.OutputRouteChanged(route))
        if (prev == resolvedSpace) return
        homeBrain.onEvent(
            HomeEvent.AcousticSpaceChanged(
                previousSpace = prev,
                currentSpace = resolvedSpace,
                transitionKind = transition,
                wasAutoResumeTriggered = false,
                timestampMs = clock.nowEpochMs(),
            ),
        )
    }

    fun onLyricsPanelVisible(
        visible: Boolean,
        positionMs: Long = 0L,
    ) {
        if (pauseTasteLearning) return
        if (visible) {
            active.update { s ->
                if (s == null || s.lyricsOpenMark != null) return@update s
                val frac = if (s.durationMs > 0L) {
                    (positionMs.toFloat() / s.durationMs.toFloat()).coerceIn(0f, 1f)
                } else {
                    s.lyricsFirstOpenAtFraction
                }
                s.copy(
                    lyricsOpenCount = s.lyricsOpenCount + 1,
                    lyricsFirstOpenAtFraction = s.lyricsFirstOpenAtFraction ?: frac,
                    lyricsOpenMark = TimeSource.Monotonic.markNow(),
                )
            }
        } else {
            closeLyricsDwellIfOpen(trackStillPlaying = true)
        }
    }

    fun onLyricsManualScroll() {
        if (pauseTasteLearning) return
        val nowMark = TimeSource.Monotonic.markNow()
        active.update { s ->
            if (s == null || s.lyricsOpenMark == null) return@update s
            val prevScroll = s.lastLyricsScrollMark
            if (prevScroll != null && prevScroll.elapsedNow().inWholeMilliseconds < 500L) {
                return@update s
            }
            s.copy(
                lyricsScrollCount = s.lyricsScrollCount + 1,
                lastLyricsScrollMark = nowMark,
            )
        }
    }

    fun rememberTrackSurfaceFacts(
        videoId: String,
        title: String? = null,
        artist: String? = null,
        album: String? = null,
        catalogLanguageIso: String? = null,
        firstLyricCueMs: Int? = null,
        validLyricLineCount: Int = 0,
        durationMs: Long = 0L,
        lyricsSampleText: String? = null,
        isInstrumentalTagged: Boolean = false,
        playlistTitleHint: String? = null,
    ) {
        if (videoId.isBlank()) return
        val density = if (durationMs > 0L && validLyricLineCount > 0) {
            validLyricLineCount.toFloat() / (durationMs.toFloat() / 60_000f)
        } else {
            null
        }
        val status = when {
            isInstrumentalTagged -> LyricsAvailabilityStatus.INSTRUMENTAL_TAGGED
            firstLyricCueMs != null && validLyricLineCount > 0 -> LyricsAvailabilityStatus.SYNCED_PRESENT
            !lyricsSampleText.isNullOrBlank() -> LyricsAvailabilityStatus.UNSYNCED_PRESENT
            else -> LyricsAvailabilityStatus.UNKNOWN
        }
        val script = ScriptDetector.detect(lyricsSampleText)
        val facts = TrackSurfaceFacts(
            titleNormalized = title?.trim()?.take(96),
            artistNormalized = artist?.trim()?.take(64),
            albumNormalized = album?.trim()?.take(64),
            catalogLanguageIso = catalogLanguageIso?.trim()?.lowercase()?.take(8),
            lyricsStatus = status,
            lyricsDominantScript = script,
            firstLyricCueMs = firstLyricCueMs?.takeIf { it >= 2_000 },
            lyricLineDensityPerMin = density,
            playlistTitleHint = playlistTitleHint?.trim()?.take(64),
        )
        pendingSurfaceFacts.update { cur ->
            val next = LinkedHashMap<String, TrackSurfaceFacts>(cur.size + 1)
            next.putAll(cur)
            next[videoId] = facts
            if (next.size > MAX_CONTEXT_ENTRIES) {
                next.keys.firstOrNull()?.let { next.remove(it) }
            }
            next
        }
        active.update { s ->
            if (s != null && s.videoId == videoId) s.copy(surfaceFacts = facts) else s
        }
    }

    private fun closeLyricsDwellIfOpen(trackStillPlaying: Boolean) {
        active.update { s ->
            val openMark = s?.lyricsOpenMark ?: return@update s
            val rawDelta = openMark.elapsedNow().inWholeMilliseconds.coerceAtLeast(0L)
            val maxSeg = if (s.durationMs > 0L) s.durationMs else 300_000L
            val delta = rawDelta.coerceAtMost(maxSeg)
            val newTotal = s.lyricsTotalDwellMs + delta
            val closedEarly = trackStillPlaying && (s.durationMs <= 0L || (s.durationMs - s.accumulatedMs) > 5_000L)
            s.copy(
                lyricsOpenMark = null,
                lyricsTotalDwellMs = newTotal,
                lyricsMaxSingleDwellMs = maxOf(s.lyricsMaxSingleDwellMs, delta),
                lyricsClosedBeforeTrackEnd = s.lyricsClosedBeforeTrackEnd || closedEarly,
                engagedLyrics = s.engagedLyrics || newTotal >= LYRICS_MIN_DWELL_MS,
                lyricsEngagedSec = (newTotal / 1_000L).toInt(),
            )
        }
    }

    /**
     * Caches genres and shelf origin for tracks launched from a Home shelf so subsequent
     * playback ticks, completions, skips, likes, and playlist additions carry full context.
     */
    fun rememberTrackContexts(items: List<RankedTrackItem>) {
        if (items.isEmpty()) return
        trackContexts.update { current ->
            val next = LinkedHashMap<String, TrackContext>(current.size + items.size)
            next.putAll(current)
            for (item in items) {
                val id = item.candidate.videoId
                if (id.isBlank()) continue
                val origin = item.originTags.firstOrNull() ?: item.candidate.originTag
                next[id] = TrackContext(
                    genres = item.candidate.genres,
                    sourceOrigin = origin,
                )
            }
            trimContextCache(next)
        }
    }

    fun rememberTrackContext(
        videoId: String,
        genres: List<GenreId>,
        sourceOrigin: OriginTag?,
    ) {
        if (videoId.isBlank()) return
        trackContexts.update { current ->
            val next = LinkedHashMap<String, TrackContext>(current.size + 1)
            next.putAll(current)
            next[videoId] = TrackContext(genres = genres, sourceOrigin = sourceOrigin)
            trimContextCache(next)
        }
    }

    fun rememberTrackInitiation(
        videoId: String,
        initiationSource: InitiationSource,
    ) {
        if (videoId.isBlank()) return
        pendingInitiations.update { current ->
            val next = LinkedHashMap<String, InitiationSource>(current.size + 1)
            next.putAll(current)
            next[videoId] = initiationSource
            if (next.size > MAX_CONTEXT_ENTRIES) {
                val first = next.keys.firstOrNull()
                if (first != null) next.remove(first)
            }
            next
        }
    }

    fun onTrackChanged(
        videoId: String,
        artistIds: List<String>,
        albumId: String?,
        durationSeconds: Int,
        genres: List<String> = emptyList(),
        sourceOrigin: OriginTag? = null,
        initiationSource: InitiationSource = InitiationSource.UNKNOWN,
        outputRoute: OutputRoute = OutputRoute.UNKNOWN,
        origin: PlaybackOriginContext = PlaybackOriginContext.SOLO,
    ) {
        if (pauseTasteLearning) return
        val current = active.value
        if (current?.videoId == videoId && !current.isReplayCompleted()) {
            if (durationSeconds > 0 && current.durationMs <= 0L) {
                active.update { s ->
                    if (s != null && s.videoId == videoId && s.durationMs <= 0L) {
                        s.copy(durationMs = durationSeconds.toLong() * 1000L)
                    } else {
                        s
                    }
                }
            }
            return
        }
        flushActiveSession(replacedByNewTrack = true)
        openSession(
            videoId = videoId,
            artistIds = artistIds,
            albumId = albumId,
            durationSeconds = durationSeconds,
            genres = genres,
            sourceOrigin = sourceOrigin,
            initiationSource = initiationSource,
            outputRoute = outputRoute,
            origin = origin,
        )
    }

    fun onProgressTick(
        videoId: String,
        artistIds: List<String>,
        albumId: String?,
        durationSeconds: Int,
        genres: List<String> = emptyList(),
        sourceOrigin: OriginTag? = null,
    ) {
        if (pauseTasteLearning) return
        val now = clock.nowEpochMs()
        val current = active.value
        if (current == null || current.videoId != videoId) {
            flushActiveSession()
            openSession(videoId, artistIds, albumId, durationSeconds, genres, sourceOrigin, now)
            return
        }
        active.update { s ->
            if (s == null || s.videoId != videoId) {
                s
            } else {
                val updatedDuration = if (s.durationMs <= 0L && durationSeconds > 0) {
                    durationSeconds.toLong() * 1000L
                } else {
                    s.durationMs
                }
                val monoNow = clock.monotonicNowMs()
                val delta = (monoNow - s.lastMonotonicMs).coerceIn(0L, MAX_TICK_DELTA_MS)
                s.copy(
                    durationMs = updatedDuration,
                    lastTickMs = now,
                    lastMonotonicMs = monoNow,
                    accumulatedMs = s.accumulatedMs + delta,
                    pausedAtMs = null,
                    hasRenderedProgress = true,
                )
            }
        }
    }

    fun onPlaybackPaused() {
        val now = clock.nowEpochMs()
        active.update { s ->
            if (s == null) return@update null
            s.copy(
                pausedAtMs = s.pausedAtMs ?: now,
                lyricsPauseCount = if (s.lyricsOpenMark != null) s.lyricsPauseCount + 1 else s.lyricsPauseCount,
            )
        }
    }

    fun onSeekBackward(videoId: String, targetPositionMs: Long = 0L) {
        if (videoId.isBlank()) return
        active.update { s ->
            if (s == null || s.videoId != videoId) {
                s
            } else {
                val fraction = if (s.durationMs > 0L && targetPositionMs > 0L) {
                    (targetPositionMs.toDouble() / s.durationMs.toDouble()).toFloat().coerceIn(0f, 1f)
                } else {
                    s.seekBackTargetFraction
                }
                s.copy(
                    seekBackCount = s.seekBackCount + 1,
                    seekBackTargetFraction = fraction,
                    lyricsSeekBackCount = if (s.lyricsOpenMark != null) s.lyricsSeekBackCount + 1 else s.lyricsSeekBackCount,
                )
            }
        }
    }

    /**
     * Records a volume change only when the output route has been stable for
     * [ROUTE_STABLE_MS]; environmental volume changes (bus, earbuds, someone entering the room)
     * are ignored rather than corrupting hedonic weights.
     */
    fun onVolumeChanged(volume: Float) {
        if (pauseTasteLearning || volume < 0f) return
        val now = clock.nowEpochMs()
        val session = active.value ?: return
        val previous = lastVolume
        val route = session.outputRoute
        if (
            previous != null && previous > 0f && volume > 0f &&
            route == lastVolumeRoute && now - lastVolumeAtMs >= ROUTE_STABLE_MS
        ) {
            val deltaDb = (20.0 * ln(volume / previous) / ln(10.0)).toFloat()
            active.update { s ->
                if (s == null || s.videoId != session.videoId) s
                else s.copy(stableRouteVolumeDeltaDb = deltaDb)
            }
        }
        lastVolume = volume
        lastVolumeAtMs = now
        lastVolumeRoute = route
    }

    fun onQueuePromoted(
        videoId: String,
        artistIds: List<String>,
        isPlayNext: Boolean,
        genres: List<String> = emptyList(),
    ) {
        if (pauseTasteLearning) return
        if (videoId.isBlank() || videoId.startsWith("trk_")) return
        rememberTrackInitiation(videoId, InitiationSource.QUEUE_MANUAL)
        active.update { s -> if (s != null && s.videoId == videoId) s.copy(savedOrQueued = true) else s }
        val parsedArtists = parseArtistIds(artistIds)
        homeBrain.onEvent(
            HomeEvent.QueuePromoted(
                trackKey = TrackKey(videoId),
                artistIds = parsedArtists,
                genres = resolveGenres(videoId, parsedArtists, genres),
                isPlayNext = isPlayNext,
            ),
        )
    }

    fun onQueueEvicted(
        videoId: String,
        artistIds: List<String>,
        genres: List<String> = emptyList(),
    ) {
        if (pauseTasteLearning) return
        if (videoId.isBlank() || videoId.startsWith("trk_")) return
        val parsedArtists = parseArtistIds(artistIds)
        homeBrain.onEvent(
            HomeEvent.QueueEvicted(
                trackKey = TrackKey(videoId),
                artistIds = parsedArtists,
                genres = resolveGenres(videoId, parsedArtists, genres),
            ),
        )
    }

    fun onLyricsInteracted(
        videoId: String,
        dwellMs: Long = 0L,
        scrubbed: Boolean = false,
    ) {
        if (videoId.isBlank() || videoId.startsWith("trk_")) return
        if (!scrubbed && dwellMs < LYRICS_MIN_DWELL_MS) return
        active.update { s ->
            if (s != null && s.videoId == videoId) {
                s.copy(
                    engagedLyrics = true,
                    lyricsEngagedSec = s.lyricsEngagedSec + (dwellMs / 1_000L).toInt().coerceAtLeast(0),
                )
            } else {
                s
            }
        }
    }

    fun onPlaybackError(videoId: String) {
        if (videoId.isBlank()) return
        active.update { s ->
            if (s != null && s.videoId == videoId) s.copy(endedWithError = true) else s
        }
        flushActiveSession(replacedByNewTrack = false)
    }

    fun onPlaybackEnded() {
        flushActiveSession()
    }

    fun onTrackLiked(
        videoId: String,
        artistIds: List<String>,
        isLiked: Boolean,
        genres: List<String> = emptyList(),
    ) {
        if (pauseTasteLearning || videoId.isBlank() || videoId.startsWith("trk_")) return
        if (isLiked) {
            active.update { s -> if (s != null && s.videoId == videoId) s.copy(savedOrQueued = true) else s }
        }
        val parsedArtists = parseArtistIds(artistIds)
        val resolvedGenres = resolveGenres(videoId, parsedArtists, genres)
        homeBrain.onEvent(
            HomeEvent.TrackLiked(
                trackKey = TrackKey(videoId),
                artistIds = parsedArtists,
                genres = resolvedGenres,
                isLiked = isLiked,
            ),
        )
    }

    fun onTrackAddedToPlaylist(
        videoId: String,
        artistIds: List<String>,
        playlistId: Long,
        genres: List<String> = emptyList(),
    ) {
        if (videoId.isBlank() || videoId.startsWith("trk_")) return
        val parsedArtists = parseArtistIds(artistIds)
        val resolvedGenres = resolveGenres(videoId, parsedArtists, genres)
        homeBrain.onEvent(
            HomeEvent.PlaylistAdded(
                trackKey = TrackKey(videoId),
                artistIds = parsedArtists,
                genres = resolvedGenres,
                playlistId = PlaylistId(playlistId.toString()),
            ),
        )
    }

    private fun openSession(
        videoId: String,
        artistIds: List<String>,
        albumId: String?,
        durationSeconds: Int,
        genres: List<String>,
        sourceOrigin: OriginTag?,
        now: Long = clock.nowEpochMs(),
        initiationSource: InitiationSource = InitiationSource.UNKNOWN,
        outputRoute: OutputRoute = OutputRoute.UNKNOWN,
        origin: PlaybackOriginContext = PlaybackOriginContext.SOLO,
    ) {
        if (videoId.isBlank() || videoId.startsWith("trk_")) {
            active.value = null
            return
        }
        val parsedArtists = parseArtistIds(artistIds)
        val cached = trackContexts.value[videoId]
        val resolvedGenres = resolveGenres(videoId, parsedArtists, genres)
        val pendingInit = consumePendingInitiation(videoId)
        val isImmediateRepeat = videoId == lastCompletedVideoId &&
            (now - lastCompletedAtMs) in 0L..IMMEDIATE_REPEAT_WINDOW_MS
        val resolvedInitiation = when {
            isImmediateRepeat -> InitiationSource.REPEAT
            initiationSource != InitiationSource.UNKNOWN -> initiationSource
            pendingInit != null -> pendingInit
            cached?.sourceOrigin != null -> InitiationSource.USER_TAP_SHELF
            else -> InitiationSource.UNKNOWN
        }
        val effectiveRoute = outputRoute.takeIf { it != OutputRoute.UNKNOWN } ?: clock.outputRoute()
        val effectiveSpace = currentAcousticSpace.takeIf { it != AcousticSpace.UNKNOWN }
            ?: mapOutputRouteToSpace(effectiveRoute)
        val msSinceRoute = lastRouteChangeMark?.elapsedNow()?.inWholeMilliseconds
        val msSinceTouch = lastUiTouchMark?.elapsedNow()?.inWholeMilliseconds
        val autoResumed = (effectiveSpace == AcousticSpace.VEHICLE || effectiveSpace == AcousticSpace.SHARED_ROOM) &&
            msSinceRoute != null && msSinceRoute <= 3_000L &&
            (msSinceTouch == null || msSinceTouch > 3_000L)
        consecutiveLoopCounter = if (videoId == lastCompletedVideoId) consecutiveLoopCounter + 1 else 0
        val loopIdx = consecutiveLoopCounter
        val sf = pendingSurfaceFacts.value[videoId]

        active.value = ActiveSession(
            videoId = videoId,
            artistIds = parsedArtists,
            genres = resolvedGenres,
            albumId = albumId?.takeIf { it.isNotBlank() },
            durationMs = durationSeconds.coerceAtLeast(0).toLong() * 1000L,
            sourceOrigin = sourceOrigin ?: cached?.sourceOrigin,
            initiationSource = resolvedInitiation,
            outputRoute = effectiveRoute,
            startedAtMs = now,
            lastTickMs = now,
            lastMonotonicMs = clock.monotonicNowMs(),
            spaceAtStart = effectiveSpace,
            spaceAtEnd = effectiveSpace,
            routeTransitionKind = if (msSinceRoute != null && msSinceRoute <= 15_000L) lastRouteTransition else RouteTransitionKind.NONE,
            wasAutoResumedOnRouteConnect = autoResumed,
            consecutiveSameTrackLoopIndex = loopIdx,
            surfaceFacts = sf,
            origin = origin,
        )
    }

    private fun consumePendingInitiation(videoId: String): InitiationSource? {
        var found: InitiationSource? = null
        pendingInitiations.update { current ->
            val hit = current[videoId] ?: return@update current
            found = hit
            val next = LinkedHashMap<String, InitiationSource>(current.size)
            next.putAll(current)
            next.remove(videoId)
            next
        }
        return found
    }

    private fun flushActiveSession(replacedByNewTrack: Boolean = false) {
        closeLyricsDwellIfOpen(trackStillPlaying = false)
        val session = active.getAndUpdate { null } ?: return
        if (session.taintedPrivate || pauseTasteLearning) return
        val now = clock.nowEpochMs()
        if (session.endedWithError || !session.hasRenderedProgress) return
        val playedMs = session.accumulatedMs
        val msSinceRoute = lastRouteChangeMark?.elapsedNow()?.inWholeMilliseconds?.takeIf { it <= 120_000L }
        val msSinceTouch = lastUiTouchMark?.elapsedNow()?.inWholeMilliseconds
        val isSocialWindow = (session.routeTransitionKind == RouteTransitionKind.PRIVATE_TO_SHARED ||
            session.wasAutoResumedOnRouteConnect) &&
            (msSinceRoute != null && msSinceRoute <= 15_000L)
        val minRequiredMs = if (isSocialWindow) 250L else MIN_SIGNIFICANT_PLAY_MS
        if (playedMs < minRequiredMs) return

        val playbackCtx = PlaybackContextFact(
            formFactor = currentFormFactor,
            acousticSpaceAtStart = session.spaceAtStart,
            acousticSpaceAtEnd = session.spaceAtEnd,
            routeTransitionKind = session.routeTransitionKind,
            msSinceLastRouteChange = msSinceRoute,
            msSinceLastUserUiTouch = msSinceTouch,
            sleepTimerActive = sleepTimerActive,
            screenInteractiveAtEnd = screenInteractive,
            dayOfWeekIso = clock.localDayOfWeek(),
        )
        val lyricsFact = if (session.lyricsOpenCount > 0) {
            LyricsInteractionFact(
                openCount = session.lyricsOpenCount,
                totalDwellMs = session.lyricsTotalDwellMs,
                maxSingleDwellMs = session.lyricsMaxSingleDwellMs,
                firstOpenAtFraction = session.lyricsFirstOpenAtFraction,
                closedBeforeTrackEnd = session.lyricsClosedBeforeTrackEnd,
                seekBackWhileOpenCount = session.lyricsSeekBackCount,
                pauseWhileOpenCount = session.lyricsPauseCount,
                scrollGestureCount = session.lyricsScrollCount,
            )
        } else {
            null
        }

        val durationMs = session.durationMs
        val isFinished = session.isReplayCompleted()

        if (isFinished) {
            lastCompletedVideoId = session.videoId
            lastCompletedAtMs = now
            homeBrain.onEvent(
                HomeEvent.PlayFinished(
                    trackKey = TrackKey(session.videoId),
                    artistIds = session.artistIds,
                    genres = session.genres,
                    albumId = session.albumId,
                    playedMs = playedMs,
                    durationMs = durationMs,
                    sourceOrigin = session.sourceOrigin,
                    initiationSource = session.initiationSource,
                    outputRoute = session.outputRoute,
                    seekBackCount = session.seekBackCount,
                    exitReason = ExitReason.FINISHED,
                    engagedLyrics = session.engagedLyrics,
                    isExplicitReplay = session.initiationSource == InitiationSource.REPEAT,
                    savedOrQueued = session.savedOrQueued,
                    lyricsEngagedSec = session.lyricsEngagedSec,
                    seekBackTargetFraction = session.seekBackTargetFraction,
                    stableRouteVolumeDeltaDb = session.stableRouteVolumeDeltaDb,
                    audioRouteClass = AudioRouteClass.fromOutputRoute(session.outputRoute),
                    isPrivateSession = pauseTasteLearning,
                    playbackContext = playbackCtx,
                    lyricsInteraction = lyricsFact,
                    surfaceFacts = session.surfaceFacts,
                    wasAutoResumedOnRouteConnect = session.wasAutoResumedOnRouteConnect,
                    consecutiveSameTrackLoopIndex = session.consecutiveSameTrackLoopIndex,
                    origin = session.origin,
                ),
            )
        } else {
            lastCompletedVideoId = null
            consecutiveLoopCounter = 0
            val exitReason = if (replacedByNewTrack && session.pausedAtMs != null) {
                ExitReason.REPLACED_FROM_PAUSE
            } else {
                ExitReason.USER_SKIP
            }
            homeBrain.onEvent(
                HomeEvent.TrackSkipped(
                    trackKey = TrackKey(session.videoId),
                    artistIds = session.artistIds,
                    genres = session.genres,
                    playedMs = playedMs,
                    durationMs = durationMs,
                    sourceOrigin = session.sourceOrigin,
                    initiationSource = session.initiationSource,
                    outputRoute = session.outputRoute,
                    seekBackCount = session.seekBackCount,
                    exitReason = exitReason,
                    engagedLyrics = session.engagedLyrics,
                    isExplicitReplay = session.initiationSource == InitiationSource.REPEAT,
                    savedOrQueued = session.savedOrQueued,
                    lyricsEngagedSec = session.lyricsEngagedSec,
                    seekBackTargetFraction = session.seekBackTargetFraction,
                    stableRouteVolumeDeltaDb = session.stableRouteVolumeDeltaDb,
                    audioRouteClass = AudioRouteClass.fromOutputRoute(session.outputRoute),
                    isPrivateSession = pauseTasteLearning,
                    playbackContext = playbackCtx,
                    lyricsInteraction = lyricsFact,
                    surfaceFacts = session.surfaceFacts,
                    wasAutoResumedOnRouteConnect = session.wasAutoResumedOnRouteConnect,
                    consecutiveSameTrackLoopIndex = session.consecutiveSameTrackLoopIndex,
                    origin = session.origin,
                ),
            )
        }
    }

    private fun mapOutputRouteToSpace(route: OutputRoute): AcousticSpace = when (route) {
        OutputRoute.HEADPHONES -> AcousticSpace.PRIVATE_BUBBLE
        OutputRoute.PHONE_SPEAKER, OutputRoute.DESKTOP -> AcousticSpace.SEMI_PRIVATE
        OutputRoute.CAST -> AcousticSpace.SHARED_ROOM
        OutputRoute.CAR_BT -> AcousticSpace.VEHICLE
        OutputRoute.UNKNOWN -> AcousticSpace.PRIVATE_BUBBLE
    }

    private fun classifyTransition(
        prev: AcousticSpace,
        next: AcousticSpace,
    ): RouteTransitionKind {
        val prevPrivate = prev == AcousticSpace.PRIVATE_BUBBLE || prev == AcousticSpace.SEMI_PRIVATE
        val nextShared = next == AcousticSpace.SHARED_ROOM || next == AcousticSpace.VEHICLE
        val prevShared = prev == AcousticSpace.SHARED_ROOM || prev == AcousticSpace.VEHICLE
        val nextPrivate = next == AcousticSpace.PRIVATE_BUBBLE || next == AcousticSpace.SEMI_PRIVATE
        return when {
            prevPrivate && nextShared -> RouteTransitionKind.PRIVATE_TO_SHARED
            prevShared && nextPrivate -> RouteTransitionKind.SHARED_TO_PRIVATE
            prevShared && nextShared -> RouteTransitionKind.WITHIN_SHARED
            prevPrivate && nextPrivate -> RouteTransitionKind.WITHIN_PRIVATE
            else -> RouteTransitionKind.UNKNOWN
        }
    }

    private fun parseArtistIds(raw: List<String>): List<ArtistId> =
        raw.filter { it.isNotBlank() }.map { ArtistId(it) }

    private fun resolveGenres(
        videoId: String,
        artistIds: List<ArtistId>,
        explicit: List<String>,
    ): List<GenreId> {
        val explicitGenres = explicit.mapNotNull { raw ->
            raw.trim().lowercase().takeIf { it.isNotEmpty() }?.let(::GenreId)
        }
        val cachedGenres = trackContexts.value[videoId]?.genres.orEmpty()
        val artistGenres = runCatching {
            val map = homeBrain.tasteCore.snapshot.value.artistGenres
            artistIds.flatMap { map[it].orEmpty() }
        }.getOrDefault(emptyList())
        return (explicitGenres + cachedGenres + artistGenres).distinct()
    }

    private fun trimContextCache(map: LinkedHashMap<String, TrackContext>): Map<String, TrackContext> {
        if (map.size <= MAX_CONTEXT_ENTRIES) return map
        val excess = map.size - MAX_CONTEXT_ENTRIES
        val iter = map.entries.iterator()
        repeat(excess) {
            if (iter.hasNext()) {
                iter.next()
                iter.remove()
            }
        }
        return map
    }

    companion object {
        private const val MAX_TICK_DELTA_MS = 2_000L
        private const val MIN_SIGNIFICANT_PLAY_MS = 1_500L
        private const val FALLBACK_FULL_PLAY_MS = 30_000L
        private const val PLAY_FINISHED_RATIO = 0.75
        private const val MAX_CONTEXT_ENTRIES = 128
        private const val IMMEDIATE_REPEAT_WINDOW_MS = 5_000L
        private const val LYRICS_MIN_DWELL_MS = 8_000L
        private const val ROUTE_STABLE_MS = 15_000L
    }
}
