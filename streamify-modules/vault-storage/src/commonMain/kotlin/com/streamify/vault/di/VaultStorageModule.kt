package com.streamify.vault.di

import com.streamify.vault.api.VaultApi
import com.streamify.vault.data.DefaultVaultApi
import com.streamify.vault.data.VaultLeaseRegistry
import com.streamify.vault.data.VaultSessionKeyHolder
import com.streamify.vault.data.crypto.FramedSubchunkCipher
import com.streamify.vault.data.crypto.VaultKeyringEngine
import com.streamify.vault.data.local.VaultCatalogRepositoryImpl
import com.streamify.vault.data.remote.SupabaseVaultMetadataClient
import com.streamify.vault.data.remote.VaultGatewayClient
import com.streamify.vault.data.remote.VaultMetadataPort
import com.streamify.vault.data.sync.VaultDeltaSyncEngine
import com.streamify.vault.data.transfer.ChainedTransferManager
import com.streamify.vault.data.transfer.ChunkSlicer
import com.streamify.vault.data.transfer.PackfileArenaBuilder
import com.streamify.vault.data.transfer.ThumbnailAndPreviewManager
import com.streamify.vault.db.VaultDatabase
import com.streamify.vault.spi.StorageGatewayPort
import com.streamify.vault.spi.VaultCdnDownloadPort
import com.streamify.vault.spi.VaultExportPort
import com.streamify.vault.spi.VaultSqlDriverFactory
import com.streamify.vault.spi.VaultTransferScheduler
import org.koin.core.module.Module
import org.koin.dsl.module

data class VaultEndpointConfig(
    val supabaseUrl: String,
    val supabaseAnonKey: String,
    val gatewayBaseUrl: String = DEFAULT_GATEWAY_URL,
) {
    companion object {
        const val DEFAULT_GATEWAY_URL = "https://streamify-vault-gateway.zephyr4289.workers.dev"
    }
}

expect val platformVaultStorageModule: Module

/**
 * Core DI graph for `:streamify-vault-storage`.
 * Host app (`composeApp`) supplies [VaultEndpointConfig] and [com.streamify.vault.spi.VaultAuthTokenPort].
 */
val vaultStorageModule: Module =
    module {
        includes(platformVaultStorageModule)

        single<VaultDatabase?> {
            get<VaultSqlDriverFactory>().createDatabase()
        }

        single { FramedSubchunkCipher(get()) }
        single { VaultKeyringEngine(get()) }
        single { VaultSessionKeyHolder(get()) }
        single { VaultLeaseRegistry() }
        single { ChunkSlicer(get(), get(), get()) }
        single { PackfileArenaBuilder(get(), get(), get(), get()) }

        single<VaultMetadataPort> {
            val cfg = get<VaultEndpointConfig>()
            SupabaseVaultMetadataClient(
                supabaseUrl = cfg.supabaseUrl,
                supabaseAnonKey = cfg.supabaseAnonKey,
                authTokenPort = get(),
            )
        }

        single {
            val cfg = get<VaultEndpointConfig>()
            VaultGatewayClient(gatewayBaseUrl = cfg.gatewayBaseUrl)
        }
        single<StorageGatewayPort> { get<VaultGatewayClient>() }
        single<VaultCdnDownloadPort> { get<VaultGatewayClient>() }

        single {
            VaultDeltaSyncEngine(
                database = getOrNull(),
                metadata = get(),
                authTokenPort = get(),
            )
        }

        single {
            VaultCatalogRepositoryImpl(
                database = getOrNull(),
                authTokenPort = get(),
            )
        }

        single {
            ChainedTransferManager(
                database = getOrNull(),
                authTokenPort = get(),
                crypto = get(),
                keyringEngine = get(),
                cipher = get(),
                chunkSlicer = get(),
                packfileArenaBuilder = get(),
                thumbnailGenerator = get(),
                metadata = get(),
                gateway = get(),
                cdnDownloader = get(),
                fileStore = get(),
                syncEngine = get(),
                sessionKeyHolder = get(),
                scheduler = getOrNull<VaultTransferScheduler>(),
                sourceResolver = get(),
                leaseRegistry = get(),
            )
        }

        single {
            ThumbnailAndPreviewManager(
                database = getOrNull(),
                authTokenPort = get(),
                gateway = get(),
                cdnDownloader = get(),
                metadata = get(),
                keyringEngine = get(),
                cipher = get(),
                packfileArenaBuilder = get(),
                fileStore = get(),
                leaseRegistry = get(),
            )
        }

        single<VaultApi> {
            DefaultVaultApi(
                vaultCapabilities = get(),
                authTokenPort = get(),
                keystore = get(),
                keyringEngine = get(),
                sessionKeyHolder = get(),
                metadata = get(),
                catalog = get(),
                syncEngine = get(),
                transferManager = get(),
                previewManager = get(),
                leaseRegistry = get(),
                fileStore = get(),
                exportPort = get<VaultExportPort>(),
            )
        }
    }