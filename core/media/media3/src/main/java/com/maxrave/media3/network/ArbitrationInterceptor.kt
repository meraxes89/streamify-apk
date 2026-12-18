package com.maxrave.media3.network

import com.maxrave.domain.data.model.network.NetworkArbitrator
import com.maxrave.domain.data.model.network.TrafficClass
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * Thrown by [ArbitrationInterceptor] when a non-exempt speculative request
 * (e.g. a non-Saavn HEAD health probe) is cleanly shed under `CRITICAL` pressure.
 */
class BudgetShedException(
    val trafficClass: TrafficClass,
) : IOException("Request shed by NetworkArbitrator for class=$trafficClass")

/**
 * OkHttp interceptor attached ONLY to non-P0 HTTP clients.
 *
 * Tagged [TrafficClass.P0_ACTIVE_MEDIA], [TrafficClass.P0_SAAVN_SEARCH], and
 * [TrafficClass.P1_TRANSITION_MEDIA] requests always pass straight through.
 * Untagged requests default to [TrafficClass.P4_BACKGROUND].
 */
class ArbitrationInterceptor(
    private val arbitrator: NetworkArbitrator,
    private val defaultClass: TrafficClass = TrafficClass.P4_BACKGROUND,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val trafficClass = request.tag(TrafficClass::class.java) ?: defaultClass
        if (trafficClass.isExemptFromThrottling) {
            return chain.proceed(request)
        }
        if (!arbitrator.shouldAdmit(trafficClass)) {
            throw BudgetShedException(trafficClass)
        }
        return chain.proceed(request)
    }
}
