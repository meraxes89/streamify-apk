package com.streamify.navigation

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Metadata describing how the current destination entered the viewport.
 *
 * Downstream choreography layers (such as staggered list/grid entrances) can read
 * [LocalNavEntranceInfo] to run serial entrances only on fresh forward/tab entries
 * (`isPop = false`) and skip them on back-pops or when motion is disabled.
 */
data class NavEntranceInfo(
    val entryId: String,
    val isPop: Boolean,
    val motionKind: MotionKind,
    val durationMillis: Int,
) {
    /**
     * Returns `true` when this entry represents a fresh entrance that should play
     * item-level entrance choreography (not a pop-back and not reduced motion).
     */
    fun shouldAnimateEntrance(reduceMotion: Boolean = false): Boolean =
        !isPop && !reduceMotion
}

/**
 * Bounded per-`NavHost` registry that captures the resolved [MotionSpec] for each
 * entering `NavBackStackEntry.id` inside [StreamifyNavHost]'s transition lambdas.
 */
@PublishedApi
internal class NavEntranceRegistry(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private val entries = LinkedHashMap<String, NavEntranceInfo>()
    private val order = ArrayDeque<String>()

    fun record(
        entryId: String,
        spec: MotionSpec,
    ) {
        val info = NavEntranceInfo(
            entryId = entryId,
            isPop = !spec.forward,
            motionKind = spec.kind,
            durationMillis = spec.durationMillis,
        )
        if (entries.containsKey(entryId)) {
            entries[entryId] = info
            return
        }
        if (order.size >= maxEntries) {
            val oldest = order.removeFirstOrNull()
            if (oldest != null) {
                entries.remove(oldest)
            }
        }
        order.addLast(entryId)
        entries[entryId] = info
    }

    fun infoFor(entryId: String): NavEntranceInfo? = entries[entryId]

    fun size(): Int = entries.size

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 64
    }
}

@PublishedApi
internal val LocalNavEntranceRegistry: ProvidableCompositionLocal<NavEntranceRegistry?> =
    staticCompositionLocalOf { null }

/**
 * Provides the [NavEntranceInfo] for the nearest [streamifyComposable] destination.
 */
val LocalNavEntranceInfo: ProvidableCompositionLocal<NavEntranceInfo?> =
    staticCompositionLocalOf { null }
