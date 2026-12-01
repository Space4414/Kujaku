package ani.dantotsu.parsers

import android.app.Activity
import android.os.Bundle
import android.os.Build
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebChromeClient
import android.widget.Button
import android.widget.LinearLayout
import ani.dantotsu.defaultHeaders
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import eu.kanade.tachiyomi.network.NetworkHelper
import ani.dantotsu.themes.ThemeManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class KotatsuVerificationComplete : RuntimeException()

class KotatsuVerificationActivity : Activity() {
    private var completed = false
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        ThemeManager(this).applyTheme()
        val url = intent.getStringExtra("url")
        if (url == null || !(url.startsWith("https://", true) || url.startsWith("http://", true))) {
            finish()
            return
        }
        val cookieManager = CookieManager.getInstance().apply { setAcceptCookie(true) }
        val web = WebView(this)
        web.settings.userAgentString = defaultHeaders["User-Agent"] ?: web.settings.userAgentString
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.javaScriptCanOpenWindowsAutomatically = true
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, finishedUrl: String) {
                val finishedTarget = runCatching { finishedUrl.toHttpUrl() }.getOrNull() ?: return
                val cookies = cookieManager.getCookie(finishedUrl).orEmpty().split(";")
                    .mapNotNull { Cookie.parse(finishedTarget, it.trim()) }
                if (cookies.isNotEmpty()) {
                    Injekt.get<NetworkHelper>().cookieJar.saveFromResponse(finishedTarget, cookies)
                }
            }
        }
        web.webChromeClient = WebChromeClient()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            cookieManager.setAcceptThirdPartyCookies(web, true)
        }
        val target = url.toHttpUrl()
        Injekt.get<NetworkHelper>().cookieJar.loadForRequest(target).forEach {
            cookieManager.setCookie(url, it.toString())
        }
        cookieManager.flush()
        val done = Button(this).apply {
            text = "Continue"
            setOnClickListener {
                cookieManager.flush()
                val cookieUrl = web.url ?: url
                val cookieTarget = runCatching { cookieUrl.toHttpUrl() }.getOrDefault(target)
                val cookies = cookieManager.getCookie(cookieUrl).orEmpty().split(";")
                    .mapNotNull { Cookie.parse(cookieTarget, it.trim()) }
                if (cookies.isNotEmpty()) {
                    Injekt.get<NetworkHelper>().cookieJar.saveFromResponse(cookieTarget, cookies)
                }
                completed = true
                finish()
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(done)
        })
        web.loadUrl(url)
    }
    override fun onDestroy() {
        pending.getAndSet(null)?.invoke(completed)
        super.onDestroy()
    }
    companion object {
        val pending = AtomicReference<((Boolean) -> Unit)?>(null)
    }
}