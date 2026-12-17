package com.streamify.blend

import com.streamify.blend.contract.BlendAssemblyInput
import com.streamify.blend.contract.BlendAssemblyResult
import com.streamify.blend.contract.BlendImpressionEntry
import com.streamify.blend.contract.BlendMemberInput
import com.streamify.blend.contract.ExternalBridgeTrack
import com.streamify.blend.crypto.Sha256Pure
import com.streamify.blend.engine.BlendAssembler
import com.streamify.blend.engine.BlendBridgePlanner
import com.streamify.brain.api.CapsuleAcousticProfile
import com.streamify.brain.api.CapsuleArtistAffinity
import com.streamify.brain.api.CapsuleDiscoveryTrack
import com.streamify.brain.api.CapsuleFamiliarTrack
import com.streamify.brain.api.CapsuleGenreAffinity
import com.streamify.brain.api.TasteCapsuleV1
import com.streamify.brain.api.TrackSeedMeta
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BlendDeterminismTest {
    @Test
    fun sha256MatchesRfc6234GoldenVectors() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            Sha256Pure.digestHex(ByteArray(0)),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Sha256Pure.digestHex("abc".encodeToByteArray()),
        )
    }

    @Test
    fun assembleIsBitExactAndPermutationInvariant() {
        val alice = makeMember("user_a", prefix = "A", sharedCount = 6, artistPrefix = "ART_A")
        val bob = makeMember("user_b", prefix = "B", sharedCount = 6, artistPrefix = "ART_B")

        val input1 =
            BlendAssemblyInput(
                playlistId = "pl-123",
                memberSetHash = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                utcDateIso = "2026-12-17",
                members = listOf(alice, bob),
            )
        val input2 =
            BlendAssemblyInput(
                playlistId = "pl-123",
                memberSetHash = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                utcDateIso = "2026-12-17",
                members = listOf(bob, alice),
            )

        val res1 = assertIs<BlendAssemblyResult.Success>(BlendAssembler.assemble(input1))
        val res2 = assertIs<BlendAssemblyResult.Success>(BlendAssembler.assemble(input2))

        assertEquals(50, res1.slate.tracks.size)
        assertEquals(res1.slate.tracks.map { it.videoId }, res2.slate.tracks.map { it.videoId })
        assertEquals(res1.slate.overlay, res2.slate.overlay)
        assertEquals(res1.slate.matchPct, res2.slate.matchPct)
    }

    @Test
    fun fiveMemberQuotaFairnessAndArtistCapAreRespected() {
        val members =
            (1..5).map { idx ->
                makeMember("user_$idx", prefix = "U$idx", sharedCount = 2, artistPrefix = "ART_$idx")
            }
        val res =
            assertIs<BlendAssemblyResult.Success>(
                BlendAssembler.assemble(
                    BlendAssemblyInput(
                        playlistId = "pl-5",
                        memberSetHash = "abcdef",
                        utcDateIso = "2026-12-17",
                        members = members,
                    ),
                ),
            )

        assertEquals(50, res.slate.tracks.size)
        val countsByArtist =
            res.slate.tracks
                .groupingBy { it.meta.primaryArtistId ?: it.meta.artistName }
                .eachCount()
        assertTrue(countsByArtist.values.all { it <= 2 })
        for (stat in res.slate.overlay.memberStats) {
            assertTrue(stat.attributedTrackCount >= 8, "Expected fair share for ${stat.userId}, got ${stat.attributedTrackCount}")
        }
    }

    @Test
    fun coldStartCasesA_B_C_BehaveAsSpecified() {
        val alice = makeMember("user_a", prefix = "A", sharedCount = 2, artistPrefix = "ART_A")
        val bob = makeMember("user_b", prefix = "B", sharedCount = 2, artistPrefix = "ART_B")
        val cold = BlendMemberInput(userId = "user_c", displayName = "Charlie", capsule = null)

        // Case A: 2 active + 1 cold
        val caseA =
            assertIs<BlendAssemblyResult.Success>(
                BlendAssembler.assemble(
                    BlendAssemblyInput(
                        playlistId = "pl-a",
                        memberSetHash = "hash",
                        utcDateIso = "2026-12-17",
                        members = listOf(alice, bob, cold),
                    ),
                ),
            )
        val coldStat =
            caseA.slate.overlay.memberStats
                .first { it.userId == "user_c" }
        assertTrue(coldStat.isWarmingUp)
        assertTrue(
            caseA.slate.overlay.pairwiseScores
                .filter { it.userB == "user_c" }
                .all { it.matchPct == null },
        )

        // Case B: 1 active + 1 cold + external bridge tracks
        val bridge =
            (0 until 15).map { idx ->
                val vid = makeVideoId("X", idx)
                ExternalBridgeTrack(
                    videoId = vid,
                    seedOwnerUserId = "user_a",
                    meta =
                        TrackSeedMeta(
                            title = "Bridge $idx",
                            artistName = "Bridge Artist $idx",
                            primaryArtistId = "ART_BR_$idx",
                            durationSec = 200,
                        ),
                )
            }
        val caseB =
            assertIs<BlendAssemblyResult.Success>(
                BlendAssembler.assemble(
                    BlendAssemblyInput(
                        playlistId = "pl-b",
                        memberSetHash = "hash",
                        utcDateIso = "2026-12-17",
                        members = listOf(alice, cold),
                        externalBridgeCandidates = bridge,
                    ),
                ),
            )
        assertEquals(50, caseB.slate.tracks.size)
        assertEquals(50, caseB.slate.matchPct)
        assertTrue(caseB.slate.overlay.isProvisional)
        assertNull(
            caseB.slate.overlay.pairwiseScores
                .first()
                .matchPct,
        )

        // Case C: 0 active + no bridge -> InsufficientSignal
        val caseC =
            BlendAssembler.assemble(
                BlendAssemblyInput(
                    playlistId = "pl-c",
                    memberSetHash = "hash",
                    utcDateIso = "2026-12-17",
                    members = listOf(cold, BlendMemberInput(userId = "user_d", capsule = null)),
                ),
            )
        assertIs<BlendAssemblyResult.InsufficientSignal>(caseC)
    }

    @Test
    fun globalVetoesExcludeTracksAndArtists() {
        val alice = makeMember("user_a", prefix = "A", sharedCount = 2, artistPrefix = "ART_A")
        val bob = makeMember("user_b", prefix = "B", sharedCount = 2, artistPrefix = "ART_B")
        val vetoedVid = makeVideoId("S", 0)
        val res =
            assertIs<BlendAssemblyResult.Success>(
                BlendAssembler.assemble(
                    BlendAssemblyInput(
                        playlistId = "pl-veto",
                        memberSetHash = "hash",
                        utcDateIso = "2026-12-17",
                        members = listOf(alice, bob),
                        serverVetoedTrackIds = setOf(vetoedVid),
                    ),
                ),
            )
        assertTrue(res.slate.tracks.none { it.videoId == vetoedVid })
    }

    @Test
    fun impressionFatigueDemotesThreeDayStreakTracks() {
        val alice = makeMember("user_a", prefix = "A", sharedCount = 0, artistPrefix = "ART_A")
        val bob = makeMember("user_b", prefix = "B", sharedCount = 0, artistPrefix = "ART_B")
        val topAliceTrack =
            alice.capsule!!
                .familiarTracks
                .first()
                .videoId
        val freshRes =
            assertIs<BlendAssemblyResult.Success>(
                BlendAssembler.assemble(
                    BlendAssemblyInput(
                        playlistId = "pl-fat",
                        memberSetHash = "hash",
                        utcDateIso = "2026-12-17",
                        members = listOf(alice, bob),
                    ),
                ),
            )
        val fatiguedRes =
            assertIs<BlendAssemblyResult.Success>(
                BlendAssembler.assemble(
                    BlendAssemblyInput(
                        playlistId = "pl-fat",
                        memberSetHash = "hash",
                        utcDateIso = "2026-12-17",
                        members = listOf(alice, bob),
                        impressionHistory =
                            listOf(
                                BlendImpressionEntry(
                                    trackId = topAliceTrack,
                                    lastServedDateIso = "2026-12-16",
                                    serveStreak = 3,
                                ),
                            ),
                    ),
                ),
            )
        val freshPos = freshRes.slate.tracks.indexOfFirst { it.videoId == topAliceTrack }
        val fatiguedPos = fatiguedRes.slate.tracks.indexOfFirst { it.videoId == topAliceTrack }
        assertTrue(fatiguedPos == -1 || fatiguedPos > freshPos)
    }

    @Test
    fun bridgePlannerTriggersWhenOverlapBelowThreshold() {
        val alice = makeMember("user_a", prefix = "A", sharedCount = 0, artistPrefix = "ART_A")
        val bob = makeMember("user_b", prefix = "B", sharedCount = 0, artistPrefix = "ART_B")
        val queries = BlendBridgePlanner.plan(listOf(alice, bob))
        assertEquals(2, queries.size)
        assertTrue(queries.all { it.radioPlaylistId.startsWith("RDAMVM") && it.limit == 15 })
    }

    private fun makeMember(
        userId: String,
        prefix: String,
        sharedCount: Int,
        artistPrefix: String,
    ): BlendMemberInput {
        val catalog = LinkedHashMap<String, TrackSeedMeta>()
        val familiar = ArrayList<CapsuleFamiliarTrack>()
        val artists = ArrayList<CapsuleArtistAffinity>()

        for (i in 0 until sharedCount) {
            val vid = makeVideoId("S", i)
            val aid = "ART_SHARED_$i"
            catalog[vid] =
                TrackSeedMeta(
                    title = "Shared Track $i",
                    artistName = "Shared Artist $i",
                    primaryArtistId = aid,
                    durationSec = 210,
                    bpm = 110 + i * 2,
                    energy = 0.65f,
                )
            familiar.add(CapsuleFamiliarTrack(videoId = vid, normScore = 0.95 - i * 0.02, rawWeight = 10.0, fastShare = 0.4, isLiked = true))
            artists.add(CapsuleArtistAffinity(artistId = aid, name = "Shared Artist $i", normScore = 0.90))
        }

        for (i in 0 until 32) {
            val vid = makeVideoId(prefix, i)
            val aid = "${artistPrefix}_${i / 2}"
            catalog[vid] =
                TrackSeedMeta(
                    title = "$prefix Track $i",
                    artistName = "$prefix Artist ${i / 2}",
                    primaryArtistId = aid,
                    durationSec = 195 + i,
                    bpm = 96 + (i % 8) * 5,
                    energy = 0.45f + (i % 5) * 0.1f,
                )
            familiar.add(CapsuleFamiliarTrack(videoId = vid, normScore = 0.92 - i * 0.02, rawWeight = 8.0, fastShare = 0.2))
            if (i % 2 == 0) {
                artists.add(CapsuleArtistAffinity(artistId = aid, name = "$prefix Artist ${i / 2}", normScore = 0.85 - i * 0.015))
            }
        }

        val discovery =
            (0 until 10).map { i ->
                val vid = makeVideoId("D$prefix", i)
                catalog[vid] =
                    TrackSeedMeta(
                        title = "Discovery $prefix $i",
                        artistName = "Disc Artist $prefix $i",
                        primaryArtistId = "ART_D_${prefix}_$i",
                        durationSec = 205,
                    )
                CapsuleDiscoveryTrack(videoId = vid, bridgeScore = 0.80 - i * 0.03, primaryEdgeKind = "RDAMVM_HOP1")
            }

        return BlendMemberInput(
            userId = userId,
            displayName = userId,
            capsule =
                TasteCapsuleV1(
                    sourceCursor = 25L,
                    generatedAtEpochMs = 1_765_900_000_000L,
                    effectivePlayMass = 40.0,
                    memoryHorizonMix = 0.5,
                    traitVector = listOf(0.5f, 0.4f, 0.6f, 0.3f, 0.7f, 0.5f),
                    acousticProfile = CapsuleAcousticProfile(meanBpm = 114f, meanEnergy = 0.62f),
                    familiarTracks = familiar,
                    discoveryCandidates = discovery,
                    topArtists = artists,
                    topGenres =
                        listOf(
                            CapsuleGenreAffinity("indie", 0.8),
                            CapsuleGenreAffinity("pop", 0.6),
                        ),
                    trackCatalog = catalog,
                ),
        )
    }

    private fun makeVideoId(
        prefix: String,
        idx: Int,
    ): String {
        val raw = "${prefix}_$idx".padEnd(11, '0')
        return raw.take(11)
    }
}