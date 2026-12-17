package com.streamify.brain.pillar1

import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.LyricsSemanticClass
import com.streamify.brain.api.PlaybackOriginKind
import com.streamify.brain.api.QuarantineTier
import com.streamify.brain.api.Signal
import com.streamify.brain.api.TrackLinguisticDescriptor
import com.streamify.brain.api.TrackSurfaceFacts
import com.streamify.brain.api.UserLinguisticProfile
import com.streamify.brain.api.UtilityScope
import kotlin.math.max

data class StagedSessionTrack(
    val envelopeSeq: Long,
    val signal: Signal,
    val acousticSpace: AcousticSpace,
    val trackLinguistic: TrackLinguisticDescriptor,
    val lyricsClass: LyricsSemanticClass,
    val isSkip: Boolean,
    val hasUiInteraction: Boolean,
    val playedMs: Long,
    val distinctPriorDaysOnPrivateBubble: Int = 0,
)

data class SessionUtilityDecision(
    val utilityScope: UtilityScope,
    val quarantineTier: QuarantineTier,
    val pSleep: Float,
    val pFocus: Float,
    val pHousehold: Float,
    val trackImmunity: Map<Long, Boolean> = emptyMap(),
)

/**
 * Bounded session staging buffer (max 64 envelopes) enabling full session hindsight without
 * delaying canonical `SignalLogPort` persistence.
 */
class ActiveSessionStagingBuffer {
    private val staged = ArrayList<StagedSessionTrack>(MAX_STAGED)

    val size: Int get() = staged.size

    fun isEmpty(): Boolean = staged.isEmpty()

    fun add(entry: StagedSessionTrack): List<StagedSessionTrack> {
        val overflowFlush = if (staged.size >= MAX_STAGED) {
            val chunk = staged.toList()
            staged.clear()
            chunk
        } else {
            emptyList()
        }
        staged.add(entry)
        return overflowFlush
    }

    fun drain(): List<StagedSessionTrack> {
        if (staged.isEmpty()) return emptyList()
        val copy = staged.toList()
        staged.clear()
        return copy
    }

    fun snapshot(): List<StagedSessionTrack> = staged.toList()

    companion object {
        const val MAX_STAGED = 64
    }
}

object UtilityQuarantineClassifier {
    private val SLEEP_LEXICON = listOf(
        "sleep", "bedtime", "lullaby", "rain", "white noise", "brown noise",
        "pink noise", "insomnia", "deep rest", "asmr",
    )

    private val FOCUS_LEXICON = listOf(
        "study", "focus", "coding", "deep work", "lofi", "lo-fi", "ambient",
        "pomodoro", "reading", "concentration", "brown noise", "binaural",
    )

    private val HOUSEHOLD_KIDS_LEXICON = listOf(
        "nursery", "rhymes", "cocomelon", "lullaby", "kids", "toddler",
        "baby", "bedtime story", "cartoon", "peppa", "disney junior",
    )

    fun classify(
        batch: List<StagedSessionTrack>,
        userLinguistic: UserLinguisticProfile,
        privateBubbleKnownArtists: Set<String> = emptySet(),
    ): SessionUtilityDecision {
        if (batch.isEmpty()) {
            return SessionUtilityDecision(UtilityScope.NONE, QuarantineTier.NONE, 0f, 0f, 0f)
        }
        val isBlendSession = batch.any { item ->
            when (val sig = item.signal) {
                is Signal.Played -> sig.origin.kind == PlaybackOriginKind.BLEND
                is Signal.Skipped -> sig.origin.kind == PlaybackOriginKind.BLEND
                else -> false
            }
        }
        if (isBlendSession) {
            return SessionUtilityDecision(
                utilityScope = UtilityScope.SOCIAL_BLEND,
                quarantineTier = QuarantineTier.HARD_QUARANTINE,
                pSleep = 0f,
                pFocus = 0f,
                pHousehold = 0f,
                trackImmunity = batch.associate { it.envelopeSeq to false },
            )
        }

        val n = batch.size
        val totalDurationMs = batch.sumOf { max(0L, it.playedMs) }
        val rSkip = batch.count { it.isSkip }.toFloat() / n.toFloat()
        val rUi = batch.count { it.hasUiInteraction }.toFloat() / n.toFloat()

        // 1. Sleep Utility Score (pSleep)
        var pSleep = 0f
        val anySleepTimer = batch.any {
            val ctx = when (val s = it.signal) {
                is Signal.Played -> s.playbackContext
                is Signal.Skipped -> s.playbackContext
                else -> null
            }
            ctx?.sleepTimerActive == true
        }
        if (anySleepTimer) pSleep += 0.55f

        val sleepLexiconHit = batch.any { item ->
            val hint = surfaceFactsOf(item.signal)?.playlistTitleHint?.lowercase().orEmpty()
            val title = surfaceFactsOf(item.signal)?.titleNormalized?.lowercase().orEmpty()
            SLEEP_LEXICON.any { hint.contains(it) || title.contains(it) }
        }
        if (sleepLexiconHit) pSleep += 0.40f

        val nocturnalRatio = batch.count {
            it.signal.localHourOfDay in 22..23 || it.signal.localHourOfDay in 0..6
        }.toFloat() / n.toFloat()
        val screenOffOrUnknown = batch.all {
            val ctx = playbackContextOf(it.signal)
            ctx?.screenInteractiveAtEnd != true
        }
        if ((n >= 5 || totalDurationMs >= 35 * 60_000L) &&
            nocturnalRatio >= 0.70f &&
            rSkip <= 0.05f &&
            rUi <= 0.08f &&
            screenOffOrUnknown
        ) {
            pSleep += 0.45f
            if (n >= 5 && batch.all { playbackContextOf(it.signal)?.screenInteractiveAtEnd == false }) {
                pSleep += 0.25f
            }
        }
        pSleep = pSleep.coerceIn(0f, 1f)

        // 2. Focus Wallpaper Utility Score (pFocus)
        var pFocus = 0f
        val focusLexiconHit = batch.any { item ->
            val hint = surfaceFactsOf(item.signal)?.playlistTitleHint?.lowercase().orEmpty()
            val title = surfaceFactsOf(item.signal)?.titleNormalized?.lowercase().orEmpty()
            FOCUS_LEXICON.any { hint.contains(it) || title.contains(it) }
        }
        if (focusLexiconHit) pFocus += 0.45f

        val cognitiveShieldRatio = batch.count {
            it.trackLinguistic.instrumentalProbability >= 0.70f ||
                userLinguistic.comprehensionOf(it.trackLinguistic.domain) < 0.45f
        }.toFloat() / n.toFloat()
        val anyLyricsOpened = batch.any { lyricsOpenCountOf(it.signal) > 0 }
        if ((n >= 4 || totalDurationMs >= 25 * 60_000L) &&
            cognitiveShieldRatio >= 0.75f &&
            !anyLyricsOpened &&
            rUi <= 0.12f
        ) {
            pFocus += 0.35f
        }

        val maxLoopIndex = batch.maxOfOrNull { loopIndexOf(it.signal) } ?: 0
        val anySeekBack = batch.any { seekBackCountOf(it.signal) > 0 }
        val daytimeRatio = batch.count { it.signal.localHourOfDay in 8..20 }.toFloat() / n.toFloat()
        if (maxLoopIndex >= 4 && !anyLyricsOpened && !anySeekBack && daytimeRatio >= 0.6f) {
            pFocus += 0.35f
        }
        pFocus = pFocus.coerceIn(0f, 1f)

        // 3. Household Shared Utility Score (pHousehold)
        var pHousehold = 0f
        val sharedRoomRatio = batch.count { it.acousticSpace == AcousticSpace.SHARED_ROOM }.toFloat() / n.toFloat()
        if (sharedRoomRatio >= 0.60f) {
            val kidsHits = batch.count { item ->
                val sf = surfaceFactsOf(item.signal)
                val hay = listOfNotNull(sf?.playlistTitleHint, sf?.titleNormalized, sf?.albumNormalized)
                    .joinToString(" ").lowercase()
                HOUSEHOLD_KIDS_LEXICON.any { hay.contains(it) }
            }
            if (kidsHits.toFloat() / n.toFloat() >= 0.50f) {
                pHousehold += 0.70f
            }
            if (privateBubbleKnownArtists.isNotEmpty() && n >= 4) {
                val unknownArtistTracks = batch.count { item ->
                    val artists = artistIdsOf(item.signal)
                    artists.isNotEmpty() && artists.none { it in privateBubbleKnownArtists }
                }
                if (unknownArtistTracks.toFloat() / n.toFloat() >= 0.80f) {
                    pHousehold += 0.35f
                }
            }
        }
        pHousehold = pHousehold.coerceIn(0f, 1f)

        val (scope, tier) = when {
            pSleep >= 0.65f -> UtilityScope.SLEEP to QuarantineTier.HARD_QUARANTINE
            pHousehold >= 0.65f -> UtilityScope.HOUSEHOLD_SHARED to QuarantineTier.HARD_QUARANTINE
            pFocus >= 0.65f -> UtilityScope.FOCUS_WALLPAPER to QuarantineTier.SOFT_ATTENUATE
            // Passive daytime unattended background audio guard
            n >= 8 && rUi == 0f && screenOffOrUnknown &&
                batch.all { it.acousticSpace == AcousticSpace.SHARED_ROOM || it.acousticSpace == AcousticSpace.SEMI_PRIVATE } ->
                UtilityScope.NONE to QuarantineTier.SOFT_ATTENUATE
            else -> UtilityScope.NONE to QuarantineTier.NONE
        }

        val immunity = HashMap<Long, Boolean>(batch.size)
        for (item in batch) {
            immunity[item.envelopeSeq] = hasEudaimonicImmunity(item)
        }

        return SessionUtilityDecision(
            utilityScope = scope,
            quarantineTier = tier,
            pSleep = pSleep,
            pFocus = pFocus,
            pHousehold = pHousehold,
            trackImmunity = immunity,
        )
    }

    fun hasEudaimonicImmunity(item: StagedSessionTrack): Boolean {
        val s = item.signal
        val activeAgency = seekBackCountOf(s) >= 1 ||
            item.lyricsClass == LyricsSemanticClass.DEEP_RESONANCE ||
            (volumeDeltaOf(s) ?: 0f) >= 2.5f ||
            savedOrQueuedOf(s)
        if (activeAgency) return true

        val deliberate = initiationSourceOf(s) in setOf(
            InitiationSource.SEARCH,
            InitiationSource.LIBRARY,
            InitiationSource.QUEUE_MANUAL,
            InitiationSource.USER_TAP_SHELF,
        )
        return deliberate &&
            item.acousticSpace == AcousticSpace.PRIVATE_BUBBLE &&
            item.distinctPriorDaysOnPrivateBubble >= 3
    }

    fun sublinearLoopDampening(
        baseWeight: Float,
        loopIndex: Int,
    ): Float = baseWeight / (1.0f + 0.65f * max(0, loopIndex).toFloat())

    private fun surfaceFactsOf(signal: Signal): TrackSurfaceFacts? = when (signal) {
        is Signal.Played -> signal.surfaceFacts
        is Signal.Skipped -> signal.surfaceFacts
        else -> null
    }

    private fun playbackContextOf(signal: Signal) = when (signal) {
        is Signal.Played -> signal.playbackContext
        is Signal.Skipped -> signal.playbackContext
        else -> null
    }

    private fun lyricsOpenCountOf(signal: Signal): Int = when (signal) {
        is Signal.Played -> signal.lyricsInteraction?.openCount ?: 0
        is Signal.Skipped -> signal.lyricsInteraction?.openCount ?: 0
        else -> 0
    }

    private fun loopIndexOf(signal: Signal): Int = when (signal) {
        is Signal.Played -> signal.consecutiveSameTrackLoopIndex
        is Signal.Skipped -> signal.consecutiveSameTrackLoopIndex
        else -> 0
    }

    private fun seekBackCountOf(signal: Signal): Int = when (signal) {
        is Signal.Played -> signal.seekBackCount
        is Signal.Skipped -> signal.seekBackCount
        else -> 0
    }

    private fun volumeDeltaOf(signal: Signal): Float? = when (signal) {
        is Signal.Played -> signal.stableRouteVolumeDeltaDb
        is Signal.Skipped -> signal.stableRouteVolumeDeltaDb
        else -> null
    }

    private fun savedOrQueuedOf(signal: Signal): Boolean = when (signal) {
        is Signal.Played -> signal.savedOrQueued
        is Signal.Skipped -> signal.savedOrQueued
        else -> false
    }

    private fun initiationSourceOf(signal: Signal): InitiationSource = when (signal) {
        is Signal.Played -> signal.initiationSource
        is Signal.Skipped -> signal.initiationSource
        else -> InitiationSource.UNKNOWN
    }

    private fun artistIdsOf(signal: Signal): List<String> = when (signal) {
        is Signal.Played -> signal.artistIds.map { it.value }
        is Signal.Skipped -> signal.artistIds.map { it.value }
        else -> emptyList()
    }
}
