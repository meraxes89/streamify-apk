package com.maxrave.simpmusic.expect

import org.junit.Assert.assertEquals
import org.junit.Test

class CiOfflineJvmTest {
    // JVM actual reads the streamify.ciOffline system property (published by
    // SimpMusicApplication from BuildConfig.CI_OFFLINE_SEED on Android, or
    // -Dstreamify.ciOffline=true on desktop). Lives in jvmTest because
    // java.lang.System does not exist in commonTest (wasm/ios targets).
    @Test
    fun actualReadsStreamifyCiOfflineProperty() {
        val previous = System.getProperty("streamify.ciOffline")
        try {
            System.setProperty("streamify.ciOffline", "true")
            assertEquals(true, ciOfflineEnabled())
            System.setProperty("streamify.ciOffline", "false")
            assertEquals(false, ciOfflineEnabled())
        } finally {
            if (previous == null) {
                System.clearProperty("streamify.ciOffline")
            } else {
                System.setProperty("streamify.ciOffline", previous)
            }
        }
    }
}
