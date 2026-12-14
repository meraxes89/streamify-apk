package com.streamify.vault.api

sealed interface VaultSyncStatus {
    data object Idle : VaultSyncStatus

    data object Syncing : VaultSyncStatus

    data class Synced(
        val lastSeq: Long,
        val syncedAtEpochMs: Long,
    ) : VaultSyncStatus

    data class Failed(
        val error: VaultError,
    ) : VaultSyncStatus
}

sealed class VaultError(
    override val message: String,
    override val cause: Throwable? = null,
) : Exception(message, cause) {
    class Unauthenticated(
        message: String = "User is not signed in",
    ) : VaultError(message)

    class VaultLocked(
        message: String = "Vault is locked; passphrase unlock required",
    ) : VaultError(message)

    class QuotaExceeded(
        message: String = "Storage quota exceeded",
    ) : VaultError(message)

    class NameConflict(
        message: String = "An active item with that name already exists",
    ) : VaultError(message)

    class CryptoTampered(
        message: String,
        cause: Throwable? = null,
    ) : VaultError(message, cause)

    class Network(
        message: String,
        cause: Throwable? = null,
    ) : VaultError(message, cause)

    class GatewayUnavailable(
        message: String,
        val statusCode: Int? = null,
    ) : VaultError(message)

    class UnsupportedPlatform(
        message: String = "Vault V3 is not supported on this platform yet",
    ) : VaultError(message)

    class InsufficientLocalSpace(
        message: String = "Insufficient local storage space for upload staging",
    ) : VaultError(message)

    class ResourceInUse(
        message: String = "File is currently open in an active preview or player session",
    ) : VaultError(message)
}

enum class VaultLockReason {
    USER_INITIATED,
    BACKGROUND_TIMEOUT,
    SIGNED_OUT,
}

data class VaultLockEvent(
    val reason: VaultLockReason,
    val occurredAtEpochMs: Long,
)