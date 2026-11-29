package com.ganguydhrubo.aira.download

import com.ganguydhrubo.aira.about.AiraLinks
import com.ganguydhrubo.aira.about.UpdateMirror
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * The allowlist of download addresses, shared by App updates and voice packs. An address may only be the "official address" itself, or "a built-in/user-added mirror prefix + the official address".
 * The mirror itself is still trusted by the user; after download the size and digest are checked as usual (and the signature too for an update package), so loosening the address does not let any other file in.
 *
 * - Update package ([suffix] is `.apk`): the official address may only be an HTTPS release attachment of the Aira repository.
 * - Voice pack ([suffix] is empty): the official address is the Release address given by the manifest or the upstream address, and the caller passes in the exact address of this file.
 *   A Release address is likewise a release attachment of the Aira repository; an upstream address is accepted only as a HuggingFace pinned commit (`/resolve/<commit>/`),
 *   and the GitHub raw file (the license text) that the manifest separately states and that is likewise pinned to a commit. Mirrors mirror only GitHub release attachments.
 */
object DownloadUrls {
    private val release = "${AiraLinks.RELEASES}/download/".toHttpUrl()
    private val commit = "[0-9a-f]{40}"
    /** The upstream host and its pinned-commit path forms: `/<author>/<repo>/resolve/<commit>/...`, `/<author>/<repo>/<commit>/...`. */
    private val upstream = mapOf(
        "huggingface.co" to Regex("/[^/]+/[^/]+/resolve/$commit/.+"),
        "raw.githubusercontent.com" to Regex("/[^/]+/[^/]+/$commit/.+"),
    )

    /** [url] is an HTTPS release attachment of the Aira repository and ends with [suffix] (case-insensitive; no limit when empty). */
    fun requireRelease(url: String, suffix: String?) {
        val parsed = url.toHttpUrl()
        requireHttps(parsed)
        require(parsed.host == release.host)
        require(parsed.encodedPath.startsWith(release.encodedPath))
        requireSuffix(parsed, suffix)
    }

    /**
     * [url] may only be [official] itself, or some prefix in [mirrors] + [official].
     * When [suffix] is `.apk` these are the rules of an update package; when empty they are the rules of a voice pack, and [official] may be a Release or an upstream address.
     * An unqualified one throws [IllegalArgumentException].
     */
    fun requireTrusted(url: String, official: String, mirrors: List<UpdateMirror>, suffix: String?) {
        if (url == official) {
            if (suffix != null) requireRelease(url, suffix) else requireOfficialPackUrl(url)
            return
        }
        require(mirrors.any { url == it.prefix + official }) { "not an official or configured mirror URL" }
        // The caller has already verified the official address of an update package; a voice pack has two kinds of official address, and a mirror can wrap only a Release address.
        if (suffix == null) requireRelease(official, null)
        val parsed = url.toHttpUrl()
        require(parsed.isHttps)
        require(parsed.username.isEmpty() && parsed.password.isEmpty())
        requireSuffix(parsed, suffix)
    }

    private fun requireOfficialPackUrl(url: String) {
        val parsed = url.toHttpUrl()
        if (parsed.host == release.host) return requireRelease(url, null)
        requireHttps(parsed)
        val path = requireNotNull(upstream[parsed.host]) { "not a trusted voice-pack host" }
        require(parsed.query == null && parsed.fragment == null)
        require(path.matches(parsed.encodedPath))
    }

    private fun requireHttps(parsed: HttpUrl) {
        require(parsed.isHttps && parsed.port == 443)
        require(parsed.username.isEmpty() && parsed.password.isEmpty())
    }

    private fun requireSuffix(parsed: HttpUrl, suffix: String?) {
        if (suffix != null) require(parsed.encodedPath.endsWith(suffix, ignoreCase = true))
    }
}
