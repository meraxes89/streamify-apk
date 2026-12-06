package com.maxrave.simpmusic.di

import org.koin.core.module.Module

/**
 * Shared root network-pool DI module. On Android and Desktop JVM, provides a
 * single `OkHttpClient` (`named("root_okhttp")`) so Coil, Ktor `OkHttp`
 * engines, and platform updaters share one `ConnectionPool`, `Dispatcher`, and `Dns`
 * instead of spawning duplicate thread pools.
 */
expect val networkCoreModule: Module
