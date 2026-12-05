package com.maxrave.simpmusic.di

import org.koin.core.context.loadKoinModules
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class KoinLazyModuleLoadingTest {
    @AfterTest
    fun tearDown() {
        stopKoin()
    }

    @Test
    fun loadKoinModulesOutsideStartKoinDefersCreatedAtStartSingletonsUntilResolved() {
        var createdCount = 0
        val eagerModule =
            module {
                single(createdAtStart = true) {
                    createdCount++
                    "eager-value"
                }
            }

        val koin = startKoin {}.koin
        loadKoinModules(eagerModule)

        assertEquals(0, createdCount, "createdAtStart singleton must not run during loadKoinModules outside startKoin")

        val resolved: String = koin.get()
        assertEquals("eager-value", resolved)
        assertEquals(1, createdCount)
    }
}
