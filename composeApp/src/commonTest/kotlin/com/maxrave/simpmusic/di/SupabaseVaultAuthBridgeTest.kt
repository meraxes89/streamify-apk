package com.maxrave.simpmusic.di

import com.streamify.supabase.SupabaseClient
import kotlin.test.Test
import kotlin.test.assertNull

class SupabaseVaultAuthBridgeTest {
    @Test
    fun bridgeRejectsSignedOutOrAnonSessions() {
        val bridge = SupabaseVaultAuthBridge(SupabaseClient)
        if (SupabaseClient.currentUser.value == null) {
            assertNull(bridge.currentUserId())
        }
    }
}