package com.ganguydhrubo.aira.cap.web

import android.util.Log
import com.ganguydhrubo.aira.core.cap.web.WebUrlPolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.net.URI
import java.util.concurrent.Executors

/** The login state seen on the page. */
enum class LoginState { SignedIn, SignedOut, Unknown }

/**
 * Page signs used to judge login state, taking only what is visible in the account area at the top of the page (header, navigation bar, banner, or the top slice of the page):
 * [url] the current address; [passwordVisible] a visible password field is on the page; [account] the text of visible links and buttons in the account area;
 * [avatars] visible avatars in the account area (ones in comments, lists and articles do not count).
 */
data class LoginSignals(
    val url: String?,
    val passwordVisible: Boolean,
    val account: List<String>,
    val avatars: Int,
)

/**
 * A generic login-state judgement that knows no specific site:
 * - Logged in: the account area shows a link like "log out", (the whole text is it or starts with it), or an entry like "my account",
 *   and no visible sign-in entry;
 * - Logged out: a visible password field, or the account area shows a "sign in" entry with no account entry and avatar;
 * - An avatar is only used to rule out "logged out" and cannot by itself make the state logged in; when the address looks like a login page (single sign-on, passport redirect in progress) no conclusion is drawn.
 * Everything else is [LoginState.Unknown]: the registry is left alone.
 */
object LoginProbe {
    private val LOGIN_PATH = Regex("""(^|[/_.-])(log-?in|sign-?in|sign_in|logon|passport|sso|oauth|authorize|auth/login|account/login|user/login)([/_.?#-]|$)""", RegexOption.IGNORE_CASE)
    /** Counts only if the whole text is it (too common, and one starting with it usually means something else, such as "exit full screen"). */
    private val LOGOUT_EXACT = setOf("logout", "signout")
    /** The whole text is it, or starts with it (at most [LOGOUT_SLACK] more characters after it). */
    private val LOGOUT = listOf("log out", "sign out", "log off")
    /** Ones with these words are not logout links (an explanation of deleting an account, a help page). */
    private val NOT_LOGOUT = listOf("help", "how to", "delete account")
    private val SIGN_IN = listOf("log in", "login", "sign in", "signin", "sign in / register", "sign up / log in")
    private val ACCOUNT = listOf("my account", "your account", "account settings")
    /** How many more characters may follow a "log out" kind of word and still count (such as "Log out >"; "Log out of Example" does not count, anything too long is a sentence). */
    private const val LOGOUT_SLACK = 4

    fun classify(s: LoginSignals): LoginState {
        val texts = s.account.map(::norm)
        val logout = texts.any(::isLogout)
        val account = texts.any { t -> ACCOUNT.any { t == it || t.startsWith(it) } }
        val signIn = texts.any { it in SIGN_IN }
        // Login, single sign-on and authorisation pages are mostly mid-redirect: draw no conclusion, leave the registry alone
        if (loginUrl(s.url)) return LoginState.Unknown
        if (s.passwordVisible && !logout) return LoginState.SignedOut
        if ((logout || account) && !signIn && !s.passwordVisible) return LoginState.SignedIn
        if (signIn && !logout && !account && s.avatars == 0) return LoginState.SignedOut
        return LoginState.Unknown
    }

    private fun isLogout(t: String) =
        NOT_LOGOUT.none { t.contains(it) } &&
            (t in LOGOUT_EXACT || LOGOUT.any { w -> t == w || (t.startsWith(w) && t.length <= w.length + LOGOUT_SLACK) })

    /** The address is a login, single sign-on or authorisation page: recognised by path (mentioning login in the query string does not count). */
    fun loginUrl(url: String?): Boolean {
        val path = url?.let { runCatching { URI(it.trim()).rawPath }.getOrNull() } ?: return false
        return LOGIN_PATH.containsMatchIn(path)
    }

    private fun norm(t: String) = t.trim().lowercase().replace(Regex("\\s+"), " ")

    /** Parses the result [SCRIPT] returns through evaluateJavascript (a JSON string literal); null if it cannot be read. */
    fun parse(raw: String?): LoginSignals? {
        val inner = runCatching { (Json.parseToJsonElement(raw ?: return null) as? JsonPrimitive)?.contentOrNull }.getOrNull() ?: return null
        val o = runCatching { Json.parseToJsonElement(inner) as? JsonObject }.getOrNull() ?: return null
        return LoginSignals(
            url = (o["url"] as? JsonPrimitive)?.contentOrNull,
            passwordVisible = (o["pw"] as? JsonPrimitive)?.booleanOrNull == true,
            account = (o["account"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content },
            avatars = (o["avatars"] as? JsonPrimitive)?.intOrNull ?: 0,
        )
    }

    /**
     * A read-only script that collects signs in the page's main frame: reads only the DOM, changes no page and sends no request. Walks at most [SCAN_BUDGET] elements in document order;
     * the account area is what is in the header / navigation / banner, or whose top edge is within the top 160 pixels of the page; avatars in comments, list items and articles do not count.
     */
    val SCRIPT = """(function(){try{
var out={url:location.href,pw:false,account:[],avatars:0},budget=$SCAN_BUDGET;
function vis(e){var r=e.getBoundingClientRect();if(r.width<2||r.height<2)return null;var c=getComputedStyle(e);return c.display!=='none'&&c.visibility!=='hidden'&&+c.opacity>0.05?r:null;}
function top(e,r){return r.top+scrollY<160||!!e.closest('header,nav,[role=banner],[role=navigation]');}
var w=document.createTreeWalker(document.body||document.documentElement,NodeFilter.SHOW_ELEMENT),e,n=0;
while((e=w.nextNode())&&n++<budget){var t=e.tagName,r;
if(t==='INPUT'){var y=(e.getAttribute('type')||'').toLowerCase();if(y==='password'&&!out.pw&&vis(e))out.pw=true;if(y!=='submit'&&y!=='button')continue;}
if(t==='A'||t==='BUTTON'||t==='INPUT'||e.getAttribute('role')==='button'||e.getAttribute('role')==='link'||e.getAttribute('role')==='menuitem'){
if(out.account.length>=60)continue;var s=String(e.innerText||e.value||e.getAttribute('aria-label')||e.getAttribute('title')||'').replace(/\s+/g,' ').trim();
if(s&&s.length<=24&&(r=vis(e))&&top(e,r))out.account.push(s);continue;}
if(t==='IMG'&&out.avatars<3){var k=(e.className&&typeof e.className==='string'?e.className:'')+' '+(e.getAttribute('alt')||'')+' '+(e.getAttribute('src')||'');
if(/avatar/i.test(k)&&(r=vis(e))&&top(e,r)&&!e.closest('article,li,[class*=comment],[class*=list],[class*=feed]'))out.avatars++;}}
return JSON.stringify(out);}catch(x){return null;}})()"""

    private const val SCAN_BUDGET = 4000
    private const val TAG = "AiraLoginProbe"
    /** Parsing, judging and writing the registry all happen on it, not on the main thread. */
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "aira-login-probe").apply { isDaemon = true } }

    /**
     * Called on the main thread: takes a look at the login state of [tab]'s current page (the script runs in the page), parsing and judging are done on a background thread, and the callback (site host name, state) is on a background thread too.
     * No callback when the tab can no longer be used, is still loading, cannot be read, or switched to another site during the read.
     */
    fun probe(tab: WebTab, onResult: (String, LoginState) -> Unit) {
        if (tab.destroyed || tab.crashed || tab.loading) return
        val host = tab.view.url?.takeIf { it.startsWith("http") }?.let(WebUrlPolicy::host) ?: return
        tab.view.evaluateJavascript(SCRIPT) { raw ->
            worker.execute {
                val signals = parse(raw) ?: return@execute
                if (signals.url?.let(WebUrlPolicy::host) != host) return@execute
                val state = classify(signals)
                Log.i(TAG, "login probe $host: $state")
                onResult(host, state)
            }
        }
    }
}
