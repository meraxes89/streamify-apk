package com.streamify.brain

import com.streamify.brain.adapter.SpraPriorAssetAdapter
import com.streamify.brain.prior.SpraReader
import com.streamify.sdui.hexToBytesOrNull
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

    @Test
    fun validSignedSprsEnvelopeVerifiesAndUpdatesHighWaterMark() =
        runTest {
            val pubKeyHex = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"
            val sigHex =
                "543b2bf55e00e0d12c946019144e4ffc6833428d2a32dd353a8e2611071bceb0" +
                    "1015e04550dc0a1fe020ce0fbf4c3bc243dd40323ad92a3fae153a3bfce9360e"
            val payload = SpraPriorAssetAdapter.buildMinimalBundledSpraV1(priorVersion = 10L)
            val sigBytes = hexToBytesOrNull(sigHex)!!
            val envelope = "SPRS".encodeToByteArray() + sigBytes + payload

            var hwm = 5L
            val adapter =
                SpraPriorAssetAdapter(
                    remoteLoader = { envelope },
                    bundledProvider = { SpraPriorAssetAdapter.buildMinimalBundledSpraV1(priorVersion = 1L) },
                    pinnedPublicKeyHex = pubKeyHex,
                    readHighWaterMark = { hwm },
                    writeHighWaterMark = { hwm = it },
                )

            val loaded = adapter.loadVerifiedBundle()
            assertNotNull(loaded)
            assertEquals(10L, SpraReader.parse(loaded)?.priorVersion)
            assertEquals(10L, hwm)

            // Rollback below persisted high-water mark (10L) must be rejected even if bundled is 1L
            assertNull(adapter.verifySignedEnvelope(envelope, minVersion = 11L))
        }
}