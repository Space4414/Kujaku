package ani.dantotsu.parsers

import android.annotation.SuppressLint
import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import ani.dantotsu.defaultHeaders
import ani.dantotsu.themes.ThemeManager
import ani.dantotsu.util.Logger
import com.google.android.material.button.MaterialButton
import eu.kanade.tachiyomi.network.NetworkHelper
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class KotatsuVerificationComplete : RuntimeException()
class KotatsuVerificationCancelled : RuntimeException()

/**
 * Shows the website in a WebView so Cloudflare's challenge can run, and returns as soon as
 * Cloudflare issues cf_clearance (same approach as Tsuki's CloudFlareActivity).
 *
 * Key points:
 *  - The WebView uses the *same user agent as the request that was challenged*. cf_clearance is
 *    bound to the UA, so a different one makes the cookie useless for the parser's requests.
 *  - OkHttp's cookie jar is CookieManager, so there is nothing to copy: the cookie is shared.
 *  - Completion is automatic on a fresh cf_clearance; the Continue button is only a fallback
 *    for sites that never issue one.
 */
class KotatsuVerificationActivity : Activity() {
    private var completed = false
    private var pageLoaded = false
    private var pageStarts = 0
    private var restarts = 0
    private lateinit var status: TextView
    private lateinit var web: WebView
    private lateinit var targetUrl: String
    private var interceptHeaders = false
    private var previousClearance: String? = null
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var cookieManager: CookieManager

    private val clearancePoller = object : Runnable {
        override fun run() {
            if (completed || isFinishing) return
            if (hasClearance()) {
                finishVerified("poll")
            } else {
                handler.postDelayed(this, POLL_INTERVAL_MS)
            }
        }
    }

    private val slowWatchdog = Runnable {
        if (!completed && !isFinishing) {
            status.text = "Still waiting for Cloudflare. Tap Retry to restart the check, or " +
                "Continue if the website itself is showing normally."
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        ThemeManager(this).applyTheme()
        targetUrl = intent.getStringExtra("url") ?: run { finish(); return }
        if (!(targetUrl.startsWith("https://", true) || targetUrl.startsWith("http://", true))) {
            finish()
            return
        }
        interceptHeaders = intent.getBooleanExtra("intercept_headers", false)
        previousClearance = intent.getStringExtra("previous_clearance")
        val userAgent = intent.getStringExtra("user_agent")?.takeIf { it.isNotBlank() }
            ?: defaultHeaders["User-Agent"]

        cookieManager = CookieManager.getInstance().apply { setAcceptCookie(true) }
        web = WebView(this)
        web.settings.apply {
            if (userAgent != null) userAgentString = userAgent
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            loadsImagesAutomatically = true
            mediaPlaybackRequiresUserGesture = false
            allowContentAccess = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            cookieManager.setAcceptThirdPartyCookies(web, true)
        }

        status = TextView(this).apply {
            text = "Complete the website's security check. This closes automatically when it passes."
            textSize = 14f
            setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface))
            setPadding(0, 0, 0, dp(12))
        }
        web.webViewClient = VerificationClient()
        web.webChromeClient = WebChromeClient()

        val retry = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Retry"
            isAllCaps = false
            cornerRadius = dp(18)
            insetTop = 0
            insetBottom = 0
            minHeight = dp(48)
            setOnClickListener { restartCheck(manual = true) }
        }
        val done = MaterialButton(this).apply {
            text = "Continue"
            isAllCaps = false
            cornerRadius = dp(18)
            insetTop = 0
            insetBottom = 0
            minHeight = dp(52)
            backgroundTintList = ColorStateList.valueOf(themeColor(com.google.android.material.R.attr.colorPrimary))
            setTextColor(themeColor(com.google.android.material.R.attr.colorOnPrimary))
            setOnClickListener { onContinueTapped() }
        }

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(retry, LinearLayout.LayoutParams(0, dp(52), 1f).apply { rightMargin = dp(8) })
            addView(done, LinearLayout.LayoutParams(0, dp(52), 2f))
        }
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(20))
            setBackgroundColor(themeColor(com.google.android.material.R.attr.colorSurface))
            addView(status, LinearLayout.LayoutParams(-1, -2))
            addView(buttons, LinearLayout.LayoutParams(-1, -2))
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(themeColor(com.google.android.material.R.attr.colorSurface))
            addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(footer, LinearLayout.LayoutParams(-1, -2))
        })

        handler.postDelayed(clearancePoller, POLL_INTERVAL_MS)
        handler.postDelayed(slowWatchdog, SLOW_AFTER_MS)
        web.loadUrl(targetUrl)
    }

    /** Fallback for sites that never issue cf_clearance: accept only if no challenge is showing. */
    private fun onContinueTapped() {
        if (hasClearance()) {
            finishVerified("continue+clearance")
            return
        }
        if (!pageLoaded) {
            status.text = "Please wait until the page finishes loading."
            return
        }
        val challengeCheck = "(function(){var t=((document.title||'')+' '+(document.body&&document.body.innerText||'')).toLowerCase();var m=['just a moment','performing security verification','verify you are human','checking your browser','enable javascript and cookies'];return m.some(function(x){return t.indexOf(x)>=0;});})()"
        web.evaluateJavascript(challengeCheck) { result ->
            if (result == "true") {
                status.text = "The security check is still showing. Complete it, wait for the page to change, then tap Continue."
            } else {
                finishVerified("continue")
            }
        }
    }

    private fun hasClearance(): Boolean {
        // Compare against the exact challenged origin. A redirect to www or another
        // subdomain can expose a different stale host-scoped cookie.
        val current = KotatsuCloudflare.clearanceFromCookieString(cookieManager.getCookie(targetUrl))
        // A cookie left over from an earlier visit is not proof that this challenge passed.
        // Cloudflare clearance is tied to the browser session and can be stale/rejected.
        return !current.isNullOrBlank() && current != previousClearance
    }

    private fun finishVerified(reason: String) {
        if (completed) return
        completed = true
        cookieManager.flush()
        Logger.log("Kotatsu verification finished ($reason), clearance=${hasClearance()}")
        // Give Cloudflare's page a moment to finish its own redirect before tearing down.
        handler.postDelayed({ if (!isFinishing) finish() }, 250L)
    }

    /** Like Tsuki's restartCheck: wipe Cloudflare cookies and load the target from scratch. */
    private fun restartCheck(manual: Boolean) {
        if (completed) return
        pageStarts = 0
        restarts++
        Logger.log("Kotatsu verification restart (manual=$manual, count=$restarts)")
        web.stopLoading()
        runCatching { KotatsuCloudflare.clearCloudflareCookies(targetUrl.toHttpUrl()) }
        status.text = "Restarting the security check…"
        handler.removeCallbacks(slowWatchdog)
        handler.postDelayed(slowWatchdog, SLOW_AFTER_MS)
        web.loadUrl(targetUrl)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun themeColor(attribute: Int): Int {
        val value = TypedValue()
        theme.resolveAttribute(attribute, value, true)
        return if (value.resourceId != 0) ContextCompat.getColor(this, value.resourceId) else value.data
    }

    private inner class VerificationClient : WebViewClient() {
        private val targetUri = runCatching { URI(targetUrl) }.getOrNull()
        private val blockedHeaders = setOf("sec-ch-ua", "sec-ch-ua-full-version-list", "x-requested-with")
        private val replayClient by lazy {
            OkHttpClient.Builder()
                .cookieJar(Injekt.get<NetworkHelper>().cookieJar)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            pageLoaded = false
            view.evaluateJavascript(ANTI_DETECTION_JS, null)
            status.text = "Waiting for the website to finish its security check…"
            if (hasClearance()) {
                finishVerified("page-start")
                return
            }
            // Loop detection (as in Tsuki): several navigations without ever getting clearance.
            pageStarts++
            if (pageStarts >= LOOP_COUNTER && restarts < MAX_AUTO_RESTARTS) {
                restartCheck(manual = false)
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            pageLoaded = true
            cookieManager.flush()
            if (hasClearance()) {
                finishVerified("page-finished")
            } else if (!completed) {
                status.text = "Page loaded. If a security check is visible, complete it. " +
                    "If the website looks normal, tap Continue."
            }
        }

        /**
         * Optional, for sources that declare ConfigKey.InterceptCloudflare: replay the main
         * document request without the headers that mark an Android WebView
         * (X-Requested-With, sec-ch-ua*), which some Cloudflare rules reject outright.
         */
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            if (!interceptHeaders || request.method != "GET" || !request.isForMainFrame) return null
            if (request.requestHeaders.keys.none { it.lowercase(Locale.ROOT) in blockedHeaders }) return null
            val uri = runCatching { URI(request.url.toString()) }.getOrNull() ?: return null
            val sameOrigin = uri.scheme.equals(targetUri?.scheme, true) &&
                uri.host.equals(targetUri?.host, true)
            if (!sameOrigin) return null
            return try {
                val builder = Request.Builder().url(request.url.toString())
                request.requestHeaders.forEach { (k, v) ->
                    if (k.lowercase(Locale.ROOT) !in blockedHeaders) builder.addHeader(k, v)
                }
                val response = replayClient.newCall(builder.build()).execute()
                val contentType = response.header("Content-Type")
                val mime = contentType?.substringBefore(';')?.trim() ?: "text/html"
                val charset = contentType?.split(';')
                    ?.firstOrNull { it.trim().startsWith("charset=", true) }
                    ?.substringAfter('=')?.trim() ?: "UTF-8"
                WebResourceResponse(mime, charset, response.body?.byteStream()).apply {
                    setStatusCodeAndReasonPhrase(response.code, response.message.ifBlank { "OK" })
                    responseHeaders = response.headers.toMultimap().mapValues { it.value.joinToString(",") }
                }
            } catch (e: Exception) {
                Logger.log("Kotatsu verification header-replay failed: ${e.message}")
                null
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (::web.isInitialized) {
            runCatching { web.stopLoading() }
            runCatching { web.destroy() }
        }
        if (::cookieManager.isInitialized) cookieManager.flush()
        pending.getAndSet(null)?.invoke(completed)
        super.onDestroy()
    }

    companion object {
        val pending = AtomicReference<((Boolean) -> Unit)?>(null)
        private const val POLL_INTERVAL_MS = 500L
        private const val SLOW_AFTER_MS = 30_000L
        private const val LOOP_COUNTER = 4
        private const val MAX_AUTO_RESTARTS = 2

        /** Best-effort masking of default WebView automation signals (same script as Tsuki). */
        private const val ANTI_DETECTION_JS = """
            (function() {
              try {
                Object.defineProperty(navigator, 'webdriver', { get: () => undefined, configurable: true });
                window.chrome = window.chrome || { runtime: {}, loadTimes: function() { return {}; }, csi: function() { return {}; }, app: { isInstalled: false } };
                Object.defineProperty(navigator, 'plugins', { get: () => [1, 2, 3, 4, 5], configurable: true });
                Object.defineProperty(navigator, 'languages', { get: () => ['en-US', 'en'], configurable: true });
                window.outerHeight = window.innerHeight;
                window.outerWidth = window.innerWidth;
              } catch (e) {}
            })();
        """
    }
}
