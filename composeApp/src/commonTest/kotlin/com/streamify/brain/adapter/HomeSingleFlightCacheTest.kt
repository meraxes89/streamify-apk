package com.streamify.brain.adapter

import com.maxrave.domain.data.model.home.HomeItem
import com.maxrave.domain.data.model.home.chart.Artists
import com.maxrave.domain.data.model.home.chart.Chart
import com.maxrave.domain.data.model.mood.Mood
import com.maxrave.domain.utils.Resource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class HomeSingleFlightCacheTest {
    @Test
    fun concurrentHomeDataCallersShareSingleFetch() =
        runTest {
            var now = 1_000L
            val cache = HomeSingleFlightCache(ttlMs = 15_000L, nowMs = { now })
            val gate = CompletableDeferred<Unit>()
            var fetchCount = 0
            val payload = Triple("cont-1", emptyList<HomeItem>(), "bg.jpg")

            val first =
                async {
                    cache
                        .homeData(params = null, viewString = "views", songString = "song") {
                            flow {
                                fetchCount++
                                emit(Resource.Loading())
                                gate.await()
                                emit(Resource.Success(payload))
                            }
                        }.first()
                }
            val second =
                async {
                    cache
                        .homeData(params = null, viewString = "views", songString = "song") {
                            flow {
                                fetchCount++
                                emit(Resource.Success(payload))
                            }
                        }.first()
                }

            testScheduler.advanceUntilIdle()
            gate.complete(Unit)

            val res1 = first.await()
            val res2 = second.await()
            assertIs<Resource.Success<*>>(res1)
            assertIs<Resource.Success<*>>(res2)
            assertEquals(1, fetchCount)
            assertEquals("cont-1", res1.data?.first)
            assertEquals("cont-1", res2.data?.first)
        }

    @Test
    fun ttlHitAndInvalidateAllBehavior() =
        runTest {
            var now = 1_000L
            val cache = HomeSingleFlightCache(ttlMs = 10_000L, nowMs = { now })
            var fetchCount = 0

            val first =
                cache
                    .moodAndMoments {
                        flow {
                            fetchCount++
                            emit(Resource.Success(Mood(sections = emptyList())))
                        }
                    }.first()
            assertIs<Resource.Success<*>>(first)
            assertEquals(1, fetchCount)

            now = 5_000L
            val second =
                cache
                    .moodAndMoments {
                        flow {
                            fetchCount++
                            emit(Resource.Success(Mood(sections = emptyList())))
                        }
                    }.first()
            assertIs<Resource.Success<*>>(second)
            assertEquals(1, fetchCount)

            cache.invalidateAll()
            val third =
                cache
                    .moodAndMoments {
                        flow {
                            fetchCount++
                            emit(Resource.Success(Mood(sections = emptyList())))
                        }
                    }.first()
            assertIs<Resource.Success<*>>(third)
            assertEquals(2, fetchCount)
        }

    @Test
    fun errorResponseIsNotCachedAcrossRetries() =
        runTest {
            var now = 1_000L
            val cache = HomeSingleFlightCache(ttlMs = 15_000L, nowMs = { now })
            var fetchCount = 0

            val err =
                cache
                    .chartData("IN") {
                        flow {
                            fetchCount++
                            emit(Resource.Error<Chart>("network down"))
                        }
                    }.first()
            assertIs<Resource.Error<*>>(err)
            assertEquals(1, fetchCount)

            val ok =
                cache
                    .chartData("IN") {
                        flow {
                            fetchCount++
                            emit(
                                Resource.Success(
                                    Chart(
                                        artists = Artists(itemArtists = arrayListOf(), playlist = ""),
                                        countries = null,
                                        listChartItem = arrayListOf(),
                                    ),
                                ),
                            )
                        }
                    }.first()
            assertIs<Resource.Success<*>>(ok)
            assertEquals(2, fetchCount)
        }
}
