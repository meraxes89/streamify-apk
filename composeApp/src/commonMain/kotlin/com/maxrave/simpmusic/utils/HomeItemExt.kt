package com.maxrave.simpmusic.utils

import com.maxrave.domain.data.model.home.HomeItem
import com.streamify.brain.api.HomeShelf

/**
 * Quick Picks artist trimming (#597): drops the final artist credit (featuring tail) from every
 * content entry and null entries, exactly as the former inline composition transform in
 * `HomeScreen` did. Pure — callers `remember` the result per shelf item.
 */
fun HomeItem.withQuickPicksArtistsTrimmed(): HomeItem =
    copy(
        contents =
            contents.mapNotNull { ct ->
                ct?.copy(
                    artists =
                        ct.artists?.let { art ->
                            if (art.size > 1) art.dropLast(1) else art
                        },
                )
            },
    )

fun HomeItem.isExactQuickPicksShelf(quickPicksTitle: String? = null): Boolean =
    (quickPicksTitle != null && title.equals(quickPicksTitle, ignoreCase = true)) ||
        title.equals("Quick picks", ignoreCase = true)

fun HomeItem.isQuickPicksShelf(quickPicksTitle: String? = null): Boolean =
    itemsPerColumn == 4 || isExactQuickPicksShelf(quickPicksTitle)

fun List<HomeItem>.pinQuickPicksToTop(quickPicksTitle: String? = null): List<HomeItem> {
    val qpIndex = indexOfFirst { it.isExactQuickPicksShelf(quickPicksTitle) }
    return if (qpIndex > 0) {
        val list = toMutableList()
        val qp = list.removeAt(qpIndex)
        list.add(0, qp)
        list
    } else {
        this
    }
}

/**
 * Filters [HomeItem] shelves rendered below `HomeBrain` in the hybrid Home feed so
 * Quick Picks and any shelf already rendered by [brainShelves] are not duplicated.
 */
fun List<HomeItem>.filterForHybridBelowBrain(
    brainShelves: List<HomeShelf>,
    quickPicksTitle: String? = null,
): List<HomeItem> {
    if (brainShelves.isEmpty()) return this
    val hasBrainQuickPicks = brainShelves.any { it is HomeShelf.QuickPicksShelf }
    val brainTitles = brainShelves.mapNotNullTo(HashSet()) { shelf ->
        shelf.title.trim().lowercase().takeIf { it.isNotEmpty() }
    }
    return filter { item ->
        if (hasBrainQuickPicks && item.isExactQuickPicksShelf(quickPicksTitle)) {
            return@filter false
        }
        val normalized = item.title.trim().lowercase()
        normalized.isEmpty() || normalized !in brainTitles
    }
}

private fun HomeItem.dedupeKey(): Pair<String, String> =
    title.trim().lowercase() to (moreEndpoint?.browseId ?: channelId ?: "")

/**
 * Appends [newItems] onto this list while dropping shelves whose normalized title + endpoint/channel
 * already exist in the feed, and keeps Quick Picks pinned at index 0.
 */
fun List<HomeItem>.appendDeduplicated(
    newItems: List<HomeItem>,
    quickPicksTitle: String? = null,
): List<HomeItem> {
    if (newItems.isEmpty()) return this
    val seen = mapTo(HashSet(size)) { it.dedupeKey() }
    val uniqueNew = ArrayList<HomeItem>(newItems.size)
    for (item in newItems) {
        if (seen.add(item.dedupeKey())) {
            uniqueNew.add(item)
        }
    }
    if (uniqueNew.isEmpty()) return this
    return (this + uniqueNew).pinQuickPicksToTop(quickPicksTitle)
}

/**
 * Returns true when `HomeBrain` shelves are present, the user has not scrolled yet, and Compose's
 * key-anchoring pushed the list away from index 0 (e.g. down to the endless feed below).
 */
fun shouldResetHomeScrollToTop(
    hasBrainShelves: Boolean,
    userHasScrolled: Boolean,
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
): Boolean =
    hasBrainShelves &&
        !userHasScrolled &&
        (firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0)

/**
 * Determines whether the folding bottom navigation bar should stay expanded (`true`) or fold into
 * the single-line MiniPlayer + nav circle (`false`) on HomeScreen scroll.
 */
fun resolveHomeBarExpanded(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    isScrollingUp: Boolean,
): Boolean =
    if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0) {
        true
    } else {
        isScrollingUp
    }

/**
 * Returns true when HomeScreen should record its content into `chipBackdrop` for Liquid Glass
 * chip refraction. Skipped while the loading skeleton is visible so 60/120fps shimmer sweeps do
 * not force per-frame backdrop re-captures and blur shader passes at cold start.
 */
fun shouldCaptureHomeChipBackdrop(
    windowBackdropPresent: Boolean,
    liquidGlassEnabled: Boolean,
    interactiveReady: Boolean,
    transitionRunning: Boolean,
    isLoading: Boolean,
): Boolean =
    !windowBackdropPresent &&
        liquidGlassEnabled &&
        interactiveReady &&
        !transitionRunning &&
        !isLoading

/**
 * Adaptive layout metrics for the 4-row Quick Picks horizontal grid so thumbnails scale with
 * screen width and rows pack tightly without excess top/bottom gaps.
 */
data class QuickPicksGridMetrics(
    val thumbSizeDp: Float,
    val rowSpacingDp: Float,
    val gridHeightDp: Float,
)

/**
 * Computes scalable thumbnail size, inter-row spacing, and exact 4-row grid height for Quick Picks.
 */
fun resolveQuickPicksGridMetrics(
    containerWidthDp: Float,
    isCompactPlatform: Boolean,
    showDebugScores: Boolean = false,
): QuickPicksGridMetrics {
    val thumbSizeDp =
        if (isCompactPlatform) {
            (containerWidthDp * 0.14f).coerceIn(50f, 58f)
        } else {
            (containerWidthDp * 0.08f).coerceIn(54f, 60f)
        }
    val cardVerticalPaddingDp = if (isCompactPlatform) 4f else 6f
    val rowSpacingDp = if (isCompactPlatform) 2f else 4f
    val debugExtraDp = if (showDebugScores) 48f else 0f
    val rowHeightDp = thumbSizeDp + cardVerticalPaddingDp * 2f + debugExtraDp
    val gridHeightDp = rowHeightDp * 4f + rowSpacingDp * 3f
    return QuickPicksGridMetrics(
        thumbSizeDp = thumbSizeDp,
        rowSpacingDp = rowSpacingDp,
        gridHeightDp = gridHeightDp,
    )
}
