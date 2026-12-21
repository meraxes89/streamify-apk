package com.maxrave.simpmusic.ui.component

import com.maxrave.domain.data.model.playlist.PlaylistArtworkProjection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class PlaylistArtworkLayoutTest {
    @Test
    fun fallbackTrackIdsUseMqDefaultInsteadOfLetterboxedHqDefault() {
        val layout = resolvePlaylistArtLayout(
            customThumbnail = null,
            trackIds = listOf("CKamNm4y3OU"),
            resolvedThumbnails = emptyList(),
        )
        val single = assertIs<PlaylistArtLayout.Single>(layout)
        assertEquals("https://i.ytimg.com/vi/CKamNm4y3OU/mqdefault.jpg", single.url)
    }

    @Test
    fun customAndResolvedThumbnailsNormalizeHqDefaultAndPreserveSquareArt() {
        val custom = resolvePlaylistArtLayout(
            customThumbnail = "http://i.ytimg.com/vi/abc12345678/hqdefault.jpg?sqp=-oaymw",
            trackIds = null,
        )
        val single = assertIs<PlaylistArtLayout.Single>(custom)
        assertEquals("https://i.ytimg.com/vi/abc12345678/mqdefault.jpg", single.url)

        val quad = resolvePlaylistArtLayout(
            customThumbnail = null,
            trackIds = null,
            resolvedThumbnails = listOf(
                "https://yt3.googleusercontent.com/a=w544-h544-l90-rj",
                "http://i.ytimg.com/vi/id2/hqdefault.jpg",
                "https://yt3.googleusercontent.com/c=w544-h544-l90-rj",
                "https://yt3.googleusercontent.com/d=w544-h544-l90-rj",
            ),
        )
        val quadLayout = assertIs<PlaylistArtLayout.Quad>(quad)
        assertEquals("https://i.ytimg.com/vi/id2/mqdefault.jpg", quadLayout.urls[1])
    }

    @Test
    fun resolvePlaylistArtLayoutEarlyExitsAtFourDistinctUrls() {
        val largeTrackList = buildList {
            add("id1")
            add("id1") // duplicate
            add("")
            add("id2")
            add("id3")
            add("id4")
            repeat(500) { add("extra_$it") }
        }
        val layout = resolvePlaylistArtLayout(
            customThumbnail = null,
            trackIds = largeTrackList,
            resolvedThumbnails = null,
        )
        val quad = assertIs<PlaylistArtLayout.Quad>(layout)
        assertEquals(
            listOf(
                "https://i.ytimg.com/vi/id1/mqdefault.jpg",
                "https://i.ytimg.com/vi/id2/mqdefault.jpg",
                "https://i.ytimg.com/vi/id3/mqdefault.jpg",
                "https://i.ytimg.com/vi/id4/mqdefault.jpg",
            ),
            quad.urls,
        )
    }

    @Test
    fun customCoverTakesPrecedenceOverResolvedThumbnails() {
        val spec =
            PlaylistArtworkProjection(
                customThumbnail = "https://custom.example/cover.jpg",
                resolvedThumbnails =
                    listOf(
                        "https://img.example/1.jpg",
                        "https://img.example/2.jpg",
                        "https://img.example/3.jpg",
                        "https://img.example/4.jpg",
                    ),
            ).toArtSpec()

        val layout =
            resolvePlaylistArtLayout(
                customThumbnail = spec.customThumbnail,
                trackIds = null,
                resolvedThumbnails = spec.resolvedThumbnails,
            )

        val single = assertIs<PlaylistArtLayout.Single>(layout)
        assertEquals("https://custom.example/cover.jpg", single.url)
    }
}