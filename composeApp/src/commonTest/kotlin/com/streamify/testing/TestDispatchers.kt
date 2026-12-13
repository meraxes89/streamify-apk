package com.streamify.testing

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain

/**
 * Holder for the two dispatcher shapes #615 names — [standard] (a
 * scheduler-driven [TestDispatcher]: advanceUntilIdle/runCurrent steer
 * execution) and [unconfined] (an eager [TestDispatcher] for in-order runs
 * of ViewModels that never suspend in their init block).
 *
 * Pass the holder's scheduler to `runTest(...)` so virtual time and the
 * Main dispatcher share one clock:
 *
 * ```kotlin
 * private val dispatchers = TestDispatchers()
 * @BeforeTest fun setUp() = dispatchers.installAsMain()
 * @AfterTest fun tearDown() = dispatchers.resetMain()
 * ... = runTest(dispatchers.standard.scheduler) { ... }
 * ```
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TestDispatchers(
    val standard: TestDispatcher = StandardTestDispatcher(),
    val unconfined: TestDispatcher = UnconfinedTestDispatcher(),
) {
    /** The scheduler backing [standard] — pass to `runTest` for one virtual clock. */
    val scheduler = standard.scheduler

    /** Installs [standard] as `Dispatchers.Main` for this test. */
    fun installAsMain() {
        Dispatchers.setMain(standard)
    }

    /** Restores the real Main dispatcher. */
    fun resetMain() {
        Dispatchers.resetMain()
    }
}

/**
 * Main-dispatcher lifecycle for ViewModel / repository coroutine tests
 * (#615): the KMP equivalent of AndroidX's `MainDispatcherRule`. kotlin.test
 * has no JUnit `TestRule`, so wire the rule into the test's own lifecycle:
 *
 * ```kotlin
 * private val rule = MainDispatcherRule()
 *
 * @BeforeTest fun setUp() = rule.setUp()
 * @AfterTest fun tearDown() = rule.tearDown()
 * ```
 *
 * [scheduler] is what to pass to `runTest(...)`; [dispatchers] exposes the
 * unconfined variant for eager child coroutines.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    val dispatchers: TestDispatchers = TestDispatchers(),
) {
    /** The scheduler shared by Main and `runTest` — pass to `runTest(...)`. */
    val scheduler = dispatchers.scheduler

    /** The Main dispatcher installed by [setUp]. */
    val mainDispatcher: TestDispatcher = dispatchers.standard

    /** Installs the standard test dispatcher as `Dispatchers.Main`; call from `@BeforeTest`. */
    fun setUp() {
        dispatchers.installAsMain()
    }

    /** Restores the real Main dispatcher; call from `@AfterTest`. */
    fun tearDown() {
        dispatchers.resetMain()
    }
}
