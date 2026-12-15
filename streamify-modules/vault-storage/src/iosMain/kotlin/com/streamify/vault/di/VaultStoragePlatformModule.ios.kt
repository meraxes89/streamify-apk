package com.streamify.vault.di

import com.streamify.vault.api.VaultCapabilities
import com.streamify.vault.platform.UnsupportedIosCryptoEngine
import com.streamify.vault.platform.UnsupportedIosRandomAccessSource
import com.streamify.vault.platform.UnsupportedIosThumbnailGenerator
import com.streamify.vault.platform.UnsupportedIosVaultExportPort
import com.streamify.vault.platform.UnsupportedIosVaultKeystore
import com.streamify.vault.platform.UnsupportedIosVaultLocalFileStore
import com.streamify.vault.platform.UnsupportedIosVaultSqlDriverFactory
import com.streamify.vault.platform.iosVaultCapabilities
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
        single<VaultCapabilities> { iosVaultCapabilities }
        single<CryptoEnginePort> { UnsupportedIosCryptoEngine() }
        single<PlatformVaultKeystore> { UnsupportedIosVaultKeystore() }
        single<VaultSqlDriverFactory> { UnsupportedIosVaultSqlDriverFactory() }
        single<VaultLocalFileStore> { UnsupportedIosVaultLocalFileStore() }
        single<PlatformRandomAccessSource> { UnsupportedIosRandomAccessSource() }
        single<PlatformThumbnailGenerator> { UnsupportedIosThumbnailGenerator() }
        single<VaultExportPort> { UnsupportedIosVaultExportPort() }
    }