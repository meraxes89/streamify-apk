package com.streamify.vault.di

import com.streamify.vault.api.VaultCapabilities
import com.streamify.vault.platform.UnsupportedCryptoEngine
import com.streamify.vault.platform.UnsupportedRandomAccessSource
import com.streamify.vault.platform.UnsupportedThumbnailGenerator
import com.streamify.vault.platform.UnsupportedVaultExportPort
import com.streamify.vault.platform.UnsupportedVaultKeystore
import com.streamify.vault.platform.UnsupportedVaultLocalFileStore
import com.streamify.vault.platform.UnsupportedVaultSqlDriverFactory
import com.streamify.vault.platform.wasmVaultCapabilities
import com.streamify.vault.spi.CryptoEnginePort
import com.streamify.vault.spi.PlatformRandomAccessSource
import com.streamify.vault.spi.PlatformThumbnailGenerator
import com.streamify.vault.spi.PlatformVaultKeystore
import com.streamify.vault.spi.VaultExportPort
import com.streamify.vault.spi.VaultLocalFileStore
import com.streamify.vault.spi.VaultSqlDriverFactory
import org.koin.core.module.Module
import org.koin.dsl.module

actual val platformVaultStorageModule: Module =
    module {
        single<VaultCapabilities> { wasmVaultCapabilities }
        single<CryptoEnginePort> { UnsupportedCryptoEngine() }
        single<PlatformVaultKeystore> { UnsupportedVaultKeystore() }
        single<VaultSqlDriverFactory> { UnsupportedVaultSqlDriverFactory() }
        single<VaultLocalFileStore> { UnsupportedVaultLocalFileStore() }
        single<PlatformRandomAccessSource> { UnsupportedRandomAccessSource() }
        single<PlatformThumbnailGenerator> { UnsupportedThumbnailGenerator() }
        single<VaultExportPort> { UnsupportedVaultExportPort() }
    }