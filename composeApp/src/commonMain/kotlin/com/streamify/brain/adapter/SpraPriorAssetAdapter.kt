package com.streamify.brain.adapter

import com.streamify.announcements.PinnedManifestSignatureVerifier
import com.streamify.brain.prior.SpraReader
import com.streamify.brain.spi.PriorAssetPort
import com.streamify.sdui.core.crypto.PureKotlinEd25519
import com.streamify.sdui.hexToBytesOrNull
import com.streamify.sdui.sha256Bytes
import kotlinx.coroutines.CancellationException

/**
 * Signed `SPRA v1` envelope verifier using the unified Streamify release Ed25519 key
 * ([PinnedManifestSignatureVerifier.PINNED_STREAMIFY_RELEASE_PUBKEY_HEX]) shared across SDUI,
 * updates, and announcements. Enforces SHA-256 + Ed25519 + anti-rollback before handing raw
 * `SPRA v1` bytes to `:streamify-home-brain`, falling back to a minimal bundled prior on failure.
 *
 * Signed envelope format:
 *   `[magic="SPRS" (4B) | signature (64B) | spraPayload (...)]`
 *   where Ed25519 signature signs the raw `spraPayload` bytes, and `spraPayload[32..63]` holds
 *   `SHA-256(spraPayload[64..])` (sections 1..3).
 */
class SpraPriorAssetAdapter(
    private val remoteLoader: suspend () -> ByteArray? = { null },
    private val bundledProvider: () -> ByteArray = { buildMinimalBundledSpraV1() },
    private val pinnedPublicKeyHex: String = PinnedManifestSignatureVerifier.PINNED_STREAMIFY_RELEASE_PUBKEY_HEX,
    private val readHighWaterMark: suspend () -> Long = { 0L },
    private val writeHighWaterMark: suspend (Long) -> Unit = {},
) : PriorAssetPort {
    override suspend fun loadVerifiedBundle(): ByteArray? {
        val bundled = bundledProvider()
        val bundledVersion = SpraReader.parse(bundled)?.priorVersion ?: 0L
        val persistedHwm = runCatching { readHighWaterMark() }
            .onFailure { if (it is CancellationException) throw it }
            .getOrDefault(0L)
        val minVersion = maxOf(bundledVersion, persistedHwm)

        val candidateEnvelope = runCatching { remoteLoader() }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
        if (candidateEnvelope != null) {
            val verified = verifySignedEnvelope(candidateEnvelope, minVersion = minVersion)
            if (verified != null) {
                val verifiedVersion = SpraReader.parse(verified)?.priorVersion ?: minVersion
                if (verifiedVersion > persistedHwm) {
                    runCatching { writeHighWaterMark(verifiedVersion) }
                        .onFailure { if (it is CancellationException) throw it }
                }
                return verified
            }
        }
        return bundled
    }

    internal fun verifySignedEnvelope(
        envelope: ByteArray,
        minVersion: Long,
    ): ByteArray? {
        if (envelope.size < ENVELOPE_HEADER_SIZE + SPRA_HEADER_SIZE) return null
        if (
            envelope[0] != 'S'.code.toByte() ||
            envelope[1] != 'P'.code.toByte() ||
            envelope[2] != 'R'.code.toByte() ||
            envelope[3] != 'S'.code.toByte()
        ) {
            return null
        }
        val signature = envelope.copyOfRange(4, ENVELOPE_HEADER_SIZE)
        val payload = envelope.copyOfRange(ENVELOPE_HEADER_SIZE, envelope.size)

        val pubKey = hexToBytesOrNull(pinnedPublicKeyHex) ?: return null
        if (pubKey.size != 32) return null
        if (!PureKotlinEd25519.verify(pubKey, payload, signature)) return null

        val parsed = SpraReader.parse(payload) ?: return null
        if (parsed.priorVersion < minVersion) return null

        val sectionsSha = sha256Bytes(payload.copyOfRange(SPRA_HEADER_SIZE, payload.size))
        if (!sectionsSha.contentEquals(parsed.payloadSha256)) return null
        return payload
    }

    companion object {
        private const val ENVELOPE_HEADER_SIZE = 68 // "SPRS" (4B) + Ed25519 sig (64B)
        private const val SPRA_HEADER_SIZE = 64

        /** Minimal valid empty `SPRA v1` prior (`priorVersion = 1`) for offline/fallback safety. */
        fun buildMinimalBundledSpraV1(priorVersion: Long = 1L): ByteArray {
            val out = ByteArray(SPRA_HEADER_SIZE + 4) // 64B header + 4B genreRowOffsets[0]=0
            out[0] = 'S'.code.toByte()
            out[1] = 'P'.code.toByte()
            out[2] = 'R'.code.toByte()
            out[3] = 'A'.code.toByte()
            out[4] = 1 // formatVersion = 1 (u16 LE)
            out[5] = 0
            out[6] = 0 // flags = 0
            out[7] = 0
            for (i in 0 until 8) {
                out[8 + i] = ((priorVersion ushr (i * 8)) and 0xFFL).toByte()
            }
            // artistCount = 0, aliasCount = 0, genreCount = 0, edgeCount = 0 (bytes 16..31 = 0)
            val sectionsSha = sha256Bytes(ByteArray(4))
            sectionsSha.copyInto(out, destinationOffset = 32)
            return out
        }
    }
}