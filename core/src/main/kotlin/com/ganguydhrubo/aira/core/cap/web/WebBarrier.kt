package com.ganguydhrubo.aira.core.cap.web

import com.ganguydhrubo.aira.core.screen.uistate.ScreenCheck
import com.ganguydhrubo.aira.core.screen.uistate.ScreenDiagnosis
import com.ganguydhrubo.aira.core.screen.uistate.ScreenFacts
import com.ganguydhrubo.aira.core.screen.uistate.ScreenState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI

/**
 * Facts collected on the web page: [base] the same as the phone (visible text, password field, black frame...), plus the main document HTTP status,
 * the addresses of frames in the page (only cross-origin ones count), and the current page host name.
 */
data class WebFacts(val base: ScreenFacts, val httpStatus: Int?, val frameUrls: List<String>, val host: String?)

/** Web barrier judgement: first look at signs unique to the web, then fall back to the same [ScreenDiagnosis.classify] as the phone. */
object WebBarrier {
    private val RISK_STATUS = setOf(403, 429, 503)
    private val RISK_WORDS = listOf("blocked", "too many requests")

    /** Frame hosts of human-verification services (recognised by domain suffix). */
    private val CAPTCHA_HOSTS = listOf(
        "recaptcha.net", "hcaptcha.com", "challenges.cloudflare.com", "geetest.com", "arkoselabs.com", "funcaptcha.com",
    )
    /** Hosts that are not dedicated to verification themselves and are told apart by path (host, path prefix). */
    private val CAPTCHA_PATHS = listOf("google.com" to "/recaptcha", "gstatic.com" to "/recaptcha")
    private val CAPTCHA_HOST_WORDS = listOf("captcha")

    /**
     * Wording on risk-control interstitial pages (where the site thinks this visit does not look human or the environment is wrong), which counts when it appears alone (compared with whitespace removed and case ignored).
     * Recognised only when the page has little text: pages with a long body (articles about this kind of problem) do not count.
     */
    private val INTERSTITIAL_WORDS = listOf(
        "unusualtraffic", "unusualactivity", "suspiciousactivity", "automatedqueries", "automatedrequests", "checkingyourbrowser",
        "accesstemporarilyrestricted", "requestwasblocked", "requesthasbeenblocked",
    )
    /** A page with only a title ("security notice", "security check") needs words of the unusual, verification or frequent kind on the same page as well. */
    private val INTERSTITIAL_TITLES = listOf("securitycheck", "securitynotice", "securityverification", "securityalert", "securitywarning")
    private val INTERSTITIAL_CUES = listOf("unusual", "verify", "verification", "suspicious", "robot", "automated", "abnormal", "frequent", "risk")
    /** The upper limit for "the page has little text": the total count of visible text characters (whitespace removed) and the number of entries. */
    private const val INTERSTITIAL_MAX_CHARS = 800
    private const val INTERSTITIAL_MAX_TEXTS = 40

    /** Wording in an API response that means it was blocked by risk control: the same kind as [INTERSTITIAL_WORDS], plus wording commonly used by APIs. */
    private val API_RISK_WORDS = INTERSTITIAL_WORDS + listOf(
        "abnormal", "riskcontrol", "toomanyrequests", "ratelimit",
    )
    /** Only these fields that report a message at the top level of the response are looked at (compared in lower case). */
    private val API_MESSAGE_KEYS = setOf("message", "msg", "errmsg", "errormsg", "error_msg", "errormessage", "error", "tip", "tips", "toast", "reason")
    private const val API_MESSAGE_MAX = 200

    /** Compared with whitespace removed: "Please download the app to continue" is recognised however the spaces are written. */
    private val UNSUPPORTED_WORDS = listOf(
        "pleaseopeninbrowser", "pleaseopeninyourbrowser", "browserisnotsupported", "browsernotsupported", "pleasedownloadtheapptocontinue",
    )

    fun classify(f: WebFacts): ScreenCheck {
        // The same rules as the phone have already judged that a human must handle it (password field, captcha wording, payment): go by that
        val base = ScreenDiagnosis.classify(f.base)
        if (base.state == ScreenState.NEEDS_HUMAN) return base
        val text = f.base.texts.joinToString("\n").lowercase()
        val compact = text.filterNot(Char::isWhitespace)
        val app = f.base.currentApp ?: f.host
        if (f.httpStatus in RISK_STATUS) {
            RISK_WORDS.firstOrNull { it in text }?.let {
                return ScreenCheck(ScreenState.NEEDS_HUMAN, app, true, "access_blocked", "HTTP ${f.httpStatus} with text: $it")
            }
        }
        f.frameUrls.firstOrNull { captchaFrame(it, f.host) }?.let {
            return ScreenCheck(ScreenState.NEEDS_HUMAN, app, true, "captcha", "verification frame from ${WebUrlPolicy.host(it)}")
        }
        interstitial(f.base.texts, compact)?.let {
            return ScreenCheck(ScreenState.NEEDS_HUMAN, app, true, "access_blocked", "risk-control page: \"$it\"")
        }
        UNSUPPORTED_WORDS.firstOrNull { it in compact }?.let {
            return ScreenCheck(ScreenState.NORMAL, app, false, ScreenDiagnosis.UNSUPPORTED_BROWSER,
                "the site refuses this embedded browser (\"$it\"): switch route to the app if it is installed, or end_not_done")
        }
        return base
    }

    /** The wording of a risk-control interstitial on a page with little text; null if there is none. */
    private fun interstitial(texts: List<String>, compact: String): String? {
        if (texts.size > INTERSTITIAL_MAX_TEXTS || compact.length > INTERSTITIAL_MAX_CHARS) return null
        INTERSTITIAL_WORDS.firstOrNull { it in compact }?.let { return it }
        val title = INTERSTITIAL_TITLES.firstOrNull { it in compact } ?: return null
        return INTERSTITIAL_CUES.firstOrNull { it in compact }?.let { "$title … $it" }
    }

    /**
     * Whether an API response [body] the page itself received says it was blocked by risk control: the fields that report a message at the top level of a JSON object (message, msg, error...) contain that kind of wording.
     * Returns that wording (shortened); null if it is not JSON, has no such field or does not say so.
     */
    fun apiRisk(body: String?): String? {
        val text = body?.trim()?.takeIf { it.startsWith("{") } ?: return null
        val o = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        for ((k, v) in o) {
            if (k.lowercase() !in API_MESSAGE_KEYS) continue
            val s = (v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            val compact = s.lowercase().filterNot(Char::isWhitespace)
            if (compact.length > API_MESSAGE_MAX) continue
            if (API_RISK_WORDS.any { it in compact }) return s.trim().take(API_MESSAGE_MAX)
        }
        return null
    }

    /** A frame that is cross-origin (host name differs from the page) and points to a human-verification service. */
    private fun captchaFrame(url: String, pageHost: String?): Boolean {
        val h = WebUrlPolicy.host(url) ?: return false
        if (pageHost != null && h == pageHost.lowercase().removePrefix("www.")) return false
        fun under(d: String) = h == d || h.endsWith(".$d")
        val path = runCatching { URI(url.trim()).rawPath }.getOrNull().orEmpty()
        return CAPTCHA_HOSTS.any(::under) || CAPTCHA_PATHS.any { (d, p) -> under(d) && path.startsWith(p) } ||
            CAPTCHA_HOST_WORDS.any { it in h }
    }
}
