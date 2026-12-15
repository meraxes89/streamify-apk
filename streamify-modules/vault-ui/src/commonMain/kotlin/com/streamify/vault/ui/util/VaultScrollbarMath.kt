package com.streamify.vault.ui.util

/** Thumb geometry for the vault scrollbars: fractions of the track height. */
data class VaultScrollbarThumb(
    val offsetFraction: Float,
    val sizeFraction: Float,
)

/**
 * Computes the scrollbar thumb for a lazy list/grid. Returns null when the
 * content fits the viewport (no thumb needed) — pure math, unit-tested.
 */
fun vaultScrollbarThumb(
    totalItems: Int,
    firstVisibleIndex: Int,
    visibleCount: Int,
): VaultScrollbarThumb? {
    if (totalItems <= 0 || visibleCount <= 0 || visibleCount >= totalItems) return null
    val sizeFraction = (visibleCount.toFloat() / totalItems).coerceIn(0.05f, 1f)
    val offsetFraction = (firstVisibleIndex.toFloat() / totalItems).coerceIn(0f, 1f - sizeFraction)
    return VaultScrollbarThumb(
        offsetFraction = offsetFraction,
        sizeFraction = sizeFraction,
    )
}

/** Maps a vertical drag (as a fraction of track height) to a target first-visible index. */
fun vaultScrollbarDragTargetIndex(
    startIndex: Int,
    dragDeltaFraction: Float,
    totalItems: Int,
): Int {
    if (totalItems <= 0) return 0
    val delta = kotlin.math.round(dragDeltaFraction * totalItems).toInt()
    return (startIndex + delta).coerceIn(0, (totalItems - 1).coerceAtLeast(0))
}