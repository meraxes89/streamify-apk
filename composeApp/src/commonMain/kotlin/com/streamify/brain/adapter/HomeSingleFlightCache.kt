package com.streamify.brain.adapter

import com.maxrave.domain.data.model.home.HomeItem
import com.maxrave.domain.data.model.home.chart.Chart
import com.maxrave.domain.data.model.mood.Mood
import com.maxrave.domain.utils.Resource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock

private typealias HomeDataPayload = Triple<String?, List<HomeItem>, String?>

/**
 * Coalesces concurrent in-flight Home catalog requests between [HomeViewModel] and
 * [HybridCatalogAdapter] above `core/` so cold start and refresh do not duplicate
 * identical `getHomeData`, `getMoodAndMomentsData`, `getChartData`, and `getNewRelease`
 * network/parse passes.
 */
class HomeSingleFlightCache(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private data class HomeKey(
        val params: String?,
        val viewString: String,
        val songString: String,
    )

    private data class NewReleaseKey(
        val newReleaseTitle: String,
        val musicVideoTitle: String,
    )

    private val homeGroup = SingleFlightGroup<HomeKey, HomeDataPayload>(ttlMs, nowMs)
    private val moodGroup = SingleFlightGroup<Unit, Mood>(ttlMs, nowMs)
    private val chartGroup = SingleFlightGroup<String, Chart>(ttlMs, nowMs)
    private val newReleaseGroup = SingleFlightGroup<NewReleaseKey, ArrayList<HomeItem>>(ttlMs, nowMs)

    fun homeData(
        params: String?,
        viewString: String,
        songString: String,
        fetcher: () -> Flow<Resource<HomeDataPayload>>,
    ): Flow<Resource<HomeDataPayload>> =
        homeGroup.flow(HomeKey(params, viewString, songString), fetcher)

    fun moodAndMoments(
        fetcher: () -> Flow<Resource<Mood>>,
    ): Flow<Resource<Mood>> =
        moodGroup.flow(Unit, fetcher)

    fun chartData(
        countryCode: String,
        fetcher: () -> Flow<Resource<Chart>>,
    ): Flow<Resource<Chart>> =
        chartGroup.flow(countryCode, fetcher)

    fun newRelease(
        newReleaseTitle: String,
        musicVideoTitle: String,
        fetcher: () -> Flow<Resource<ArrayList<HomeItem>>>,
    ): Flow<Resource<ArrayList<HomeItem>>> =
        newReleaseGroup.flow(NewReleaseKey(newReleaseTitle, musicVideoTitle), fetcher)

    suspend fun invalidateAll() {
        homeGroup.clear()
        moodGroup.clear()
        chartGroup.clear()
        newReleaseGroup.clear()
    }

    private class SingleFlightGroup<K, V>(
        private val ttlMs: Long,
        private val nowMs: () -> Long,
    ) {
        private val mutex = Mutex()
        private val inFlight = LinkedHashMap<K, CompletableDeferred<Resource<V>>>()
        private val cache = LinkedHashMap<K, Pair<Long, Resource.Success<V>>>()

        fun flow(
            key: K,
            fetcher: () -> Flow<Resource<V>>,
        ): Flow<Resource<V>> =
            flow {
                val now = nowMs()
                var leader: CompletableDeferred<Resource<V>>? = null
                var waiter: CompletableDeferred<Resource<V>>? = null
                var cached: Resource.Success<V>? = null

                mutex.withLock {
                    val entry = cache[key]
                    if (entry != null && (now - entry.first) <= ttlMs) {
                        cached = entry.second
                    } else {
                        cache.remove(key)
                        val existing = inFlight[key]
                        if (existing != null) {
                            waiter = existing
                        } else {
                            leader = CompletableDeferred<Resource<V>>().also { inFlight[key] = it }
                        }
                    }
                }

                cached?.let {
                    emit(it)
                    return@flow
                }

                waiter?.let { deferred ->
                    emit(deferred.await())
                    return@flow
                }

                val ownDeferred = leader ?: return@flow
                var terminal: Resource<V>? = null
                try {
                    fetcher().collect { item ->
                        if (item !is Resource.Loading) {
                            terminal = item
                        }
                    }
                    val result = terminal ?: Resource.Error("Empty response")
                    if (result is Resource.Success) {
                        mutex.withLock {
                            cache[key] = nowMs() to result
                        }
                    }
                    ownDeferred.complete(result)
                    emit(result)
                } catch (e: CancellationException) {
                    ownDeferred.cancel(e)
                    throw e
                } catch (t: Throwable) {
                    val err = Resource.Error<V>(t.message ?: "Unknown error")
                    ownDeferred.complete(err)
                    emit(err)
                } finally {
                    mutex.withLock {
                        if (inFlight[key] === ownDeferred) {
                            inFlight.remove(key)
                        }
                    }
                }
            }

        suspend fun clear() {
            mutex.withLock {
                cache.clear()
            }
        }
    }

    companion object {
        const val DEFAULT_TTL_MS: Long = 15_000L
    }
}
