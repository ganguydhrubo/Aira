package com.ganguydhrubo.aira.core.net

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Whether an address is on this machine or the LAN. It looks only at the address itself, with no domain name resolution.
 * - [isLocal] (strict): this machine (localhost, 127.0.0.0/8, ::1), private ranges (10/8, 172.16/12, 192.168/16, IPv6 fc00::/7),
 *   link-local (169.254/16, fe80::/10) and `.local` names. Used for judging whether plain-text http is safe and the like.
 * - [bypassesProxy] (looser): addresses that still connect directly when going through a network proxy -- besides [isLocal], also host names without a dot (machine names on the LAN),
 *   suffixes commonly used on a LAN (`.lan`, `.home.arpa`, `.internal`) and the carrier-grade NAT shared range 100.64/10 (mesh networking tools often give devices addresses in this range).
 *   A proxy mostly cannot reach model services running on this machine or the LAN, so they connect directly.
 */
object LocalHosts {
    fun isLocal(host: String): Boolean {
        val h = normalize(host)
        if (h.isEmpty()) return false
        if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local")) return true
        ipv4(h)?.let { (a, b) -> return privateIpv4(a, b) }
        if (':' in h) {
            // The full form of ::1 is also this machine's loopback
            if (h == "::1" || h == "0:0:0:0:0:0:0:1") return true
            // ::ffff:a.b.c.d is IPv4-mapped IPv6, judged by the IPv4 part inside; local model services are often written this way
            if (h.startsWith("::ffff:")) {
                val (a, b) = ipv4(h.removePrefix("::ffff:")) ?: return false
                return privateIpv4(a, b)
            }
            val first = h.substringBefore(':').toIntOrNull(16) ?: return false
            return first and 0xfe00 == 0xfc00 || first and 0xffc0 == 0xfe80
        }
        return false
    }

    private fun privateIpv4(a: Int, b: Int) =
        a == 127 || a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)

    /**
     * Whether it is this machine, the LAN, or the CGNAT range 100.64/10 commonly used by mesh networking tools.
     * VPNs like Tailscale give devices addresses in this range and the traffic is already encrypted at the network layer, so plain-text http is also safe;
     * so judgements such as "is plain-text http acceptable" treat it as a private address. It recognises this one range more than [isLocal].
     */
    fun isPrivateOrMesh(host: String): Boolean {
        if (isLocal(host)) return true
        val h = normalize(host)
        if (h.isEmpty()) return false
        ipv4(h)?.let { (a, b) -> return a == 100 && b in 64..127 }
        if (h.startsWith("::ffff:")) {
            val (a, b) = ipv4(h.removePrefix("::ffff:")) ?: return false
            return a == 100 && b in 64..127
        }
        return false
    }

    /** This host still connects directly when going through a network proxy. */
    fun bypassesProxy(host: String): Boolean {
        if (isLocal(host)) return true
        val h = normalize(host)
        if (h.isEmpty()) return false
        if (PROXY_SUFFIXES.any { h.endsWith(it) }) return true
        ipv4(h)?.let { (a, b) -> return a == 100 && b in 64..127 }
        if (':' in h) return false
        return '.' !in h
    }

    /** An address that is plain-text http and not on this machine or the LAN: the key and the conversation would travel the network unencrypted. Addresses that cannot be recognised do not count. */
    fun unencryptedRemote(url: String): Boolean {
        val u = url.trim().toHttpUrlOrNull() ?: return false
        return !u.isHttps && !isLocal(u.host)
    }

    private val PROXY_SUFFIXES = listOf(".lan", ".home.arpa", ".internal")

    /**
     * The browser's direct-connect rules (the same set as [bypassesProxy], written in the format the browser engine understands); the engine already connects directly to local addresses,
     * and host names without a dot are handled separately by "simple host names connect directly".
     */
    val BYPASS_RULES: List<String> = listOf(
        "localhost", "*.localhost", "*.local", "*.lan", "*.home.arpa", "*.internal",
        "127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10",
        "fc00::/7", "fe80::/10",
    )

    /** The no_proxy for command-line tools: comma-separated hosts, suffixes and ranges (a tool that does not understand ranges at least understands the first three). */
    const val NO_PROXY = "localhost,127.0.0.1,::1,127.0.0.0/8,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,169.254.0.0/16,100.64.0.0/10," +
        "fc00::/7,fe80::/10,.localhost,.local,.lan,.home.arpa,.internal"

    private fun normalize(host: String) = host.trim().trimStart('[').trimEnd(']').trimEnd('.').lowercase()

    /** The first two segments of a dotted four-segment IPv4; null if it is not IPv4. */
    private fun ipv4(h: String): Pair<Int, Int>? {
        val parts = h.split('.')
        if (parts.size != 4) return null
        val n = parts.map { p -> p.toIntOrNull()?.takeIf { p.isNotEmpty() && p.all(Char::isDigit) && it in 0..255 } ?: return null }
        return n[0] to n[1]
    }
}
