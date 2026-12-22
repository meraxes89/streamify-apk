package com.maxrave.kotlinytmusicscraper.extractor

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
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
                    var bytes = obtainPoToken(window.__bgSignal, $safeToken, new TextEncoder().encode($safeId));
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
