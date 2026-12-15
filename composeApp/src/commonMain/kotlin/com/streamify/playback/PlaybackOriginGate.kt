package com.streamify.playback

import com.maxrave.common.MERGING_DATA_TYPE
import com.streamify.sync.synchronizedLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Explicit origin tag governing player telemetry, HomeBrain taste learning,
 * Wrapped attribution, Listening Together, and cold-start queue recovery.
 */
enum class PlaybackOrigin {
    CATALOG,
    LOCAL_DEVICE,
    VAULT_PRIVATE,
}

/**
 * Process-wide origin gate preventing [PlaybackOrigin.VAULT_PRIVATE] media from
 * leaking into `playback_event`, `HomeBrain`, `WrappedPlaybackEvent`, `Analytics`,
 * `SupabaseFriendSync`, `ListenTogether`, or cold-start queue restoration.
 */
class PlaybackOriginGate {
    private val lock = Any()
    private val _origin = MutableStateFlow(PlaybackOrigin.CATALOG)
    val origin: StateFlow<PlaybackOrigin> = _origin.asStateFlow()

    private val _activeVaultFileId = MutableStateFlow<String?>(null)
    val activeVaultFileId: StateFlow<String?> = _activeVaultFileId.asStateFlow()

    fun currentOrigin(): PlaybackOrigin = synchronizedLock(lock) { _origin.value }

    fun currentVaultFileId(): String? = synchronizedLock(lock) { _activeVaultFileId.value }

    fun enterVaultPrivate(fileId: String) {
        synchronizedLock(lock) {
            _activeVaultFileId.value = fileId
            _origin.value = PlaybackOrigin.VAULT_PRIVATE
        }
    }

    fun enterLocalDevice() {
        synchronizedLock(lock) {
            _activeVaultFileId.value = null
            _origin.value = PlaybackOrigin.LOCAL_DEVICE
        }
    }

    fun enterCatalog() {
        synchronizedLock(lock) {
            _activeVaultFileId.value = null
            _origin.value = PlaybackOrigin.CATALOG
        }
    }

    fun isVaultPrivateMedia(mediaId: String?): Boolean =
        synchronizedLock(lock) {
            _origin.value == PlaybackOrigin.VAULT_PRIVATE || isVaultPrivateMediaId(mediaId)
        }

    companion object {
        const val VAULT_PRIVATE_MEDIA_PREFIX = "vault_private://"

        val shared: PlaybackOriginGate = PlaybackOriginGate()

        fun vaultMediaId(fileId: String): String = "$VAULT_PRIVATE_MEDIA_PREFIX$fileId"

        fun isVaultPrivateMediaId(mediaId: String?): Boolean {
            if (mediaId.isNullOrBlank()) return false
            val stripped = mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO)
            return stripped.startsWith(VAULT_PRIVATE_MEDIA_PREFIX)
        }

        fun extractVaultFileId(mediaId: String?): String? {
            if (mediaId.isNullOrBlank()) return null
            val stripped = mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO)
            return if (stripped.startsWith(VAULT_PRIVATE_MEDIA_PREFIX)) {
                stripped.removePrefix(VAULT_PRIVATE_MEDIA_PREFIX).takeIf { it.isNotBlank() }
            } else {
                null
            }
        }
    }
}