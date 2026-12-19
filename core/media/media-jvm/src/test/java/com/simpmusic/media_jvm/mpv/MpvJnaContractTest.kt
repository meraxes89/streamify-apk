package com.simpmusic.media_jvm.mpv

import com.sun.jna.Pointer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test

/**
 * JNA/libmpv ABI contract (Trap 5): load the staged libmpv exactly as
 * production does (`MpvLibrary.INSTANCE`, bundled-natives search path),
 * verify the client-API major the hand-mapped structs were written
 * against, create/initialize a headless handle (vo=null, ao=null), read a
 * property back, poll one event through the `MpvEvent` struct mapping,
 * and destroy cleanly.
 *
 * Catches struct-offset drift (SIGSEGV in prod) and staged-binary breakage
 * before an installer ships. Note: this runs against the un-ProGuarded
 * `:media-jvm` JVM classes — ProGuard shrinking is covered by the packaged
 * launcher `--ci-smoke-test` boot, not by this unit test.
 *
 * Skips (Assume) locally when no libmpv is loadable; FAILS (assertNotNull)
 * when `mpv.requireNative=true` or `mpv.bundled.path` is set (CI), so a
 * staging or `dlopen` failure never masquerades as a pass.
 */
class MpvJnaContractTest {
    @Test
    fun libmpvLoadsInitializesAndAnswersHeadlessly() {
        val lib = MpvLibrary.INSTANCE
        val requireNative =
            System.getProperty("mpv.requireNative") == "true" ||
                !System.getProperty("mpv.bundled.path").isNullOrBlank()
        if (requireNative) {
            assertNotNull("libmpv failed to load despite mpv.bundled.path / mpv.requireNative", lib)
        } else {
            assumeNotNull("libmpv not loadable on this machine (stage mpv-natives or install libmpv)", lib)
        }
        val mpv = lib!!

        val version = mpv.mpv_client_api_version()
        assertEquals("client API major must stay 2 (struct layouts verified against 2.x)", 2L, version ushr 16)

        val ctx = mpv.mpv_create()
        assertNotNull("mpv_create() returned null", ctx)
        // JUnit assertNotNull has no Kotlin contract, so unwrap explicitly for the non-null Pointer APIs.
        val handle = ctx!!
        try {
            assertEquals("success", mpv.mpv_error_string(0))
            assertEquals(0, mpv.mpv_set_option_string(handle, "vo", "null"))
            assertEquals(0, mpv.mpv_set_option_string(handle, "ao", "null"))
            assertEquals(0, mpv.mpv_initialize(handle))

            val versionString = mpv.mpv_get_property_string(handle, "mpv-version")
            assertNotNull("mpv-version property must be readable", versionString)
            val text = versionString!!.getString(0)
            assertTrue("mpv-version looks wrong: $text", text.isNotBlank())
            mpv.mpv_free(versionString)

            // One event poll through the mapped struct (timeout 0 = non-blocking-ish
            // short wait). Any event id is fine; the mapping must not crash.
            val eventPtr: Pointer? = mpv.mpv_wait_event(handle, 0.5)
            if (eventPtr != null) {
                val event = MpvEvent(eventPtr)
                event.read()
                assertTrue("event_id out of range: ${event.event_id}", event.event_id in 0..30)
            }
        } finally {
            mpv.mpv_terminate_destroy(handle)
        }
    }

    @Test
    fun mpvEventStructLayoutRoundTrips() {
        // JNA contract for the hand-mapped struct: fields must preserve their
        // @Structure.FieldOrder names, offsets, and platform size. (Runs on
        // JVM module classes; packaged ProGuard shrinking is checked by smoke boot.)
        val event = MpvEvent()
        event.event_id = MpvEventId.PLAYBACK_RESTART
        event.error = -8
        event.write()
        val reread = MpvEvent(event.pointer)
        reread.read()
        assertEquals(MpvEventId.PLAYBACK_RESTART, reread.event_id)
        assertEquals(-8, reread.error)
        // LP64 mpv_event is 24 bytes; on 32-bit it would be 16 — accept either
        // exact platform size but never a shrunken/misaligned mapping.
        val size = event.size()
        assertTrue("unexpected mpv_event size $size", size == 24 || size == 16)
    }
}