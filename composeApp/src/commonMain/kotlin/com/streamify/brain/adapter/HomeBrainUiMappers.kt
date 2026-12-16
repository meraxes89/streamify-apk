package com.streamify.brain.adapter

import androidx.compose.runtime.Composable
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.home.Content
import com.maxrave.domain.data.model.home.HomeItem
import com.maxrave.domain.data.model.searchResult.songs.Album
import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.domain.data.model.searchResult.songs.Thumbnail
import com.maxrave.domain.utils.toTrack
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.Reason
import com.streamify.brain.api.ShelfFramingKey
import com.streamify.brain.api.YtmPassthroughItem
import org.jetbrains.compose.resources.stringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.brain_framing_deep_cuts
import simpmusic.composeapp.generated.resources.brain_framing_drive_safe
import simpmusic.composeapp.generated.resources.brain_framing_easy_familiar_start
import simpmusic.composeapp.generated.resources.brain_framing_evening_heritage
import simpmusic.composeapp.generated.resources.brain_framing_explore_beyond
import simpmusic.composeapp.generated.resources.brain_framing_focus_rhythm
import simpmusic.composeapp.generated.resources.brain_framing_quiet_evening
import simpmusic.composeapp.generated.resources.brain_framing_reanchored
import simpmusic.composeapp.generated.resources.brain_framing_revisit_favorites
import simpmusic.composeapp.generated.resources.brain_framing_room_dj
import simpmusic.composeapp.generated.resources.brain_framing_slow_burn
import simpmusic.composeapp.generated.resources.brain_framing_steady_no_lyrics
import simpmusic.composeapp.generated.resources.brain_framing_unwind_familiar
import simpmusic.composeapp.generated.resources.brain_reason_because_picked
import simpmusic.composeapp.generated.resources.brain_reason_current_vibe
import simpmusic.composeapp.generated.resources.brain_reason_deep_slow_burn
import simpmusic.composeapp.generated.resources.brain_reason_easy_favorite
import simpmusic.composeapp.generated.resources.brain_reason_energize
import simpmusic.composeapp.generated.resources.brain_reason_for_you
import simpmusic.composeapp.generated.resources.brain_reason_fresh_picks
import simpmusic.composeapp.generated.resources.brain_reason_from_favorites
import simpmusic.composeapp.generated.resources.brain_reason_from_playlist
import simpmusic.composeapp.generated.resources.brain_reason_genre_mix
import simpmusic.composeapp.generated.resources.brain_reason_late_night
import simpmusic.composeapp.generated.resources.brain_reason_on_repeat
import simpmusic.composeapp.generated.resources.brain_reason_recently_played
import simpmusic.composeapp.generated.resources.brain_reason_rediscover
import simpmusic.composeapp.generated.resources.brain_reason_rested_favorite
import simpmusic.composeapp.generated.resources.brain_reason_similar_to
import simpmusic.composeapp.generated.resources.brain_reason_steady_flow
import simpmusic.composeapp.generated.resources.brain_reason_top_song
import simpmusic.composeapp.generated.resources.brain_reason_trending_in
import simpmusic.composeapp.generated.resources.brain_shelf_genre_mixes
import simpmusic.composeapp.generated.resources.brain_shelf_jump_back_in
import simpmusic.composeapp.generated.resources.brain_shelf_micro_vibe_fmt
import simpmusic.composeapp.generated.resources.brain_shelf_new_releases
import simpmusic.composeapp.generated.resources.brain_shelf_personal_playlists
import simpmusic.composeapp.generated.resources.brain_shelf_regional_charts
import simpmusic.composeapp.generated.resources.brain_shelf_top_related_artists
import simpmusic.composeapp.generated.resources.quick_picks
import simpmusic.composeapp.generated.resources.speed_dial
import kotlin.math.roundToInt

// ids/names are parallel lists and can desync upstream (identity merge): an
// entry whose only "name" is its own channel ID must never render as an artist.
private fun buildArtistPairs(
    ids: List<ArtistId>,
    names: List<String>,
): List<Artist> {
    return buildList {
        val count = maxOf(ids.size, names.size)
        for (i in 0 until count) {
            val id = ids.getOrNull(i)?.value?.takeIf { it.isNotBlank() }
            val name = names.getOrNull(i)?.takeIf { it.isNotBlank() && it != id } ?: continue
            add(Artist(id = id, name = name))
        }
    }
}

fun CandidateItem.toDomainContent(): Content {
    val artistPairs = buildArtistPairs(artistIds, artistNames)
    return Content(
        album = albumId?.let { Album(id = it, name = albumName.orEmpty()) }
            ?: albumName?.takeIf { it.isNotBlank() }?.let { Album(id = "", name = it) },
        artists = artistPairs.ifEmpty { null },
        description = null,
        isExplicit = isExplicit,
        playlistId = null,
        browseId = null,
        thumbnails = resolvedThumbnails(thumbnailUrl, videoId),
        title = title,
        videoId = videoId,
        views = null,
        durationSeconds = durationSeconds.takeIf { it > 0 },
        videoType = videoType,
        isLive = isLive,
    )
}

fun RankedTrackItem.toDomainContent(): Content = candidate.toDomainContent()

fun RankedTrackItem.toDomainTrack(): Track = candidate.toDomainContent().toTrack().let { track ->
    // core's Track.toSongEntity() calls thumbnails?.last(), which throws NoSuchElementException on an empty list.
    if (track.thumbnails.isNullOrEmpty()) track.copy(thumbnails = null) else track
}

private fun resolvedThumbnails(thumbnailUrl: String?, videoId: String?): List<Thumbnail> {
    val resolved = thumbnailUrl?.takeIf { it.isNotBlank() }
        ?: videoId?.takeIf { it.isNotBlank() }?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }
    return resolved?.let { listOf(Thumbnail(height = 544, url = it, width = 544)) } ?: emptyList()
}

fun HomeShelf.YtmPassthroughShelf.toDomainHomeItem(): HomeItem {
    val mappedContents = items.map { item -> item.toDomainContent() }
    return HomeItem(
        contents = mappedContents,
        title = title,
        subtitle = subtitle,
        thumbnail = thumbnailUrl?.takeIf { it.isNotBlank() }?.let {
            listOf(Thumbnail(height = 544, url = it, width = 544))
        },
        moreEndpoint = browseId?.takeIf { it.isNotBlank() }?.let { bid ->
            HomeItem.MoreEndpoint(browseId = bid, params = params)
        },
    )
}

fun YtmPassthroughItem.toDomainContent(): Content {
    val artistPairs = buildArtistPairs(artistIds, artistNames)
    return Content(
        album = albumId?.takeIf { it.isNotBlank() }?.let { Album(id = it, name = "") },
        artists = artistPairs.ifEmpty { null },
        description = subtitle,
        isExplicit = isExplicit,
        playlistId = playlistId,
        browseId = browseId ?: if (itemType != YtmPassthroughItem.Kind.TRACK) id else null,
        thumbnails = resolvedThumbnails(
            thumbnailUrl = thumbnailUrl,
            videoId = id.takeIf { itemType == YtmPassthroughItem.Kind.TRACK },
        ),
        title = title,
        videoId = if (itemType == YtmPassthroughItem.Kind.TRACK) id else null,
        views = null,
        videoType = videoType,
        isLive = isLive,
    )
}

@Composable
fun Reason.localizedDisplayLabel(): String = when (this) {
    Reason.RecentlyPlayed -> stringResource(Res.string.brain_reason_recently_played)
    Reason.YourTopSong -> stringResource(Res.string.brain_reason_top_song)
    is Reason.BecauseYouSelected -> stringResource(Res.string.brain_reason_because_picked, artistName)
    Reason.FromYourFavorites -> stringResource(Res.string.brain_reason_from_favorites)
    is Reason.SimilarTo -> stringResource(Res.string.brain_reason_similar_to, artistName)
    is Reason.FromYourPlaylist -> stringResource(Res.string.brain_reason_from_playlist, playlistName)
    is Reason.TrendingIn -> stringResource(Res.string.brain_reason_trending_in, region)
    is Reason.GenrePick -> stringResource(Res.string.brain_reason_genre_mix, genre)
    Reason.BecauseYouLooped -> stringResource(Res.string.brain_reason_on_repeat)
    Reason.RestedFavorite -> stringResource(Res.string.brain_reason_rested_favorite)
    Reason.CurrentVibeMatch -> stringResource(Res.string.brain_reason_current_vibe)
    Reason.LateNightCluster -> stringResource(Res.string.brain_reason_late_night)
    Reason.RecommendedForYou -> stringResource(Res.string.brain_reason_for_you)
    Reason.EasyFavorite -> stringResource(Res.string.brain_reason_easy_favorite)
    Reason.Rediscover -> stringResource(Res.string.brain_reason_rediscover)
    Reason.SteadyFlow -> stringResource(Res.string.brain_reason_steady_flow)
    Reason.FreshPicks -> stringResource(Res.string.brain_reason_fresh_picks)
    Reason.DeepSlowBurn -> stringResource(Res.string.brain_reason_deep_slow_burn)
    Reason.Energize -> stringResource(Res.string.brain_reason_energize)
}

@Composable
fun ShelfFramingKey.localizedDisplayLabel(
    domainDisplayName: String? = null,
): String = when (this) {
    ShelfFramingKey.UNWIND_FAMILIAR -> stringResource(Res.string.brain_framing_unwind_familiar)
    ShelfFramingKey.STEADY_NO_LYRICS -> stringResource(Res.string.brain_framing_steady_no_lyrics)
    ShelfFramingKey.FOCUS_RHYTHM_NO_VOCALS -> stringResource(Res.string.brain_framing_focus_rhythm)
    ShelfFramingKey.EASY_FAMILIAR_START -> stringResource(Res.string.brain_framing_easy_familiar_start)
    ShelfFramingKey.QUIET_EVENING_COMFORT -> stringResource(Res.string.brain_framing_quiet_evening)
    ShelfFramingKey.ROOM_DJ_READY -> stringResource(Res.string.brain_framing_room_dj)
    ShelfFramingKey.DRIVE_SAFE_CONTINUITY -> stringResource(Res.string.brain_framing_drive_safe)
    ShelfFramingKey.EVENING_HERITAGE_HOME -> stringResource(
        Res.string.brain_framing_evening_heritage,
        domainDisplayName?.takeIf { it.isNotBlank() } ?: "home",
    )
    ShelfFramingKey.REVISIT_FAVORITES -> stringResource(Res.string.brain_framing_revisit_favorites)
    ShelfFramingKey.EXPLORE_BEYOND_USUAL -> stringResource(Res.string.brain_framing_explore_beyond)
    ShelfFramingKey.SLOW_BURN_REVISIT -> stringResource(Res.string.brain_framing_slow_burn)
    ShelfFramingKey.DEEP_CUTS_CRAFT -> stringResource(Res.string.brain_framing_deep_cuts)
    ShelfFramingKey.REANCHORED_FOR_NOW -> stringResource(Res.string.brain_framing_reanchored)
}

@Composable
fun localizedBrainShelfTitle(
    shelfId: String,
    fallbackTitle: String,
): String = when (shelfId) {
    "quick_picks" -> stringResource(Res.string.quick_picks)
    "home_speed_dial" -> stringResource(Res.string.speed_dial)
    "top_and_related_artists" -> stringResource(Res.string.brain_shelf_top_related_artists)
    "new_releases_for_you" -> stringResource(Res.string.brain_shelf_new_releases)
    "genre_mixes" -> stringResource(Res.string.brain_shelf_genre_mixes)
    "regional_charts" -> stringResource(Res.string.brain_shelf_regional_charts)
    "personal_playlists" -> stringResource(Res.string.brain_shelf_personal_playlists)
    "jump_back_in" -> stringResource(Res.string.brain_shelf_jump_back_in)
    else -> fallbackTitle
}

@Composable
fun localizedMicroVibeShelfTitle(
    seedTitle: String?,
    fallbackTitle: String,
): String = if (!seedTitle.isNullOrBlank()) {
    stringResource(Res.string.brain_shelf_micro_vibe_fmt, seedTitle)
} else {
    fallbackTitle
}

fun formatBrainScore(value: Double): String {
    val scaled = (value * 100.0).roundToInt()
    val sign = if (scaled < 0) "-" else ""
    val absScaled = kotlin.math.abs(scaled)
    val whole = absScaled / 100
    val frac = (absScaled % 100).toString().padStart(2, '0')
    return "$sign$whole.$frac"
}
