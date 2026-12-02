package com.streamify.navigation

import androidx.navigation.NavDestination

/**
 * Spatial transition vocabulary for `:streamify-navigation`.
 */
enum class MotionKind {
    /** Opaque parallax `DepthPush` (100% -> 0% incoming, 0% -> -12% outgoing, 280/240 ms). */
    SharedAxisX,

    /** `HeroExpand` (200/240 ms fade, zero parent scale) with `DepthPush` fallback when no hero anchor exists. */
    SharedAxisZ,

    /** Crossfade + subtle 0.985f -> 1f lift (150 ms fade / 200 ms lift). */
    Fade,

    /** Vertical slide + fade (340 ms) for modal or full-bleed takeovers. */
    SlideVertical,

    /** Instant cut (used when reduceMotion is active or explicitly configured). */
    None,
}

/**
 * Declarative shell chrome visibility for a destination.
 */
data class ChromePolicy(
    val showNavBar: Boolean = true,
    val showMiniPlayer: Boolean = true,
    val showRailOnExpanded: Boolean = showNavBar,
)

/**
 * Navigation motion and chrome policy for a single destination.
 */
data class ScreenPolicy(
    val motion: MotionKind = MotionKind.SharedAxisX,
    val chrome: ChromePolicy = ChromePolicy(),
)

/**
 * Resolves the [ScreenPolicy] for a [NavDestination] without coupling `:streamify-navigation`
 * to app `@Serializable` route classes.
 */
fun interface PolicyResolver {
    fun policyFor(destination: NavDestination?): ScreenPolicy
}

/**
 * Normalizes a Navigation Compose route pattern or concrete route string to its base
 * class/pattern prefix by stripping query parameters and path arguments.
 */
fun normalizeRoute(route: String?): String? {
    val trimmed = route?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return trimmed
        .substringBefore('?')
        .substringBefore('/')
        .trimEnd('/')
        .takeIf { it.isNotEmpty() }
}

/**
 * Builds a [PolicyResolver] backed by a map of normalized route keys to [ScreenPolicy].
 * Keys in [routes] are normalized on construction so callers may pass `KClass.qualifiedName`,
 * pattern strings, or concrete routes.
 */
fun policyResolverOf(
    routes: Map<String, ScreenPolicy>,
    fallback: ScreenPolicy = ScreenPolicy(),
): PolicyResolver {
    val normalized = buildMap(routes.size) {
        for ((key, value) in routes) {
            normalizeRoute(key)?.let { put(it, value) }
        }
    }
    return PolicyResolver { destination ->
        val key = normalizeRoute(destination?.route)
        if (key != null) normalized[key] ?: fallback else fallback
    }
}
