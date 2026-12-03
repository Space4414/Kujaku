package ani.dantotsu.parsers

import eu.kanade.tachiyomi.network.NetworkHelper
import okhttp3.HttpUrl
import okhttp3.Response
import org.jsoup.Jsoup
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException

/** Cloudflare says this site is hard-blocking the user (not a solvable challenge). */
class KotatsuCloudflareBlocked(val url: String) : IOException("Blocked by Cloudflare: $url")

/**
 * Cloudflare detection and cookie helpers for the Kotatsu integration.
 *
 * Detection is ported from Tsuki and is deliberately strict. A request is only treated
 * as challenged when Cloudflare actually answered with a challenge:
 *  - `cf-mitigated: challenge` header (Cloudflare only sends this on challenged responses), or
 *  - HTTP 403/503 from a Cloudflare edge AND an interstitial page (title / DOM markers).
 *
 * Ordinary 200 pages must never trigger it. Many Cloudflare sites embed
 * `/cdn-cgi/challenge-platform/...` scripts (JS detections) or Turnstile widgets in
 * perfectly normal pages, so scanning bodies for those strings caused endless
 * "verification required" loops on pages that had loaded fine.
 */
object KotatsuCloudflare {
    enum class Protection { NONE, CAPTCHA, BLOCKED }

    const val CF_CLEARANCE = "cf_clearance"
    private const val MAX_PEEK_BYTES = 512L * 1024

    fun check(response: Response): Protection {
        val mitigated = response.header("cf-mitigated")
        if (mitigated?.contains("challenge", ignoreCase = true) == true) return Protection.CAPTCHA

        if (response.code != 403 && response.code != 503) return Protection.NONE
        val cloudflareEdge = response.header("cf-ray") != null ||
            response.header("server")?.contains("cloudflare", ignoreCase = true) == true
        if (!cloudflareEdge) return Protection.NONE

        val subtype = response.body?.contentType()?.subtype
        if (subtype != null && !subtype.contains("html", ignoreCase = true)) return Protection.NONE

        val html = runCatching { response.peekBody(MAX_PEEK_BYTES).string() }.getOrNull()
            ?: return Protection.NONE
        val doc = runCatching { Jsoup.parse(html, response.request.url.toString()) }.getOrNull()
            ?: return Protection.NONE
        val title = doc.title().lowercase()

        return when {
            doc.selectFirst("h2[data-translate=blocked_why_headline]") != null -> Protection.BLOCKED
            title.contains("just a moment") || title.contains("attention required") -> Protection.CAPTCHA
            doc.getElementById("challenge-error-title") != null ||
                doc.getElementById("challenge-error-text") != null -> Protection.CAPTCHA
            html.contains("__cf_chl_opt") ||
                html.contains("cf-browser-verification") ||
                html.contains("challenges.cloudflare.com/turnstile") -> Protection.CAPTCHA
            else -> Protection.NONE
        }
    }

    /** True for cookies Cloudflare owns (cleared before a fresh challenge). */
    fun isCloudflareCookie(name: String): Boolean =
        name.startsWith("cf_") || name.startsWith("_cf") || name.startsWith("__cf")

    /** Current `cf_clearance` value for [url], or null. */
    fun clearance(url: HttpUrl): String? =
        Injekt.get<NetworkHelper>().cookieJar.get(url).firstOrNull { it.name == CF_CLEARANCE }?.value

    /** Same as [clearance], reading the raw WebView cookie string for a URL. */
    fun clearanceFromCookieString(cookies: String?): String? =
        cookies.orEmpty().split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("$CF_CLEARANCE=") }
            ?.substringAfter('=')
            ?.takeIf { it.isNotEmpty() }

    /**
     * Expire Cloudflare cookies for [url] under every domain scope they may have been stored
     * with. Older Kujaku builds re-saved clearance as host-scoped copies next to Cloudflare's
     * own domain-scoped cookie; two different `cf_clearance` values sent together are rejected,
     * so every variant has to go before a new challenge is solved.
     */
    fun clearCloudflareCookies(url: HttpUrl) {
        val manager = Injekt.get<NetworkHelper>().cookieJar.manager ?: return
        val origin = url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString()
        val names = manager.getCookie(origin).orEmpty().split(';')
            .map { it.trim().substringBefore('=') }
            .filter { it.isNotEmpty() && isCloudflareCookie(it) }
            .toSet()
        if (names.isEmpty()) return
        val labels = url.host.split('.')
        val scopes = buildList<String?> {
            add(null)
            for (i in 0 until labels.size - 1) {
                val domain = labels.drop(i).joinToString(".")
                add(domain)
                add(".$domain")
            }
        }
        for (name in names) {
            for (scope in scopes) {
                val domainPart = if (scope == null) "" else "; Domain=$scope"
                manager.setCookie(origin, "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/$domainPart")
            }
        }
        manager.flush()
    }
}
