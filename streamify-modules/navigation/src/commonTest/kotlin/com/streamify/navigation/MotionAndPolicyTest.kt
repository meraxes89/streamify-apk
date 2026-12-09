package com.streamify.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.navigation.NavDestination
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MotionAndPolicyTest {
    @Test
    fun normalizeRouteStripsQueriesArgsAndSlashes() {
        assertNull(normalizeRoute(null))
        assertNull(normalizeRoute("   "))
        assertEquals("com.maxrave.AlbumDestination", normalizeRoute("com.maxrave.AlbumDestination/{browseId}?from=home"))
        assertEquals("com.maxrave.HomeDestination", normalizeRoute("com.maxrave.HomeDestination/"))
        assertEquals("home", normalizeRoute("home?tab=1"))
    }

    @Test
    fun policyResolverNormalizesKeysAndFallsBack() {
        val fallback = ScreenPolicy(motion = MotionKind.Fade, chrome = ChromePolicy(showNavBar = false))
        val albumPolicy = ScreenPolicy(motion = MotionKind.SharedAxisZ, chrome = ChromePolicy(showMiniPlayer = true))
        val resolver = policyResolverOf(
            routes = mapOf("com.maxrave.AlbumDestination/{browseId}" to albumPolicy),
            fallback = fallback,
        )

        val albumDest = NavDestination("composable").apply {
            route = "com.maxrave.AlbumDestination/MPREb_123?ref=search"
        }
        val unknownDest = NavDestination("composable").apply {
            route = "com.maxrave.UnknownDestination"
        }

        assertEquals(albumPolicy, resolver.policyFor(albumDest))
        assertEquals(fallback, resolver.policyFor(unknownDest))
        assertEquals(fallback, resolver.policyFor(null))
    }

    @Test
    fun motionResolverUsesTargetOnPushAndInitialOnPop() {
        val home = ScreenPolicy(motion = MotionKind.Fade)
        val wrapped = ScreenPolicy(motion = MotionKind.SlideVertical)

        val pushSpec = MotionResolver.resolve(initial = home, target = wrapped, pop = false)
        assertEquals(MotionKind.SlideVertical, pushSpec.kind)
        assertTrue(pushSpec.forward)
        assertEquals(MotionResolver.DEFAULT_DURATION_MS, pushSpec.durationMillis)

        // Popping from Wrapped back to Home must play Wrapped's SlideVertical axis in reverse,
        // not Home's Fade axis.
        val popSpec = MotionResolver.resolve(initial = wrapped, target = home, pop = true)
        assertEquals(MotionKind.SlideVertical, popSpec.kind)
        assertFalse(popSpec.forward)
        assertEquals(MotionResolver.SLIDE_VERTICAL_EXIT_MS, popSpec.durationMillis)
        assertTrue(popSpec.durationMillis < pushSpec.durationMillis)
    }

    @Test
    fun motionResolverHandlesAllMotionKindsAndReduceMotion() {
        for (kind in MotionKind.entries) {
            val policy = ScreenPolicy(motion = kind)
            val push = MotionResolver.resolve(initial = ScreenPolicy(), target = policy, pop = false)
            val pop = MotionResolver.resolve(initial = policy, target = ScreenPolicy(), pop = true)

            assertEquals(kind, push.kind)
            assertEquals(kind, pop.kind)

            if (kind == MotionKind.None) {
                assertEquals(0, push.durationMillis)
                assertEquals(EnterTransition.None, MotionResolver.enterTransition(push))
                assertEquals(ExitTransition.None, MotionResolver.exitTransition(push))
            } else {
                val expectedPushMs = when (kind) {
                    MotionKind.SharedAxisX -> MotionResolver.DEPTH_PUSH_ENTER_MS
                    MotionKind.SharedAxisZ -> MotionResolver.DEPTH_PUSH_ENTER_MS
                    MotionKind.Fade -> 200
                    MotionKind.SlideVertical -> MotionResolver.DEFAULT_DURATION_MS
                    MotionKind.None -> 0
                }
                assertEquals(expectedPushMs, push.durationMillis)
                assertNotEquals(EnterTransition.None, MotionResolver.enterTransition(push))
                assertNotEquals(ExitTransition.None, MotionResolver.exitTransition(push))
                assertNotEquals(EnterTransition.None, MotionResolver.enterTransition(pop))
                assertNotEquals(ExitTransition.None, MotionResolver.exitTransition(pop))
            }
        }

        val reduced = MotionResolver.resolve(
            initial = ScreenPolicy(MotionKind.SharedAxisX),
            target = ScreenPolicy(MotionKind.SharedAxisZ),
            pop = false,
            reduceMotion = true,
        )
        assertEquals(MotionKind.None, reduced.kind)
        assertEquals(0, reduced.durationMillis)
        assertEquals(EnterTransition.None, MotionResolver.enterTransition(reduced))
        assertEquals(ExitTransition.None, MotionResolver.exitTransition(reduced))
    }

    @Test
    fun decelerateEasingMatchesFelicityCurveEndpointsAndMonotonicity() {
        assertEquals(0f, MotionResolver.DecelerateEasing.transform(0f), absoluteTolerance = 1e-5f)
        assertEquals(1f, MotionResolver.DecelerateEasing.transform(1f), absoluteTolerance = 1e-5f)
        assertTrue(MotionResolver.DecelerateEasing.transform(0.5f) > 0.5f)
    }

    @Test
    fun heroKeysIncludeExplicitMountDiscriminator() {
        val homeKey = HeroKeys.of(origin = "album", id = "MPREb_1", mount = "home_quick_picks")
        val searchKey = HeroKeys.of(origin = "album", id = "MPREb_1", mount = "search_results")
        assertEquals("album:home_quick_picks:MPREb_1", homeKey.value)
        assertNotEquals(homeKey, searchKey)
    }

    @Test
    fun capabilityGateRespectsExplicitInputs() {
        assertTrue(NavigationCapability.heroesAllowed(reduceMotion = false, tier4SoftwareRasterizer = false))
        assertFalse(NavigationCapability.heroesAllowed(reduceMotion = true, tier4SoftwareRasterizer = false))
        assertFalse(NavigationCapability.heroesAllowed(reduceMotion = false, tier4SoftwareRasterizer = true))
        assertFalse(NavigationCapability.heroesAllowed(reduceMotion = true, tier4SoftwareRasterizer = true))
    }

    @Test
    fun policyResolverSwapDoesNotMutateDestinationAndUpdatesResolution() {
        val destination = NavDestination("composable").apply {
            route = "com.maxrave.SettingsDestination"
        }
        val resolverV1 = policyResolverOf(
            mapOf("com.maxrave.SettingsDestination" to ScreenPolicy(motion = MotionKind.SharedAxisX)),
        )
        val resolverV2 = policyResolverOf(
            mapOf(
                "com.maxrave.SettingsDestination" to ScreenPolicy(
                    motion = MotionKind.Fade,
                    chrome = ChromePolicy(showNavBar = false),
                ),
            ),
        )

        assertEquals(MotionKind.SharedAxisX, resolverV1.policyFor(destination).motion)
        assertEquals(MotionKind.Fade, resolverV2.policyFor(destination).motion)
        assertFalse(resolverV2.policyFor(destination).chrome.showNavBar)
        assertEquals("com.maxrave.SettingsDestination", destination.route)
    }

    @Test
    fun popAlwaysMirrorsOutgoingInitialPolicyAcrossAllPairs() {
        for (initialKind in MotionKind.entries) {
            for (targetKind in MotionKind.entries) {
                val initial = ScreenPolicy(motion = initialKind)
                val target = ScreenPolicy(motion = targetKind)

                val push = MotionResolver.resolve(initial = initial, target = target, pop = false)
                assertEquals(targetKind, push.kind)
                assertTrue(push.forward)

                val pop = MotionResolver.resolve(initial = initial, target = target, pop = true)
                assertEquals(initialKind, pop.kind)
                assertFalse(pop.forward)
            }
        }
    }

    @Test
    fun sharedAxisZUsesHeroExpandWhenActiveHeroPresentAndDepthPushFallbackOtherwise() {
        val home = ScreenPolicy(motion = MotionKind.SharedAxisX)
        val detail = ScreenPolicy(motion = MotionKind.SharedAxisZ)

        val heroPush = MotionResolver.resolve(initial = home, target = detail, pop = false, hasActiveHero = true)
        assertTrue(heroPush.hasActiveHero)
        assertEquals(MotionResolver.HERO_ENTER_FADE_MS, heroPush.durationMillis)
        val heroPop = MotionResolver.resolve(initial = detail, target = home, pop = true, hasActiveHero = true)
        assertEquals(MotionResolver.HERO_EXIT_FADE_MS, heroPop.durationMillis)
        assertTrue(heroPop.durationMillis < heroPush.durationMillis)
        assertNotEquals(EnterTransition.None, MotionResolver.enterTransition(heroPush))
        assertNotEquals(ExitTransition.None, MotionResolver.exitTransition(heroPush))

        val fallbackPush = MotionResolver.resolve(initial = home, target = detail, pop = false, hasActiveHero = false)
        assertFalse(fallbackPush.hasActiveHero)
        assertNotEquals(MotionResolver.enterTransition(heroPush), MotionResolver.enterTransition(fallbackPush))
    }
}
