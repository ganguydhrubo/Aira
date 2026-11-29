package com.ganguydhrubo.aira.core.net

import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.net.Authenticator as JavaAuthenticator
import okhttp3.Authenticator as OkAuthenticator

/** Errors that occur when going through a network proxy, told apart from errors on the provider's side. */
enum class ProxyFailure {
    /** Cannot connect to the proxy, or the proxy did not forward this request. */
    Unreachable,
    /** The proxy wants a username and password, and the one given is wrong (or none was given). */
    AuthFailed,
}

/**
 * The network proxy used by Aira's own network connections (calling models, listing models, signing in to exchange tokens, downloading updates, built-in browser downloads).
 * [source] gives the proxy address currently stored each time (an empty string means none is used); the parsed result is cached by the original text, and [changed] is called after the settings change.
 *
 * - Every request of the OkHttp client built through [client] asks [selector]: this machine and LAN addresses ([LocalHosts.bypassesProxy]) connect directly, others go through the proxy;
 *   when no proxy is set or the proxy does not apply ([ProxyAddress.forApp] is false) it connects directly. Streaming replies are still read piece by piece, without buffering.
 * - The username and password of an HTTP proxy are sent as `Proxy-Authorization` when the proxy asks for them (and before building a tunnel); if a request already sent them and is still rejected, it is not retried.
 * - The username and password of a SOCKS proxy can be given only through the single process-wide [java.net.Authenticator]: the one installed by [installSocksAuth]
 *   answers only queries addressed to the current SOCKS proxy (host and port both match) and answers none else.
 */
class NetProxy(private val source: () -> String) {
    private class Parsed(val raw: String, val address: ProxyAddress?)

    @Volatile private var parsed: Parsed? = null
    private val pools = CopyOnWriteArrayList<WeakReference<okhttp3.ConnectionPool>>()

    /** The proxy Aira's own connections should use right now; null when none is set, the form is wrong, or it does not apply. */
    fun current(): ProxyAddress? {
        val raw = runCatching(source).getOrDefault("")
        parsed?.takeIf { it.raw == raw }?.let { return it.address }
        val address = ProxyAddress.parse(raw)?.takeIf { it.forApp }
        parsed = Parsed(raw, address)
        return address
    }

    /** The proxy to use when connecting to this host; this machine and LAN addresses connect directly (null). */
    fun proxyFor(host: String): ProxyAddress? = current()?.takeUnless { LocalHosts.bypassesProxy(host) }

    val selector: ProxySelector = Selector()

    val authenticator: OkAuthenticator = OkAuthenticator { route, response -> authenticate(route, response) }

    private fun authenticate(route: Route?, response: Response): Request? {
        // Credentials were sent and it was still rejected: no more retries, and the caller reports "the proxy's username or password is wrong"
        if (response.request.header(PROXY_AUTHORIZATION) != null) return null
        val proxy = current() ?: return null
        if (proxy.socks || !proxy.hasCredentials) return null
        if (route != null && route.proxy.type() != Proxy.Type.HTTP) return null
        return response.request.newBuilder().header(PROXY_AUTHORIZATION, Credentials.basic(proxy.user, proxy.password)).build()
    }

    /** Build a client from [builder] that follows the proxy settings here; its connection pool drops idle connections when the settings change. */
    fun client(builder: OkHttpClient.Builder = OkHttpClient.Builder()): OkHttpClient =
        builder.proxySelector(selector).proxyAuthenticator(authenticator).build().also { pools += WeakReference(it.connectionPool) }

    /** The settings changed: parse again, drop all idle connections, and the next request connects by the new settings (requests in progress run to completion as before). */
    fun changed() {
        parsed = null
        pools.removeAll { it.get() == null }
        pools.forEach { it.get()?.evictAll() }
    }

    /** The SOCKS proxy's username and password: answers only queries addressed to the current SOCKS proxy. */
    val socksAuthenticator: JavaAuthenticator = object : JavaAuthenticator() {
        override fun getPasswordAuthentication(): PasswordAuthentication? =
            socksCredentials(requestingProtocol, requestingHost, requestingPort)
    }

    internal fun socksCredentials(protocol: String?, host: String?, port: Int): PasswordAuthentication? {
        val proxy = current() ?: return null
        if (!proxy.socks || !proxy.hasCredentials) return null
        if (protocol?.startsWith("SOCKS", ignoreCase = true) != true) return null
        if (host == null || !host.removeSurrounding("[", "]").equals(proxy.host, ignoreCase = true) || port != proxy.port) return null
        return PasswordAuthentication(proxy.user, proxy.password.toCharArray())
    }

    /** Install [socksAuthenticator] (one per process); called once when the App starts. */
    fun installSocksAuth() = JavaAuthenticator.setDefault(socksAuthenticator)

    private inner class Selector : ProxySelector() {
        val owner: NetProxy get() = this@NetProxy

        override fun select(uri: URI?): List<Proxy> {
            val host = uri?.host ?: return listOf(Proxy.NO_PROXY)
            return listOf(proxyFor(host)?.javaProxy() ?: Proxy.NO_PROXY)
        }

        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
    }

    companion object {
        private const val PROXY_AUTHORIZATION = "Proxy-Authorization"

        /** The one used in the product: when the App starts, [sharedSource] is connected to the stored settings. */
        @Volatile var sharedSource: () -> String = { "" }
        val shared: NetProxy = NetProxy { sharedSource() }

        /** The one that belongs to a client built through [client]; null for other clients. */
        fun of(http: OkHttpClient): NetProxy? = (http.proxySelector as? Selector)?.owner

        /** Whether this failure is a proxy problem: [http] went through a proxy when connecting to [url], and the error was in connecting to the proxy or passing through it. */
        fun failure(http: OkHttpClient, url: HttpUrl, e: IOException): ProxyFailure? {
            of(http)?.proxyFor(url.host) ?: return null
            return classify(e)
        }

        /**
         * Classification of network errors when going through a proxy: the proxy rejecting the username/password counts as [ProxyFailure.AuthFailed]; failing to connect to the proxy (connection refused, host not found, connection timeout),
         * the proxy failing to build a tunnel, or a SOCKS handshake error counts as [ProxyFailure.Unreachable]; a drop while reading the reply and the like are not proxy problems (null).
         */
        fun classify(e: IOException): ProxyFailure? {
            val chain = generateSequence(e as Throwable) { it.cause }.take(6).toList()
            val messages = chain.map { it.message.orEmpty() }
            if (messages.any { it.contains("authenticate with proxy", true) || (it.contains("SOCKS", true) && it.contains("auth", true)) }) {
                return ProxyFailure.AuthFailed
            }
            if (messages.any { it.contains("for CONNECT", true) || it.contains("SOCKS", true) }) return ProxyFailure.Unreachable
            val connecting = chain.any {
                it is ConnectException || it is NoRouteToHostException || it is UnknownHostException ||
                    (it is SocketTimeoutException && it.message.orEmpty().contains("connect", true))
            }
            return if (connecting) ProxyFailure.Unreachable else null
        }
    }
}
