package com.streamify.brain

import com.streamify.brain.adapter.SpraPriorAssetAdapter
import com.streamify.brain.prior.SpraReader
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SpraPriorAssetAdapterTest {
    @Test
    fun g4_tamperedOrUnsignedRemoteEnvelopeFallsBackToBundledPrior() =
        runTest {
            val bundled = SpraPriorAssetAdapter.buildMinimalBundledSpraV1(priorVersion = 5L)
            val invalidEnvelope = ByteArray(160) { 0x2A }

            val adapter =
                SpraPriorAssetAdapter(
                    remoteLoader = { invalidEnvelope },
                    bundledProvider = { bundled },
                )

            assertNull(adapter.verifySignedEnvelope(invalidEnvelope, minVersion = 5L))

            val loaded = adapter.loadVerifiedBundle()
            assertNotNull(loaded)
            val parsed = SpraReader.parse(loaded)
            assertNotNull(parsed)
            assertEquals(5L, parsed.priorVersion)
        }
}