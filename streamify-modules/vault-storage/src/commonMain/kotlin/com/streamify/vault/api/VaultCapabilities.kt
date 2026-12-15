package com.streamify.vault.api

/**
 * Runtime feature flags describing what Vault V3 capabilities are active
 * on the current KMP target (full on Android & Desktop JVM; explicit
 * UNSUPPORTED stubs on wasmJs and iOS until later phases).
 */
enum class VaultFeature {
    RESUMABLE_UPLOAD,
    CHUNKED_DOWNLOAD,
    PACKFILE_ARENA,
    INLINE_PREVIEW,
    OFFLINE_FTS5_SEARCH,
    HARDWARE_KEY_CACHE,
}

data class VaultCapabilities(
    val supported: Boolean,
    val features: Set<VaultFeature>,
    val cryptoVersion: Int = 1,
    val activeDriver: String = "gh_release",
) {
    fun supports(feature: VaultFeature): Boolean = supported && feature in features

    companion object {
        val UNSUPPORTED =
            VaultCapabilities(
                supported = false,
                features = emptySet(),
            )
    }
}