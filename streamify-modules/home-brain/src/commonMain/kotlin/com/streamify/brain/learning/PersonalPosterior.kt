package com.streamify.brain.learning

import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.prior.PublicPriorAsset

/**
 * Computes single-user Empirical Bayes affinity posteriors for a candidate track,
 * shrinking sparse track evidence toward artist/genre posteriors and [PublicPriorAsset].
 */
internal object PersonalPosterior {
    fun evaluateCandidateAffinity(
        candidate: CandidateItem,
        taste: TasteSnapshot,
        config: HomeBrainConfig,
        priorAsset: PublicPriorAsset? = null,
    ): Double {
        val adaptation = config.adaptation
        val artistRaw =
            candidate.artistIds
                .maxOfOrNull { (taste.artistScores[it] ?: 0.0).coerceAtLeast(0.0) }
                ?: 0.0
        val artistPrior = resolveArtistPrior(candidate, priorAsset)
        val artistPosterior =
            EmpiricalBayes.posteriorMean(
                weightedRewardSum = artistRaw,
                totalWeight = artistRaw,
                prior = artistPrior,
                kappa = adaptation.ebArtistKappa,
            )

        val genreRaw =
            candidate.genres.maxOfOrNull {
                val g = GenreId(it.value.trim().lowercase())
                (taste.genreScores[g] ?: 0.0).coerceAtLeast(0.0)
            } ?: 0.0
        val genrePosterior =
            EmpiricalBayes.posteriorMean(
                weightedRewardSum = genreRaw,
                totalWeight = genreRaw,
                prior = EmpiricalBayes.NEUTRAL_PRIOR,
                kappa = adaptation.ebGenreKappa,
            )

        val trackPrior = (0.65 * artistPosterior + 0.35 * genrePosterior).coerceIn(0.0, 1.0)
        val trackRaw = (taste.trackScores[candidate.trackKey] ?: 0.0).coerceAtLeast(0.0)
        val trackPosterior =
            EmpiricalBayes.posteriorMean(
                weightedRewardSum = trackRaw,
                totalWeight = trackRaw,
                prior = trackPrior,
                kappa = adaptation.ebTrackKappa,
            )

        val r = config.ranking
        val weightSum =
            (r.affinityTrackShare + r.affinityArtistShare + r.affinityGenreShare)
                .coerceAtLeast(1e-6)
        return (
            (
                trackPosterior * r.affinityTrackShare +
                    artistPosterior * r.affinityArtistShare +
                    genrePosterior * r.affinityGenreShare
            ) / weightSum
        ).coerceIn(0.0, 1.0)
    }

    private fun resolveArtistPrior(
        candidate: CandidateItem,
        priorAsset: PublicPriorAsset?,
    ): Double {
        if (priorAsset == null) return EmpiricalBayes.NEUTRAL_PRIOR
        for (name in candidate.artistNames) {
            val hit = priorAsset.lookupArtist(name.trim().lowercase()) ?: continue
            if (hit.isHighConfidence) return 0.60
        }
        return EmpiricalBayes.NEUTRAL_PRIOR
    }
}