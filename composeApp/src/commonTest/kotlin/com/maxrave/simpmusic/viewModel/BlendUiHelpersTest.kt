package com.maxrave.simpmusic.viewModel

import com.maxrave.simpmusic.utils.buildBlendInviteUrl
import com.maxrave.simpmusic.utils.buildPlaylistJoinUrl
import com.maxrave.simpmusic.utils.parsePlaylistJoinDeepLink
import com.streamify.blend.contract.BlendMemberStatV1
import com.streamify.blend.contract.BlendOverlayV1
import com.streamify.blend.contract.BlendPairwiseMatchV1
import com.streamify.blend.contract.BlendStoryPayloadV1
import com.streamify.sync.blend.BlendOverlayStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BlendUiHelpersTest {
    @Test
    fun `AddedByUi secondary constructor preserves Plane G single-editor semantics`() {
        val legacy = AddedByUi(userId = "u1", displayName = "Aarav Sharma", avatarUrl = "https://img/1")
        assertFalse(legacy.isBlendAttribution)
        assertEquals("u1", legacy.userId)
        assertEquals("Aarav Sharma", legacy.displayName)
        assertEquals("https://img/1", legacy.avatarUrl)
        assertEquals(1, legacy.contributors.size)
    }

    @Test
    fun `buildAddedByMap falls back to Room primary contributor when overlay is null`() {
        val directory =
            mapOf(
                "u1" to ContributorBadgeUi("u1", "Priya Nair", null),
                "u2" to ContributorBadgeUi("u2", "Arjun Mehta", null),
            )
        val result =
            PlaylistCollaborationViewModel.buildAddedByMap(
                trackPrimaryAdders = mapOf("vid_0000001" to "u1"),
                memberDirectory = directory,
                isBlend = true,
                overlay = null,
            )

        val badge = result.getValue("vid_0000001")
        assertTrue(badge.isBlendAttribution)
        assertEquals(listOf("u1"), badge.contributors.map { it.userId })
    }

    @Test
    fun `buildAddedByMap hydrates multi-contributor avatars from BlendOverlayV1`() {
        val directory =
            mapOf(
                "u1" to ContributorBadgeUi("u1", "Priya Nair", null),
                "u2" to ContributorBadgeUi("u2", "Arjun Mehta", null),
                "u3" to ContributorBadgeUi("u3", "Kabir Rao", null),
            )
        val overlay =
            BlendOverlayV1(
                epochSeedHex = "0123456789abcdef",
                computedBy = "client_b3",
                groupMatchPct = 82,
                pairwiseScores =
                    listOf(
                        BlendPairwiseMatchV1(
                            userA = "u1",
                            userB = "u2",
                            matchPct = 86,
                            sharedArtistNames = listOf("Seedhe Maut", "Pritam"),
                        ),
                    ),
                memberStats =
                    listOf(
                        BlendMemberStatV1("u1", 20),
                        BlendMemberStatV1("u2", 18),
                        BlendMemberStatV1("u3", 12),
                    ),
                story = BlendStoryPayloadV1(vibeArchetype = "BRIDGE_BUILDERS"),
                trackAttributions = mapOf("vid_0000001" to listOf("u2", "u1", "u3")),
            )

        val result =
            PlaylistCollaborationViewModel.buildAddedByMap(
                trackPrimaryAdders = mapOf("vid_0000001" to "u2"),
                memberDirectory = directory,
                isBlend = true,
                overlay = overlay,
            )

        val badge = result.getValue("vid_0000001")
        assertEquals(listOf("u2", "u1", "u3"), badge.contributors.map { it.userId })
        assertEquals("Arjun, Priya +1", PlaylistCollaborationViewModel.formatBlendBylineLabel(badge.contributors))

        val pairReverse = PlaylistCollaborationViewModel.findPairwiseMatch(overlay, "u2", "u1")
        assertNotNull(pairReverse)
        assertEquals(86, pairReverse.matchPct)
    }

    @Test
    fun `BlendOverlayStore optimistic hide and unhide updates hidden track flow`() =
        runTest {
            val store = BlendOverlayStore()
            store.hideTrackLocally("pl-1", "vid_0000001")
            assertEquals(setOf("vid_0000001"), store.observeHiddenTracks("pl-1").first())

            store.unhideTrackLocally("pl-1", "vid_0000001")
            assertEquals(emptySet(), store.observeHiddenTracks("pl-1").first())
        }

    @Test
    fun `parsePlaylistJoinDeepLink disambiguates Blend and Plane G invite links`() {
        val blendWeb = parsePlaylistJoinDeepLink("https://streamify.app/blend#t=AbCdEfGhIjKlMnOpQrStUvWxYz")
        assertNotNull(blendWeb)
        assertTrue(blendWeb.isBlendLink)
        assertEquals("AbCdEfGhIjKlMnOpQrStUvWxYz", blendWeb.rawToken)

        val blendCustom = parsePlaylistJoinDeepLink("streamify://blend#t=AbCdEfGhIjKlMnOpQrStUvWxYz")
        assertNotNull(blendCustom)
        assertTrue(blendCustom.isBlendLink)

        val collabLink =
            parsePlaylistJoinDeepLink("simpmusic://join/11111111-1111-1111-1111-111111111111#t=AbCdEfGhIjKlMnOpQrStUvWxYz")
        assertNotNull(collabLink)
        assertFalse(collabLink.isBlendLink)
        assertEquals("11111111-1111-1111-1111-111111111111", collabLink.playlistId)

        assertNull(parsePlaylistJoinDeepLink("https://streamify.app/blend?t=AbCdEfGhIjKlMnOpQrStUvWxYz"))
    }

    @Test
    fun `canonical builders round-trip and streamify query fallback works strictly for local IPC`() {
        val tok = "AbCdEfGhIjKlMnOpQrStUvWxYz"
        val host = com.maxrave.simpmusic.utils.LINK_HOST
        val blendUrl = buildBlendInviteUrl(tok)
        assertEquals("https://$host/blend#t=$tok", blendUrl)
        val parsedBlend = parsePlaylistJoinDeepLink(blendUrl)
        assertNotNull(parsedBlend)
        assertTrue(parsedBlend.isBlendLink)
        assertEquals(tok, parsedBlend.rawToken)

        val pid = "11111111-1111-1111-1111-111111111111"
        val joinUrl = buildPlaylistJoinUrl(pid, tok)
        assertEquals("https://$host/join/$pid#t=$tok", joinUrl)
        val parsedJoin = parsePlaylistJoinDeepLink(joinUrl)
        assertNotNull(parsedJoin)
        assertFalse(parsedJoin.isBlendLink)
        assertEquals(pid, parsedJoin.playlistId)
        assertEquals(tok, parsedJoin.rawToken)

        val ipcBlend = parsePlaylistJoinDeepLink("streamify://blend?t=$tok")
        assertNotNull(ipcBlend)
        assertTrue(ipcBlend.isBlendLink)
        assertEquals(tok, ipcBlend.rawToken)

        assertNull(parsePlaylistJoinDeepLink("https://$host/join/$pid?t=$tok"))
    }
}