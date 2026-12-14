package com.streamify.vault.data.crypto

internal object VaultCryptoConstants {
    const val CRYPTO_VERSION = 1

    const val CHUNK_SIZE_BYTES = 64 * 1024 * 1024 // 64 MiB
    const val SUBFRAME_PLAIN_BYTES = 1 * 1024 * 1024 // 1 MiB
    const val AEAD_TAG_BYTES = 16
    const val SUBFRAME_CIPHER_BYTES = SUBFRAME_PLAIN_BYTES + AEAD_TAG_BYTES // 1,048,592 bytes

    const val KEY_BYTES = 32
    const val NONCE_BYTES = 24
    const val SALT_BYTES = 16
    const val FILE_ID_BYTES = 16
    const val AAD_BYTES = 27 // 16B file_id + 4B version + 4B chunk_idx + 2B subframe_idx + 1B is_eof_frame

    const val ARGON2ID_MEM_BYTES = 64 * 1024 * 1024 // 64 MiB
    const val ARGON2ID_OPS_LIMIT = 3UL
    const val ARGON2ID_PARALLELISM = 2

    const val WRAPPED_BLOB_VERSION_V1: Byte = 0x01

    const val SMALL_FILE_PACK_THRESHOLD_BYTES = 4 * 1024 * 1024L // < 4 MiB packed into arena
    const val INLINE_PREVIEW_MAX_BYTES = 16 * 1024 * 1024L // < 16 MiB decrypted inline preview
    const val PACK_MAX_ITEMS = 500
    const val THUMBNAIL_STREAM_VERSION = -1 // Domain-separated from data streams (version >= 1)
}