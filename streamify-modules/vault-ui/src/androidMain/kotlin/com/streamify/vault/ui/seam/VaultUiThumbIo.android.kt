package com.streamify.vault.ui.seam

actual fun readVaultUiThumbBytes(path: String): ByteArray? = runCatching { java.io.File(path).readBytes() }.getOrNull()