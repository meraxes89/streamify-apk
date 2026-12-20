package com.maxrave.domain.repository

import com.maxrave.domain.data.entities.NewFormatEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.mediaService.SponsorSkipSegments
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.version.ResolvedVideoManifest
import com.maxrave.domain.utils.Resource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

interface StreamRepository {
    suspend fun insertNewFormat(newFormat: NewFormatEntity)

    fun getNewFormat(videoId: String): Flow<NewFormatEntity?>

    suspend fun getFormatFlow(videoId: String): Flow<NewFormatEntity?>

    suspend fun updateFormat(videoId: String)

    fun getStream(
        dataStoreManager: DataStoreManager,
        videoId: String,
        isDownloading: Boolean,
        isVideo: Boolean,
        muxed: Boolean = false, // m3u8 or mp4 (both contain audio and video)
    ): Flow<String?>

    /**
     * Extracts a full [ResolvedVideoManifest] (all video variants, duration, client profile,
     * and URL expiry) for the companion video engine. Defaulted null for non-video targets/fakes.
     */
    suspend fun getVideoManifest(
        dataStoreManager: DataStoreManager,
        videoId: String,
        skipClients: Set<String> = emptySet(),
        ageRestricted: Boolean = false,
    ): ResolvedVideoManifest? = null

    /**
     * YouTube-only stream fetch for pinned-session provenance recovery
     * (ADR-029): skips the Saavn race entirely. The Media3 resolver uses it
     * when a race inside a YouTube-pinned session wins Saavn — serving that
     * URL would mix encodings, and failing the chunk would strand the
     * session. Defaulted null for targets without the resolver path.
     */
    suspend fun getYouTubeStreamOnly(
        dataStoreManager: DataStoreManager,
        videoId: String,
    ): String? = null

    fun initPlayback(
        playback: String,
        atr: String,
        watchTime: String,
        cpn: String,
        playlistId: String?,
    ): Flow<Pair<Int, Float>>

    fun updateWatchTimeFull(
        watchTime: String,
        cpn: String,
        playlistId: String?,
    ): Flow<Int>

    fun updateWatchTime(
        playbackTrackingVideostatsWatchtimeUrl: String,
        watchTimeList: ArrayList<Float>,
        cpn: String,
        playlistId: String?,
    ): Flow<Int>

    fun getSkipSegments(videoId: String): Flow<Resource<List<SponsorSkipSegments>>>

    fun getFullMetadata(videoId: String): Flow<Resource<Track>>

    fun is403Url(url: String): Flow<Boolean>

    suspend fun invalidateFormat(videoId: String)

    /**
     * Expires every cached format row at once, for provider preference changes:
     * a row resolved under the previous provider must not keep serving its URL.
     */
    suspend fun invalidateAllFormats()

    /**
     * Which extractor and cipher decoder produced this video's stream URLs, for the info sheet.
     *
     * Null until the video has actually been extracted in this run — it is not persisted, because it
     * describes one extraction rather than the format row, which outlives it in the cache.
     */
    fun getExtractSource(videoId: String): String?

    /**
     * Videos whose JioSaavn resolution is still in flight inside [getStream]
     * (#551): added when a race/sequential ask starts, removed when it settles,
     * fails or is cancelled. Repository-internal since ADR-028 (stamp
     * deferral while a detached race owns the outcome); the player badge
     * reads `MediaPlayerInterface.activePlaybackQuality` instead.
     */
    val racingVideoIds: StateFlow<Set<String>>

    /**
     * Detached JioSaavn wins (#575): emitted exactly once per winning attempt,
     * after its format row is inserted — cold races that outlived the grace
     * window, cached-track upgrades and prefetch/scan wins. The Android
     * Crossfade adapter hot-swaps the currently playing track onto the winner
     * (zero-gap dual-player handoff) and must answer every event that concerns
     * it via [settleSaavnUpgrade]. Replay is 0 with a small buffer: a win no
     * collector saw applies from the next play through the inserted row.
     * Defaulted empty so fakes/targets without a hot-swap consumer need no stub
     * (Desktop MPV simply never subscribes; the row still applies next play).
     */
    val saavnUpgradeEvents: SharedFlow<SaavnUpgradeEvent>
        get() = EMPTY_SAAVN_UPGRADE_EVENTS

    /**
     * Consumer acknowledgement for one [SaavnUpgradeEvent] (#575/ADR-028/029):
     * clears the racing flag held open from the win (pin guards and stamp
     * deferral still read that flag internally; a bounded timeout covers
     * consumers that never answer) and, for
     * [SaavnUpgradeSettleResult.REVERTED], stamps the attempt store transient
     * so the failed upgraded stream is not retried immediately. The badge
     * itself no longer reads the flag. Defaulted no-op for fakes/targets
     * without events.
     */
    suspend fun settleSaavnUpgrade(
        videoId: String,
        result: SaavnUpgradeSettleResult,
    ) {}

    /**
     * Runs the one-time stale-YouTube-cache purge (#551) when the gate in
     * `JioSaavnPolicy.shouldPurgeYouTubeCache` allows: JioSaavn enabled and
     * not yet purged. Idempotent and safe to call on every app start.
     */
    suspend fun purgeStaleYouTubeFormatsOnce(dataStoreManager: DataStoreManager)

    /**
     * Attempts to upgrade one cached track to its JioSaavn stream (#557): evaluates
     * `JioSaavnUpgradePolicy`'s gate from the cached format row, local song metadata
     * and the persisted attempt record, then either asks Saavn alone (warm YouTube row
     * with known bitrate — no `YouTube.player()` call) or runs the shared
     * `getStream` race. Single-flighted per videoId on a detached scope, so joining
     * with [blockingBudgetMs] never cancels the attempt: on budget expiry the race
     * keeps running to the full cap and settles the attempt record. Callers on the
     * playback hot path join with the policy's blocking budget and fall back to the
     * warm YouTube cache on [UpgradeResult.BlockingBudgetExceeded]; prefetch callers
     * fire and forget at the full budget.
     */
    suspend fun upgradeCachedFormat(
        dataStoreManager: DataStoreManager,
        videoId: String,
        blockingBudgetMs: Long,
        isOnline: Boolean = true,
    ): UpgradeResult

    /**
     * [upgradeCachedFormat] with an explicit [UpgradeOrigin] (ADR-030 review
     * #5): the Media3 resolver uses it so precache-player launches stamp as
     * background speculation instead of foreground plays. Defaulted to the
     * foreground entry for fakes/targets without origin routing.
     */
    suspend fun upgradeCachedFormatForOrigin(
        dataStoreManager: DataStoreManager,
        videoId: String,
        blockingBudgetMs: Long,
        isOnline: Boolean = true,
        origin: UpgradeOrigin,
    ): UpgradeResult = upgradeCachedFormat(dataStoreManager, videoId, blockingBudgetMs, isOnline)

    /** Detached [upgradeCachedFormat] at the full race budget, for next-item prefetch (#557). */
    suspend fun prefetchNextUpgrade(
        dataStoreManager: DataStoreManager,
        videoId: String,
        isOnline: Boolean = true,
    )

    /**
     * The persisted proven JioSaavn identity for [videoId] (ADR-024), or null when
     * no search has ever proven one (or it was deleted as stale). Defaulted so
     * test/wasm fakes that never resolve Saavn need no stub.
     */
    suspend fun getSaavnResolution(videoId: String): SaavnResolution? = null

    /** Whether a proven JioSaavn identity exists for [videoId]; the resolver's cheap hot-path check. */
    suspend fun hasSaavnResolution(videoId: String): Boolean = getSaavnResolution(videoId) != null

    /**
     * Whether a stored resolution exists with a WON verdict. The resolver's
     * blocking by-id path gates on this (not mere existence): a
     * BITRATE_REJECTED verdict should take the deferred-discovery exit, not
     * block the cached serve to re-derive a verdict doUpgrade will short-circuit.
     */
    suspend fun hasWonSaavnResolution(videoId: String): Boolean = getSaavnResolution(videoId)?.verdict == SaavnVerdict.WON

    /**
     * Metadata-only sweep over already-cached tracks (ADR-024): for each id with
     * no current JioSaavn verdict, run the detached upgrade attempt (single-
     * flighted against plays racing it) so a library cached under YouTube
     * converges to proven Saavn identities without waiting for replays.
     * Byte fetching stays with playback/precache. Defaulted no-op for
     * fakes/targets without the Media3 cache.
     */
    suspend fun scanCachedForSaavn(
        dataStoreManager: DataStoreManager,
        cachedVideoIds: List<String>,
        isOnline: Boolean = true,
    ) {}
}