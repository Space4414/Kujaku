package ani.dantotsu.parsers

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.content.res.ColorStateList
import android.util.TypedValue
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import android.widget.TextView
import ani.dantotsu.defaultHeaders
import ani.dantotsu.util.Logger
import ani.dantotsu.themes.ThemeManager
import eu.kanade.tachiyomi.network.NetworkHelper
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.atomic.AtomicReference

class KotatsuVerificationComplete : RuntimeException()
class KotatsuVerificationCancelled : RuntimeException()

class KotatsuVerificationActivity : Activity() {
    private var completed = false
    private var pageLoaded = false
    private lateinit var status: TextView
    private lateinit var web: WebView
    private lateinit var targetUrl: String

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        ThemeManager(this).applyTheme()
        targetUrl = intent.getStringExtra("url") ?: run { finish(); return }
        if (!(targetUrl.startsWith("https://", true) || targetUrl.startsWith("http://", true))) {
            finish()
            return
        }

        val cookieManager = CookieManager.getInstance().apply { setAcceptCookie(true) }
        web = WebView(this)
        web.settings.apply {
            userAgentString = defaultHeaders["User-Agent"] ?: userAgentString
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            loadsImagesAutomatically = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            cookieManager.setAcceptThirdPartyCookies(web, true)
        }

        val network = Injekt.get<NetworkHelper>()
        val target = targetUrl.toHttpUrl()
        network.cookieJar.loadForRequest(target).forEach { cookie ->
            cookieManager.setCookie(targetUrl, cookie.toString())
        }
        cookieManager.flush()

        status = TextView(this).apply {
            text = "Complete the website's security check, then continue."
            textSize = 14f
            setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface))
            setPadding(0, 0, 0, dp(12))
        }
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                pageLoaded = false
                Logger.log("Kotatsu verification WebView started: ${url.toHttpUrl().host}${url.toHttpUrl().encodedPath}")
                persistCookies(url, cookieManager)
                status.text = "Waiting for the website to finish its security check…"
            }

            override fun onPageFinished(view: WebView, finishedUrl: String) {
                persistCookies(finishedUrl, cookieManager)
                val hasClearance = cookieManager.getCookie(finishedUrl)
                    .orEmpty()
                    .split(";")
                    .any { it.trim().startsWith("cf_clearance=") }
                pageLoaded = true
                Logger.log(
                    "Kotatsu verification WebView finished: ${runCatching { finishedUrl.toHttpUrl().host + finishedUrl.toHttpUrl().encodedPath }.getOrDefault("unknown-url")}, " +
                        "clearanceCookie=$hasClearance"
                )
                status.text = if (hasClearance) {
                    "Verification cookie detected. Tap Continue to return to Kujaku."
                } else {
                    "Page loaded. If a security check is visible, complete it first, then tap Continue."
                }
            }
        }
        web.webChromeClient = WebChromeClient()

        val done = MaterialButton(this).apply {
            text = "Continue"
            isAllCaps = false
            cornerRadius = dp(18)
            insetTop = 0
            insetBottom = 0
            minHeight = dp(52)
            backgroundTintList = ColorStateList.valueOf(themeColor(com.google.android.material.R.attr.colorPrimary))
            setTextColor(themeColor(com.google.android.material.R.attr.colorOnPrimary))
            setOnClickListener {
                if (!pageLoaded) {
                    status.text = "Please wait until the page finishes loading."
                    return@setOnClickListener
                }
                // CookieManager may not expose cf_clearance immediately after a redirect.
                // Inspect the rendered page; OkHttp remains responsible for rejecting an
                // unverified session and requesting another challenge when necessary.
                val challengeCheck = "(function(){var t=((document.title||'')+' '+(document.body&&document.body.innerText||'')).toLowerCase();var m=['just a moment','performing security verification','verify you are human','checking your browser','enable javascript and cookies'];return m.some(function(x){return t.indexOf(x)>=0;});})()"
                web.evaluateJavascript(challengeCheck) { result ->
                    if (result == "true") {
                        Logger.log("Kotatsu verification Continue tapped while challenge markers remain visible")
                        status.text = "The security check is still showing. Complete it, wait for the page to change, then tap Continue."
                        return@evaluateJavascript
                    }
                    cookieManager.flush()
                    val cookieUrl = web.url ?: targetUrl
                    persistCookies(cookieUrl, cookieManager)
                    Logger.log("Kotatsu verification Continue accepted; returning to parser")
                    completed = true
                    finish()
                }
            }
        }

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(20))
            setBackgroundColor(themeColor(com.google.android.material.R.attr.colorSurface))
            addView(status, LinearLayout.LayoutParams(-1, -2))
            addView(done, LinearLayout.LayoutParams(-1, dp(52)))
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(themeColor(com.google.android.material.R.attr.colorSurface))
            addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(footer, LinearLayout.LayoutParams(-1, -2))
        })
        web.loadUrl(targetUrl)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun themeColor(attribute: Int): Int {
        val value = TypedValue()
        theme.resolveAttribute(attribute, value, true)
        return if (value.resourceId != 0) ContextCompat.getColor(this, value.resourceId) else value.data
    }

    private fun persistCookies(url: String, manager: CookieManager) {
        val target = runCatching { url.toHttpUrl() }.getOrNull() ?: return
        val cookies = manager.getCookie(url).orEmpty().split(";")
        val network = Injekt.get<NetworkHelper>()
        cookies.forEach { raw ->
            val pair = raw.trim()
            if (pair.isEmpty() || !pair.contains("=")) return@forEach
            // CookieManager returns name/value pairs but omits Path and Domain attributes.
            // Rebuild the cookie with Path=/ so the clearance cookie is sent on chapter
            // and image requests, not just the challenge URL's directory.
            val attributes = buildString {
                append(pair)
                // __Host- cookies must not have a Domain attribute.
                if (!pair.substringBefore("=").startsWith("__Host-")) {
                    append("; Domain=")
                    append(target.host)
                }
                append("; Path=/")
                if (target.isHttps) append("; Secure")
            }
            Cookie.parse(target, attributes)?.let {
                network.cookieJar.saveFromResponse(target, listOf(it))
            }
        }
    }

    override fun onDestroy() {
        if (::web.isInitialized) {
            runCatching { web.stopLoading() }
            runCatching { web.destroy() }
        }
        pending.getAndSet(null)?.invoke(completed)
        super.onDestroy()
    }

    companion object {
        val pending = AtomicReference<((Boolean) -> Unit)?>(null)
    }
}
