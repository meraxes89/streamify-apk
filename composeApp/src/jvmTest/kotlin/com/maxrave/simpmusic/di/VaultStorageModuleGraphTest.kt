package com.maxrave.simpmusic.di

import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.ListenTogetherRepository
import com.maxrave.domain.repository.SongRepository
import com.streamify.analytics.PlaybackAnalyticsRecorder
import com.streamify.playback.PlaybackOriginGate
import com.streamify.supabase.SupabaseClient
import com.streamify.vault.api.VaultApi
import com.streamify.vault.db.VaultDatabase
import com.streamify.vault.di.VaultEndpointConfig
import com.streamify.vault.spi.VaultAuthTokenPort
import com.streamify.vault.spi.VaultLocalFileStore
import com.streamify.vault.spi.VaultTransferScheduler
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.serialization.json.Json
import org.koin.core.annotation.KoinInternalApi
import org.koin.core.module.flatten
import org.koin.test.verify.verify
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Static Koin DI graph verification (`Module.verify()`) for [vaultIntegrationModule]
 * and its included `vaultStorageModule` + `platformVaultStorageModule` bindings.
 */
@OptIn(KoinInternalApi::class)
class VaultStorageModuleGraphTest {
    @Test
    fun vaultIntegrationModuleClosesWithSupabaseAndOptionalPlatformBindings() {
        vaultIntegrationModule.verify(extraTypes = externalDependencySurface)
    }

    @Test
    fun vaultIntegrationModuleIncludesVaultStorageSubmodules() {
        assertTrue(
            vaultIntegrationModule.includedModules.isNotEmpty(),
            "vaultIntegrationModule must include vaultStorageModule",
        )
        flatten(listOf(vaultIntegrationModule)).forEach { module ->
            module.verify(extraTypes = externalDependencySurface)
        }
    }

    private companion object {
        val externalDependencySurface: List<KClass<*>> =
            listOf(
                Boolean::class,
                Int::class,
                String::class,
                Set::class,
                java.io.File::class,
                okio.FileSystem::class,
                Function0::class,
                SupabaseClient::class,
                VaultEndpointConfig::class,
                VaultAuthTokenPort::class,
                VaultDatabase::class,
                VaultTransferScheduler::class,
                VaultLocalFileStore::class,
                VaultApi::class,
                PlaybackOriginGate::class,
                PlaybackAnalyticsRecorder::class,
                ListenTogetherRepository::class,
                DataStoreManager::class,
                SongRepository::class,
                HttpClient::class,
                Json::class,
                CoroutineDispatcher::class,
            )
    }
}