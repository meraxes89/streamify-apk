package com.maxrave.kotlinytmusicscraper.extractor

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.util.Base64
import android.webkit.JavascriptInterface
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

/** Minimal abstraction over a lazily created BotGuard token minter. */
interface BotGuardMinter : Closeable {
    suspend fun mint(identifier: String): String?
}

/**
 * Lazy, Main-marshaled, timeout-bounded [PoTokenProvider] backed by an Android [WebView].
 *
 * - Allocates zero WebView memory until the first [mintToken] call.
 * - Marshals only WebView creation/evaluation/teardown onto [mainDispatcher].
 * - Bounds every mint with [timeoutMs] (default 4 s) so it cannot starve the 12 s video watchdog.
 * - Caches minted tokens keyed strictly by exact `visitorData` with a TTL ceiling.
 * - Degrades cleanly to `null` on any non-cancellation error or timeout.
 */
class LazyWebViewPoTokenProvider(
    private val minterFactory: suspend () -> BotGuardMinter,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) : PoTokenProvider,
    Closeable {
    private data class CachedToken(
        val token: String,
        val expiresAtMs: Long,
    )

    private val cache = ConcurrentHashMap<String, CachedToken>()
    private val initMutex = Mutex()

    @Volatile
    private var minter: BotGuardMinter? = null

    @Volatile
    private var closed = false

    constructor(
        context: Context,
        httpClient: OkHttpClient,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        ttlMs: Long = DEFAULT_TTL_MS,
        nowMs: () -> Long = { SystemClock.elapsedRealtime() },
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    ) : this(
        context = context,
        challengeProvider = { BotGuardRpcClient(httpClient).createChallenge() },
        integrityTokenProvider = { bgResponse -> BotGuardRpcClient(httpClient).fetchIntegrityToken(bgResponse) },
        timeoutMs = timeoutMs,
        ttlMs = ttlMs,
        nowMs = nowMs,
        mainDispatcher = mainDispatcher,
    )

    constructor(
        context: Context,
        challengeProvider: suspend () -> BotGuardChallenge?,
        integrityTokenProvider: suspend (botguardResponse: String) -> String?,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        ttlMs: Long = DEFAULT_TTL_MS,
        nowMs: () -> Long = { SystemClock.elapsedRealtime() },
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    ) : this(
        minterFactory = {
            WebViewBotGuardMinter.create(
                context = context.applicationContext,
                challengeProvider = challengeProvider,
                integrityTokenProvider = integrityTokenProvider,
                mainDispatcher = mainDispatcher,
            )
        },
        timeoutMs = timeoutMs,
        ttlMs = ttlMs,
        nowMs = nowMs,
        mainDispatcher = mainDispatcher,
    )

    override suspend fun mintToken(
        videoId: String,
        visitorData: String?,
    ): String? {
        if (closed) return null
        val key = visitorData?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val now = nowMs()
        cache[key]?.let { entry ->
            if (now < entry.expiresAtMs) return entry.token
            cache.remove(key, entry)
        }

        return try {
            withTimeoutOrNull(timeoutMs) {
                val activeMinter = ensureMinter() ?: return@withTimeoutOrNull null
                val minted =
                    withContext(mainDispatcher) {
                        activeMinter.mint(key)
                    }?.takeIf { it.isNotBlank() } ?: return@withTimeoutOrNull null
                cache[key] = CachedToken(token = minted, expiresAtMs = nowMs() + ttlMs)
                minted
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Logger.w(TAG, "PoToken mint degraded to null: ${t.message}")
            null
        }
    }

    private suspend fun ensureMinter(): BotGuardMinter? {
        if (closed) return null
        minter?.let { return it }
        return initMutex.withLock {
            if (closed) return@withLock null
            minter?.let { return@withLock it }
            minterFactory().also { created ->
                minter = created
            }
        }
    }

    override fun close() {
        closed = true
        cache.clear()
        val existing = minter
        minter = null
        existing?.close()
    }

    companion object {
        private const val TAG = "LazyWebViewPoToken"
        const val DEFAULT_TIMEOUT_MS = 4_000L
        const val DEFAULT_TTL_MS = 6 * 60 * 60 * 1_000L
    }
}

/** Parsed BotGuard challenge payload consumed by `po_token.html`. */
data class BotGuardChallenge(
    val globalName: String,
    val program: String,
    val interpreterJs: String,
)

/**
 * Headless Android [WebView] wrapper that executes `assets/po_token.html` strictly on
 * [Dispatchers.Main] and exposes a single `mint(identifier)` suspend entrypoint.
 */
@SuppressLint("SetJavaScriptEnabled")
private class WebViewBotGuardMinter private constructor(
    private val webView: WebView,
    private val mainDispatcher: CoroutineDispatcher,
) : BotGuardMinter {
    private val pending = ConcurrentHashMap<String, CompletableDeferred<String?>>()
    private var integrityToken: String? = null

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
    }

    private val bridge = Bridge()

    override suspend fun mint(identifier: String): String? {
        val token = integrityToken ?: return null
        val key = "mint_${System.nanoTime()}"
        val deferred = CompletableDeferred<String?>()
        pending[key] = deferred
        val safeId = JSONObject.quote(identifier)
        val safeToken = JSONObject.quote(token)
        val js =
            """
            (function() {
                try {
                    var b64 = $safeToken.replace(/-/g, '+').replace(/_/g, '/');
                    while (b64.length % 4) b64 += '=';
                    var raw = atob(b64);
                    var tokenBytes = new Uint8Array(raw.length);
                    for (var j = 0; j < raw.length; j++) tokenBytes[j] = raw.charCodeAt(j);
                    var bytes = obtainPoToken(window.__bgSignal, tokenBytes, new TextEncoder().encode($safeId));
                    var binary = '';
                    for (var i = 0; i < bytes.length; i++) binary += String.fromCharCode(bytes[i]);
                    $JS_BRIDGE.onMintResult('$key', btoa(binary).replace(/\+/g,'-').replace(/\//g,'_').replace(/=+$/,''));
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

    override fun close() {
        pending.values.forEach { it.cancel() }
        pending.clear()
        webView.post {
            runCatching {
                webView.stopLoading()
                webView.removeJavascriptInterface(JS_BRIDGE)
                webView.destroy()
            }
        }
    }

    companion object {
        private const val JS_BRIDGE = "StreamifyPoToken"
        private const val HTML_ASSET = "po_token.html"

        suspend fun create(
            context: Context,
            challengeProvider: suspend () -> BotGuardChallenge?,
            integrityTokenProvider: suspend (botguardResponse: String) -> String?,
            mainDispatcher: CoroutineDispatcher,
        ): BotGuardMinter {
            val challenge = challengeProvider() ?: throw IllegalStateException("No BotGuard challenge")
            val html = context.assets.open(HTML_ASSET).bufferedReader().use { it.readText() }
            val pageLoaded = CompletableDeferred<Unit>()
            val created =
                withContext(mainDispatcher) {
                    val wv = WebView(context)
                    wv.settings.javaScriptEnabled = true
                    wv.settings.domStorageEnabled = false
                    wv.settings.cacheMode = WebSettings.LOAD_NO_CACHE
                    wv.webViewClient =
                        object : WebViewClient() {
                            override fun onPageFinished(
                                view: WebView?,
                                url: String?,
                            ) {
                                pageLoaded.complete(Unit)
                            }
                        }
                    WebViewBotGuardMinter(wv, mainDispatcher).also { holder ->
                        wv.addJavascriptInterface(holder.bridge, JS_BRIDGE)
                        wv.loadDataWithBaseURL("https://www.youtube.com", html, "text/html", "UTF-8", null)
                    }
                }
            pageLoaded.await()
            val initKey = "init_${System.nanoTime()}"
            val initDeferred = CompletableDeferred<String?>()
            created.pending[initKey] = initDeferred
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
                created.webView.evaluateJavascript(initJs, null)
            }
            val bgResponse = initDeferred.await() ?: throw IllegalStateException("BotGuard init failed")
            val integrity = integrityTokenProvider(bgResponse) ?: throw IllegalStateException("Integrity token unavailable")
            created.integrityToken = integrity
            return created
        }
    }
}

/**
 * Minimal BotGuard Waa RPC client sharing the app's DI [OkHttpClient].
 * Always executes network I/O on [Dispatchers.IO].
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
        withContext(ioDispatcher) {
            val quoted = JSONObject.quote(botguardResponse)
            val body = postWaa(GENERATE_IT_URL, "[\"$REQUEST_KEY\", $quoted]") ?: return@withContext null
            parseIntegrityToken(body)?.first
        }

    private fun postWaa(
        url: String,
        jsonPayload: String,
    ): String? {
        val request =
            Request
                .Builder()
                .url(url)
                .header("Content-Type", "application/json+protobuf")
                .header("Origin", "https://www.youtube.com")
                .header("Referer", "https://www.youtube.com/")
                .header("User-Agent", USER_AGENT)
                .post(jsonPayload.toRequestBody(MEDIA_TYPE))
                .build()
        return httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            response.body.string().takeIf { it.isNotBlank() }
        }
    }

    companion object {
        private const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
        private const val CREATE_URL = "https://www.youtube.com/api/jnn/v1/Create"
        private const val GENERATE_IT_URL = "https://www.youtube.com/api/jnn/v1/GenerateIT"
        private const val USER_AGENT =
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
