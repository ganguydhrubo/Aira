package com.ganguydhrubo.aira.export.html

import org.commonmark.renderer.html.DefaultUrlSanitizer
import org.commonmark.renderer.html.UrlSanitizer
import java.net.URLEncoder

/** All text in the HTML that comes from conversations, web pages, tools or files passes through here. */
internal object HtmlText {
    fun escape(text: String): String = buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    /** External links allow only http/https, and the returned value has already been attribute-escaped. */
    fun link(url: String): String? {
        val trimmed = url.trim()
        if (!isRemote(trimmed)) return null
        return escape(trimmed)
    }

    /** A path inside the package keeps a single-segment file name, and the separators and HTML characters are all percent-encoded. */
    fun assetPath(fileName: String): String =
        "assets/" + URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")

    /**
     * CommonMark's own sanitizer keeps relative addresses. The model body allows only explicit http/https links,
     * and the safe data images on this class's allowlist; relative paths are generated only by this backend for the assets inside the package.
     */
    fun urlSanitizer(): UrlSanitizer {
        val delegate = DefaultUrlSanitizer(listOf("http", "https"))
        return object : UrlSanitizer {
            override fun sanitizeLinkUrl(url: String): String =
                if (isRemote(url.trim())) delegate.sanitizeLinkUrl(url) else ""

            override fun sanitizeImageUrl(url: String): String {
                val trimmed = url.trim()
                if (SAFE_DATA_IMAGE.containsMatchIn(trimmed)) return trimmed
                return if (isRemote(trimmed)) delegate.sanitizeImageUrl(url) else ""
            }
        }
    }

    private val SAFE_DATA_IMAGE = Regex("^data:image/(?:png|gif|jpeg|webp)(?:[;,]|$)", RegexOption.IGNORE_CASE)

    private fun isRemote(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)
}
