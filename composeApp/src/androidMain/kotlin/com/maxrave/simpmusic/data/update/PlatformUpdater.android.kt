package com.maxrave.simpmusic.data.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.app.PendingIntent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.FileProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

actual object PlatformUpdater : KoinComponent {
    private val context: Context by inject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null

    private val _state = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    actual val state: StateFlow<UpdateDownloadState> = _state.asStateFlow()

    private val client = HttpClient(OkHttp) {
        engine {
            preconfigured = com.maxrave.simpmusic.di.SharedOkHttpProvider.newDerivedClient()
        }
        followRedirects = true
        expectSuccess = false
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            socketTimeoutMillis = 30_000
        }
    }

    actual fun startDownload(tag: String, url: String, expectedSha256: String) {
        if (downloadJob?.isActive == true) return
        if (_state.value is UpdateDownloadState.Ready) return

        downloadJob = scope.launch {
            runCatching {
                val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
                val safeTag = tag.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val finalFile = File(updatesDir, "streamify-$safeTag.apk")
                val partFile = File(updatesDir, "streamify-$safeTag.apk.part")

                if (finalFile.exists() && finalFile.length() > 0L) {
                    if (verifySha256(finalFile, expectedSha256)) {
                        _state.value = UpdateDownloadState.Ready(finalFile.absolutePath)
                        return@launch
                    } else {
                        finalFile.delete()
                    }
                }

                val existingBytes = if (partFile.exists()) partFile.length() else 0L
                _state.value = UpdateDownloadState.Downloading(existingBytes, -1L)

                client.prepareGet(url) {
                    header(HttpHeaders.UserAgent, "Streamify-App")
                    if (existingBytes > 0L) {
                        header(HttpHeaders.Range, "bytes=$existingBytes-")
                    }
                }.execute { response ->
                    val status = response.status
                    if (status == HttpStatusCode.RequestedRangeNotSatisfiable) {
                        // Already complete in .part
                        _state.value = UpdateDownloadState.Verifying
                        if (verifySha256(partFile, expectedSha256)) {
                            partFile.renameTo(finalFile)
                            _state.value = UpdateDownloadState.Ready(finalFile.absolutePath)
                        } else {
                            partFile.delete()
                            _state.value = UpdateDownloadState.Error("Checksum verification failed")
                        }
                        return@execute
                    }

                    if (status != HttpStatusCode.OK && status != HttpStatusCode.PartialContent) {
                        _state.value = UpdateDownloadState.Error("Download failed (HTTP ${status.value})")
                        return@execute
                    }

                    val append = status == HttpStatusCode.PartialContent && existingBytes > 0L
                    val contentLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: -1L
                    val totalBytes = if (append && contentLength > 0L) existingBytes + contentLength else contentLength
                    var downloaded = if (append) existingBytes else 0L

                    _state.value = UpdateDownloadState.Downloading(downloaded, totalBytes)

                    val channel = response.bodyAsChannel()
                    val buffer = ByteArray(16 * 1024)
                    FileOutputStream(partFile, append).use { fos ->
                        while (!channel.isClosedForRead) {
                            val read = channel.readAvailable(buffer, 0, buffer.size)
                            if (read < 0) break
                            if (read == 0) continue
                            fos.write(buffer, 0, read)
                            downloaded += read
                            _state.value = UpdateDownloadState.Downloading(downloaded, totalBytes)
                        }
                    }

                    if (!isDownloadComplete(downloaded, totalBytes)) {
                        _state.value = UpdateDownloadState.Error(
                            "Connection interrupted ($downloaded / $totalBytes bytes). Tap Resume Download.",
                        )
                        return@execute
                    }

                    _state.value = UpdateDownloadState.Verifying
                    if (verifySha256(partFile, expectedSha256)) {
                        if (finalFile.exists()) finalFile.delete()
                        partFile.renameTo(finalFile)
                        _state.value = UpdateDownloadState.Ready(finalFile.absolutePath)
                    } else {
                        partFile.delete()
                        _state.value = UpdateDownloadState.Error("Checksum verification failed")
                    }
                }
            }.onFailure { e ->
                _state.value = UpdateDownloadState.Error(e.message ?: "Download interrupted")
            }
        }
    }

    actual fun canAutoInstall(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            context.packageManager.canRequestPackageInstalls() &&
            ownsUpdates()

    private fun ownsUpdates(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            runCatching {
                context.packageManager
                    .getInstallSourceInfo(context.packageName)
                    .updateOwnerPackageName
                    .let { it == null || it == context.packageName }
            }.getOrDefault(false)

    actual fun installOrApply(onFallbackOpenUrl: (String) -> Unit, fallbackUrl: String) {
        val ready = _state.value as? UpdateDownloadState.Ready
        if (ready == null) {
            onFallbackOpenUrl(fallbackUrl)
            return
        }
        val file = File(ready.filePath)
        if (!file.exists() || file.length() <= 0L) {
            onFallbackOpenUrl(fallbackUrl)
            return
        }
        if (installViaPackageInstaller(file)) return

        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.FileProvider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            onFallbackOpenUrl(fallbackUrl)
        }
    }

    private fun installViaPackageInstaller(file: File): Boolean {
        val installer = context.packageManager.packageInstaller
        var sessionId = -1
        return runCatching {
            val params =
                PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(context.packageName)
                    setSize(file.length())
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                    }
                }
            sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                file.inputStream().use { input ->
                    session.openWrite("base.apk", 0, file.length()).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
                val flags =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                    } else {
                        PendingIntent.FLAG_UPDATE_CURRENT
                    }
                val callback =
                    PendingIntent.getBroadcast(
                        context,
                        sessionId,
                        Intent(context, UpdateInstallReceiver::class.java),
                        flags,
                    )
                session.commit(callback.intentSender)
            }
            true
        }.onFailure {
            if (sessionId >= 0) {
                runCatching { installer.abandonSession(sessionId) }
            }
        }.getOrDefault(false)
    }

    internal fun onPackageInstallResult(status: Int, message: String?) {
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> _state.value = UpdateDownloadState.Idle
            PackageInstaller.STATUS_FAILURE_ABORTED -> Unit
            else -> _state.value = UpdateDownloadState.Error(message ?: "PackageInstaller failed ($status)")
        }
    }

    actual fun reset() {
        downloadJob?.cancel()
        downloadJob = null
        _state.value = UpdateDownloadState.Idle
    }

    private fun verifySha256(file: File, expectedSha256: String): Boolean {
        if (expectedSha256.isBlank() || !file.exists() || file.length() <= 0L) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { fis ->
            val buf = ByteArray(16 * 1024)
            var read: Int
            while (fis.read(buf).also { read = it } != -1) {
                digest.update(buf, 0, read)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        return actual.equals(expectedSha256.trim(), ignoreCase = true)
    }
}

class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirmIntent = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            if (confirmIntent != null) {
                confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(confirmIntent) }
            }
            return
        }
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        PlatformUpdater.onPackageInstallResult(status, message)
    }
}
