package com.streamify.vault.di

import android.content.Context
import com.streamify.vault.api.VaultCapabilities
import com.streamify.vault.api.VaultFeature
import com.streamify.vault.data.crypto.LibsodiumCryptoEngine
import com.streamify.vault.platform.AndroidRandomAccessSource
import com.streamify.vault.platform.AndroidThumbnailGenerator
import com.streamify.vault.platform.AndroidVaultExportPort
import com.streamify.vault.platform.AndroidVaultKeystore
import com.streamify.vault.platform.AndroidVaultSqlDriverFactory
import com.streamify.vault.platform.AndroidVaultTransferScheduler
import com.streamify.vault.platform.OkioVaultLocalFileStore
import com.streamify.vault.spi.CryptoEnginePort
import com.streamify.vault.spi.PlatformRandomAccessSource
import com.streamify.vault.spi.PlatformThumbnailGenerator
import com.streamify.vault.spi.PlatformVaultKeystore
import com.streamify.vault.spi.VaultExportPort
import com.streamify.vault.spi.VaultLocalFileStore
import com.streamify.vault.spi.VaultSqlDriverFactory
import com.streamify.vault.spi.VaultTransferScheduler
import org.koin.core.module.Module
import org.koin.dsl.module
import java.io.File

actual val platformVaultStorageModule: Module =
    module {
        single {
            VaultCapabilities(
                supported = true,
                features = VaultFeature.entries.toSet(),
            )
        }
        single<CryptoEnginePort> { LibsodiumCryptoEngine() }
        single<PlatformVaultKeystore> { AndroidVaultKeystore(get()) }
        single<VaultSqlDriverFactory> { AndroidVaultSqlDriverFactory(get()) }
        single<VaultLocalFileStore> {
            val ctx: Context = get()
            OkioVaultLocalFileStore(File(ctx.filesDir, "vault_v3").absolutePath)
        }
        single<PlatformRandomAccessSource> { AndroidRandomAccessSource(get(), get()) }
        single<PlatformThumbnailGenerator> { AndroidThumbnailGenerator(get()) }
        single<VaultTransferScheduler> { AndroidVaultTransferScheduler(get()) }
        single<VaultExportPort> { AndroidVaultExportPort(get()) }
    }