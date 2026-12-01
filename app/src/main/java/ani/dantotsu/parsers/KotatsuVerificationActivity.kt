package ani.dantotsu.parsers

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import ani.dantotsu.defaultHeaders
import ani.dantotsu.themes.ThemeManager
import eu.kanade.tachiyomi.network.NetworkHelper
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.atomic.AtomicReference

class KotatsuVerificationComplete : RuntimeException()

class KotatsuVerificationActivity : Activity() {
    private var completed = false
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
            text = "Complete the Cloudflare check in the page, then tap Continue."
            setPadding(24, 12, 24, 12)
        }
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                persistCookies(url, cookieManager)
                status.text = "Waiting for the website to finish its security check…"
            }

            override fun onPageFinished(view: WebView, finishedUrl: String) {
                persistCookies(finishedUrl, cookieManager)
                val hasClearance = cookieManager.getCookie(finishedUrl)
                    .orEmpty()
                    .split(";")
                    .any { it.trim().startsWith("cf_clearance=") }
                status.text = if (hasClearance) {
                    "Verification detected. Tap Continue to return to Kujaku."
                } else {
                    "If a security check appears, complete it first. Tap Continue once the page has loaded."
                }
            }
        }
        web.webChromeClient = WebChromeClient()

        val done = Button(this).apply {
            text = "Continue"
            setOnClickListener {
                cookieManager.flush()
                val cookieUrl = web.url ?: targetUrl
                persistCookies(cookieUrl, cookieManager)
                val hasClearance = cookieManager.getCookie(cookieUrl)
                    .orEmpty()
                    .split(";")
                    .any { it.trim().startsWith("cf_clearance=") }
                if (!hasClearance) {
                    status.text = "Cloudflare has not issued a clearance cookie yet. Finish the check and try again."
                    return@setOnClickListener
                }
                completed = true
                finish()
            }
        }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(status, LinearLayout.LayoutParams(-1, -2))
            addView(done, LinearLayout.LayoutParams(-1, -2))
        })
        web.loadUrl(targetUrl)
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
