package com.streamify.brain.pillar1

import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.DeviceFormFactor
import com.streamify.brain.api.ExitReason
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.LinguisticDomain
import com.streamify.brain.api.LyricsAvailabilityStatus
import com.streamify.brain.api.LyricsInteractionFact
import com.streamify.brain.api.LyricsSemanticClass
import com.streamify.brain.api.PlaybackContextFact
import com.streamify.brain.api.QuarantineTier
import com.streamify.brain.api.RouteTransitionKind
import com.streamify.brain.api.ScriptFamily
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SkipSemanticClass
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.TrackLinguisticDescriptor
import com.streamify.brain.api.TrackSurfaceFacts
import com.streamify.brain.api.UserLinguisticProfile
import com.streamify.brain.api.UtilityScope
import com.streamify.brain.config.WeightPolicy
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Pillar1CoreTest {
    private val weights = WeightPolicy()

    @Test
    fun withinPersonBaselineTest() {
        var stateA = PersonalBaselineState()
        var stateB = PersonalBaselineState()

        // User A: ADHD/mobile browser (65% skip rate, ~9s skips)
        repeat(40) { i ->
            val skip = i % 20 < 13
            stateA = PersonalBaselineTracker.updateOnPlay(
                state = stateA,
                formFactor = DeviceFormFactor.PHONE,
                isQuarantined = false,
                isSkip = skip,
                playedMs = if (skip) 9_000L else 180_000L,
                durationMs = 200_000L,
                isOutroImpatience = false,
                isSocialOrOfflineSkip = false,
                lyricsDwellMs = null,
                isRepeat = false,
            )
        }
        // User B: Comfort anchor (12% skip rate, ~28s skips)
        repeat(40) { i ->
            val skip = i % 8 == 0
            stateB = PersonalBaselineTracker.updateOnPlay(
                state = stateB,
                formFactor = DeviceFormFactor.DESKTOP,
                isQuarantined = false,
                isSkip = skip,
                playedMs = if (skip) 28_000L else 200_000L,
                durationMs = 210_000L,
                isOutroImpatience = false,
                isSocialOrOfflineSkip = false,
                lyricsDwellMs = null,
                isRepeat = false,
            )
        }

        val snapA = PersonalBaselineTracker.snapshot(stateA, DeviceFormFactor.PHONE)
        val snapB = PersonalBaselineTracker.snapshot(stateB, DeviceFormFactor.DESKTOP)
        val probeSkip = Signal.Skipped(
            id = "s-probe",
            atEpochMs = 1_000_000L,
            localHourOfDay = 14,
            trackKey = TrackKey("t-probe"),
            playedMs = 12_000L,
            durationMs = 200_000L,
        )
        val resA = SignalDisambiguator.disambiguateSkip(
            signal = probeSkip,
            baseline = snapA,
            isCognitiveShieldActive = false,
            trackPriorAffinity = 0.0f,
            trackLifetimeCompletions = 0,
            isExplicitlySaved = false,
            recentBurstCount72h = 0,
            trackLinguistic = LinguisticDomainResolver.resolve(null, emptyList(), ArtistLanguageTable(), emptyList(), UserLinguisticProfile()),
            userLinguistic = UserLinguisticProfile(),
            acousticSpace = AcousticSpace.PRIVATE_BUBBLE,
            weights = weights,
        )
        val resB = SignalDisambiguator.disambiguateSkip(
            signal = probeSkip,
            baseline = snapB,
            isCognitiveShieldActive = false,
            trackPriorAffinity = 0.0f,
            trackLifetimeCompletions = 0,
            isExplicitlySaved = false,
            recentBurstCount72h = 0,
            trackLinguistic = LinguisticDomainResolver.resolve(null, emptyList(), ArtistLanguageTable(), emptyList(), UserLinguisticProfile()),
            userLinguistic = UserLinguisticProfile(),
            acousticSpace = AcousticSpace.PRIVATE_BUBBLE,
            weights = weights,
        )

        assertEquals(SkipSemanticClass.GENUINE_AVERSION, resA.skipClass)
        assertEquals(SkipSemanticClass.GENUINE_AVERSION, resB.skipClass)
        assertTrue(
            abs(resA.baseTasteDelta) <= 0.65f * abs(resB.baseTasteDelta),
            "Expected A (${resA.baseTasteDelta}) milder than 0.65 * B (${resB.baseTasteDelta})",
        )

        // Overnight sleep session of 50 quarantined zero-skip tracks leaves skipRate unchanged
        val beforeSkipRate = snapA.skipRate
        var afterSleep = stateA
        repeat(50) {
            afterSleep = PersonalBaselineTracker.updateOnPlay(
                state = afterSleep,
                formFactor = DeviceFormFactor.PHONE,
                isQuarantined = true,
                isSkip = false,
                playedMs = 180_000L,
                durationMs = 180_000L,
                isOutroImpatience = false,
                isSocialOrOfflineSkip = false,
                lyricsDwellMs = null,
                isRepeat = false,
            )
        }
        val afterSnap = PersonalBaselineTracker.snapshot(afterSleep, DeviceFormFactor.PHONE)
        assertTrue(abs(afterSnap.skipRate - beforeSkipRate) < 0.001f)
    }

    @Test
    fun socialMismatchSkipTest() {
        val snap = PersonalBaselineTracker.snapshot(PersonalBaselineState(), DeviceFormFactor.PHONE)
        val skip = Signal.Skipped(
            id = "s-social",
            atEpochMs = 2_000_000L,
            localHourOfDay = 9,
            trackKey = TrackKey("t-private-fav"),
            playedMs = 1_100L,
            durationMs = 190_000L,
            wasAutoResumedOnRouteConnect = true,
            playbackContext = PlaybackContextFact(
                formFactor = DeviceFormFactor.PHONE,
                acousticSpaceAtStart = AcousticSpace.PRIVATE_BUBBLE,
                acousticSpaceAtEnd = AcousticSpace.VEHICLE,
                routeTransitionKind = RouteTransitionKind.PRIVATE_TO_SHARED,
                msSinceLastRouteChange = 1_800L,
            ),
        )
        val res = SignalDisambiguator.disambiguateSkip(
            signal = skip,
            baseline = snap,
            isCognitiveShieldActive = false,
            trackPriorAffinity = 0.80f,
            trackLifetimeCompletions = 5,
            isExplicitlySaved = true,
            recentBurstCount72h = 0,
            trackLinguistic = LinguisticDomainResolver.resolve(null, emptyList(), ArtistLanguageTable(), emptyList(), UserLinguisticProfile()),
            userLinguistic = UserLinguisticProfile(),
            acousticSpace = AcousticSpace.VEHICLE,
            weights = weights,
        )
        assertEquals(SkipSemanticClass.SOCIAL_MISMATCH, res.skipClass)
        assertEquals(0.0f, res.baseTasteDelta)

        val blocklist = AcousticSpaceIsolator.recordSocialMismatch(emptyList(), "t-private-fav", AcousticSpace.VEHICLE, 2_000_000L)
        val contract = AcousticSpaceIsolator.buildReadContract(
            activeSpace = AcousticSpace.VEHICLE,
            activeUtilityScope = UtilityScope.NONE,
            blocklist = blocklist,
            privateTrackStats = emptyMap(),
            preferredVocalShield = false,
            shieldedDomains = emptySet(),
            activeLinguisticCoherence = null,
            nowEpochMs = 2_000_000L,
        )
        assertTrue("t-private-fav" in contract.blockedTrackIdsForSpace)
    }

    @Test
    fun vocalEntryShieldSkipTest() {
        val snap = PersonalBaselineTracker.snapshot(PersonalBaselineState(), DeviceFormFactor.DESKTOP)
        val userLang = LinguisticDomainResolver.seedFromLocales(UserLinguisticProfile(), listOf("en"))
        val sf = TrackSurfaceFacts(
            titleNormalized = "Morning Verse",
            catalogLanguageIso = "en",
            lyricsStatus = LyricsAvailabilityStatus.SYNCED_PRESENT,
            firstLyricCueMs = 14_000,
            lyricLineDensityPerMin = 12.0f,
        )
        val desc = LinguisticDomainResolver.resolve(sf, emptyList(), ArtistLanguageTable(), emptyList(), userLang)
        val skip = Signal.Skipped(
            id = "s-vocal",
            atEpochMs = 3_000_000L,
            localHourOfDay = 11,
            trackKey = TrackKey("t-en-vocal"),
            playedMs = 17_500L,
            durationMs = 200_000L,
            surfaceFacts = sf,
        )
        val res = SignalDisambiguator.disambiguateSkip(
            signal = skip,
            baseline = snap,
            isCognitiveShieldActive = true,
            trackPriorAffinity = 0.1f,
            trackLifetimeCompletions = 0,
            isExplicitlySaved = false,
            recentBurstCount72h = 0,
            trackLinguistic = desc,
            userLinguistic = userLang,
            acousticSpace = AcousticSpace.PRIVATE_BUBBLE,
            weights = weights,
        )
        assertEquals(SkipSemanticClass.VOCAL_ENTRY_SHIELD, res.skipClass)
        assertEquals(0.0f, res.baseTasteDelta)

        val updatedLang = LinguisticDomainResolver.updateProfile(
            profile = userLang,
            domain = desc.domain,
            lyricsClass = res.lyricsClass,
            skipClass = res.skipClass,
            isFocusCompleted = false,
            localHourOfDay = 11,
        )
        assertTrue(updatedLang.comprehensionOf(LinguisticDomain.EN) > userLang.comprehensionOf(LinguisticDomain.EN))
    }

    @Test
    fun wrongMomentAndOutroSkipTest() {
        val snap = PersonalBaselineTracker.snapshot(PersonalBaselineState(), DeviceFormFactor.PHONE)
        val lang = LinguisticDomainResolver.resolve(null, emptyList(), ArtistLanguageTable(), emptyList(), UserLinguisticProfile())
        val wrongMoment = Signal.Skipped(
            id = "s-wm",
            atEpochMs = 4_000_000L,
            localHourOfDay = 15,
            trackKey = TrackKey("t-fav"),
            playedMs = 4_000L,
            durationMs = 200_000L,
        )
        val wmRes = SignalDisambiguator.disambiguateSkip(
            signal = wrongMoment,
            baseline = snap,
            isCognitiveShieldActive = false,
            trackPriorAffinity = 0.75f,
            trackLifetimeCompletions = 8,
            isExplicitlySaved = true,
            recentBurstCount72h = 0,
            trackLinguistic = lang,
            userLinguistic = UserLinguisticProfile(),
            acousticSpace = AcousticSpace.PRIVATE_BUBBLE,
            weights = weights,
        )
        assertEquals(SkipSemanticClass.WRONG_MOMENT_FAVORITE, wmRes.skipClass)
        assertTrue(abs(wmRes.baseTasteDelta) <= 0.12f)

        val outro = Signal.Skipped(
            id = "s-outro",
            atEpochMs = 4_100_000L,
            localHourOfDay = 15,
            trackKey = TrackKey("t-outro"),
            playedMs = 198_000L,
            durationMs = 210_000L,
        )
        val outroRes = SignalDisambiguator.disambiguateSkip(
            signal = outro,
            baseline = snap,
            isCognitiveShieldActive = false,
            trackPriorAffinity = 0.2f,
            trackLifetimeCompletions = 0,
            isExplicitlySaved = false,
            recentBurstCount72h = 0,
            trackLinguistic = lang,
            userLinguistic = UserLinguisticProfile(),
            acousticSpace = AcousticSpace.PRIVATE_BUBBLE,
            weights = weights,
        )
        assertEquals(SkipSemanticClass.OUTRO_IMPATIENCE, outroRes.skipClass)
        assertTrue(outroRes.baseTasteDelta >= 0.70f)
    }

    @Test
    fun lyricsPolysemyTest() {
        val snap = PersonalBaselineTracker.snapshot(PersonalBaselineState(), DeviceFormFactor.PHONE)
        val userLang = LinguisticDomainResolver.seedFromLocales(UserLinguisticProfile(), listOf("en"))
        val jaSf = TrackSurfaceFacts(titleNormalized = "夜に駆ける", lyricsDominantScript = ScriptFamily.KANA_KANJI)
        val jaDesc = LinguisticDomainResolver.resolve(jaSf, emptyList(), ArtistLanguageTable(), emptyList(), userLang)

        val boredom = Signal.Played(
            id = "p-bore",
            atEpochMs = 5_000_000L,
            localHourOfDay = 12,
            trackKey = TrackKey("t-1"),
            playedMs = 180_000L,
            durationMs = 180_000L,
            lyricsInteraction = LyricsInteractionFact(openCount = 1, totalDwellMs = 4_000L, closedBeforeTrackEnd = true),
        )
        val boreRes = SignalDisambiguator.disambiguatePlay(
            boredom,
            snap,
            LinguisticDomainResolver.resolve(null, emptyList(), ArtistLanguageTable(), emptyList(), userLang),
            userLang,
            AcousticSpace.PRIVATE_BUBBLE,
            emptyList(),
            1L,
            weights,
        )
        assertEquals(LyricsSemanticClass.BOREDOM_GLANCE, boreRes.lyricsClass)
        assertEquals(0.0f, boreRes.lyricsBonus)

        val learning = Signal.Played(
            id = "p-learn",
            atEpochMs = 5_100_000L,
            localHourOfDay = 12,
            trackKey = TrackKey("t-ja"),
            playedMs = 180_000L,
            durationMs = 180_000L,
            lyricsInteraction = LyricsInteractionFact(
                openCount = 2,
                totalDwellMs = 38_000L,
                seekBackWhileOpenCount = 2,
                pauseWhileOpenCount = 1,
            ),
            surfaceFacts = jaSf,
        )
        val learnRes = SignalDisambiguator.disambiguatePlay(
            learning,
            snap,
            jaDesc,
            userLang,
            AcousticSpace.PRIVATE_BUBBLE,
            emptyList(),
            2L,
            weights,
        )
        assertEquals(LyricsSemanticClass.LANGUAGE_LEARNING, learnRes.lyricsClass)
        assertTrue(learnRes.lyricsBonus in 0.30f..0.40f)

        val deep = Signal.Played(
            id = "p-deep",
            atEpochMs = 5_200_000L,
            localHourOfDay = 22,
            trackKey = TrackKey("t-deep"),
            playedMs = 200_000L,
            durationMs = 200_000L,
            lyricsInteraction = LyricsInteractionFact(openCount = 1, totalDwellMs = 42_000L, scrollGestureCount = 3),
        )
        val deepRes = SignalDisambiguator.disambiguatePlay(
            deep,
            snap,
            LinguisticDomainResolver.resolve(null, emptyList(), ArtistLanguageTable(), emptyList(), userLang),
            userLang,
            AcousticSpace.PRIVATE_BUBBLE,
            emptyList(),
            3L,
            weights,
        )
        assertEquals(LyricsSemanticClass.DEEP_RESONANCE, deepRes.lyricsClass)
        assertTrue(deepRes.lyricsBonus >= 0.45f)
    }

    @Test
    fun scarrattSleepQuarantineTest() {
        val batch = (1..12).map { i ->
            StagedSessionTrack(
                envelopeSeq = i.toLong(),
                signal = Signal.Played(
                    id = "sleep-$i",
                    atEpochMs = 10_000_000L + i * 240_000L,
                    localHourOfDay = if (i <= 2) 23 else 0,
                    trackKey = TrackKey("pop-$i"),
                    playedMs = 220_000L,
                    durationMs = 220_000L,
                    initiationSource = if (i == 1) InitiationSource.SEARCH else InitiationSource.AUTOPLAY,
                    playbackContext = PlaybackContextFact(
                        acousticSpaceAtStart = AcousticSpace.PRIVATE_BUBBLE,
                        acousticSpaceAtEnd = AcousticSpace.PRIVATE_BUBBLE,
                        screenInteractiveAtEnd = false,
                        sleepTimerActive = i == 1,
                    ),
                ),
                acousticSpace = AcousticSpace.PRIVATE_BUBBLE,
                trackLinguistic = TrackLinguisticDescriptor(),
                lyricsClass = LyricsSemanticClass.NONE,
                isSkip = false,
                hasUiInteraction = false,
                playedMs = 220_000L,
            )
        }
        val decision = UtilityQuarantineClassifier.classify(batch, UserLinguisticProfile())
        assertEquals(UtilityScope.SLEEP, decision.utilityScope)
        assertEquals(QuarantineTier.HARD_QUARANTINE, decision.quarantineTier)

        val iso = AcousticSpaceIsolator.computeLeakageWeights(
            rawWeight = 1.5f,
            acousticSpace = AcousticSpace.PRIVATE_BUBBLE,
            utilityScope = decision.utilityScope,
            quarantineTier = decision.quarantineTier,
            eudaimonicImmunity = false,
            loopIndex = 0,
            isAlreadyInPrivateOrSaved = false,
        )
        assertEquals(0.0f, iso.privateLeisureWeight)
        assertTrue(iso.utilityScopeWeight > 0.0f)
        assertEquals(UtilityScope.SLEEP, iso.utilityTargetScope)
    }

    @Test
    fun eudaimonicVsFocusLoopTest() {
        val focusLoopBatch = (0 until 15).map { k ->
            StagedSessionTrack(
                envelopeSeq = k.toLong(),
                signal = Signal.Played(
                    id = "loop-$k",
                    atEpochMs = 20_000_000L + k * 180_000L,
                    localHourOfDay = 14,
                    trackKey = TrackKey("lofi-loop"),
                    playedMs = 180_000L,
                    durationMs = 180_000L,
                    consecutiveSameTrackLoopIndex = k,
                    surfaceFacts = TrackSurfaceFacts(
                        titleNormalized = "Rain Study Lofi",
                        lyricsStatus = LyricsAvailabilityStatus.INSTRUMENTAL_TAGGED,
                    ),
                ),
                acousticSpace = AcousticSpace.PRIVATE_BUBBLE,
                trackLinguistic = TrackLinguisticDescriptor(instrumentalProbability = 0.92f),
                lyricsClass = LyricsSemanticClass.NONE,
                isSkip = false,
                hasUiInteraction = false,
                playedMs = 180_000L,
            )
        }
        val focusDecision = UtilityQuarantineClassifier.classify(focusLoopBatch, UserLinguisticProfile())
        assertEquals(UtilityScope.FOCUS_WALLPAPER, focusDecision.utilityScope)
        assertFalse(focusDecision.trackImmunity[14L] == true)
        val loopIso = AcousticSpaceIsolator.computeLeakageWeights(
            rawWeight = 1.0f,
            acousticSpace = AcousticSpace.PRIVATE_BUBBLE,
            utilityScope = focusDecision.utilityScope,
            quarantineTier = focusDecision.quarantineTier,
            eudaimonicImmunity = false,
            loopIndex = 5,
            isAlreadyInPrivateOrSaved = false,
        )
        assertEquals(0.0f, loopIso.privateLeisureWeight)
        assertEquals(1.0f, loopIso.utilityScopeWeight)

        val eudaimonicTrack = StagedSessionTrack(
            envelopeSeq = 99L,
            signal = Signal.Played(
                id = "eud-1",
                atEpochMs = 25_000_000L,
                localHourOfDay = 21,
                trackKey = TrackKey("deep-song"),
                playedMs = 240_000L,
                durationMs = 240_000L,
                seekBackCount = 2,
                initiationSource = InitiationSource.SEARCH,
            ),
            acousticSpace = AcousticSpace.PRIVATE_BUBBLE,
            trackLinguistic = TrackLinguisticDescriptor(),
            lyricsClass = LyricsSemanticClass.DEEP_RESONANCE,
            isSkip = false,
            hasUiInteraction = true,
            playedMs = 240_000L,
            distinctPriorDaysOnPrivateBubble = 4,
        )
        assertTrue(UtilityQuarantineClassifier.hasEudaimonicImmunity(eudaimonicTrack))
    }

    @Test
    fun acousticSpaceFirewallTest() {
        val kidsBatch = (1..6).map { i ->
            StagedSessionTrack(
                envelopeSeq = i.toLong(),
                signal = Signal.Played(
                    id = "kids-$i",
                    atEpochMs = 30_000_000L + i * 120_000L,
                    localHourOfDay = 16,
                    trackKey = TrackKey("nursery-$i"),
                    playedMs = 120_000L,
                    durationMs = 120_000L,
                    surfaceFacts = TrackSurfaceFacts(playlistTitleHint = "Nursery Rhymes for Kids"),
                ),
                acousticSpace = AcousticSpace.SHARED_ROOM,
                trackLinguistic = TrackLinguisticDescriptor(),
                lyricsClass = LyricsSemanticClass.NONE,
                isSkip = false,
                hasUiInteraction = false,
                playedMs = 120_000L,
            )
        }
        val decision = UtilityQuarantineClassifier.classify(kidsBatch, UserLinguisticProfile())
        assertEquals(UtilityScope.HOUSEHOLD_SHARED, decision.utilityScope)
        assertEquals(QuarantineTier.HARD_QUARANTINE, decision.quarantineTier)

        val privateStats = mapOf(
            "nocturnal-1" to PrivateTrackStats(privateBubblePlays = 3, sharedCompletions = 0, nocturnalPlays = 3),
        )
        val contract = AcousticSpaceIsolator.buildReadContract(
            activeSpace = AcousticSpace.VEHICLE,
            activeUtilityScope = UtilityScope.NONE,
            blocklist = emptyList(),
            privateTrackStats = privateStats,
            preferredVocalShield = false,
            shieldedDomains = emptySet(),
            activeLinguisticCoherence = null,
            nowEpochMs = 31_000_000L,
        )
        assertTrue(contract.blockPrivateOnlyTracks)
        assertTrue("nocturnal-1" in contract.privateOnlyTrackIds)
    }

    @Test
    fun linguisticShieldAndCoherenceTest() {
        val userLang = LinguisticDomainResolver.seedFromLocales(UserLinguisticProfile(), listOf("en", "hi"))
        var table = ArtistLanguageTable()
        table = table.record("a-hi", LinguisticDomain.HI, 1L)
        table = table.record("a-hi", LinguisticDomain.HI, 2L)

        val devanagari = LinguisticDomainResolver.resolve(
            TrackSurfaceFacts(titleNormalized = "तुम ही हो"),
            listOf(ArtistId("a-hi")),
            table,
            emptyList(),
            userLang,
        )
        assertEquals(LinguisticDomain.HI, devanagari.domain)
        assertTrue(devanagari.estimatedVerbalLoad > 0.70f)

        val romanized = LinguisticDomainResolver.resolve(
            TrackSurfaceFacts(titleNormalized = "Tum Hi Ho"),
            listOf(ArtistId("a-hi")),
            table,
            emptyList(),
            userLang,
        )
        assertEquals(LinguisticDomain.HI, romanized.domain)

        val japanese = LinguisticDomainResolver.resolve(
            TrackSurfaceFacts(titleNormalized = "夜に駆ける", lyricsDominantScript = ScriptFamily.KANA_KANJI),
            emptyList(),
            table,
            emptyList(),
            userLang,
        )
        assertEquals(LinguisticDomain.JA, japanese.domain)
        assertTrue(japanese.estimatedVerbalLoad < 0.35f)

        val piano = LinguisticDomainResolver.resolve(
            TrackSurfaceFacts(
                titleNormalized = "Nocturne Op 9 Piano",
                lyricsStatus = LyricsAvailabilityStatus.INSTRUMENTAL_TAGGED,
            ),
            emptyList(),
            table,
            emptyList(),
            userLang,
        )
        assertEquals(LinguisticDomain.INSTRUMENTAL, piano.domain)
        assertTrue(piano.estimatedVerbalLoad < 0.12f)
    }
}
