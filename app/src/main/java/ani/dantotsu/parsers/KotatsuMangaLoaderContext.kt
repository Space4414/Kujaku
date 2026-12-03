package ani.dantotsu.parsers

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.webkit.CookieManager
import android.graphics.Bitmap as AndroidBitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect as AndroidRect
import android.os.Handler
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import ani.dantotsu.defaultHeaders
import ani.dantotsu.util.Logger
import com.google.gson.JsonParser
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.CookieJar
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaType
import org.koitharu.kotatsu.parsers.DirectParsersAccess
import org.koitharu.kotatsu.parsers.MangaLoaderContext
import org.koitharu.kotatsu.parsers.ParsersBundle
import org.koitharu.kotatsu.parsers.core.ParsersBundleImpl
import org.koitharu.kotatsu.parsers.MangaParser as KotatsuParser
import org.koitharu.kotatsu.parsers.bitmap.Bitmap as ParserBitmap
import org.koitharu.kotatsu.parsers.bitmap.Rect as ParserRect
import org.koitharu.kotatsu.parsers.config.ConfigKey
import org.koitharu.kotatsu.parsers.config.MangaSourceConfig
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.webview.InterceptedRequest
import org.koitharu.kotatsu.parsers.webview.InterceptionConfig
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.io.use
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class KotatsuVerificationRequired : RuntimeException()

/** Bridges Kotatsu parsers to Kujaku's shared networking, preferences and Android bitmap APIs. */
class KotatsuMangaLoaderContext(
    context: Context,
    private val allowBrowserVerification: Boolean = true,
) : MangaLoaderContext() {
    // Kujaku currently ships the parsers inside its APK; expose that bundle through
    // the loader context so newer Kotatsu APIs can resolve sources consistently.
    @OptIn(DirectParsersAccess::class)
    override val parsers: ParsersBundle = ParsersBundleImpl

    private val appContext = context.applicationContext
    private val networkHelper = Injekt.get<NetworkHelper>()

    override val httpClient = networkHelper.client.newBuilder()
        .addInterceptor { chain ->
            val request = chain.request()
            val requestStartedAt = SystemClock.elapsedRealtime()
            val response = chain.proceed(request)
            val elapsedMs = SystemClock.elapsedRealtime() - requestStartedAt
            val requestLabel = "${request.method} ${request.url.host}${request.url.encodedPath}"
            // Strict, Tsuki-style detection: only a real challenge response (cf-mitigated header,
            // or 403/503 from Cloudflare with an interstitial page) counts. Normal pages that
            // merely embed Cloudflare scripts must pass through untouched.
            when (KotatsuCloudflare.check(response)) {
                KotatsuCloudflare.Protection.BLOCKED -> {
                    Logger.log("Kotatsu Cloudflare block: $requestLabel, HTTP ${response.code}")
                    response.close()
                    throw KotatsuCloudflareBlocked(request.url.toString())
                }
                KotatsuCloudflare.Protection.CAPTCHA -> {
                    Logger.log(
                        "Kotatsu Cloudflare challenge: $requestLabel, HTTP ${response.code}, " +
                            "cf-mitigated=${response.header("cf-mitigated")}, elapsed=${elapsedMs}ms"
                    )
                    response.close()
                    if (!allowBrowserVerification) throw KotatsuVerificationRequired()
                    verifyInBrowser(
                        request.url.toString(),
                        requestStartedAt,
                        userAgent = request.header("User-Agent"),
                        interceptHeaders = interceptCloudflareHeaders,
                    )
                }
                KotatsuCloudflare.Protection.NONE -> {
                    if (elapsedMs >= 1500L) {
                        Logger.log("Kotatsu slow HTTP request: $requestLabel, HTTP ${response.code}, ${elapsedMs}ms")
                    }
                    response
                }
            }
        }.build()
    override val cookieJar: CookieJar = networkHelper.cookieJar

    override fun getConfig(source: MangaSource): MangaSourceConfig =
        KotatsuSourceConfig(appContext, source)

    /**
     * The device's real WebView user agent (minus the "; wv" marker), as Tsuki does. Cloudflare
     * binds cf_clearance to the UA and cross-checks it against what the browser reports in JS,
     * so a spoofed UA that differs from the installed WebView makes challenges fail or loop.
     */
    private val webViewUserAgent: String by lazy {
        runCatching { WebSettings.getDefaultUserAgent(appContext) }.getOrNull()
            ?.replace(Regex(";\\s*wv\\)"), ")")
            ?.replace(Regex("\\s*\\bwv\\b"), "")
            ?.takeIf { it.isNotBlank() }
            ?: runCatching { defaultHeaders["User-Agent"] }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    }

    override fun getDefaultUserAgent(): String = webViewUserAgent

    override fun getPreferredLocales(): List<Locale> = listOf(Locale.getDefault())

    override fun encodeBase64(data: ByteArray): String = Base64.encodeToString(data, Base64.NO_WRAP)

    override fun decodeBase64(data: String): ByteArray = Base64.decode(data, Base64.DEFAULT)

    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun evaluateJs(script: String): String? = evaluateJs("", script, 10_000L)

    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun evaluateJs(baseUrl: String, script: String, timeout: Long): String? =
        withTimeout(timeout.coerceAtLeast(1L)) {
            withContext(Dispatchers.Main.immediate) {
                suspendCancellableCoroutine { continuation ->
                    val webView = WebView(appContext)
                    var evaluated = false
                    var disposed = false

                    fun dispose() {
                        if (disposed) return
                        disposed = true
                        runCatching { webView.stopLoading() }
                        runCatching { webView.destroy() }
                    }

                    fun complete(result: String?) {
                        if (continuation.isActive) continuation.resume(decodeJavascriptResult(result))
                        dispose()
                    }

                    webView.settings.javaScriptEnabled = true
                    webView.settings.domStorageEnabled = true
                    webView.settings.userAgentString = getDefaultUserAgent()
                    configureWebViewCookies(webView, baseUrl)
                    webView.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            persistWebViewCookies(url)
                            if (evaluated || !continuation.isActive) return
                            evaluated = true
                            view.evaluateJavascript(script) { result -> complete(result) }
                        }
                    }
                    continuation.invokeOnCancellation {
                        Handler(Looper.getMainLooper()).post { dispose() }
                    }
                    if (baseUrl.isBlank()) {
                        webView.loadDataWithBaseURL(
                            "https://kotatsu.invalid/",
                            "<html><body></body></html>",
                            "text/html",
                            "UTF-8",
                            null,
                        )
                    } else {
                        webView.loadUrl(baseUrl)
                    }
                }
            }
        }

    override suspend fun interceptWebViewRequests(
        url: String,
        interceptorScript: String,
        timeout: Long,
    ): List<InterceptedRequest> = interceptWebViewRequests(
        url,
        InterceptionConfig(timeoutMs = timeout, filterScript = interceptorScript),
    )

    override suspend fun interceptWebViewRequests(
        url: String,
        config: InterceptionConfig,
    ): List<InterceptedRequest> = captureWebViewRequests(url, config)

    override suspend fun captureWebViewUrls(
        pageUrl: String,
        urlPattern: Regex,
        timeout: Long,
    ): List<String> = captureWebViewRequests(
        pageUrl,
        InterceptionConfig(timeoutMs = timeout, urlPattern = urlPattern),
    ).map { it.url }

    private suspend fun captureWebViewRequests(
        pageUrl: String,
        config: InterceptionConfig,
    ): List<InterceptedRequest> = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine { continuation ->
            val captured = mutableListOf<InterceptedRequest>()
            val webView = WebView(appContext)
            val handler = Handler(Looper.getMainLooper())
            val disposed = AtomicBoolean(false)
            var hardTimeout: Runnable? = null
            var idleFinish: Runnable? = null
            var pageScriptStarted = false

            fun cleanup() {
                hardTimeout?.let(handler::removeCallbacks)
                idleFinish?.let(handler::removeCallbacks)
                runCatching { webView.stopLoading() }
                runCatching { webView.destroy() }
            }

            fun dispose() {
                if (disposed.compareAndSet(false, true)) cleanup()
            }

            fun complete() {
                if (!disposed.compareAndSet(false, true)) return
                val result = synchronized(captured) { captured.toList() }
                cleanup()
                if (continuation.isActive) continuation.resume(result)
            }

            fun scheduleIdleFinish(delayMs: Long = 750L) {
                idleFinish?.let(handler::removeCallbacks)
                idleFinish = Runnable { complete() }
                handler.postDelayed(idleFinish!!, delayMs)
            }

            hardTimeout = Runnable { complete() }
            idleFinish = Runnable { complete() }
            webView.settings.javaScriptEnabled = true
            webView.settings.domStorageEnabled = true
            webView.settings.userAgentString = getDefaultUserAgent()
            configureWebViewCookies(webView, pageUrl)
            webView.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest,
                ): android.webkit.WebResourceResponse? {
                    val intercepted = InterceptedRequest(
                        url = request.url.toString(),
                        method = request.method,
                        headers = request.requestHeaders,
                        timestamp = System.currentTimeMillis(),
                    )
                    val patternMatches = config.urlPattern?.containsMatchIn(intercepted.url) != false
                    val scriptMatches = matchesInterceptionFilter(config.filterScript, intercepted.url)
                    if (patternMatches && scriptMatches && !disposed.get()) {
                        val reachedLimit = synchronized(captured) {
                            if (captured.size >= config.maxRequests.coerceAtLeast(1)) {
                                true
                            } else {
                                captured.add(intercepted)
                                captured.size >= config.maxRequests.coerceAtLeast(1)
                            }
                        }
                        handler.post {
                            if (reachedLimit) complete() else scheduleIdleFinish()
                        }
                    }
                    return null
                }

                override fun onPageFinished(view: WebView, url: String) {
                    persistWebViewCookies(url)
                    val pageScript = config.pageScript
                    if (!pageScript.isNullOrBlank() && !pageScriptStarted) {
                        pageScriptStarted = true
                        view.evaluateJavascript(pageScript) { scheduleIdleFinish() }
                    } else {
                        scheduleIdleFinish()
                    }
                }
            }
            continuation.invokeOnCancellation { handler.post { dispose() } }
            handler.postDelayed(hardTimeout!!, config.timeoutMs.coerceAtLeast(1L))
            runCatching { webView.loadUrl(pageUrl) }.onFailure { complete() }
        }
    }

    /**
     * OkHttp's jar ([NetworkHelper.cookieJar]) reads and writes android.webkit.CookieManager
     * directly, so WebViews and OkHttp already share one cookie store. Copying cookies between
     * them (as earlier builds did) only created duplicate host-scoped copies of cf_clearance,
     * which Cloudflare rejects. Just make sure WebViews accept cookies.
     */
    private fun configureWebViewCookies(webView: WebView, @Suppress("UNUSED_PARAMETER") url: String) {
        val manager = CookieManager.getInstance()
        manager.setAcceptCookie(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            manager.setAcceptThirdPartyCookies(webView, true)
        }
    }

    private fun persistWebViewCookies(@Suppress("UNUSED_PARAMETER") url: String) {
        CookieManager.getInstance().flush()
    }

    private fun matchesInterceptionFilter(script: String?, requestUrl: String): Boolean {
        if (script.isNullOrBlank()) return true
        val returnIndex = script.lastIndexOf("return")
        if (returnIndex < 0) return true
        val expression = script.substring(returnIndex + "return".length).substringBefore(";").trim()
        if (expression.isEmpty() || expression == "true") return true
        if (expression == "false") return false
        return expression.split("||").any { clause ->
            clause.trim().trim('(', ')').split("&&").all { rawTerm ->
                val term = rawTerm.trim().trim('(', ')').trim()
                when {
                    term == "true" -> true
                    term == "false" -> false
                    term.startsWith("url.includes(") && term.endsWith(")") -> {
                        val needle = term.substringAfter("url.includes(")
                            .substringBeforeLast(")")
                            .trim()
                            .trim { it == 39.toChar() || it == 34.toChar() }
                        requestUrl.contains(needle)
                    }
                    else -> false
                }
            }
        }
    }

    /** Set by [KotatsuMangaParser] when the source declares ConfigKey.InterceptCloudflare. */
    @Volatile
    var interceptCloudflareHeaders: Boolean = false

    override fun requestBrowserAction(parser: KotatsuParser, url: String): Nothing =
        verifyInBrowser(url, requestStartedAt = null, force = true)

    private fun verifyInBrowser(
        url: String,
        requestStartedAt: Long? = null,
        force: Boolean = false,
        userAgent: String? = null,
        interceptHeaders: Boolean = false,
    ): Nothing {
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "Browser verification cannot block the main thread"
        }
        val verificationStartedAt = SystemClock.elapsedRealtime()
        val target = runCatching { url.toHttpUrl() }.getOrNull()
        val targetLabel = target?.let { "${it.host}${it.encodedPath}" } ?: "unknown-host"
        // Match Tsuki: a clearance cookie only completes this challenge when it is new.
        val previousClearance = target?.let { KotatsuCloudflare.clearance(it) }
        Logger.log("Kotatsu verification started: $targetLabel")
        // Kotatsu may issue several requests together (catalogue, filters and icons).
        // Serialize challenges so they cannot overwrite the single pending callback
        // or launch multiple verification Activities on top of one another.
        verificationLock.withLock {
            val host = target?.host ?: url
            val completedAt = verifiedHosts[host]
            // Reuse a verification that finished *after* this request began: it was already in
            // flight during that same challenge. A later rejection forces a fresh challenge.
            if (!force && requestStartedAt != null &&
                completedAt != null && completedAt > requestStartedAt
            ) {
                throw KotatsuVerificationComplete()
            }
            // Loop guard: if we keep being challenged right after "succeeding", stop asking
            // instead of bouncing the user between the site and the app forever.
            val recent = failedAttempts.getOrPut(host) { mutableListOf() }
            val now = SystemClock.elapsedRealtime()
            recent.removeAll { now - it > 3 * 60_000L }
            if (recent.size >= MAX_UNCLEARED_ATTEMPTS) {
                recent.clear()
                Logger.log("Kotatsu verification loop detected for $host; giving up")
                throw KotatsuVerificationCancelled()
            }
            // Drop stale/duplicate Cloudflare cookies so the next cf_clearance is unambiguous,
            // and so a leftover value is never mistaken for a fresh solve.
            target?.let { runCatching { KotatsuCloudflare.clearCloudflareCookies(it) } }

            val latch = CountDownLatch(1)
            val verified = AtomicReference(false)
            KotatsuVerificationActivity.pending.set { success ->
                verified.set(success)
                latch.countDown()
            }
            try {
                Handler(Looper.getMainLooper()).post {
                    runCatching {
                        appContext.startActivity(
                            Intent(appContext, KotatsuVerificationActivity::class.java)
                                .putExtra("url", url)
                                .putExtra("user_agent", userAgent?.takeIf { it.isNotBlank() } ?: getDefaultUserAgent())
                                .putExtra("intercept_headers", interceptHeaders)
                                .putExtra("previous_clearance", previousClearance)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }.onFailure {
                        verified.set(false)
                        latch.countDown()
                    }
                }
                val deadline = SystemClock.elapsedRealtime() + 120_000L
                var signalled = false
                while (!signalled && SystemClock.elapsedRealtime() < deadline) {
                    signalled = latch.await(500, TimeUnit.MILLISECONDS)
                    if (Thread.currentThread().isInterrupted) {
                        Logger.log("Kotatsu verification interrupted: $targetLabel")
                        throw InterruptedException("Kotatsu verification wait interrupted")
                    }
                }
                if (!signalled || !verified.get()) {
                    Logger.log(
                        "Kotatsu verification cancelled or timed out: $targetLabel, " +
                            "elapsed=${SystemClock.elapsedRealtime() - verificationStartedAt}ms"
                    )
                    throw KotatsuVerificationCancelled()
                }
                CookieManager.getInstance().flush()
                val gotClearance = target?.let { KotatsuCloudflare.clearance(it) } != null
                if (!gotClearance) {
                    recent.add(SystemClock.elapsedRealtime())
                } else {
                    recent.clear()
                    verifiedHosts[host] = SystemClock.elapsedRealtime()
                }
                Logger.log(
                    "Kotatsu verification completed: $targetLabel, clearance=$gotClearance, " +
                        "elapsed=${SystemClock.elapsedRealtime() - verificationStartedAt}ms"
                )
                // The upstream contract is Nothing. Retry must occur at the caller.
                throw KotatsuVerificationComplete()
            } finally {
                KotatsuVerificationActivity.pending.set(null)
            }
        }
    }

    override fun redrawImageResponse(
        response: Response,
        redraw: (image: ParserBitmap) -> ParserBitmap,
    ): Response {
        val originalBody = response.body ?: return response
        val contentType = originalBody.contentType()
        val originalBytes = originalBody.bytes()
        val decoded = BitmapFactory.decodeByteArray(originalBytes, 0, originalBytes.size)
            ?: return response.newBuilder().body(originalBytes.toResponseBody(contentType)).build()
        val input = KotatsuBitmap.create(decoded)
        val output = try {
            redraw(input) as KotatsuBitmap
        } catch (error: Exception) {
            input.close()
            return response.newBuilder().body(originalBytes.toResponseBody(contentType)).build()
        }
        val outputBytes = try {
            ByteArrayOutputStream().use { stream ->
                output.compressTo(stream)
                stream.toByteArray()
            }
        } finally {
            output.close()
            if (output !== input) input.close()
        }
        return response.newBuilder()
            .body(outputBytes.toResponseBody("image/png".toMediaType()))
            .build()
    }

    override fun createBitmap(width: Int, height: Int): ParserBitmap =
        KotatsuBitmap.create(AndroidBitmap.createBitmap(width, height, AndroidBitmap.Config.ARGB_8888))

    private fun decodeJavascriptResult(result: String?): String? {
        if (result == null || result == "null" || result == "undefined") return null
        return runCatching { JsonParser.parseString(result).asString }.getOrDefault(result)
    }

    companion object {
        private val verificationLock = ReentrantLock()
        // In-memory only: cookies restored from a previous app version/session are
        // deliberately not trusted as proof that Cloudflare still accepts them.
        private val verifiedHosts = ConcurrentHashMap<String, Long>()
        private val failedAttempts = ConcurrentHashMap<String, MutableList<Long>>()
        private const val MAX_UNCLEARED_ATTEMPTS = 2
    }

    private class KotatsuSourceConfig(
        context: Context,
        source: MangaSource,
    ) : MangaSourceConfig {
        private val preferences = context.getSharedPreferences(
            "kotatsu_source_" + source.name,
            Context.MODE_PRIVATE,
        )

        @Suppress("UNCHECKED_CAST")
        override fun <T> get(key: ConfigKey<T>): T {
            val default = key.defaultValue
            val value: Any? = when (default) {
                is String -> preferences.getString(key.key, default)
                is Boolean -> preferences.getBoolean(key.key, default)
                null -> preferences.getString(key.key, null)
                else -> default
            }
            return (value ?: default) as T
        }
    }
}

private class KotatsuBitmap private constructor(
    private val androidBitmap: AndroidBitmap,
) : ParserBitmap, AutoCloseable {
    private val canvas by lazy { Canvas(androidBitmap) }

    override val width: Int get() = androidBitmap.width
    override val height: Int get() = androidBitmap.height

    override fun drawBitmap(sourceBitmap: ParserBitmap, src: ParserRect, dst: ParserRect) {
        val source = (sourceBitmap as KotatsuBitmap).androidBitmap
        canvas.drawBitmap(
            source,
            AndroidRect(src.left, src.top, src.right, src.bottom),
            AndroidRect(dst.left, dst.top, dst.right, dst.bottom),
            null,
        )
    }

    override fun close() {
        if (!androidBitmap.isRecycled) androidBitmap.recycle()
    }

    fun compressTo(output: java.io.OutputStream) {
        androidBitmap.compress(AndroidBitmap.CompressFormat.PNG, 100, output)
    }

    companion object {
        fun create(bitmap: AndroidBitmap): KotatsuBitmap = KotatsuBitmap(
            if (bitmap.isMutable) bitmap else bitmap.copy(AndroidBitmap.Config.ARGB_8888, true),
        )
    }
}