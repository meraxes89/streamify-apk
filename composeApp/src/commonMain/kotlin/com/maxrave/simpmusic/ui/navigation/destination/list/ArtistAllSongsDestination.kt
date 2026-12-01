package com.maxrave.simpmusic.ui.navigation.destination.list

import kotlinx.serialization.Serializable

@Serializable
data class ArtistAllSongsDestination(
    val channelId: String,
    val artistName: String = "",
)
