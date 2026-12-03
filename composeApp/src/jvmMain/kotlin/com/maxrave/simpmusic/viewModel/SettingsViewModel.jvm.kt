package com.maxrave.simpmusic.viewModel

import com.eygraber.uri.Uri
import com.maxrave.common.DB_NAME
import com.maxrave.common.SETTINGS_FILENAME
import com.maxrave.data.io.getHomeFolderPath
import com.maxrave.domain.repository.CacheRepository
import com.maxrave.domain.repository.CommonRepository
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.extension.zipOutputStream
import com.streamify.brain.adapter.HOME_BRAIN_BACKUP_FOLDER
import com.streamify.brain.adapter.JvmBrainSegmentWriter
import com.streamify.brain.adapter.isExportableHomeBrainEntry
import com.streamify.brain.adapter.prepareHomeBrainAfterBackupRestore
import com.streamify.brain.spi.ExposureStorePort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import multiplatform.network.cmptoast.ToastGravity
import multiplatform.network.cmptoast.showToast
import org.jetbrains.compose.resources.getString
import org.koin.mp.KoinPlatform.getKoin
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.restore_success
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.system.exitProcess

actual suspend fun calculateDataFraction(cacheRepository: CacheRepository): SettingsStorageSectionFraction? = null

actual suspend fun readPickedFile(uri: Uri): ByteArray = File(uri.toString()).readBytes()

actual suspend fun restoreNative(
    commonRepository: CommonRepository,
    uri: Uri,
    getData: () -> Unit,
) {
    val homeBrainDir = File(getHomeFolderPath(listOf(".simpmusic", HOME_BRAIN_BACKUP_FOLDER)))
    val preRestoreTelemetry = runCatching {
        val localMonths = homeBrainDir.listFiles()
            ?.mapNotNull { dir ->
                dir.name.takeIf { it.startsWith(com.streamify.telemetry.MonthlyTelemetryLedger.SEGMENT_PREFIX) }
                    ?.removePrefix(com.streamify.telemetry.MonthlyTelemetryLedger.SEGMENT_PREFIX)
            }
            .orEmpty()
        com.streamify.telemetry.TelemetryBackupArchive.captureBeforeRestore(
            writer = JvmBrainSegmentWriter(),
            yearMonths = localMonths,
        )
    }.getOrNull()
    var restoredHomeBrain = false
    var homeBrainCleared = false

    // Cancel any pending exposure debounce timer and drop in-memory cache before touching
    // backup segments on disk so a pre-restore snapshot cannot overwrite restored state.
    runCatching { getKoin().getOrNull<ExposureStorePort>()?.clear() }
        .onFailure { if (it is CancellationException) throw it }

    ZipInputStream(
        FileInputStream(File(uri.toString())),
    ).use { inputStream ->
        var entry =
            try {
                inputStream.nextEntry
            } catch (e: Exception) {
                null
            }
        while (entry != null) {
            Logger.d("BackupRestore", "Processing entry: ${entry.name}")
            when {
                entry.name == "$SETTINGS_FILENAME.preferences_pb" -> {
                    File(getHomeFolderPath(listOf(".simpmusic")), "$SETTINGS_FILENAME.preferences_pb")
                        .outputStream()
                        .use { outputStream ->
                            inputStream.copyTo(outputStream)
                        }
                }

                entry.name == DB_NAME -> {
                    runBlocking(Dispatchers.IO) {
                        commonRepository.databaseDaoCheckpoint()
                        commonRepository.closeDatabase()
                    }
                    restoreSqliteDatabaseFile(
                        inputStream = inputStream,
                        targetDbFile = File(commonRepository.getDatabasePath()),
                    )
                }

                entry.name.startsWith("$HOME_BRAIN_BACKUP_FOLDER/") -> {
                    val rel = entry.name.removePrefix("$HOME_BRAIN_BACKUP_FOLDER/")
                    if (isExportableHomeBrainEntry(rel)) {
                        if (!homeBrainCleared) {
                            homeBrainDir.deleteRecursively()
                            homeBrainCleared = true
                        }
                        val rootCanonical = homeBrainDir.canonicalFile
                        val target = File(rootCanonical, rel).canonicalFile
                        if (target.path.startsWith(rootCanonical.path + File.separator)) {
                            target.parentFile?.mkdirs()
                            target.outputStream().use { out -> inputStream.copyTo(out) }
                            restoredHomeBrain = true
                        }
                    }
                }
            }
            entry = inputStream.nextEntry
        }
    }

    try {
        prepareHomeBrainAfterBackupRestore(
            writer = JvmBrainSegmentWriter(),
            restoredHomeBrainFromArchive = restoredHomeBrain,
        )
        if (preRestoreTelemetry != null) {
            com.streamify.telemetry.TelemetryBackupArchive.mergeAfterRestore(
                writer = JvmBrainSegmentWriter(),
                preRestore = preRestoreTelemetry,
            )
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        Logger.e("BackupRestore", "HomeBrain post-restore alignment prep failed", e)
    }

    withContext(Dispatchers.Main) {
        showToast(getString(Res.string.restore_success), ToastGravity.Bottom)
        showToast("App will restart to apply changes", ToastGravity.Bottom)
        delay(2000)
        exitProcess(0)
    }
}

actual suspend fun backupNative(
    commonRepository: CommonRepository,
    uri: Uri,
    backupDownloaded: Boolean,
) {
    getKoin().getOrNull<ExposureStorePort>()?.flush()
    FileOutputStream(File(uri.toString())).use {
        it.buffered().zipOutputStream().use { outputStream ->
            File(getHomeFolderPath(listOf(".simpmusic")), "$SETTINGS_FILENAME.preferences_pb")
                .inputStream()
                .buffered()
                .use { inputStream ->
                    outputStream.putNextEntry(ZipEntry("$SETTINGS_FILENAME.preferences_pb"))
                    inputStream.copyTo(outputStream)
                }
            runBlocking(Dispatchers.IO) {
                commonRepository.databaseDaoCheckpoint()
            }
            FileInputStream(commonRepository.getDatabasePath()).use { inputStream ->
                outputStream.putNextEntry(ZipEntry(DB_NAME))
                inputStream.copyTo(outputStream)
            }
            val homeBrainDir = File(getHomeFolderPath(listOf(".simpmusic", HOME_BRAIN_BACKUP_FOLDER)))
            backupHomeBrainFolderJvm(homeBrainDir, outputStream)
        }
    }
}

private fun backupHomeBrainFolderJvm(
    homeBrainDir: File,
    zipOutputStream: ZipOutputStream,
) {
    if (!homeBrainDir.exists() || !homeBrainDir.isDirectory) return
    homeBrainDir.listFiles()?.forEach { segDir ->
        if (!segDir.isDirectory) return@forEach
        segDir.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val rel = "${segDir.name}/${file.name}"
            if (!isExportableHomeBrainEntry(rel)) return@forEach
            zipOutputStream.putNextEntry(ZipEntry("$HOME_BRAIN_BACKUP_FOLDER/$rel"))
            file.inputStream().buffered().use { it.copyTo(zipOutputStream) }
            zipOutputStream.closeEntry()
        }
    }
}

actual fun getPackageName(): String = ""

actual fun getFileDir(): String = ""

actual fun changeLanguageNative(code: String) {
    Locale.setDefault(
        Locale.forLanguageTag(
            if (code == "id-ID") {
                "in-ID"
            } else {
                code
            },
        ),
    )
}