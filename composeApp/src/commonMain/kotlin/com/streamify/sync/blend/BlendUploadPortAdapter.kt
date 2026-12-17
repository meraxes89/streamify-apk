package com.streamify.sync.blend

import com.streamify.brain.adapter.TasteCapsuleUploadPort
import com.streamify.supabase.v5.PlaneHBlendClient

/**
 * Bridges B1's [TasteCapsuleUploadPort] to B5's [PlaneHBlendClient] without coupling
 * `:streamify-home-brain` to Supabase.
 */
class BlendUploadPortAdapter(
    private val client: PlaneHBlendClient,
    private val currentUserIdProvider: () -> String?,
    private val gzipCompress: (ByteArray) -> ByteArray = { it },
) : TasteCapsuleUploadPort {
    override suspend fun uploadCapsule(
        capsuleRev: Long,
        sha256Hex: String,
        canonicalJsonUtf8: ByteArray,
    ): Result<Unit> {
        val uid =
            currentUserIdProvider()?.takeIf { it.isNotBlank() }
                ?: return Result.failure(IllegalStateException("No authenticated user for capsule upload"))
        val compressed = gzipCompress(canonicalJsonUtf8)
        return client.uploadTasteCapsule(
            uid = uid,
            gzippedBytes = compressed,
            capsuleRev = capsuleRev,
            sha256Hex = sha256Hex,
        )
    }
}