package com.ganguydhrubo.aira.core.agent

/**
 * Website places are written as "Site <host>". Chats saved by version 0.1.53 and older used another prefix; it is still
 * read here so old chats keep their place names, but it is never written.
 */
object SitePlace {
    const val PREFIX = "Site "
    internal const val LEGACY_PREFIX = "\u7f51\u7ad9 "

    fun isSite(target: String): Boolean = target.startsWith(PREFIX) || target.startsWith(LEGACY_PREFIX)

    /** The host without the prefix; the text as it is when it is not a website place. */
    fun host(target: String): String = when {
        target.startsWith(PREFIX) -> target.removePrefix(PREFIX)
        target.startsWith(LEGACY_PREFIX) -> target.removePrefix(LEGACY_PREFIX)
        else -> target
    }
}

fun String.isSitePlace(): Boolean = SitePlace.isSite(this)
fun String.siteHost(): String = SitePlace.host(this)
