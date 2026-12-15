package com.streamify.vault.di

import com.streamify.vault.api.VaultCapabilities
import com.streamify.vault.api.VaultFeature
import com.streamify.vault.data.crypto.LibsodiumCryptoEngine
import com.streamify.vault.platform.DesktopThumbnailGenerator
import com.streamify.vault.platform.DesktopVaultKeystore
import com.streamify.vault.platform.DesktopVaultSqlDriverFactory
import com.streamify.vault.platform.JvmVaultExportPort
import com.streamify.vault.platform.OkioVaultLocalFileStore
import com.streamify.vault.spi.CryptoEnginePort
import com.streamify.vault.spi.LocalFileStoreRandomAccessSource
import com.streamify.vault.spi.PlatformRandomAccessSource
import com.streamify.vault.spi.PlatformThumbnailGenerator
import com.streamify.vault.spi.PlatformVaultKeystore
import com.streamify.vault.spi.VaultExportPort
import com.streamify.vault.spi.VaultLocalFileStore
import com.streamify.vault.spi.VaultSqlDriverFactory
import org.koin.core.module.Module
import org.koin.dsl.module
import java.io.File

actual val platformVaultStorageModule: Module =
    module {
        single {
            VaultCapabilities(
                supported = true,
                features = VaultFeature.entries.toSet() - VaultFeature.HARDWARE_KEY_CACHE,
            )
        }
        single<CryptoEnginePort> { LibsodiumCryptoEngine() }
        single<PlatformVaultKeystore> { DesktopVaultKeystore() }
        single<VaultSqlDriverFactory> { DesktopVaultSqlDriverFactory() }
        single<VaultLocalFileStore> {
            val filesDir = File(System.getProperty("user.home", "."), ".streamify/vault/files")
            OkioVaultLocalFileStore(filesDir.absolutePath)
        }
        single<PlatformRandomAccessSource> { LocalFileStoreRandomAccessSource(get()) }
        single<PlatformThumbnailGenerator> { DesktopThumbnailGenerator() }
        single<VaultExportPort> { JvmVaultExportPort() }
    }