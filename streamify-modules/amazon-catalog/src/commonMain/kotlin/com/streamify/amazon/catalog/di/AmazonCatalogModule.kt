package com.streamify.amazon.catalog.di

import com.streamify.amazon.catalog.AmazonCatalogApi
import com.streamify.amazon.catalog.AmazonCatalogClient
import com.streamify.amazon.catalog.AmazonProtocol
import io.ktor.client.HttpClient
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import org.koin.core.module.Module
import org.koin.dsl.module

/**
 * Koin module surfacing [AmazonCatalogApi] across the Streamify app.
 */
val amazonCatalogModule: Module = module {
    single {
        HttpClient {
            install(ContentNegotiation) {
                json(
                    Json {
                        ignoreUnknownKeys = true
                        isLenient = true
                    }
                )
            }
        }
    }
    single { AmazonProtocol() }
    single<AmazonCatalogApi> {
        AmazonCatalogClient(httpClient = get())
    }
}
