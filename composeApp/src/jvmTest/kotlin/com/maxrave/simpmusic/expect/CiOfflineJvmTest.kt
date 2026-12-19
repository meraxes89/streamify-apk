package com.maxrave.simpmusic.expect

import org.junit.Assert.assertEquals
import org.junit.Test

class CiOfflineJvmTest {
    // Tests the JVM actual (`CiOffline.jvm.kt`), which reads streamify.ciOffline.
    // `CiOffline.android.kt` uses the identical expression (Android runtime
    // publication from BuildConfig.CI_OFFLINE_SEED is exercised in Tier 1).
    // Lives in jvmTest because java.lang.System is unavailable in commonTest.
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