package com.streamify.brain.adapter

import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.home.Content
import com.maxrave.domain.data.model.home.HomeItem
import com.maxrave.domain.data.model.searchResult.songs.Album
import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.domain.data.model.searchResult.songs.Thumbnail
import com.maxrave.domain.utils.toTrack
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.Reason
import com.streamify.brain.api.YtmPassthroughItem
import kotlin.math.roundToInt

fun CandidateItem.toDomainContent(): Content {
    val artistPairs = buildList {
        val count = maxOf(artistIds.size, artistNames.size)
        for (i in 0 until count) {
            val id = artistIds.getOrNull(i)?.value?.takeIf { it.isNotBlank() }
            val name = artistNames.getOrNull(i)?.takeIf { it.isNotBlank() } ?: id ?: continue
            add(Artist(id = id, name = name))
        }
    }
    return Content(
        album = albumId?.let { Album(id = it, name = albumName.orEmpty()) }
            ?: albumName?.takeIf { it.isNotBlank() }?.let { Album(id = "", name = it) },
        artists = artistPairs.ifEmpty { null },
        description = null,
        isExplicit = isExplicit,
        playlistId = null,
        browseId = null,
        thumbnails = thumbnailUrl?.takeIf { it.isNotBlank() }?.let {
            listOf(Thumbnail(height = 544, url = it, width = 544))
        } ?: emptyList(),
        title = title,
        videoId = videoId,
        views = null,
        durationSeconds = durationSeconds.takeIf { it > 0 },
        videoType = videoType,
        isLive = isLive,
    )
}

fun RankedTrackItem.toDomainContent(): Content = candidate.toDomainContent()

fun RankedTrackItem.toDomainTrack(): Track = candidate.toDomainContent().toTrack()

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
    val artistPairs = buildList {
        val count = maxOf(artistIds.size, artistNames.size)
        for (i in 0 until count) {
            val aid = artistIds.getOrNull(i)?.value?.takeIf { it.isNotBlank() }
            val name = artistNames.getOrNull(i)?.takeIf { it.isNotBlank() } ?: aid ?: continue
            add(Artist(id = aid, name = name))
        }
    }
    return Content(
        album = albumId?.takeIf { it.isNotBlank() }?.let { Album(id = it, name = "") },
        artists = artistPairs.ifEmpty { null },
        description = subtitle,
        isExplicit = isExplicit,
        playlistId = playlistId,
        browseId = browseId ?: if (itemType != YtmPassthroughItem.Kind.TRACK) id else null,
        thumbnails = thumbnailUrl?.takeIf { it.isNotBlank() }?.let {
            listOf(Thumbnail(height = 544, url = it, width = 544))
        } ?: emptyList(),
        title = title,
        videoId = if (itemType == YtmPassthroughItem.Kind.TRACK) id else null,
        views = null,
        videoType = videoType,
        isLive = isLive,
    )
}

fun Reason.toDisplayLabel(): String = when (this) {
    Reason.RecentlyPlayed -> "Recently played"
    Reason.YourTopSong -> "Top song"
    is Reason.BecauseYouSelected -> "Because you picked $artistName"
    Reason.FromYourFavorites -> "From favorites"
    is Reason.SimilarTo -> "Similar to $artistName"
    is Reason.FromYourPlaylist -> "From $playlistName"
    is Reason.TrendingIn -> "Trending · $region"
    is Reason.GenrePick -> "Mix · $genre"
    Reason.RecommendedForYou -> "For you"
}

fun formatBrainScore(value: Double): String {
    val scaled = (value * 100.0).roundToInt()
    val whole = scaled / 100
    val frac = kotlin.math.abs(scaled % 100).toString().padStart(2, '0')
    return "$whole.$frac"
}
