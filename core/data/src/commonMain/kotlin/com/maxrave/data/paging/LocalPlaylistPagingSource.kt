package com.maxrave.data.paging

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.maxrave.data.db.Converters
import com.maxrave.data.db.datasource.LocalDataSource
import com.maxrave.domain.data.entities.PairSongLocalPlaylist
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.utils.FilterState
import com.maxrave.logger.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

internal class LocalPlaylistPagingSource(
    private val playlistId: Long,
    private val filter: FilterState,
    private val localDataSource: LocalDataSource,
) : PagingSource<Int, Pair<SongEntity, PairSongLocalPlaylist>>() {
    private val invalidationJob =
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            if (invalid) {
                cancel()
                return@launch
            }
            localDataSource.observeTableInvalidations("song", "pair_song_local_playlist").collect {
                invalidate()
                cancel()
            }
        }

    init {
        registerInvalidatedCallback {
            invalidationJob.cancel()
        }
    }

    override fun getRefreshKey(state: PagingState<Int, Pair<SongEntity, PairSongLocalPlaylist>>): Int? = state.anchorPosition

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Pair<SongEntity, PairSongLocalPlaylist>> {
        return try {
            val currentPage = params.key ?: 0
            val pairs =
                localDataSource.getPlaylistPairSongByOffset(
                    playlistId = playlistId,
                    filterState = filter,
                    offset = currentPage,
                )
            Logger.d("LocalPlaylistPagingSource", "load: $pairs")
            val songs =
                localDataSource
                    .getSongByListVideoIdFull(
                        pairs?.map { it.songId } ?: emptyList(),
                    )
            val idValue = songs.associateBy { it.videoId }
            val sorted =
                (pairs ?: mutableListOf<PairSongLocalPlaylist>()).mapNotNull {
                    idValue[it.songId]?.let { songEntity ->
                        Pair(songEntity, it)
                    }
                }
            Logger.d("LocalPlaylistPagingSource", "load: $songs")
            return LoadResult.Page(
                data = sorted,
                prevKey = if (currentPage == 0) null else currentPage - 1,
                nextKey = if (songs.isEmpty()) null else currentPage + 1,
            )
        } catch (e: Exception) {
            Logger.e("LocalPlaylistPagingSource", "load: ${e.printStackTrace()}")
            LoadResult.Error(e)
        }
    }
}

internal data class TimePageCursor(
    val timestampMs: Long,
    val id: Int,
)

internal class LocalPlaylistTimeBasedPagingSource(
    private val playlistId: Long,
    private val filter: FilterState,
    private val localDataSource: LocalDataSource,
) : PagingSource<TimePageCursor, Pair<SongEntity, PairSongLocalPlaylist>>() {
    private val invalidationJob =
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            if (invalid) {
                cancel()
                return@launch
            }
            localDataSource.observeTableInvalidations("song", "pair_song_local_playlist").collect {
                invalidate()
                cancel()
            }
        }

    init {
        registerInvalidatedCallback {
            invalidationJob.cancel()
        }
    }

    val converter = Converters()

    override fun getRefreshKey(state: PagingState<TimePageCursor, Pair<SongEntity, PairSongLocalPlaylist>>): TimePageCursor? =
        state.anchorPosition?.let { anchor ->
            state.closestItemToPosition(anchor)?.let { (_, pair) ->
                val ts = converter.dateToTimestamp(pair.inPlaylist) ?: return@let null
                TimePageCursor(timestampMs = ts, id = pair.id)
            }
        }

    override suspend fun load(params: LoadParams<TimePageCursor>): LoadResult<TimePageCursor, Pair<SongEntity, PairSongLocalPlaylist>> {
        return try {
            val currentCursor = params.key
            val newestAnchor =
                if (currentCursor == null && filter == FilterState.NewerFirst) {
                    localDataSource.getNewestPlaylistPairSong(playlistId = playlistId)
                } else {
                    null
                }
            val timestamp =
                when {
                    currentCursor != null -> converter.fromTimestamp(currentCursor.timestampMs)
                    filter == FilterState.NewerFirst -> newestAnchor?.inPlaylist
                    else -> converter.fromTimestamp(0L)
                } ?: return LoadResult.Page(data = emptyList(), prevKey = null, nextKey = null)
            val cutId =
                when {
                    currentCursor != null -> currentCursor.id
                    filter == FilterState.NewerFirst -> newestAnchor?.id ?: Int.MAX_VALUE
                    else -> Int.MIN_VALUE
                }
            val pairs =
                localDataSource
                    .getPlaylistPairSongByTime(
                        playlistId = playlistId,
                        filterState = filter,
                        localDateTime = timestamp,
                        cutId = cutId,
                    ).let {
                        if (newestAnchor != null) {
                            listOf(newestAnchor) + (it ?: emptyList())
                        } else {
                            it
                        }
                    }
            Logger.d("LocalPlaylistPagingSource", "load: $pairs")
            val songs =
                localDataSource
                    .getSongByListVideoIdFull(
                        pairs?.map { it.songId } ?: emptyList(),
                    )
            val idValue = songs.associateBy { it.videoId }
            val sorted =
                (pairs ?: mutableListOf<PairSongLocalPlaylist>()).mapNotNull {
                    idValue[it.songId]?.let { songEntity ->
                        Pair(songEntity, it)
                    }
                }
            Logger.d("LocalPlaylistPagingSource", "load: $songs")
            val nextKey =
                pairs?.lastOrNull()?.let { last ->
                    val ts = converter.dateToTimestamp(last.inPlaylist) ?: return@let null
                    TimePageCursor(timestampMs = ts, id = last.id)
                }
            return LoadResult.Page(
                data = sorted,
                prevKey = null,
                nextKey =
                    if (pairs.isNullOrEmpty() || nextKey == currentCursor) {
                        null
                    } else {
                        nextKey
                    },
            )
        } catch (e: Exception) {
            Logger.e("LocalPlaylistPagingSource", "load: ${e.printStackTrace()}")
            LoadResult.Error(e)
        }
    }
}