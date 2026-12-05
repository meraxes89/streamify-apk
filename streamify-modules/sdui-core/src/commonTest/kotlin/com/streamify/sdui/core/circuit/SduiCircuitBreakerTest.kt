/**
 * Tests for [SduiCircuitBreaker]: threshold crossing (the single true return), scoping by
 * (screenId, revision, appVersionCode), success re-arming, app-version un-poisoning in both
 * directions, resetAll, and persistence of the "sdui.breaker.index" DEVICE_PERSISTED key
 * across instances.
 */
package com.streamify.sdui.core.circuit

import com.streamify.sdui.contract.SduiStateScope
import com.streamify.sdui.core.fakes.FakeClock
import com.streamify.sdui.core.fakes.FakeStoragePort
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SduiCircuitBreakerTest {

    private val clock = FakeClock()

    // ------------------------------------------------------------- threshold & crossing

    @Test
    fun `failures below the threshold do not poison and the crossing returns true exactly once`() = runTest {
        val breaker = SduiCircuitBreaker(FakeStoragePort(), clock, failureThreshold = 3)

        assertFalse(breaker.isPoisoned("home", 3, 71), "nothing has failed yet")
        assertFalse(breaker.onFailure("home", 3, 71), "failure 1 is below the threshold")
        assertFalse(breaker.isPoisoned("home", 3, 71))
        assertFalse(breaker.onFailure("home", 3, 71), "failure 2 is below the threshold")
        assertFalse(breaker.isPoisoned("home", 3, 71))
        assertTrue(breaker.onFailure("home", 3, 71), "failure 3 crosses the threshold")
        assertTrue(breaker.isPoisoned("home", 3, 71))
        assertFalse(breaker.onFailure("home", 3, 71), "failure 4 does not cross again")
        assertTrue(breaker.isPoisoned("home", 3, 71))
    }

    @Test
    fun `poisonedRevisions lists the screenId-revision-appVersionCode triple`() = runTest {
        val breaker = SduiCircuitBreaker(FakeStoragePort(), clock, failureThreshold = 3)

        repeat(3) { breaker.onFailure("home", 3, 71) }

        assertEquals(listOf("home|3|71"), breaker.poisonedRevisions())
    }

    // ------------------------------------------------------------- success re-arming

    @Test
    fun `onSuccess clears the recorded failures`() = runTest {
        val breaker = SduiCircuitBreaker(FakeStoragePort(), clock, failureThreshold = 3)

        repeat(2) { breaker.onFailure("home", 3, 71) }
        breaker.onSuccess("home", 3, 71)

        assertFalse(breaker.isPoisoned("home", 3, 71))
        assertEquals(emptyList(), breaker.poisonedRevisions())
        // the count starts from zero again after the success
        assertFalse(breaker.onFailure("home", 3, 71))
        assertFalse(breaker.isPoisoned("home", 3, 71))
    }

    @Test
    fun `onSuccess re-arms an already poisoned revision`() = runTest {
        val breaker = SduiCircuitBreaker(FakeStoragePort(), clock, failureThreshold = 3)

        repeat(3) { breaker.onFailure("home", 3, 71) }
        assertTrue(breaker.isPoisoned("home", 3, 71))
        breaker.onSuccess("home", 3, 71)

        assertFalse(breaker.isPoisoned("home", 3, 71), "a single success un-poisons the revision")
    }

    // ------------------------------------------------------------- scoping

    @Test
    fun `different revisions of the same screen are independent`() = runTest {
        val breaker = SduiCircuitBreaker(FakeStoragePort(), clock, failureThreshold = 3)

        repeat(3) { breaker.onFailure("home", 3, 71) }

        assertTrue(breaker.isPoisoned("home", 3, 71))
        assertFalse(breaker.isPoisoned("home", 4, 71), "the poison verdict pins the failing revision")
        assertEquals(listOf("home|3|71"), breaker.poisonedRevisions())
    }

    @Test
    fun `different app version codes are independent`() = runTest {
        val breaker = SduiCircuitBreaker(FakeStoragePort(), clock, failureThreshold = 3)

        repeat(3) { breaker.onFailure("home", 3, 71) }

        assertFalse(breaker.isPoisoned("home", 3, 72), "failure counts are scoped to the app build")
    }

    // ------------------------------------------------------------- app-version un-poisoning

    @Test
    fun `a newer app version un-poisons older-build entries`() = runTest {
        val breaker = SduiCircuitBreaker(FakeStoragePort(), clock, failureThreshold = 3)

        repeat(3) { breaker.onFailure("home", 3, 71) }
        breaker.onAppVersionChanged(72)

        assertFalse(breaker.isPoisoned("home", 3, 71), "71 < 72: the new build retries the revision")
        assertEquals(emptyList(), breaker.poisonedRevisions())
    }

    @Test
    fun `an older app version keeps the entry`() = runTest {
        val breaker = SduiCircuitBreaker(FakeStoragePort(), clock, failureThreshold = 3)

        repeat(3) { breaker.onFailure("home", 3, 71) }
        breaker.onAppVersionChanged(70)

        assertTrue(breaker.isPoisoned("home", 3, 71), "71 >= 70: the entry survives a downgrade report")
    }

    // ------------------------------------------------------------- reset & persistence

    @Test
    fun `resetAll clears memory and the persisted index`() = runTest {
        val storage = FakeStoragePort()
        val breaker = SduiCircuitBreaker(storage, clock, failureThreshold = 3)

        repeat(3) { breaker.onFailure("home", 3, 71) }
        breaker.resetAll()

        assertFalse(breaker.isPoisoned("home", 3, 71))
        assertEquals(emptyList(), breaker.poisonedRevisions())
        assertNull(storage.scoped[SduiStateScope.DEVICE_PERSISTED]?.get("sdui.breaker.index"), "the persisted index blob is deleted")
        // a fresh instance must not resurrect the deleted blob either
        assertFalse(SduiCircuitBreaker(storage, clock, failureThreshold = 3).isPoisoned("home", 3, 71))
    }

    @Test
    fun `a new breaker instance hydrates the persisted index`() = runTest {
        val storage = FakeStoragePort()

        // three separate instances each record one failure against the SAME persisted index
        repeat(3) { SduiCircuitBreaker(storage, clock, failureThreshold = 3).onFailure("home", 3, 71) }

        val persisted = storage.scoped[SduiStateScope.DEVICE_PERSISTED]?.get("sdui.breaker.index")
        assertTrue(persisted != null && persisted.contains("\"home|3|71\":3"), "the index blob carries the key with its count")

        val fresh = SduiCircuitBreaker(storage, clock, failureThreshold = 3)
        assertTrue(fresh.isPoisoned("home", 3, 71), "the poison verdict survives a restart")
        assertEquals(listOf("home|3|71"), fresh.poisonedRevisions())
    }
}
