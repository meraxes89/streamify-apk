package com.maxrave.domain.data.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.maxrave.domain.extension.now
import kotlinx.datetime.LocalDateTime

@Entity(
    tableName = "pair_song_local_playlist",
    indices = [
        Index(value = ["playlistId", "sortKey", "songId"]),
    ],
    foreignKeys = [
        ForeignKey(
            entity = LocalPlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = SongEntity::class,
            parentColumns = ["videoId"],
            childColumns = ["songId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class PairSongLocalPlaylist(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    @ColumnInfo(index = true) val playlistId: Long,
    @ColumnInfo(index = true) val songId: String,
    val position: Int = 0,
    val inPlaylist: LocalDateTime = now(),
    @ColumnInfo(defaultValue = "NULL") val sortKey: String? = null,
    @ColumnInfo(defaultValue = "NULL") val addedByUserId: String? = null,
    @ColumnInfo(defaultValue = "NULL") val entryEpoch: Long? = null,
    @ColumnInfo(defaultValue = "NULL") val modifiedHlc: Long? = null,
    @ColumnInfo(defaultValue = "NULL") val modifiedBy: String? = null,
)