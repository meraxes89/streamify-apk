package com.maxrave.kotlinytmusicscraper.extractor

import com.maxrave.kotlinytmusicscraper.YouTube
import com.maxrave.kotlinytmusicscraper.models.ResponseContext
import com.maxrave.kotlinytmusicscraper.models.YouTubeClient
import com.maxrave.kotlinytmusicscraper.models.response.PlayerResponse
import com.maxrave.logger.Logger
import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.InnerTubeLogLevel
import com.metrolist.innertubex.InnerTubeLogger
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.cipher.RemotePlayerConfigStore
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.ExtractedStream
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.PoTokenResult
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.innertubex.extraction.TokenProviderCapabilities
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import com.metrolist.innertubex.extraction.generateClientPlaybackNonce
import com.metrolist.innertubex.extraction.strategy.PoTokenProviderKind
import com.metrolist.innertubex.models.YouTubeLocale
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Android [VideoStreamExtractor] backed by `com.metrolist.innertubex` (InnerTubeX),
 * mirroring Metrolist and BitChord's multi-client catalog, disk-cached EJS/QuickJS
 * cipher solving, optional BotGuard [PoTokenProvider], and explicit `VISIONOS_0_1`
 * hedging support.
 */
class InnerTubeXVideoExtractor(
    private val playerCacheDir: File? = null,
    private val configStore: PlayerConfigCacheStore = InMemoryPlayerConfigCacheStore,
    private val poTokenProvider: PoTokenProvider? = null,
    private val cookieProvider: () -> String? = { null },
    private val visitorDataProvider: suspend () -> String? = { null },
    private val localeProvider: () -> Pair<String, String> = { "US" to "en" },
    private val maxVideoHeight: Int = DEFAULT_MAX_VIDEO_HEIGHT,
    private val clientOverrideId: String? = null,
    okHttpClient: OkHttpClient = OkHttpClient(),
) : VideoStreamExtractor {
    interface PlayerConfigCacheStore {
        fun getString(key: String): String?

        fun getLong(key: String): Long?

        fun putString(
            key: String,
            value: String,
        )

        fun putLong(
            key: String,
            value: Long,
        )
    }

    object InMemoryPlayerConfigCacheStore : PlayerConfigCacheStore {
        private val strings = HashMap<String, String>()
        private val longs = HashMap<String, Long>()

        override fun getString(key: String): String? = strings[key]

        override fun getLong(key: String): Long? = longs[key]

        override fun putString(
            key: String,
            value: String,
        ) {
            strings[key] = value
        }

        override fun putLong(
            key: String,
            value: Long,
        ) {
            longs[key] = value
        }
    }

    private val http =
        HttpClient(OkHttp) {
            engine { preconfigured = okHttpClient }
            install(ContentNegotiation) {
                json(
                    Json {
                        ignoreUnknownKeys = true
                        explicitNulls = false
                        encodeDefaults = true
                    },
                )
            }
            install(HttpTimeout) {
                requestTimeoutMillis = 30_000
                connectTimeoutMillis = 15_000
                socketTimeoutMillis = 20_000
            }
            expectSuccess = false
        }

    private val logger =
        InnerTubeLogger { event ->
            val details =
                if (event.details.isEmpty()) {
                    ""
                } else {
                    event.details.entries.joinToString(prefix = " [", postfix = "]") { "${it.key}=${it.value}" }
                }
            val line = "ITX ${event.tag}: ${event.message}$details"
            if (event.level == InnerTubeLogLevel.INFO || event.level == InnerTubeLogLevel.DEBUG) {
                Logger.d(TAG, line)
            } else {
                Logger.w(TAG, line)
            }
        }

    private val repository =
        object : PlayerConfigRepository {
            override val enabled: Boolean = true
            override val sourceUrl: String = PLAYER_CONFIG_URL
            override val defaultSourceUrl: String = PLAYER_CONFIG_URL
            override var cachedJson: String
                get() = configStore.getString("json").orEmpty()
                set(value) {
                    configStore.putString("json", value)
                }
            override var cachedAtMs: Long
                get() = configStore.getLong("cached_at_ms") ?: 0L
                set(value) {
                    configStore.putLong("cached_at_ms", value)
                }
            override var cachedSourceUrl: String
                get() = configStore.getString("source_url").orEmpty()
                set(value) {
                    configStore.putString("source_url", value)
                }
            override var cachedEtag: String
                get() = configStore.getString("etag").orEmpty()
                set(value) {
                    configStore.putString("etag", value)
                }
        }

    private val tokenProvider =
        object : TokenProvider {
            override val capabilities: TokenProviderCapabilities =
                TokenProviderCapabilities(
                    providers =
                        if (poTokenProvider != null) {
                            setOf(PoTokenProviderKind.WEB_BOTGUARD)
                        } else {
                            emptySet()
                        },
                    usesWebView = poTokenProvider != null,
                )

            override suspend fun getPoToken(
                videoId: String,
                visitorData: String,
                cookie: String?,
            ): PoTokenResult? {
                if (poTokenProvider is LazyWebViewPoTokenProvider) {
                    val pair = poTokenProvider.mintTokenPair(videoId = videoId, visitorData = visitorData) ?: return null
                    return PoTokenResult(
                        playerRequestToken = pair.playerRequestToken,
                        streamingDataToken = pair.streamingDataToken,
                        visitorData = visitorData,
                    )
                }
                val minted = poTokenProvider?.mintToken(videoId, visitorData) ?: return null
                return PoTokenResult(
                    playerRequestToken = minted,
                    streamingDataToken = minted,
                    visitorData = visitorData,
                )
            }

            override suspend fun close() = Unit
        }

    private val innerTube = InnerTube(http, logger = logger)
    private val remoteStore = RemotePlayerConfigStore(http, repository, logger)
    private val cipherService = YouTubeCipherService(http, remoteStore, logger)
    @Volatile
    private var cacheInitialized = false
    private val extractor =
        InnerTubeExtractor(
            configParser = YtConfigParserImpl(http, innerTube, remoteStore, logger),
            cipherService = cipherService,
            innerTube = innerTube,
            tokenProvider = tokenProvider,
            logger = logger,
        )

    private suspend fun ensurePlayerCache() {
        if (!cacheInitialized && playerCacheDir != null) {
            playerCacheDir.mkdirs()
            cipherService.setPreprocessedPlayerCache(::readPlayer, ::writePlayer)
            cacheInitialized = true
        }
    }

    private val excluded = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()

    /** Warms remote player config, EJS cipher solver, and visitor identity off the hot path. */
    suspend fun prewarm() {
        val startMs = System.currentTimeMillis()
        ensurePlayerCache()
        val (gl, hl) = localeProvider()
        innerTube.cookie = cookieProvider()
        innerTube.visitorData = visitorDataProvider()
        innerTube.locale = YouTubeLocale(gl = gl, hl = hl)
        extractor.prewarm()
        Logger.d(TAG, "InnerTubeX prewarm finished in ${System.currentTimeMillis() - startMs}ms")
    }

    /** Records a refused profile for [videoId] and refreshes player configs on CDN rejection. */
    suspend fun onVideoRefused(
        videoId: String,
        profileId: String?,
    ) {
        if (!profileId.isNullOrBlank()) {
            excluded.getOrPut(videoId) { ConcurrentHashMap() }[profileId] =
                System.currentTimeMillis() + EXCLUDE_MS
        }
        runCatching { cipherService.refreshAfterStreamRejection() }
    }

    /** Clears per-video exclusion memory (e.g., after account/session change). */
    fun clearExclusions() {
        excluded.clear()
    }

    private fun excludedFor(videoId: String): Set<String> {
        val entries = excluded[videoId] ?: return emptySet()
        val now = System.currentTimeMillis()
        entries.entries.removeAll { it.value <= now }
        return entries.keys.toSet()
    }

    override suspend fun resolveVideoStreams(
        videoId: String,
        skipClients: Set<String>,
        noLogIn: Boolean,
        preferredAudioLanguage: String?,
    ): Result<YouTube.PlayerClientResult> =
        runCatching {
            ensurePlayerCache()
            val (gl, hl) = localeProvider()
            innerTube.cookie = if (noLogIn) null else cookieProvider()
            innerTube.visitorData = visitorDataProvider()
            innerTube.locale = YouTubeLocale(gl = gl, hl = hl)

            val stream =
                extractor.extract(
                    videoId = videoId,
                    hints =
                        ContentHints(
                            isAgeRestricted = true.takeIf { !noLogIn },
                            wantVideo = true,
                            maxVideoHeight = maxVideoHeight,
                            playbackClientOverrideId = clientOverrideId,
                        ).withStreamCapabilities(
                            allowHls = false,
                            allowSabr = false,
                            allowBoundedRange = true,
                        ),
                    excludedClients = excludedFor(videoId) + skipClients,
                    audioQuality = AudioQuality.LOW,
                    clientPlaybackNonce = generateClientPlaybackNonce(),
                ) ?: throw YouTube.VideoExtractionException(
                    videoId = videoId,
                    attempts =
                        listOf(
                            YouTube.ClientAttemptTrace(
                                clientName = clientOverrideId ?: "INNERTUBEX",
                                error = "returned null",
                            ),
                        ),
                )

            val videoUrl =
                stream.videoUrl?.takeIf { it.isNotBlank() }
                    ?: throw YouTube.VideoExtractionException(
                        videoId = videoId,
                        attempts =
                            listOf(
                                YouTube.ClientAttemptTrace(
                                    clientName = stream.profileId,
                                    error = "no videoUrl",
                                ),
                            ),
                    )

            toPlayerClientResult(videoId = videoId, stream = stream, videoUrl = videoUrl)
        }.onFailure { error ->
            if (error is kotlinx.coroutines.CancellationException) throw error
        }

    private fun toPlayerClientResult(
        videoId: String,
        stream: ExtractedStream,
        videoUrl: String,
    ): YouTube.PlayerClientResult {
        val headers = stream.headers
        val userAgent =
            headers.entries
                .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                ?.value
                ?: VideoTransportSpec.fromStreamUrl(videoUrl).userAgent
        val origin =
            headers.entries
                .firstOrNull { it.key.equals("Origin", ignoreCase = true) }
                ?.value
        val referer =
            headers.entries
                .firstOrNull { it.key.equals("Referer", ignoreCase = true) }
                ?.value
        val transport =
            VideoTransportSpec(
                clientName = stream.profileId.ifBlank { stream.clientName },
                clientVersion = null,
                userAgent = userAgent,
                origin = origin,
                referer = referer,
                maxRangeBytes = VideoTransportSpec.rangeBytesForClient(stream.clientName),
            )
        val width = stream.videoWidth ?: 1280
        val height = stream.videoHeight ?: 720
        val mime = stream.videoMimeType.orEmpty().ifBlank { "video/mp4" }
        val fullMime =
            if (stream.videoCodecs.isNullOrBlank()) {
                mime
            } else {
                "$mime; codecs=\"${stream.videoCodecs}\""
            }
        val format =
            PlayerResponse.StreamingData.Format(
                itag = 0,
                url = videoUrl,
                mimeType = fullMime,
                bitrate = 0,
                width = width,
                height = height,
                contentLength = null,
                quality = "${height}p",
                fps = 30,
                qualityLabel = "${height}p",
                averageBitrate = null,
                audioQuality = null,
                approxDurationMs = null,
                audioSampleRate = null,
                audioChannels = null,
                loudnessDb = null,
                lastModified = null,
                signatureCipher = null,
            )
        val response =
            PlayerResponse(
                responseContext = ResponseContext(visitorData = null, serviceTrackingParams = null),
                playabilityStatus = PlayerResponse.PlayabilityStatus(status = "OK", reason = null),
                playerConfig = null,
                streamingData =
                    PlayerResponse.StreamingData(
                        formats = emptyList(),
                        adaptiveFormats = listOf(format),
                        expiresInSeconds = 21_600,
                        hlsManifestUrl = null,
                    ),
                videoDetails = null,
                playbackTracking = null,
                captions = null,
            )
        val pseudoClient =
            YouTubeClient(
                clientName = transport.clientName,
                clientVersion = "",
                api_key = "",
                userAgent = transport.userAgent,
                origin = transport.origin,
                referer = transport.referer,
                supportsLogin = false,
            )
        return YouTube.PlayerClientResult(
            response = response,
            client = pseudoClient,
            attempts =
                listOf(
                    YouTube.ClientAttemptTrace(
                        clientName = transport.clientName,
                        playabilityStatus = "OK",
                        totalAdaptiveFormats = 1,
                        directVideoUrlCount = 1,
                    ),
                ),
            transportSpec = transport,
        )
    }

    private fun readPlayer(key: String): String? =
        playerCacheDir?.let { File(it, key) }?.takeIf { it.isFile }?.readText()

    private fun writePlayer(
        key: String,
        value: String?,
    ) {
        val dir = playerCacheDir ?: return
        val file = File(dir, key)
        if (value == null) {
            file.delete()
            return
        }
        val tmp = File(dir, "$key.tmp")
        tmp.writeText(value)
        tmp.renameTo(file)
        dir
            .listFiles()
            ?.filter { !it.name.endsWith(".tmp") }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(KEPT_PLAYERS)
            ?.forEach { it.delete() }
    }

    companion object {
        private const val TAG = "InnerTubeXVideo"
        private const val PLAYER_CONFIG_URL =
            "https://raw.githubusercontent.com/MetrolistGroup/faraday/master/registry/player_configs.json"
        private const val DEFAULT_MAX_VIDEO_HEIGHT = 1080
        private const val EXCLUDE_MS = 10 * 60 * 1_000L
        private const val KEPT_PLAYERS = 3
        const val VISIONOS_CLIENT = "VISIONOS_0_1"
    }
}
