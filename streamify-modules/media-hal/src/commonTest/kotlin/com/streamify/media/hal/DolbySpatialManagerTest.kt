package com.streamify.media.hal

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Contracts the HAL surface promises downstream (#619): the capability flags
 * start from a conservative "nothing detected" baseline, the detail line is
 * a non-blank human-readable string so settings rows never render empty,
 * the three capability flows are distinct observables (recombining them
 * would leak one capability's updates into another's collector), and the
 * StateFlow contract holds — a fresh collector receives the present value
 * without waiting for a probe.
 *
 * These run against the platform actual (JVM lane in CI), so they also pin
 * each actual's constants: a desktop build that claims Dolby detection by
 * default would fail here, not in a review.
 */
class DolbySpatialManagerTest {

    @Test
    fun capabilityFlagsStartFromTheConservativeFalseBaseline() {
        assertEquals(false, DolbySpatialManager.isDolbyAtmosDetected.value)
        assertEquals(false, DolbySpatialManager.isSpatializerAvailable.value)
        assertEquals(false, DolbySpatialManager.hasHeadTracking.value)
    }

    @Test
    fun hardwareDetailIsNeverBlank() {
        // The settings row reads this verbatim; an empty string renders a
        // blank row instead of "unverified", which reads as a bug.
        val detail = DolbySpatialManager.hardwareDetail.value
        assertNotNull(detail)
        assertTrue(detail.isNotBlank(), "hardwareDetail must not be blank, was: '$detail'")
    }

    @Test
    fun capabilityFlowsAreDistinctObservables() {
        // These must never be the same StateFlow instance: S09 combines all
        // three, and a shared backing flow would fire phantom capability
        // changes across unrelated rows.
        val detected = DolbySpatialManager.isDolbyAtmosDetected
        val spatializer = DolbySpatialManager.isSpatializerAvailable
        val headTracking = DolbySpatialManager.hasHeadTracking
        assertTrue(detected !== spatializer, "detected and spatializer share one backing flow")
        assertTrue(detected !== headTracking, "detected and head tracking share one backing flow")
        assertTrue(spatializer !== headTracking, "spatializer and head tracking share one backing flow")
    }

    @Test
    fun freshCollectorReceivesPresentValueWithoutAProbe() = runTest {
        // The settings screen combines these flows and expects the current
        // state on subscribe (StateFlow semantics); a cold flow would hang
        // the first() below until some platform probe emits.
        assertEquals(false, DolbySpatialManager.isDolbyAtmosDetected.first())
        assertEquals(false, DolbySpatialManager.isSpatializerAvailable.first())
        assertEquals(false, DolbySpatialManager.hasHeadTracking.first())
    }

    @Test
    fun flowReferencesAreStableAcrossReads() {
        // The object is a singleton, so the exposed flows must be the same
        // references on every read — upstream combine() subscriptions would
        // otherwise re-subscribe on each recomposition.
        assertTrue(DolbySpatialManager.isDolbyAtmosDetected === DolbySpatialManager.isDolbyAtmosDetected)
        assertTrue(DolbySpatialManager.hardwareDetail === DolbySpatialManager.hardwareDetail)
    }
}
