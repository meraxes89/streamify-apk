package com.maxrave.simpmusic.expect

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CiOfflineTest {
    @Test
    fun policySkipsAllRemoteBootWorkOnlyWhenEnabled() {
        assertTrue(CiOfflinePolicy.skipSduiNetwork(enabled = true))
        assertTrue(CiOfflinePolicy.skipGreetingSync(enabled = true))

        assertFalse(CiOfflinePolicy.skipSduiNetwork(enabled = false))
        assertFalse(CiOfflinePolicy.skipGreetingSync(enabled = false))
    }
}
