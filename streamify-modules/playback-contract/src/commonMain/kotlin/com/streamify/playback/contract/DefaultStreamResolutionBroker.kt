package com.streamify.playback.contract

import kotlin.time.Clock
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
    /** Wall-clock ms supplier for lease-expiry filtering; monotonicity is the caller's concern. */
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    /** Bounds a hung refresh so it can never park a loader thread indefinitely. */
    private val refreshBudgetMs: Long = DEFAULT_REFRESH_BUDGET_MS,
    /** Telemetry for upgrade-candidate failures (silent by default — see emission contract). */
    private val onUpgradeFailure: (Throwable) -> Unit = {},
) : StreamResolutionBroker {
    init {
        require(initialBudgetMs > 0L) { "initialBudgetMs must be positive, got $initialBudgetMs" }
        require(upgradeBudgetMs > 0L) { "upgradeBudgetMs must be positive, got $upgradeBudgetMs" }
        require(refreshBudgetMs > 0L) { "refreshBudgetMs must be positive, got $refreshBudgetMs" }
    }

    override fun resolve(
        mediaId: String,
        epoch: EpochId,
        origin: ResolutionOrigin,
    ): Flow<StreamPlanEvent> =
        flow {
            // A blank id can never produce a lease (StreamLease init would throw
            // out of the flow): fail the collection terminally instead.
            if (mediaId.isBlank()) {
                notifyMiss(mediaId, origin, isTransient = false)
                emit(
                    StreamPlanEvent.ResolutionFailed(
                        epoch = epoch,
                        mediaId = mediaId,
                        reason = "blank mediaId",
                        isTransient = false,
                    ),
                )
                return@flow
            }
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
                    notifyMiss(mediaId, origin, isTransient = true)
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
                    notifyMiss(mediaId, origin, initial.isTransient)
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
                    val lease = initial.lease
                    when {
                        // Never relabel another track's lease as this track's: a
                        // foreign win reads as a (transient) miss, not a stamp-over.
                        lease.mediaId != mediaId -> {
                            notifyMiss(mediaId, origin, isTransient = true)
                            emit(
                                StreamPlanEvent.ResolutionFailed(
                                    epoch = epoch,
                                    mediaId = mediaId,
                                    reason = "foreign lease for ${lease.mediaId}",
                                    isTransient = true,
                                ),
                            )
                        }
                        lease.isExpiredAt(nowMs()) -> {
                            notifyMiss(mediaId, origin, isTransient = true)
                            emit(
                                StreamPlanEvent.ResolutionFailed(
                                    epoch = epoch,
                                    mediaId = mediaId,
                                    reason = "initial lease already expired",
                                    isTransient = true,
                                ),
                            )
                        }
                        else -> {
                            emit(StreamPlanEvent.InitialLease(lease.stamped(epoch, mediaId)))
                            val upgrade =
                                try {
                                    withTimeoutOrNull(upgradeBudgetMs) { source.upgradeCandidate(mediaId, origin) }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    onUpgradeFailure(e)
                                    null
                                }
                            if (upgrade is StreamCandidateOutcome.Won &&
                                upgrade.lease.mediaId == mediaId &&
                                !upgrade.lease.isExpiredAt(nowMs()) &&
                                isUpgradeCandidate(upgrade.lease, lease)
                            ) {
                                emit(StreamPlanEvent.UpgradeCandidateLease(upgrade.lease.stamped(epoch, mediaId)))
                            }
                        }
                    }
                }
            }
        }

    /** Miss-policy notification must never lose the terminal event itself. */
    private fun notifyMiss(
        mediaId: String,
        origin: ResolutionOrigin,
        isTransient: Boolean,
    ) {
        try {
            missPolicy.onResolutionMiss(mediaId, origin, isTransient)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The ResolutionFailed emission below is the contract; a throwing
            // policy (e.g. its own IO) must not replace it with an exception.
        }
    }

    private fun StreamLease.isExpiredAt(nowMs: Long): Boolean =
        expiresAtMs != null && expiresAtMs <= nowMs

    override suspend fun refreshExpiredUrl(
        contentKey: ContentKey,
        failedUri: String,
    ): Result<String> {
        val fresh =
            try {
                withTimeoutOrNull(refreshBudgetMs) { source.refreshExpiredUrl(contentKey, failedUri) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return Result.failure(e)
            }
        return when {
            fresh.isNullOrBlank() -> Result.failure(
                IllegalStateException("No same-rendition refresh available for ${contentKey.cacheKey}"),
            )
            // The identical dead URL is not a refresh: serving it again would
            // loop the loader between the same 403 forever.
            fresh == failedUri -> Result.failure(
                IllegalStateException("Refresh returned the failed URI for ${contentKey.cacheKey}"),
            )
            else -> Result.success(fresh)
        }
    }

    /**
     * True when [upgrade] is a genuine upgrade over [initial]: a different key
     * that is never worse. An upgrade whose bitrate is unknown is NOT an
     * upgrade over a known initial bitrate (the sole JioSaavn impl reports
     * `bitrateBps = null`, which previously upgraded blind over a known 256k);
     * when both are unknown the keys alone decide, and a known upgrade bitrate
     * over an unknown initial counts as an upgrade.
     */
    private fun isUpgradeCandidate(
        upgrade: StreamLease,
        initial: StreamLease,
    ): Boolean {
        if (upgrade.contentKey == initial.contentKey) return false
        val initialBitrate = initial.format.bitrateBps
        val upgradeBitrate = upgrade.format.bitrateBps
        return when {
            initialBitrate != null && upgradeBitrate != null -> upgradeBitrate > initialBitrate
            upgradeBitrate == null && initialBitrate != null -> false
            else -> true
        }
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

        /**
         * Bound for a same-key refresh (a full re-resolve under the hood):
         * generous against the initial/upgrade grace budgets, finite so a hung
         * source can never park a loader thread indefinitely.
         */
        const val DEFAULT_REFRESH_BUDGET_MS: Long = 10_000L
    }
}
