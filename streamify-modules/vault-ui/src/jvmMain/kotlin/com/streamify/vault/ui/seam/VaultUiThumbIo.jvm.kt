package com.streamify.vault.ui.seam

actual fun readVaultUiThumbBytes(path: String): ByteArray? =
    runCatching {
        val file = java.io.File(path)
        if (!file.isFile || file.length() > MAX_VAULT_THUMB_BYTES) {
            null
        } else {
            file.readBytes()
        }
    }.getOrNull()