package com.maxrave.simpmusic.viewModel

import com.eygraber.uri.Uri
import com.maxrave.domain.repository.CommonRepository
import com.streamify.brain.spi.ExposureRecord
import com.streamify.brain.spi.ExposureStorePort
import kotlinx.coroutines.runBlocking
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.io.File
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class BackupExposureFlushTest {
    @Test
    fun backupNativeAbortsWhenExposureFlushFails() = runBlocking {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "backup_flush_test_${System.nanoTime()}")
        tempDir.mkdirs()
        val targetFile = File(tempDir, "out.backup")
        val failingExposureStore = object : ExposureStorePort {
            override suspend fun readRecent(sinceEpochMs: Long): List<ExposureRecord> = emptyList()
            override suspend fun append(record: ExposureRecord) {}
            override suspend fun pruneBefore(cutoffEpochMs: Long) {}
            override suspend fun flush() {
                throw IllegalStateException("disk full during exposure flush")
            }
        }
        val commonRepo = Proxy.newProxyInstance(
            CommonRepository::class.java.classLoader,
            arrayOf(CommonRepository::class.java),
        ) { _, _, _ -> null } as CommonRepository

        try {
            stopKoin()
            startKoin {
                modules(module { single<ExposureStorePort> { failingExposureStore } })
            }
            val thrown = runCatching {
                backupNative(
                    commonRepository = commonRepo,
                    uri = Uri.parse(targetFile.absolutePath),
                    backupDownloaded = false,
                )
            }.exceptionOrNull()

            assertNotNull(thrown)
            assertFalse(targetFile.exists(), "Partial backup archive must not be created when exposure flush fails")
        } finally {
            stopKoin()
            tempDir.deleteRecursively()
        }
    }
}
