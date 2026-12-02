package com.streamify.navigation

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.mutableStateMapOf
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
     * Returns `true` when this entry represents a fresh, animated entrance that should play
     * item-level entrance choreography (not a pop-back, not reduced motion, and not `MotionKind.None`).
     */
    fun shouldAnimateEntrance(reduceMotion: Boolean = false): Boolean =
        !isPop && !reduceMotion && motionKind != MotionKind.None && durationMillis > 0
}

/**
 * Bounded per-`NavHost` registry that captures the resolved [MotionSpec] for each
 * entering `NavBackStackEntry.id` inside [StreamifyNavHost]'s transition lambdas.
 *
 * Backed by [mutableStateMapOf] so [streamifyComposable] observes [infoFor] reactively
 * and picks up `isPop = true` immediately even on interrupted mid-flight pop gestures.
 */
@PublishedApi
internal class NavEntranceRegistry(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private val entries = mutableStateMapOf<String, NavEntranceInfo>()
    private val staged = HashMap<String, NavEntranceInfo>()
    private val order = ArrayDeque<String>()

    /**
     * Stages [spec] for [entryId] inside `NavHost` transition lambdas without mutating
     * Compose snapshot state during transitions.
     */
    fun stage(
        entryId: String,
        spec: MotionSpec,
    ) {
        staged[entryId] = NavEntranceInfo(
            entryId = entryId,
            isPop = !spec.forward,
            motionKind = spec.kind,
            durationMillis = spec.durationMillis,
        )
    }

    /**
     * Commits any staged [NavEntranceInfo] for [entryId] into the reactive [entries] map
     * from a `SideEffect` outside transition lambdas.
     */
    fun commitStaged(entryId: String) {
        val info = staged.remove(entryId) ?: return
        putCommitted(entryId, info)
    }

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
        putCommitted(entryId, info)
    }

    private fun putCommitted(
        entryId: String,
        info: NavEntranceInfo,
    ) {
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

    fun infoFor(entryId: String): NavEntranceInfo? = staged[entryId] ?: entries[entryId]

    fun evict(entryId: String) {
        staged.remove(entryId)
        entries.remove(entryId)
        order.remove(entryId)
    }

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
