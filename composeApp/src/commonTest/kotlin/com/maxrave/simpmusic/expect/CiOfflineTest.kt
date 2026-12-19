package com.maxrave.simpmusic.expect

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CiOfflineTest {
    @Test
    fun policySkipsAllRemoteBootWorkOnlyWhenEnabled() {
        assertTrue(CiOfflinePolicy.skipSduiNetwork(enabled = true))
        assertTrue(CiOfflinePolicy.skipGreetingSync(enabled = true))
        assertTrue(CiOfflinePolicy.skipUpdateCheck(enabled = true))
        assertTrue(CiOfflinePolicy.skipBackgroundSync(enabled = true))

        assertFalse(CiOfflinePolicy.skipSduiNetwork(enabled = false))
        assertFalse(CiOfflinePolicy.skipGreetingSync(enabled = false))
        assertFalse(CiOfflinePolicy.skipUpdateCheck(enabled = false))
        assertFalse(CiOfflinePolicy.skipBackgroundSync(enabled = false))
    }
}
