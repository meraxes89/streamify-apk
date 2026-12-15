package com.streamify.playback.contract

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Reference [StreamResolutionBroker] engine (S12 Phase 1A, RFC-009/ADR-034):
 * ahead-of-time, two-phase stream resolution over an injected
 * [StreamResolutionSource], with no repository, cache or platform types.
 *
 * Emission contract per `resolve(mediaId, epoch, origin)` collection:
 * 1. [StreamPlanEvent.InitialLease] is emitted as soon as the source produces
 *    a warm hit or bounded-grace winner (within [initialBudgetMs]); the
 *    lease is re-stamped with the requested [EpochId] and `mediaId`.
 * 2. At most one [StreamPlanEvent.UpgradeCandidateLease] may follow when the
 *    async candidate is a genuine upgrade — a different [ContentKey] with a
 *    strictly higher bitrate whenever both are known. Same-key or lower
 *    quality outcomes are filtered, and a failed upgrade after a successful
 *    initial lease is NOT a resolution failure (the stream keeps playing).
 * 3. Otherwise exactly one [StreamPlanEvent.ResolutionFailed] terminal for
 *    the collection: terminal misses pass the source's classification
 *    through, while source exceptions and initial-budget expiry are
 *    transient. Every failure is routed to [missPolicy] with the original
 *    [ResolutionOrigin] so persistent stamps stay a foreground-only concern.
 *
 * `refreshExpiredUrl` delegates to the source verbatim — the exact
 * [ContentKey] and failed URI — and fails (rather than substituting) when no
 * same-key refresh exists, so a caller can never mistake a provider flip for
 * a refresh.
 *
 * The flow is cold: each collection re-resolves. Phase 1B's FSM collects once
 * per `(epoch, mediaId)`; multi-collector sharing is a consumer decision.
 */
class DefaultStreamResolutionBroker(
    private val source: StreamResolutionSource,
    private val initialBudgetMs: Long = DEFAULT_INITIAL_BUDGET_MS,
    private val upgradeBudgetMs: Long = DEFAULT_UPGRADE_BUDGET_MS,
    private val missPolicy: ResolutionMissPolicy = ResolutionMissPolicy { _, _, _ -> },
) : StreamResolutionBroker {
    init {
        require(initialBudgetMs > 0L) { "initialBudgetMs must be positive, got $initialBudgetMs" }
        require(upgradeBudgetMs > 0L) { "upgradeBudgetMs must be positive, got $upgradeBudgetMs" }
    }

    override fun resolve(
        mediaId: String,
        epoch: EpochId,
        origin: ResolutionOrigin,
    ): Flow<StreamPlanEvent> =
        flow {
            val initial =
                try {
                    withTimeoutOrNull(initialBudgetMs) { source.initialLease(mediaId, origin) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    StreamCandidateOutcome.Missed(
                        reason = "initial lease failed: ${e.message ?: e::class.simpleName}",
                        isTransient = true,
                    )
                }
            when (initial) {
                null -> {
                    // Budget expiry while the source is still racing: retryable.
                    missPolicy.onResolutionMiss(mediaId, origin, isTransient = true)
                    emit(
                        StreamPlanEvent.ResolutionFailed(
                            epoch = epoch,
                            mediaId = mediaId,
                            reason = "initial lease budget (${initialBudgetMs}ms) expired",
                            isTransient = true,
                        ),
                    )
                }
                is StreamCandidateOutcome.Missed -> {
                    missPolicy.onResolutionMiss(mediaId, origin, initial.isTransient)
                    emit(
                        StreamPlanEvent.ResolutionFailed(
                            epoch = epoch,
                            mediaId = mediaId,
                            reason = initial.reason,
                            isTransient = initial.isTransient,
                        ),
                    )
                }
                is StreamCandidateOutcome.Won -> {
                    emit(StreamPlanEvent.InitialLease(initial.lease.stamped(epoch, mediaId)))
                    val upgrade =
                        try {
                            withTimeoutOrNull(upgradeBudgetMs) { source.upgradeCandidate(mediaId, origin) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null
                        }
                    if (upgrade is StreamCandidateOutcome.Won && isUpgradeCandidate(upgrade.lease, initial.lease)) {
                        emit(StreamPlanEvent.UpgradeCandidateLease(upgrade.lease.stamped(epoch, mediaId)))
                    }
                }
            }
        }

    override suspend fun refreshExpiredUrl(
        contentKey: ContentKey,
        failedUri: String,
    ): Result<String> {
        val fresh =
            try {
                source.refreshExpiredUrl(contentKey, failedUri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return Result.failure(e)
            }
        return if (fresh.isNullOrBlank()) {
            Result.failure(
                IllegalStateException("No same-rendition refresh available for ${contentKey.cacheKey}"),
            )
        } else {
            Result.success(fresh)
        }
    }

    /** True when [upgrade] is a genuine upgrade over [initial]: a different key that is never worse. */
    private fun isUpgradeCandidate(
        upgrade: StreamLease,
        initial: StreamLease,
    ): Boolean {
        if (upgrade.contentKey == initial.contentKey) return false
        val initialBitrate = initial.format.bitrateBps
        val upgradeBitrate = upgrade.format.bitrateBps
        if (initialBitrate != null && upgradeBitrate != null && upgradeBitrate <= initialBitrate) return false
        return true
    }

    private fun StreamLease.stamped(
        epoch: EpochId,
        mediaId: String,
    ): StreamLease = copy(epoch = epoch, mediaId = mediaId)

    companion object {
        /**
         * Bounded grace for the initial lease, matching the repository's
         * first-past-the-post grace (`SaavnUpgradeBudgets.GRACE_MS`, #575).
         */
        const val DEFAULT_INITIAL_BUDGET_MS: Long = 400L

        /**
         * Full budget for the async upgrade candidate, matching the detached
         * settlement cap (`SaavnUpgradeBudgets.FULL_MS`).
         */
        const val DEFAULT_UPGRADE_BUDGET_MS: Long = 2_500L
    }
}
