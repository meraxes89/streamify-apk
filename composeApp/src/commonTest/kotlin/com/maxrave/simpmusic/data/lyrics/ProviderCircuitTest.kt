package com.maxrave.simpmusic.data.lyrics

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProviderCircuitTest {
    @Test
    fun failureCoolsTheHostDownWithExponentialBackoff() =
        runTest {
            var now = 0L
            val circuit = ProviderCircuit { now }

            assertFalse(circuit.isCoolingDown("host.test"))
            circuit.recordFailure("host.test")
            assertTrue(circuit.isCoolingDown("host.test"))
            now = ProviderCircuit.BASE_COOLDOWN_MS - 1
            assertTrue(circuit.isCoolingDown("host.test"))
            now = ProviderCircuit.BASE_COOLDOWN_MS
            assertFalse(circuit.isCoolingDown("host.test"))

            // A second consecutive failure doubles the window.
            circuit.recordFailure("host.test")
            now += ProviderCircuit.BASE_COOLDOWN_MS * 2 - 1
            assertTrue(circuit.isCoolingDown("host.test"))
            now += 1
            assertFalse(circuit.isCoolingDown("host.test"))
        }

    @Test
    fun retryAfterIsHonouredAndCapped() =
        runTest {
            var now = 0L
            val circuit = ProviderCircuit { now }
            circuit.recordFailure("host.test", retryAfterMs = 120_000L)
            now = 119_999L
            assertTrue(circuit.isCoolingDown("host.test"))
            now = 120_000L
            assertFalse(circuit.isCoolingDown("host.test"))

            circuit.recordFailure("host.test", retryAfterMs = Long.MAX_VALUE)
            now += ProviderCircuit.MAX_COOLDOWN_MS - 1
            assertTrue(circuit.isCoolingDown("host.test"))
            now += 1
            assertFalse(circuit.isCoolingDown("host.test"))
        }

    @Test
    fun successResetsTheHost() =
        runTest {
            var now = 0L
            val circuit = ProviderCircuit { now }
            circuit.recordFailure("host.test")
            circuit.recordSuccess("host.test")
            assertFalse(circuit.isCoolingDown("host.test"))
            // The failure count restarted, so the next window is the base one again.
            circuit.recordFailure("host.test")
            now = ProviderCircuit.BASE_COOLDOWN_MS
            assertFalse(circuit.isCoolingDown("host.test"))
        }

    @Test
    fun hostsAreIndependent() =
        runTest {
            val circuit = ProviderCircuit { 0L }
            circuit.recordFailure("a.test")
            assertTrue(circuit.isCoolingDown("a.test"))
            assertFalse(circuit.isCoolingDown("b.test"))
        }

    @Test
    fun cooldownExpiryAdmitsOneProbeAndRefusesTheHerd() =
        runTest {
            var now = 0L
            val circuit = ProviderCircuit { now }
            circuit.recordFailure("host.test")
            now = ProviderCircuit.BASE_COOLDOWN_MS

            // The first caller to notice the expiry becomes the half-open probe…
            assertFalse(circuit.isCoolingDown("host.test"))
            // …every concurrent lookup is refused until it reports back…
            assertTrue(circuit.isCoolingDown("host.test"))
            assertTrue(circuit.isCoolingDown("host.test"))
            // …but a probe whose caller died without reporting cannot wedge
            // the host shut: the window lapses and a new probe is admitted.
            now += ProviderCircuit.PROBE_WINDOW_MS + 1
            assertFalse(circuit.isCoolingDown("host.test"))
            assertTrue(circuit.isCoolingDown("host.test"))
            // …and the probe's success opens the host to everyone again.
            circuit.recordSuccess("host.test")
            assertFalse(circuit.isCoolingDown("host.test"))
            assertFalse(circuit.isCoolingDown("host.test"))
        }

    @Test
    fun aFailedProbeRearmsTheCooldown() =
        runTest {
            var now = 0L
            val circuit = ProviderCircuit { now }
            circuit.recordFailure("host.test")
            now = ProviderCircuit.BASE_COOLDOWN_MS
            assertFalse(circuit.isCoolingDown("host.test")) // the probe goes out
            circuit.recordFailure("host.test") // and fails
            now += ProviderCircuit.BASE_COOLDOWN_MS * 2 - 1
            assertTrue(circuit.isCoolingDown("host.test"))
        }
}