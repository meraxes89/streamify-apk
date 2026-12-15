package com.streamify.vault.spi

/**
 * Platform background work scheduler for chunked transfers.
 * Android delegates to WorkManager (`OneTimeWorkRequest`); Desktop JVM runs on
 * a supervised IO coroutine scope.
 */
interface VaultTransferScheduler {
    fun scheduleTransfer(transferId: String)

    fun cancelScheduledTransfer(transferId: String)
}