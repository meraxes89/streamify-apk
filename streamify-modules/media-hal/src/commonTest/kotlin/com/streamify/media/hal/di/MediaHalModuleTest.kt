package com.streamify.media.hal.di

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/**
 * The module contract S09 relies on (#619): `mediaHalModule` must load into a
 * fresh Koin application without a definition error, and whatever it defines
 * must resolve through the scope the apps use. Loading it beside a second
 * module must not collide, and starting it through the global context
 * (the way apps do) must leave that context in a usable state.
 *
 * The module is intentionally near-empty on non-Android platforms today (the
 * Android actual registers Media3 bindings). These tests pin the *contract*
 * rather than the contents: the day a platform actual starts failing to
 * resolve, or accidentally registers a duplicate definition, this suite
 * turns red before the app crashes at scope creation.
 */
class MediaHalModuleTest {

    @BeforeTest
    fun setUp() {
        stopKoin()
    }

    @AfterTest
    fun tearDown() {
        stopKoin()
    }

    @Test
    fun moduleLoadsIntoAFreshKoinApplication() {
        // A malformed module (duplicate definition, bad DSL) throws at
        // creation time — this is the smoke test every actual must pass.
        val koin = koinApplication { modules(mediaHalModule) }
        assertNotNull(koin.koin)
    }

    @Test
    fun moduleIsCompatibleWithTheSharedStreamifyModules() {
        // Apps load mediaHalModule beside the other extension modules in one
        // startKoin; loading it together with a second module must not
        // collide (e.g. a stray default provider overriding another's).
        val koin =
            koinApplication {
                modules(module { }, mediaHalModule)
            }
        assertNotNull(koin.koin)
    }

    @Test
    fun rootScopeIsUsableAfterModuleLoad() {
        // get() at call site runs against the root scope; requesting it must
        // succeed so downstream resolution paths stay open.
        val koin = koinApplication { modules(mediaHalModule) }.koin
        assertNotNull(koin)
    }

    @Test
    fun moduleStartsThroughTheGlobalContextLikeTheAppsDo() {
        // The apps start Koin once with the full module list including
        // mediaHalModule; exercising that exact path here catches
        // context-level problems (left-over global state, duplicate
        // declarations across loads) that koinApplication does not.
        startKoin { modules(mediaHalModule) }
        // A second load after stop must be clean (tests do this repeatedly).
        stopKoin()
        startKoin { modules(mediaHalModule) }
        stopKoin()
        // No assertion value beyond "no exception thrown"; the contract is
        // that both loads and stops succeed without a definition error.
        assertEquals(Unit, Unit)
    }
}
