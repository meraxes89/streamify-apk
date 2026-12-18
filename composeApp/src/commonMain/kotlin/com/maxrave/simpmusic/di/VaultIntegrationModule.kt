package com.maxrave.simpmusic.di

import com.streamify.playback.PlaybackOriginGate
import com.streamify.supabase.SupabaseClient
import com.streamify.supabase.SupabaseConfig
import com.streamify.vault.bridge.VaultPlaybackQuarantineCoordinator
import com.streamify.vault.di.VaultEndpointConfig
import com.streamify.vault.di.vaultStorageModule
import com.streamify.vault.spi.VaultAuthTokenPort
import org.koin.core.module.Module
import org.koin.dsl.module

/**
 * Bridges `:streamify-supabase` session state into `:streamify-vault-storage`
 * via [VaultAuthTokenPort] without coupling the vault module to `:streamify-supabase`.
 */
class SupabaseVaultAuthBridge(
    private val supabaseClient: SupabaseClient,
) : VaultAuthTokenPort {
    override fun currentUserId(): String? =
        supabaseClient.currentUser.value
            ?.id
            ?.takeIf { it.isNotBlank() }

    override fun currentAccessToken(): String? =
        supabaseClient.accessToken.value?.takeIf { token ->
            token.isNotBlank() && token != SupabaseConfig.ANON_KEY
        }
}

val vaultIntegrationModule: Module =
    module {
        includes(vaultStorageModule)
        single {
            VaultEndpointConfig(
                supabaseUrl = SupabaseConfig.SUPABASE_URL,
                supabaseAnonKey = SupabaseConfig.ANON_KEY,
                gatewayBaseUrl = VaultEndpointConfig.DEFAULT_GATEWAY_URL,
            )
        }
        single<VaultAuthTokenPort> { SupabaseVaultAuthBridge(get()) }
        single { PlaybackOriginGate.shared }
        single {
            VaultPlaybackQuarantineCoordinator(
                vaultApi = get(),
                originGate = get(),
                analyticsRecorder = getOrNull(),
                listenTogetherRepository = getOrNull(),
                dataStoreManager = getOrNull(),
                songRepository = getOrNull(),
                commandArbiter = getOrNull(),
            )
        }
    }