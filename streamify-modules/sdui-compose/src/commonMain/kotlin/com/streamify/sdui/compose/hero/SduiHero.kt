/**
 * Hero-transition keying: stable test tags and artwork request keys shared between the
 * renderer, the app's hero-transition pipeline and the artwork cache. Pure functions, no
 * Compose dependency — the app's navigation/hero layer mirrors this format.
 */
package com.streamify.sdui.compose.hero

/**
 * Hero test tag for a node carrying [heroKey]: `sdui_hero_<heroKey>`, or null when the node has
 * no hero key. The app's shared-element transition pipeline locates transition endpoints by
 * this tag (expanded header ↔ collapsed list row pair sharing one key).
 */
fun heroTestTag(heroKey: String?): String? =
    heroKey?.takeIf { it.isNotEmpty() }?.let { "sdui_hero_$it" }

/**
 * StreamifyArtworkRequests hero request key: `hero|<heroKey or '-'>|<artworkUri>|<w>x<h>`.
 *
 * Contract with the app's artwork pipeline: the SAME key must decode to the SAME cached bitmap
 * for the same (uri, size) — hero transitions reuse the decode so the shared element never
 * flashes a placeholder mid-flight. A null heroKey degrades to `-` so hero-less artwork still
 * gets a stable, size-qualified cache key.
 */
fun heroArtworkRequestKey(
    artworkUri: String,
    heroKey: String?,
    widthDp: Int,
    heightDp: Int,
): String = "hero|${heroKey ?: "-"}|$artworkUri|${widthDp}x${heightDp}"
