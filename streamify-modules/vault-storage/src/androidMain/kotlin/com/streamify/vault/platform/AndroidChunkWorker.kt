package com.streamify.vault.platform

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.streamify.vault.data.transfer.ChainedTransferManager
import com.streamify.vault.spi.VaultTransferScheduler
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * Android WorkManager scheduler + CoroutineWorker executing large chunked transfers
 * cleanly across chunk boundaries with network constraints.
 */
class AndroidVaultTransferScheduler(
    private val context: Context,
) : VaultTransferScheduler {
    private val workManager: WorkManager
        get() = WorkManager.getInstance(context)

    override fun scheduleTransfer(transferId: String) {
        val constraints =
            Constraints
                .Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

        val request =
            OneTimeWorkRequestBuilder<AndroidChunkWorker>()
                .setConstraints(constraints)
                .setInputData(workDataOf(KEY_TRANSFER_ID to transferId))
                .build()

        workManager.enqueueUniqueWork(
            uniqueWorkName(transferId),
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    override fun cancelScheduledTransfer(transferId: String) {
        workManager.cancelUniqueWork(uniqueWorkName(transferId))
    }

    private fun uniqueWorkName(transferId: String): String = "vault_transfer_$transferId"

    companion object {
        const val KEY_TRANSFER_ID = "transfer_id"
    }
}

class AndroidChunkWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params),
    KoinComponent {
    private val transferManager: ChainedTransferManager by inject()

    override suspend fun doWork(): Result {
        val transferId =
            inputData.getString(AndroidVaultTransferScheduler.KEY_TRANSFER_ID)
                ?: return Result.failure()

        val execResult = transferManager.executeTransfer(transferId)
        return if (execResult.isSuccess) Result.success() else Result.retry()
    }
}