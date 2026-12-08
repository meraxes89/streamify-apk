package com.streamify.wrapped

import com.maxrave.domain.data.model.analytics.ListeningFingerprint
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/** Sources that can contribute to a compiled [WrappedSnapshot]. */
@Serializable
enum class WrappedSource {
    LOCAL_TELEMETRY,
    LOCAL_LEGACY_DB,
    SUPABASE_CLOUD,
    YOUTUBE_MUSIC_HISTORY,
    LAST_FM,
}

/** Progressive eligibility tiers replacing the legacy 30-active-day hard gate. */
@Serializable
enum class WrappedEligibilityTier {
    EMPTY,
    MINI,
    STANDARD,
    FULL,
}

/** Ranking policy used by [WrappedCompiler]. */
@Serializable
enum class WrappedRankingMode {
    MEASURED_TIME,
    COUNT_FALLBACK,
}

/** Ordered chapter identifiers unlocked according to [WrappedEligibilityTier] and data availability. */
@Serializable
enum class WrappedChapterKind {
    OPENING,
    MINUTES,
    TOP_TRACKS,
    PATTERNS,
    TOP_ARTISTS,
    ARTIST_MIX,
    TOP_ALBUMS,
    CLOCK,
    BIGGEST_DAY,
    TYPE,
    DECADES,
    SHARE,
}

/**
 * Transparent summary of which sources, measured durations, and metadata coverage backed a
 * compiled [WrappedSnapshot].
 */
data class DataCoverageDisclosure(
    val activeSources: Set<WrappedSource>,
    val measuredPlayCount: Int,
    val unmeasuredPlayCount: Int,
    val measuredDurationMs: Long,
    val datedTrackCoverage: Float,
    val rankingMode: WrappedRankingMode,
    val compactBadgeText: String,
)

/**
 * Time-of-day, streak, and marathon session patterns computed from local-timezone timestamps.
 */
data class ListeningPatterns(
    val longestSessionMs: Long,
    val longestSessionDate: LocalDate?,
    val longestSessionTrackCount: Int,
    val longestDayStreak: Int,
    val peakHourLocal: Int,
    val peakHourShare: Float,
    val activeDays: Int,
    val playsByHour: List<Int>,
    val busiestDay: LocalDate?,
    val busiestDayPlays: Int,
    val playsPerActiveDay: Int,
    val biggestDayTopTrackId: String?,
    val biggestDayTopTrackTitle: String?,
    val biggestDayTopTrackPlays: Int,
    val playsByDay: Map<LocalDate, Int> = emptyMap(),
    val streakStartDate: LocalDate? = null,
    val streakEndDate: LocalDate? = null,
)

data class WrappedTrackStat(
    val rank: Int,
    val canonicalKey: String,
    val videoId: String?,
    val title: String,
    val artistName: String,
    val artistIds: List<String>,
    val albumId: String?,
    val albumTitle: String?,
    val thumbUrl: String?,
    val releaseYear: Int?,
    val measuredPlayCount: Int,
    val unmeasuredPlayCount: Int,
    val measuredPlayTimeMs: Long,
) {
    val totalPlayCount: Int get() = measuredPlayCount + unmeasuredPlayCount
}

data class WrappedArtistStat(
    val rank: Int,
    val canonicalKey: String,
    val channelId: String?,
    val name: String,
    val thumbUrl: String?,
    val measuredPlayCount: Int,
    val unmeasuredPlayCount: Int,
    val measuredPlayTimeMs: Long,
) {
    val totalPlayCount: Int get() = measuredPlayCount + unmeasuredPlayCount
}

data class WrappedAlbumStat(
    val rank: Int,
    val albumId: String?,
    val title: String,
    val artistName: String,
    val thumbUrl: String?,
    val releaseYear: Int?,
    val measuredPlayCount: Int,
    val unmeasuredPlayCount: Int,
    val measuredPlayTimeMs: Long,
) {
    val totalPlayCount: Int get() = measuredPlayCount + unmeasuredPlayCount
}

data class WrappedDecadeStat(
    val decade: Int,
    val plays: Int,
    val share: Float,
)

data class DecadeBreakdown(
    val coverage: Float,
    val datedPlays: Int,
    val shares: List<WrappedDecadeStat>,
)

/** Chapter-level audio preview cue for the isolated soundtrack engine. */
data class WrappedAudioCue(
    val chapterId: String,
    val videoId: String,
    val startOffsetMs: Long = DEFAULT_START_OFFSET_MS,
    val excerptDurationMs: Long = DEFAULT_EXCERPT_DURATION_MS,
) {
    companion object {
        const val DEFAULT_START_OFFSET_MS = 35_000L
        const val DEFAULT_EXCERPT_DURATION_MS = 15_000L
    }
}

/**
 * Immutable, single-source-of-truth Wrapped report compiled in `commonMain`.
 */
data class WrappedSnapshot(
    val year: Int,
    val tier: WrappedEligibilityTier,
    val coverage: DataCoverageDisclosure,
    val totalPlayCount: Int,
    val totalMeasuredTimeMs: Long,
    val distinctTracks: Int,
    val distinctArtists: Int,
    val distinctAlbums: Int,
    val topSongs: List<WrappedTrackStat>,
    val topArtists: List<WrappedArtistStat>,
    val topAlbums: List<WrappedAlbumStat>,
    val topArtistStreakYears: Int,
    val fingerprint: ListeningFingerprint?,
    val previousFingerprint: ListeningFingerprint?,
    val decades: DecadeBreakdown?,
    val patterns: ListeningPatterns,
    val chapters: List<WrappedChapterKind>,
    val soundtrackPlan: Map<String, WrappedAudioCue>,
    val averageReleaseYear: Int? = null,
)
