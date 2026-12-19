package com.maxrave.kotlinytmusicscraper.extractor

import com.maxrave.common.ITAG
import com.maxrave.domain.data.model.network.NetworkArbitrator
import com.maxrave.kotlinytmusicscraper.models.YouTubeClient
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.koin.mp.KoinPlatform
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

internal fun List<Pair<Int, String>>.hasRequiredItags(): Boolean {
    val itags = this.mapTo(HashSet()) { it.first }
    val hasAudio = ITAG.AUDIO.any { it in itags }
    val hasVideo = ITAG.VIDEO.any { it in itags }
    return hasAudio && hasVideo
}

private const val HEALTH_PROBE_CONNECT_TIMEOUT_MS = 2_500L
private const val HEALTH_PROBE_READ_TIMEOUT_MS = 3_000L

// Cap speculative inline HEAD health probes to 1 concurrent socket globally (S12 P0-2).
private val streamHealthProbeGate = Semaphore(1)

private val streamHealthCheckClient: OkHttpClient by lazy {
    OkHttpClient
        .Builder()
        .connectTimeout(HEALTH_PROBE_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(HEALTH_PROBE_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()
}

private fun resolveNetworkArbitrator(): NetworkArbitrator? =
    runCatching { KoinPlatform.getKoin().getOrNull<NetworkArbitrator>() }.getOrNull()

/**
 * HEAD-probe [healthProbeCandidates] in list order until one answers 2xx
 * (#562: previously one randomly chosen URL decided the tier, so a single
 * stale URL among healthy ones rejected the whole tier ~1-in-N of plays).
 * Gated as `P2_SPECULATIVE` with global concurrency capped at 1 (S12 P0-2).
 * Only the verdict aggregation and admission logic are shared/platform-free —
 * see [streamHealthVerdict] and [probeStreamHealth] in commonMain.
 */
internal fun List<Pair<Int, String>>.checkStreamHealth(): StreamHealthResult {
    val arbitrator = resolveNetworkArbitrator()
    if (!streamHealthProbeGate.tryAcquire(HEALTH_PROBE_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
        return StreamHealthResult.NETWORK_ERROR
    }
    return try {
        probeStreamHealth(arbitrator) { url ->
            runCatching {
                val request =
                    okhttp3.Request
                        .Builder()
                        .head()
                        .url(url)
                        .build()
                streamHealthCheckClient.newCall(request).execute().use { it.code }
            }.getOrDefault(0)
        }
    } finally {
        streamHealthProbeGate.release()
    }
}

class BraveNewPipeDownloaderImpl(
    proxy: Proxy?,
) : Downloader() {
    private val client =
        OkHttpClient
            .Builder()
            .proxy(proxy)
            .build()

    @Throws(IOException::class, ReCaptchaException::class)
    override fun execute(request: Request): Response {
        val httpMethod = request.httpMethod()
        val url = request.url()
        val headers = request.headers()
        val dataToSend = request.dataToSend()

        val requestBuilder =
            okhttp3.Request
                .Builder()
                .method(httpMethod, dataToSend?.toRequestBody())
                .url(url)
                .addHeader("User-Agent", YouTubeClient.USER_AGENT_WEB)

        headers.forEach { (headerName, headerValueList) ->
            if (headerValueList.size > 1) {
                requestBuilder.removeHeader(headerName)
                headerValueList.forEach { headerValue ->
                    requestBuilder.addHeader(headerName, headerValue)
                }
            } else if (headerValueList.size == 1) {
                requestBuilder.header(headerName, headerValueList[0])
            }
        }

        val response = client.newCall(requestBuilder.build()).execute()

        if (response.code == 429) {
            response.close()

            throw ReCaptchaException("reCaptcha Challenge requested", url)
        }

        val responseBodyToReturn = response.body?.string()

        val latestUrl = response.request.url.toString()
        return Response(response.code, response.message, response.headers.toMultimap(), responseBodyToReturn, latestUrl)
    }
}