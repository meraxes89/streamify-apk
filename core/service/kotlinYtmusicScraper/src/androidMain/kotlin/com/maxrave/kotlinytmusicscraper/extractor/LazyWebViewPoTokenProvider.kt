package com.maxrave.kotlinytmusicscraper.extractor

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.maxrave.logger.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap

/** Pair of BotGuard tokens bound to distinct identifiers per InnerTubeX / BitChord contract. */
data class BotGuardTokenPair(
    /** Bound to `visitorData` (session-scoped). */
    val playerRequestToken: String,
    /** Bound to `videoId` (per-video). */
    val streamingDataToken: String,
)

/** Minimal abstraction over a lazily created BotGuard token minter. */
interface BotGuardMinter : Closeable {
    val isExpired: Boolean get() = false
    val isDead: Boolean get() = false

    suspend fun mint(identifier: String): String?
}

/**
 * Lazy, Main-marshaled, split-timeout BotGuard [PoTokenProvider] mirroring BitChord's
 * `PoTokenGenerator` + `PoTokenWebView` contract:
 * - Zero WebView allocation until first token demand.
 * - Inline [PO_TOKEN_HTML] (never depends on KMP APK asset merging).
 * - `blockNetworkLoads = true` + desktop Chrome UA matching `BotGuardRpcClient`.
 * - Distinct token bindings: `playerRequestToken` (`visitorData`) and `streamingDataToken` (`videoId`).
 * - Split timeouts: cold init (`18 s`) vs warm mint (`5 s`), degrading cleanly to `null`.
 */
class LazyWebViewPoTokenProvider(
    private val minterFactory: suspend () -> BotGuardMinter,
    private val initTimeoutMs: Long = DEFAULT_INIT_TIMEOUT_MS,
    private val mintTimeoutMs: Long = DEFAULT_MINT_TIMEOUT_MS,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) : PoTokenProvider,
    Closeable {
    private data class CachedToken(
        val token: String,
        val expiresAtMs: Long,
    )

    private val sessionTokenCache = ConcurrentHashMap<String, CachedToken>()
    private val initMutex = Mutex()

    @Volatile
    private var minter: BotGuardMinter? = null

    @Volatile
    private var minterVisitorData: String? = null

    @Volatile
    private var closed = false

    constructor(
        context: Context,
        httpClient: OkHttpClient,
        initTimeoutMs: Long = DEFAULT_INIT_TIMEOUT_MS,
        mintTimeoutMs: Long = DEFAULT_MINT_TIMEOUT_MS,
        ttlMs: Long = DEFAULT_TTL_MS,
        nowMs: () -> Long = { SystemClock.elapsedRealtime() },
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    ) : this(
        context = context,
        challengeProvider = { BotGuardRpcClient(httpClient).createChallenge() },
        integrityTokenProvider = { bgResponse -> BotGuardRpcClient(httpClient).fetchIntegrityTokenData(bgResponse) },
        initTimeoutMs = initTimeoutMs,
        mintTimeoutMs = mintTimeoutMs,
        ttlMs = ttlMs,
        nowMs = nowMs,
        mainDispatcher = mainDispatcher,
    )

    constructor(
        context: Context,
        challengeProvider: suspend () -> BotGuardChallenge?,
        integrityTokenProvider: suspend (botguardResponse: String) -> Pair<String, Long>?,
        initTimeoutMs: Long = DEFAULT_INIT_TIMEOUT_MS,
        mintTimeoutMs: Long = DEFAULT_MINT_TIMEOUT_MS,
        ttlMs: Long = DEFAULT_TTL_MS,
        nowMs: () -> Long = { SystemClock.elapsedRealtime() },
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    ) : this(
        minterFactory = {
            WebViewBotGuardMinter.create(
                context = context.applicationContext,
                challengeProvider = challengeProvider,
                integrityTokenProvider = integrityTokenProvider,
                nowMs = nowMs,
                mainDispatcher = mainDispatcher,
            )
        },
        initTimeoutMs = initTimeoutMs,
        mintTimeoutMs = mintTimeoutMs,
        ttlMs = ttlMs,
        nowMs = nowMs,
        mainDispatcher = mainDispatcher,
    )

    override suspend fun mintToken(
        videoId: String,
        visitorData: String?,
    ): String? = mintTokenPair(videoId = videoId, visitorData = visitorData)?.streamingDataToken

    /**
     * Mints both session-bound (`playerRequestToken` = `visitorData`) and video-bound
     * (`streamingDataToken` = `videoId`) BotGuard tokens using one shared lazy minter.
     */
    suspend fun mintTokenPair(
        videoId: String,
        visitorData: String?,
    ): BotGuardTokenPair? {
        if (closed) return null
        val visitorKey = visitorData?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val videoKey = videoId.trim().takeIf { it.isNotEmpty() } ?: return null
        return try {
            mintTokenPairInternal(visitorKey = visitorKey, videoKey = videoKey, forceRecreate = false)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Logger.w(TAG, "PoToken mint degraded to null: ${t::class.simpleName}: ${t.message}")
            null
        }
    }

    private suspend fun mintTokenPairInternal(
        visitorKey: String,
        videoKey: String,
        forceRecreate: Boolean,
    ): BotGuardTokenPair? {
        val (activeMinter, playerRequestToken, recreated) =
            initMutex.withLock {
                if (closed) return@withLock null
                val existing = minter
                val shouldRecreate =
                    forceRecreate ||
                        existing == null ||
                        existing.isExpired ||
                        existing.isDead ||
                        minterVisitorData != visitorKey
                val target =
                    if (shouldRecreate) {
                        minter?.close()
                        minter = null
                        minterVisitorData = null
                        sessionTokenCache.remove(visitorKey)
                        val created =
                            withTimeoutOrNull(initTimeoutMs) {
                                minterFactory()
                            } ?: run {
                                Logger.w(TAG, "BotGuard minter init timed out after ${initTimeoutMs}ms")
                                return@withLock null
                            }
                        minter = created
                        minterVisitorData = visitorKey
                        created
                    } else {
                        existing
                    }
                val cachedSession =
                    sessionTokenCache[visitorKey]?.takeIf { nowMs() < it.expiresAtMs }?.token
                val sessionToken =
                    cachedSession
                        ?: mintWithTimeout(target, visitorKey)?.also { minted ->
                            sessionTokenCache[visitorKey] = CachedToken(token = minted, expiresAtMs = nowMs() + ttlMs)
                        }
                        ?: run {
                            if (shouldRecreate) {
                                minter?.close()
                                minter = null
                                minterVisitorData = null
                            }
                            return@withLock null
                        }
                Triple(target, sessionToken, shouldRecreate)
            } ?: return null

        val streamingDataToken = mintWithTimeout(activeMinter, videoKey)
        if (streamingDataToken == null) {
            if (!recreated) {
                return mintTokenPairInternal(visitorKey = visitorKey, videoKey = videoKey, forceRecreate = true)
            }
            return null
        }
        return BotGuardTokenPair(
            playerRequestToken = playerRequestToken,
            streamingDataToken = streamingDataToken,
        )
    }

    private suspend fun mintWithTimeout(
        target: BotGuardMinter,
        identifier: String,
    ): String? =
        withTimeoutOrNull(mintTimeoutMs) {
            target.mint(identifier)?.takeIf { it.isNotBlank() }
        }

    override fun close() {
        closed = true
        sessionTokenCache.clear()
        minterVisitorData = null
        val existing = minter
        minter = null
        existing?.close()
    }

    companion object {
        private const val TAG = "LazyWebViewPoToken"
        const val DEFAULT_INIT_TIMEOUT_MS = 18_000L
        const val DEFAULT_MINT_TIMEOUT_MS = 5_000L
        const val DEFAULT_TTL_MS = 6 * 60 * 60 * 1_000L
    }
}

/** Parsed BotGuard challenge payload consumed by [PO_TOKEN_HTML]. */
data class BotGuardChallenge(
    val globalName: String,
    val program: String,
    val interpreterJs: String,
)

/**
 * Headless Android [WebView] wrapper executing inline [PO_TOKEN_HTML] strictly on
 * [Dispatchers.Main] with `blockNetworkLoads = true` and BitChord's `createPoTokenMinter`
 * + `obtainPoToken` lifecycle.
 */
@SuppressLint("SetJavaScriptEnabled")
private class WebViewBotGuardMinter private constructor(
    private val webView: WebView,
    private val mainDispatcher: CoroutineDispatcher,
    private val nowMs: () -> Long,
) : BotGuardMinter {
    private val pending = ConcurrentHashMap<String, CompletableDeferred<String?>>()

    @Volatile
    private var expiresAtMs: Long = Long.MAX_VALUE

    @Volatile
    override var isDead: Boolean = false
        private set

    override val isExpired: Boolean
        get() = nowMs() >= expiresAtMs

    private inner class Bridge {
        @JavascriptInterface
        fun onMintResult(
            key: String,
            token: String?,
        ) {
            pending.remove(key)?.complete(token?.takeIf { it.isNotBlank() })
        }

        @JavascriptInterface
        fun onInitResult(
            key: String,
            response: String?,
        ) {
            pending.remove(key)?.complete(response)
        }

        @JavascriptInterface
        fun onMinterResult(
            key: String,
            error: String?,
        ) {
            pending.remove(key)?.complete(error)
        }
    }

    private val bridge = Bridge()

    override suspend fun mint(identifier: String): String? {
        if (isDead || isExpired) return null
        val key = "mint_${System.nanoTime()}"
        val deferred = CompletableDeferred<String?>()
        pending[key] = deferred
        val safeId = JSONObject.quote(identifier)
        val js =
            """
            (function() {
                try {
                    obtainPoToken(new TextEncoder().encode($safeId)).then(function(bytes) {
                        var binary = '';
                        for (var i = 0; i < bytes.length; i++) binary += String.fromCharCode(bytes[i]);
                        $JS_BRIDGE.onMintResult('$key', btoa(binary).replace(/\+/g,'-').replace(/\//g,'_').replace(/=+$/,''));
                    }).catch(function() {
                        $JS_BRIDGE.onMintResult('$key', null);
                    });
                } catch (e) {
                    $JS_BRIDGE.onMintResult('$key', null);
                }
            })();
            """.trimIndent()
        return try {
            withContext(mainDispatcher) {
                webView.evaluateJavascript(js, null)
            }
            deferred.await()
        } catch (e: CancellationException) {
            pending.remove(key)
            throw e
        } catch (_: Throwable) {
            pending.remove(key)
            null
        }
    }

    private fun failPending() {
        pending.values.forEach { it.complete(null) }
        pending.clear()
    }

    override fun close() {
        isDead = true
        failPending()
        webView.post {
            runCatching {
                webView.stopLoading()
                webView.removeJavascriptInterface(JS_BRIDGE)
                webView.destroy()
            }
        }
    }

    companion object {
        private const val TAG = "WebViewBotGuardMinter"
        private const val JS_BRIDGE = "StreamifyPoToken"
        private const val BASE_URL = "https://www.youtube.com"
        private const val EXPIRY_MARGIN_SECONDS = 600L
        private const val MIN_LIFETIME_SECONDS = 60L

        suspend fun create(
            context: Context,
            challengeProvider: suspend () -> BotGuardChallenge?,
            integrityTokenProvider: suspend (botguardResponse: String) -> Pair<String, Long>?,
            nowMs: () -> Long,
            mainDispatcher: CoroutineDispatcher,
        ): BotGuardMinter {
            val challenge = challengeProvider() ?: throw IllegalStateException("No BotGuard challenge")
            val pageLoaded = CompletableDeferred<Unit>()
            lateinit var holder: WebViewBotGuardMinter
            val wv =
                withContext(mainDispatcher) {
                    WebView(context).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = false
                        settings.cacheMode = WebSettings.LOAD_NO_CACHE
                        settings.blockNetworkLoads = true
                        settings.userAgentString = BotGuardRpcClient.USER_AGENT
                        holder = WebViewBotGuardMinter(this, mainDispatcher, nowMs)
                        webViewClient =
                            object : WebViewClient() {
                                override fun onPageFinished(
                                    view: WebView?,
                                    url: String?,
                                ) {
                                    pageLoaded.complete(Unit)
                                }

                                override fun onRenderProcessGone(
                                    view: WebView?,
                                    detail: RenderProcessGoneDetail?,
                                ): Boolean {
                                    Logger.w(
                                        TAG,
                                        "WebView render process gone (sdk=${Build.VERSION.SDK_INT}); marking minter dead",
                                    )
                                    holder.isDead = true
                                    holder.failPending()
                                    pageLoaded.complete(Unit)
                                    return true
                                }
                            }
                        addJavascriptInterface(holder.bridge, JS_BRIDGE)
                        loadDataWithBaseURL(BASE_URL, PO_TOKEN_HTML, "text/html", "UTF-8", null)
                    }
                }
            return try {
                pageLoaded.await()
                if (holder.isDead) {
                    throw IllegalStateException("WebView render process died during init")
                }
                val initKey = "init_${System.nanoTime()}"
                val initDeferred = CompletableDeferred<String?>()
                holder.pending[initKey] = initDeferred
                val challengeJson =
                    JSONObject()
                        .put("globalName", challenge.globalName)
                        .put("program", challenge.program)
                        .put(
                            "interpreterJavascript",
                            JSONObject().put("privateDoNotAccessOrElseSafeScriptWrappedValue", challenge.interpreterJs),
                        ).toString()
                val initJs =
                    """
                    (function() {
                        runBotGuard($challengeJson).then(function(res) {
                            window.__bgSignal = res.webPoSignalOutput;
                            $JS_BRIDGE.onInitResult('$initKey', res.botguardResponse || '');
                        }).catch(function() {
                            $JS_BRIDGE.onInitResult('$initKey', null);
                        });
                    })();
                    """.trimIndent()
                withContext(mainDispatcher) {
                    wv.evaluateJavascript(initJs, null)
                }
                val bgResponse = initDeferred.await() ?: throw IllegalStateException("BotGuard init failed")
                val (integrityToken, ttlSeconds) =
                    integrityTokenProvider(bgResponse) ?: throw IllegalStateException("Integrity token unavailable")
                val effectiveLifetimeSec = (ttlSeconds - EXPIRY_MARGIN_SECONDS).coerceAtLeast(MIN_LIFETIME_SECONDS)
                holder.expiresAtMs = nowMs() + effectiveLifetimeSec * 1_000L

                val minterKey = "minter_${System.nanoTime()}"
                val minterDeferred = CompletableDeferred<String?>()
                holder.pending[minterKey] = minterDeferred
                val safeIntegrity = JSONObject.quote(integrityToken)
                val createMinterJs =
                    """
                    (function() {
                        try {
                            var b64 = $safeIntegrity.replace(/-/g, '+').replace(/_/g, '/');
                            while (b64.length % 4) b64 += '=';
                            var raw = atob(b64);
                            var tokenBytes = new Uint8Array(raw.length);
                            for (var j = 0; j < raw.length; j++) tokenBytes[j] = raw.charCodeAt(j);
                            createPoTokenMinter(window.__bgSignal, tokenBytes).then(function() {
                                $JS_BRIDGE.onMinterResult('$minterKey', 'OK');
                            }).catch(function(e) {
                                $JS_BRIDGE.onMinterResult('$minterKey', 'ERR:' + (e && e.message ? e.message : e));
                            });
                        } catch (e) {
                            $JS_BRIDGE.onMinterResult('$minterKey', 'ERR:' + (e && e.message ? e.message : e));
                        }
                    })();
                    """.trimIndent()
                withContext(mainDispatcher) {
                    wv.evaluateJavascript(createMinterJs, null)
                }
                val minterResult = minterDeferred.await()
                if (minterResult != "OK") {
                    throw IllegalStateException("createPoTokenMinter failed: $minterResult")
                }
                holder
            } catch (t: Throwable) {
                holder.close()
                throw t
            }
        }
    }
}

/**
 * BotGuard Waa RPC client sharing the dedicated unthrottled extractor [OkHttpClient].
 * Sends BitChord's exact gRPC-Web headers on `Dispatchers.IO`.
 */
class BotGuardRpcClient(
    private val httpClient: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun createChallenge(): BotGuardChallenge? =
        withContext(ioDispatcher) {
            val body = postWaa(CREATE_URL, "[\"$REQUEST_KEY\"]") ?: return@withContext null
            parseBotGuardChallenge(body)
        }

    suspend fun fetchIntegrityToken(botguardResponse: String): String? =
        fetchIntegrityTokenData(botguardResponse)?.first

    suspend fun fetchIntegrityTokenData(botguardResponse: String): Pair<String, Long>? =
        withContext(ioDispatcher) {
            val quoted = JSONObject.quote(botguardResponse)
            val body = postWaa(GENERATE_IT_URL, "[\"$REQUEST_KEY\", $quoted]") ?: return@withContext null
            parseIntegrityToken(body)
        }

    private fun postWaa(
        url: String,
        jsonPayload: String,
    ): String? {
        val request =
            Request
                .Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json+protobuf")
                .header("x-goog-api-key", GOOGLE_API_KEY)
                .header("x-user-agent", X_USER_AGENT)
                .header("Origin", "https://www.youtube.com")
                .header("Referer", "https://www.youtube.com/")
                .header("User-Agent", USER_AGENT)
                .post(jsonPayload.toRequestBody(MEDIA_TYPE))
                .build()
        return httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                Logger.w(TAG, "Waa RPC $url failed with HTTP ${response.code}")
                return null
            }
            response.body.string().takeIf { it.isNotBlank() }
        }
    }

    companion object {
        private const val TAG = "BotGuardRpcClient"
        private const val GOOGLE_API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"
        private const val X_USER_AGENT = "grpc-web-javascript/0.1"
        private const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
        private const val CREATE_URL = "https://www.youtube.com/api/jnn/v1/Create"
        private const val GENERATE_IT_URL = "https://www.youtube.com/api/jnn/v1/GenerateIT"
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private val MEDIA_TYPE = "application/json+protobuf".toMediaType()

        fun parseBotGuardChallenge(rawJson: String): BotGuardChallenge? =
            runCatching {
                val scrambled = JSONArray(rawJson)
                val challengeArray =
                    if (scrambled.length() > 1 && scrambled.opt(1) is String) {
                        JSONArray(descrambleChallenge(scrambled.getString(1)))
                    } else {
                        scrambled.getJSONArray(0)
                    }
                val interpreterArr = challengeArray.optJSONArray(1) ?: return@runCatching null
                var interpreterJs: String? = null
                for (i in 0 until interpreterArr.length()) {
                    val value = interpreterArr.opt(i)
                    if (value is String && value.isNotEmpty()) {
                        interpreterJs = value
                        break
                    }
                }
                val js = interpreterJs ?: return@runCatching null
                BotGuardChallenge(
                    globalName = challengeArray.getString(5),
                    program = challengeArray.getString(4),
                    interpreterJs = js,
                )
            }.getOrNull()

        fun parseIntegrityToken(rawJson: String): Pair<String, Long>? =
            runCatching {
                val arr = JSONArray(rawJson)
                val token = arr.getString(0).takeIf { it.isNotBlank() } ?: return@runCatching null
                val ttlSeconds = arr.optLong(1, 0L)
                token to ttlSeconds
            }.getOrNull()

        private fun descrambleChallenge(scrambled: String): String {
            val normalized = scrambled.replace('-', '+').replace('_', '/')
            val decoded = Base64.decode(normalized, Base64.DEFAULT)
            val descrambled = ByteArray(decoded.size) { i -> (decoded[i].toInt() + 97).toByte() }
            return String(descrambled, Charsets.UTF_8)
        }
    }
}
