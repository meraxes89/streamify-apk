package com.streamify.telemetry

import com.maxrave.domain.data.entities.AlbumEntity
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.repository.AnalyticsRepository
import com.streamify.analytics.AnalyticsWindowBuilder
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.offsetAt
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Canonical Listening Telemetry Spine coordinating lossless monthly shard writes, Stage-0
 * birth-time catalog freezing, and monotonic first-seen tracking.
 */
@OptIn(ExperimentalTime::class)
class ListeningTelemetrySpine(
    val ledger: MonthlyTelemetryLedger,
    val frozenCatalog: FrozenCatalogStore,
    val firstSeen: FirstSeenIndex,
    val contextTracker: PlaybackContextTracker,
    private val lookupSong: suspend (String) -> SongEntity?,
    private val lookupAlbum: suspend (String) -> AlbumEntity?,
    private val deviceIdProvider: suspend () -> String,
    private val platformProvider: () -> DevicePlatform,
) {
    suspend fun onPlayFinalized(
        eventId: String,
        utcMs: Long,
        tzOffsetMin: Short,
        videoId: String,
        sessionId: String,
        sessionSeq: Int,
        listenedMs: Long,
        durationMs: Long,
        qualifiedForCore: Boolean,
        exitReason: ExitReason,
        consecutiveLoopIndex: Int,
        context: PlaybackContextTracker.ResolvedPlayContext,
        interactions: PlaybackContextTracker.PerTrackInteractions,
    ) {
        val outcome = PlayOutcomeClassifier.classify(
            listenedMs = listenedMs,
            durationMs = durationMs,
            qualifiedForCore = qualifiedForCore,
            exitReason = exitReason,
        )
        if (outcome == PlayOutcome.SCRUB_PASS || outcome == PlayOutcome.ERROR_ABORT) {
            return
        }

        val song = runCatching { lookupSong(videoId) }.getOrNull()
        val albumId = song?.albumId
        val album = if (!albumId.isNullOrBlank()) runCatching { lookupAlbum(albumId) }.getOrNull() else null
        val artistIds = song?.artistId.orEmpty().filter { it.isNotBlank() }.distinct()
        val deviceId = runCatching { deviceIdProvider() }.getOrDefault("kmp_device")

        val record = WrappedPlaybackEvent(
            eventId = eventId,
            utcMs = utcMs,
            tzOffsetMin = tzOffsetMin,
            deviceId = deviceId,
            platform = platformProvider(),
            videoId = videoId,
            canonicalArtistIds = artistIds,
            albumBrowseId = albumId,
            sessionId = sessionId,
            sessionSeq = sessionSeq,
            outcome = outcome,
            exitReason = exitReason,
            listenedMs = listenedMs,
            durationMs = durationMs.coerceAtLeast(0L),
            qualifiedForCore = qualifiedForCore,
            sourceSurface = context.sourceSurface,
            sourceEntityId = context.sourceEntityId,
            isAutoplay = context.isAutoplay,
            isOffline = context.isOffline,
            outputRoute = context.outputRoute,
            seekForwardCount = interactions.seekForwardCount,
            seekBackCount = interactions.seekBackCount,
            consecutiveLoopIndex = consecutiveLoopIndex,
            lyricsActiveMs = interactions.lyricsActiveMs,
            lyricsLineSeekCount = interactions.lyricsLineSeekCount,
            flags = interactions.flags,
            jamRoomId = context.jamRoomId,
            jamPeerIds = context.jamPeerIds,
            jamRole = context.jamRole,
        )
        ledger.record(record)

        if (song != null) {
            val year = album?.year?.trim()?.take(4)?.toIntOrNull()?.takeIf { it in 1901..2100 }
            val durationSec = when {
                song.durationSeconds > 0 -> song.durationSeconds
                durationMs > 0L -> (durationMs / 1000L).toInt()
                else -> 0
            }
            frozenCatalog.upsertMonotonic(
                FrozenTrackSnapshot(
                    videoId = videoId,
                    metaTier = 1,
                    title = song.title,
                    canonicalArtistIds = artistIds,
                    artistNames = song.artistName.orEmpty().filter { it.isNotBlank() },
                    albumId = albumId,
                    albumTitle = album?.title ?: song.albumName,
                    thumbUrl = song.thumbnails,
                    durationSec = durationSec,
                    releaseYear = year,
                    frozenAtUtcMs = utcMs,
                ),
            )
        }

        if (qualifiedForCore) {
            firstSeen.recordObservation(videoId, artistIds, utcMs)
        }
    }

    suspend fun recordInteraction(
        videoId: String,
        kind: InteractionKind,
        sourceSurface: SourceSurface = SourceSurface.UNKNOWN,
        relatedPlayEventId: String? = null,
    ) {
        if (videoId.isBlank()) return
        val nowInstant = Clock.System.now()
        val utcMs = nowInstant.toEpochMilliseconds()
        val tzOffsetMin = (TimeZone.currentSystemDefault().offsetAt(nowInstant).totalSeconds / 60).toShort()
        val deviceId = runCatching { deviceIdProvider() }.getOrDefault("kmp_device")

        if (contextTracker.currentActiveVideoId() == videoId) {
            when (kind) {
                InteractionKind.LIKED -> contextTracker.markFlag(TelemetryInteractionFlags.LIKED_DURING)
                InteractionKind.SHARED -> contextTracker.markFlag(TelemetryInteractionFlags.SHARED_DURING)
                InteractionKind.PLAYLIST_ADDED -> contextTracker.markFlag(TelemetryInteractionFlags.PLAYLIST_ADDED)
                else -> Unit
            }
        }

        ledger.record(
            WrappedInteractionEvent(
                eventId = "int_${videoId}_${utcMs}_${kind.name}",
                utcMs = utcMs,
                tzOffsetMin = tzOffsetMin,
                deviceId = deviceId,
                platform = platformProvider(),
                videoId = videoId,
                kind = kind,
                sourceSurface = sourceSurface,
                relatedPlayEventId = relatedPlayEventId,
            ),
        )
    }

    suspend fun seedFirstSeenFromRoomIfNeeded(analyticsRepository: AnalyticsRepository) {
        val epoch = LocalDateTime(1970, 1, 1, 0, 0, 0)
        val collected = mutableListOf<Triple<String, List<String>, Long>>()
        var offset = 0
        val pageSize = 500
        while (true) {
            val page = analyticsRepository
                .getPlaybackEventsByOffsetAndTimestamp(offset, pageSize, epoch)
                .firstOrNull()
                .orEmpty()
            if (page.isEmpty()) break
            for (event in page) {
                val song = runCatching { lookupSong(event.videoId) }.getOrNull()
                val artists = song?.artistId.orEmpty().filter { it.isNotBlank() }.distinct()
                val utcMs = AnalyticsWindowBuilder.localDateTimeToKeyMs(event.timestamp)
                collected += Triple(event.videoId, artists, utcMs)
            }
            if (page.size < pageSize) break
            offset += page.size
        }
        firstSeen.seedOnce(collected.asSequence())
    }

    companion object {
        fun currentTzOffsetMinutes(utcMs: Long = Clock.System.now().toEpochMilliseconds()): Short {
            val instant = Instant.fromEpochMilliseconds(utcMs)
            return (TimeZone.currentSystemDefault().offsetAt(instant).totalSeconds / 60).toShort()
        }
    }
}
