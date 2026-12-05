package com.streamify.sdui

import com.streamify.sdui.contract.SduiStateScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SduiAdaptersTest {

    @Test
    fun sha256HexMatchesNistVectors() {
        val crypto = SduiCryptoAdapter()
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            crypto.sha256Hex(ByteArray(0)),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            crypto.sha256Hex("abc".encodeToByteArray()),
        )
    }

    @Test
    fun ed25519VerifyRejectsMalformedLengthsAndInvalidSig() {
        val crypto = SduiCryptoAdapter()
        assertFalse(crypto.ed25519Verify(ByteArray(16), "hello".encodeToByteArray(), ByteArray(64)))
        assertFalse(crypto.ed25519Verify(ByteArray(32), "hello".encodeToByteArray(), ByteArray(32)))
        assertFalse(crypto.ed25519Verify(ByteArray(32), "hello".encodeToByteArray(), ByteArray(64)))
    }

    @Test
    fun dataStoreStorageAdapterIsolatesScopesAndClearsBlobsByPrefix() = runTest {
        val storage = DataStoreSduiStorageAdapter(dataStoreManager = null)
        storage.write(SduiStateScope.DEVICE_PERSISTED, "k1", "device")
        storage.write(SduiStateScope.PROFILE_PERSISTED, "k1", "profile")

        assertEquals("device", storage.read(SduiStateScope.DEVICE_PERSISTED, "k1"))
        assertEquals("profile", storage.read(SduiStateScope.PROFILE_PERSISTED, "k1"))

        storage.clear(SduiStateScope.DEVICE_PERSISTED)
        assertNull(storage.read(SduiStateScope.DEVICE_PERSISTED, "k1"))
        assertEquals("profile", storage.read(SduiStateScope.PROFILE_PERSISTED, "k1"))

        storage.writeBlob("sdui.bundle.home", "{home}")
        storage.writeBlob("sdui.bundle.search", "{search}")
        storage.writeBlob("sdui.other.keep", "{keep}")
        storage.clearBlobs("sdui.bundle.")

        assertNull(storage.readBlob("sdui.bundle.home"))
        assertNull(storage.readBlob("sdui.bundle.search"))
        assertEquals("{keep}", storage.readBlob("sdui.other.keep"))
    }

    @Test
    fun composeStringResAdapterFormatsPositionalArgsAndReturnsNullWhenMissing() {
        val res = ComposeStringResAdapter(
            lookup = mapOf("greeting" to "Hello %1\$s, %2\$s tracks"),
        )
        assertEquals("Hello Alice, 12 tracks", res.resolve("greeting", "en", listOf("Alice", "12")))
        assertNull(res.resolve("missing_key", "en"))
    }

    @Test
    fun runtimeConfigProvidesPinnedKeyAndDualStaticOrigins() {
        val key = SduiRuntimeConfig.DEFAULT_TRUSTED_KEYS[SduiRuntimeConfig.DEFAULT_KEY_ID]
        assertEquals(32, key?.size)
        val home = SduiRuntimeConfig.sourceFor("home")
        assertTrue(home.primaryUrl.startsWith("https://sdui.streamify.app/"))
        assertTrue(home.fallbackUrl?.startsWith("https://raw.githubusercontent.com/") == true)
    }
}
