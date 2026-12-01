package com.streamify.brain.api

import kotlinx.serialization.Serializable

/**
 * Append-only immutable behavioral and calibration facts.
 * Signals store *what* happened and *when* — never baked-in weights or scores.
 */
@Serializable
sealed interface Signal {
    val id: String
    val atEpochMs: Long
    val localHourOfDay: Int

    @Serializable
    data class Played(
        override val id: String,
        override val atEpochMs: Long,
        override val localHourOfDay: Int,
        val trackKey: TrackKey,
        val artistIds: List<ArtistId> = emptyList(),
        val genres: List<GenreId> = emptyList(),
        val albumId: String? = null,
        val playedMs: Long,
        val durationMs: Long,
        val sourceOrigin: OriginTag? = null,
        val shelfId: String? = null,
        val slotIndex: Int? = null,
        val initiationSource: InitiationSource = InitiationSource.UNKNOWN,
        val outputRoute: OutputRoute = OutputRoute.UNKNOWN,
        val dayOfWeek: Int = 1,
        val seekBackCount: Int = 0,
    ) : Signal

    @Serializable
    data class Skipped(
        override val id: String,
        override val atEpochMs: Long,
        override val localHourOfDay: Int,
        val trackKey: TrackKey,
        val artistIds: List<ArtistId> = emptyList(),
        val genres: List<GenreId> = emptyList(),
        val playedMs: Long,
        val durationMs: Long,
        val sourceOrigin: OriginTag? = null,
        val shelfId: String? = null,
        val slotIndex: Int? = null,
        val initiationSource: InitiationSource = InitiationSource.UNKNOWN,
        val outputRoute: OutputRoute = OutputRoute.UNKNOWN,
        val dayOfWeek: Int = 1,
        val seekBackCount: Int = 0,
    ) : Signal

    @Serializable
    data class Liked(
        override val id: String,
        override val atEpochMs: Long,
        override val localHourOfDay: Int,
        val trackKey: TrackKey,
        val artistIds: List<ArtistId> = emptyList(),
        val genres: List<GenreId> = emptyList(),
        val isLiked: Boolean,
    ) : Signal

    @Serializable
    data class Vetoed(
        override val id: String,
        override val atEpochMs: Long,
        override val localHourOfDay: Int,
        val subject: SubjectRef,
        val reason: VetoReason = VetoReason.NOT_INTERESTED,
        val label: String? = null,
    ) : Signal

    @Serializable
    data class Unvetoed(
        override val id: String,
        override val atEpochMs: Long,
        override val localHourOfDay: Int,
        val subject: SubjectRef,
    ) : Signal

    @Serializable
    data class PlaylistAdded(
        override val id: String,
        override val atEpochMs: Long,
        override val localHourOfDay: Int,
        val trackKey: TrackKey,
        val artistIds: List<ArtistId> = emptyList(),
        val genres: List<GenreId> = emptyList(),
        val playlistId: PlaylistId,
    ) : Signal

    @Serializable
    data class PlaylistRemoved(
        override val id: String,
        override val atEpochMs: Long,
        override val localHourOfDay: Int,
        val trackKey: TrackKey,
        val artistIds: List<ArtistId> = emptyList(),
        val genres: List<GenreId> = emptyList(),
        val playlistId: PlaylistId,
    ) : Signal

    @Serializable
    data class Anchor(
        override val id: String,
        override val atEpochMs: Long,
        override val localHourOfDay: Int,
        val artists: List<AnchorArtist>,
        val genres: List<GenreId>,
        val calibrationRevision: Int = 1,
    ) : Signal

    @Serializable
    data class Impressed(
        override val id: String,
        override val atEpochMs: Long,
        override val localHourOfDay: Int,
        val trackKey: TrackKey,
        val artistIds: List<ArtistId> = emptyList(),
        val shelfId: String,
        val slotIndex: Int,
        val visibleFraction: Float = 1.0f,
        val dwellMs: Long = 0L,
    ) : Signal

    @Serializable
    data class SearchIntent(
        override val id: String,
        override val atEpochMs: Long,
        override val localHourOfDay: Int,
        val trackKey: TrackKey? = null,
        val artistIds: List<ArtistId> = emptyList(),
        val genres: List<GenreId> = emptyList(),
    ) : Signal

    @Serializable
    data class QueuePromoted(
        override val id: String,
        override val atEpochMs: Long,
        override val localHourOfDay: Int,
        val trackKey: TrackKey,
        val artistIds: List<ArtistId> = emptyList(),
        val genres: List<GenreId> = emptyList(),
        val isPlayNext: Boolean = false,
        val dayOfWeek: Int = 1,
    ) : Signal

    @Serializable
    data class QueueEvicted(
        override val id: String,
        override val atEpochMs: Long,
        override val localHourOfDay: Int,
        val trackKey: TrackKey,
        val artistIds: List<ArtistId> = emptyList(),
        val genres: List<GenreId> = emptyList(),
        val dayOfWeek: Int = 1,
    ) : Signal

    @Serializable
    data class VolumeBoosted(
        override val id: String,
        override val atEpochMs: Long,
        override val localHourOfDay: Int,
        val trackKey: TrackKey,
        val artistIds: List<ArtistId> = emptyList(),
        val genres: List<GenreId> = emptyList(),
        val deltaRatio: Float = 0.15f,
        val dayOfWeek: Int = 1,
    ) : Signal

    @Serializable
    data class LyricsEngaged(
        override val id: String,
        override val atEpochMs: Long,
        override val localHourOfDay: Int,
        val trackKey: TrackKey,
        val artistIds: List<ArtistId> = emptyList(),
        val genres: List<GenreId> = emptyList(),
        val scrubbed: Boolean = false,
        val dayOfWeek: Int = 1,
    ) : Signal

    @Serializable
    data class PauseAbandoned(
        override val id: String,
        override val atEpochMs: Long,
        override val localHourOfDay: Int,
        val trackKey: TrackKey,
        val artistIds: List<ArtistId> = emptyList(),
        val genres: List<GenreId> = emptyList(),
        val playedMs: Long = 0L,
        val durationMs: Long = 0L,
        val dayOfWeek: Int = 1,
    ) : Signal

    @Serializable
    data class ShelfSkipped(
        override val id: String,
        override val atEpochMs: Long,
        override val localHourOfDay: Int,
        val shelfId: String,
        val dayOfWeek: Int = 1,
    ) : Signal
}

@Serializable
data class SignalEnvelope(
    val cursor: Long,
    val signal: Signal,
)
