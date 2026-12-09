package com.maxrave.simpmusic.viewModel

import kotlin.random.Random

internal sealed interface ChipFeedRequest {
    data class Initial(val params: String) : ChipFeedRequest

    data class Continue(val params: String, val token: String) : ChipFeedRequest
}

/**
 * Metrolist-style chip-feed pager for unfiltered Home feeds.
 *
 * Once `FEmusic_home` exhausts its own `sectionListContinuation` chain, this pager cycles
 * through unused mood/activity `HOME_PARAMS_*` chips and their continuations so the feed
 * below `HomeBrain` remains deeply scrollable.
 */
internal class HomeChipFeedPager(
    private val chipPool: List<String> = DEFAULT_CHIP_POOL,
    private val random: Random = Random.Default,
) {
    private val usedChips = HashSet<String>()
    private val requestedChipTokens = HashSet<String>()

    var activeChipParam: String? = null
        private set
    var activeChipContinuation: String? = null
        private set

    fun reset() {
        usedChips.clear()
        requestedChipTokens.clear()
        activeChipParam = null
        activeChipContinuation = null
    }

    fun hasMore(isFiltered: Boolean): Boolean {
        if (isFiltered) return false
        val cont = activeChipContinuation
        if (!cont.isNullOrEmpty() && cont !in requestedChipTokens) {
            return true
        }
        return usedChips.size < chipPool.size
    }

    fun nextRequest(isFiltered: Boolean): ChipFeedRequest? {
        if (isFiltered) return null
        val cont = activeChipContinuation
        val currentParam = activeChipParam
        if (!cont.isNullOrEmpty() && currentParam != null && requestedChipTokens.add(cont)) {
            return ChipFeedRequest.Continue(params = currentParam, token = cont)
        }
        val remaining = chipPool.filter { it !in usedChips }
        if (remaining.isEmpty()) {
            activeChipParam = null
            activeChipContinuation = null
            return null
        }
        val nextParam = remaining[random.nextInt(remaining.size)]
        usedChips.add(nextParam)
        activeChipParam = nextParam
        activeChipContinuation = null
        return ChipFeedRequest.Initial(params = nextParam)
    }

    fun onPageLoaded(nextContinuation: String?) {
        activeChipContinuation =
            nextContinuation?.takeUnless { it.isEmpty() || it in requestedChipTokens }
    }

    fun onPageFailed() {
        activeChipContinuation = null
    }

    companion object {
        val DEFAULT_CHIP_POOL: List<String> =
            listOf(
                HomeViewModel.HOME_PARAMS_RELAX,
                HomeViewModel.HOME_PARAMS_SLEEP,
                HomeViewModel.HOME_PARAMS_ENERGIZE,
                HomeViewModel.HOME_PARAMS_SAD,
                HomeViewModel.HOME_PARAMS_ROMANCE,
                HomeViewModel.HOME_PARAMS_FEEL_GOOD,
                HomeViewModel.HOME_PARAMS_WORKOUT,
                HomeViewModel.HOME_PARAMS_PARTY,
                HomeViewModel.HOME_PARAMS_COMMUTE,
                HomeViewModel.HOME_PARAMS_FOCUS,
            )
    }
}
