package com.maxrave.media3.di

import com.maxrave.domain.repository.ActiveAudioSource
import com.maxrave.domain.repository.ActivePlaybackQuality
import com.maxrave.domain.repository.QualityUpgradePhase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Process-wide holder for the single badge authority (ADR-028): the quality
 * of the audio actually playing, written by the two components that know —
 * the resolver (direct Saavn serves, detached-launch RESOLVING) and the
 * adapter (initial provenance at READY, PREPARING_SWAP, LIVE_UPGRADED, and
 * honest IDLE fallbacks). The adapter stamps its monotonic playback epoch
 * here on every new instance; resolver writes adopt that epoch so a stale
 * write from a previous instance can never resurrect over a newer one
 * ([publish] drops qualities whose epoch is behind the adapter's).
 *
 * One holder per process mirrors the single adapter instance the app runs;
 * the flow is the exact object `CrossfadeExoPlayerAdapter.activePlaybackQuality`
 * exposes through `MediaPlayerInterface`.
 */
internal object ActivePlaybackQualityState {
    private val _flow = MutableStateFlow<ActivePlaybackQuality?>(null)

    val flow: StateFlow<ActivePlaybackQuality?> = _flow.asStateFlow()

    @Volatile
    var adapterEpoch: Long = 0L
        private set

    fun setAdapterEpoch(epoch: Long) {
        adapterEpoch = epoch
    }

    /**
     * Publishes [quality]; writes behind the adapter's current epoch are
     * dropped (ADR-029 review — the floor is [adapterEpoch] itself, so it
     * survives [clear] and a delayed write can never resurrect a superseded
     * instance over the new one).
     */
    fun publish(quality: ActivePlaybackQuality) {
        _flow.update { current ->
            if (quality.playbackEpoch < adapterEpoch) {
                current
            } else {
                quality
            }
        }
    }

    /**
     * Resolver-side publish at the adapter's current epoch, atomically
     * guarded (ADR-030 review — check-then-act across resolver IO threads
     * and the Main adapter could resurrect a stale-checked write):
     * dropped when a *different* track already owns this epoch's badge
     * (precache chunk-0 writes must never overwrite the playing track),
     * never downgrades LIVE_UPGRADED/PREPARING_SWAP to IDLE for the same
     * track+epoch, and never replaces a verified bitrate with null.
     * Resolver publishes carry no decoder-verified bitrate (null) — the
     * adapter's READY/promotion reads fill it (ADR-028's whole point).
     */
    fun publishFromResolver(
        mediaId: String,
        source: ActiveAudioSource,
        phase: QualityUpgradePhase,
        verifiedBitrateBps: Int?,
    ) {
        _flow.update { current ->
            when {
                current != null && current.mediaId != mediaId && current.playbackEpoch == adapterEpoch ->
                    current
                current != null &&
                    current.mediaId == mediaId &&
                    current.playbackEpoch == adapterEpoch &&
                    phase == QualityUpgradePhase.IDLE &&
                    (
                        current.phase == QualityUpgradePhase.LIVE_UPGRADED ||
                            current.phase == QualityUpgradePhase.PREPARING_SWAP
                        ) ->
                    current
                else ->
                    ActivePlaybackQuality(
                        playbackEpoch = adapterEpoch,
                        mediaId = mediaId,
                        source = source,
                        phase = phase,
                        verifiedBitrateBps =
                            verifiedBitrateBps
                                ?: current
                                    ?.takeIf { it.mediaId == mediaId && it.playbackEpoch == adapterEpoch }
                                    ?.verifiedBitrateBps,
                    )
            }
        }
    }

    /**
     * Updates source/bitrate in place (phase preserved) when [mediaId] is the
     * track the holder currently describes for the adapter's epoch — used by
     * the adapter's STATE_READY provenance read so it cannot clobber a
     * RESOLVING/PREPARING phase the resolver or a swap already published.
     * Atomic (ADR-030 review): the guard and the copy land in one update.
     */
    fun updateProvenance(
        mediaId: String,
        source: ActiveAudioSource,
        verifiedBitrateBps: Int?,
    ) {
        _flow.update { current ->
            if (current == null || current.mediaId != mediaId || current.playbackEpoch != adapterEpoch) {
                current
            } else {
                current.copy(
                    source = source,
                    verifiedBitrateBps = verifiedBitrateBps ?: current.verifiedBitrateBps,
                )
            }
        }
    }

    fun clear() {
        _flow.value = null
    }
}
