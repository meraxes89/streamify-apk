package com.streamify.testing

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest

/**
 * Holder for the two dispatcher shapes #615 names — [StandardTestDispatcher]
 * for scheduler-driven suites (advanceUntilIdle/runCurrent steer execution)
 * and [UnconfinedTestDispatcher] for eager, in-order runs of ViewModels that
 * never suspend in their init block.
 *
 * Shared by both lifecycle helpers below; pass the holder to
 * `runTest(dispatchers.standard.scheduler)` so virtual time and the Main
 * dispatcher share one scheduler.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TestDispatchers(
    val standard: StandardTestDispatcher = StandardTestDispatcher(),
    val unconfined: UnconfinedTestDispatcher = UnconfinedTestDispatcher(),
) {
    /** The dispatcher to install as `Dispatchers.Main` for this test. */
    val main: StandardTestDispatcher = standard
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
 * [mainDispatcher] is the scheduler to pass to `runTest(...)`; [dispatchers]
 * exposes the unconfined variant for eager child coroutines.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    val dispatchers: TestDispatchers = TestDispatchers(),
) {
    /** The dispatcher installed as Main; also the `runTest` scheduler. */
    val mainDispatcher: StandardTestDispatcher = dispatchers.main

    /** Installs [mainDispatcher] as `Dispatchers.Main`; call from `@BeforeTest`. */
    fun setUp() {
        Dispatchers.setMain(dispatchers.main)
    }

    /** Restores the real Main dispatcher; call from `@AfterTest`. */
    fun tearDown() {
        Dispatchers.resetMain()
    }
}
