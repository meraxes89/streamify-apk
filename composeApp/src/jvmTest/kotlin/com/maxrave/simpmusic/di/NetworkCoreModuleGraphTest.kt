package com.maxrave.simpmusic.di

import okhttp3.OkHttpClient
import org.koin.core.context.loadKoinModules
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Koin graph verification for [networkCoreModule] (#618): the JVM actual
 * must bind exactly one named root `OkHttpClient` under
 * `ROOT_OKHTTP_QUALIFIER`, and every derived client (the SharedOkHttpProvider
 * path Coil/Ktor/updater use) must share the root's connection pool and
 * dispatcher instead of spawning duplicate thread pools.
 *
 * Runs a real (throwaway) Koin application per test; [SharedOkHttpProvider]
 * must resolve the root through Koin when one is running, falling back to
 * its own root only outside a graph — both paths are pinned here.
 */
class NetworkCoreModuleGraphTest {

    @AfterTest
    fun tearDown() {
        stopKoin()
    }

    @Test
    fun networkCoreModuleBindsTheNamedRootOkHttpClient() {
        startKoin { }
        loadKoinModules(networkCoreModule)

        val root: OkHttpClient = org.koin.mp.KoinPlatform.getKoin().get(ROOT_OKHTTP_QUALIFIER)

        assertNotNull(root)
        // The Koin-resolved root and the provider's derived clients must be
        // the same instance: the provider reads the named definition.
        val derived = SharedOkHttpProvider.newDerivedClient()
        assertSame(root, SharedOkHttpProvider.rootClient(), "provider must resolve the Koin-bound root")
        assertNotSame(root, derived, "derived clients are new builders, never the root itself")
        assertSame(root.connectionPool, derived.connectionPool)
        assertSame(root.dispatcher, derived.dispatcher)
    }

    @Test
    fun providerFallsBackToItsOwnRootOutsideAKoinGraph() {
        // No Koin running: the provider must still work (it is also used
        // before startKoin in some startup orders) and stay self-consistent.
        val fallbackRoot = SharedOkHttpProvider.rootClient()
        assertNotNull(fallbackRoot)

        val derived = SharedOkHttpProvider.newDerivedClient { }
        assertSame(fallbackRoot.connectionPool, derived.connectionPool)
        assertSame(fallbackRoot.dispatcher, derived.dispatcher)

        // Once a Koin graph appears, the provider switches to the bound root.
        startKoin { }
        loadKoinModules(networkCoreModule)
        val koinRoot: OkHttpClient = org.koin.mp.KoinPlatform.getKoin().get(ROOT_OKHTTP_QUALIFIER)
        assertSame(koinRoot, SharedOkHttpProvider.rootClient())
        assertTrue(koinRoot !== fallbackRoot, "Koin root must be a distinct instance from the pre-graph fallback")
    }

    @Test
    fun everyDerivedClientSharesOnePoolAndDispatcher() {
        startKoin { }
        loadKoinModules(networkCoreModule)
        val root: OkHttpClient = org.koin.mp.KoinPlatform.getKoin().get(ROOT_OKHTTP_QUALIFIER)

        val coilLike = SharedOkHttpProvider.newDerivedClient { connectTimeout(15L, java.util.concurrent.TimeUnit.SECONDS) }
        val updaterLike = SharedOkHttpProvider.newDerivedClient { callTimeout(10L, java.util.concurrent.TimeUnit.SECONDS) }

        assertSame(root.dispatcher, coilLike.dispatcher)
        assertSame(root.dispatcher, updaterLike.dispatcher)
        assertSame(root.connectionPool, coilLike.connectionPool)
        assertSame(root.connectionPool, updaterLike.connectionPool)
    }
}
