package com.maxrave.simpmusic.di

import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertSame

class NetworkCoreModuleTest {

    @Test
    fun `derived okHttp clients share root connection pool and dispatcher`() {
        val root = SharedOkHttpProvider.rootClient()
        val coilClient = SharedOkHttpProvider.newDerivedClient {
            callTimeout(15L, TimeUnit.SECONDS)
        }
        val updaterClient = SharedOkHttpProvider.newDerivedClient {
            connectTimeout(10L, TimeUnit.SECONDS)
        }

        assertSame(root.connectionPool, coilClient.connectionPool)
        assertSame(root.dispatcher, coilClient.dispatcher)
        assertSame(root.connectionPool, updaterClient.connectionPool)
        assertSame(root.dispatcher, updaterClient.dispatcher)
    }
}
