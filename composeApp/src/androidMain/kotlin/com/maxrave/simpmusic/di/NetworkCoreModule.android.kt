package com.maxrave.simpmusic.di

import com.maxrave.domain.data.model.network.NetworkArbitrator
import com.maxrave.domain.data.model.network.TrafficClass
import com.maxrave.media3.network.ArbitrationInterceptor
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.mp.KoinPlatform
import java.util.concurrent.TimeUnit

val ROOT_OKHTTP_QUALIFIER = named("root_okhttp")

private fun createRootOkHttpClient(): OkHttpClient {
    val dispatcher = Dispatcher().apply {
        maxRequests = 32
        maxRequestsPerHost = 6
    }
    return OkHttpClient.Builder()
        .dispatcher(dispatcher)
        .connectionPool(ConnectionPool(8, 5L, TimeUnit.MINUTES))
        .addInterceptor { chain ->
            val arbitrator =
                runCatching { KoinPlatform.getKoin().getOrNull<NetworkArbitrator>() }
                    .getOrNull()
                    ?: return@addInterceptor chain.proceed(chain.request())
            ArbitrationInterceptor(arbitrator, defaultClass = TrafficClass.P4_BACKGROUND).intercept(chain)
        }
        .retryOnConnectionFailure(true)
        .build()
}

actual val networkCoreModule: Module = module {
    single<OkHttpClient>(ROOT_OKHTTP_QUALIFIER) {
        createRootOkHttpClient()
    }
}

object SharedOkHttpProvider {
    @Volatile
    private var fallbackRoot: OkHttpClient? = null

    fun rootClient(): OkHttpClient =
        runCatching { KoinPlatform.getKoin().getOrNull<OkHttpClient>(ROOT_OKHTTP_QUALIFIER) }
            .getOrNull()
            ?: (fallbackRoot ?: synchronized(this) {
                fallbackRoot ?: createRootOkHttpClient().also { fallbackRoot = it }
            })

    fun newDerivedClient(configure: OkHttpClient.Builder.() -> Unit = {}): OkHttpClient =
        rootClient().newBuilder().apply(configure).build()
}
