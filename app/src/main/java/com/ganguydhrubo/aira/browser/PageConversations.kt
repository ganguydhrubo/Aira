package com.ganguydhrubo.aira.browser

import com.ganguydhrubo.aira.chat.ConversationSummary
import com.ganguydhrubo.aira.chat.PageOrigin
import com.ganguydhrubo.aira.core.cap.web.WebUrlPolicy

/**
 * Which conversation to continue when asking Aira about a page on the browser page (pure logic). Rules:
 * 1. For a page (same URL, the part after `#` not counted) that was asked about before, continue the most recent conversation, however long ago;
 * 2. Otherwise, for the same site (same host name) asked about within [SAME_SITE_MS], continue the most recent one -- clicking through a site (search results -> product page -> cart)
 *    is still the same matter;
 * 3. If neither exists, start a new conversation. The user can choose "New conversation" at any time.
 * Coming back after a long time to another page of the same site is mostly a different matter, so rule 2 has a time limit; the same page has no limit, and returning to this page means carrying on with this page's matter.
 */
object PageConversations {
    /** The time limit for "continuing to ask" on the same site: the most recent change is within this. */
    const val SAME_SITE_MS = 2 * 60 * 60 * 1000L

    /** [all] is the conversation list (most recently changed first, see [com.ganguydhrubo.aira.chat.ConversationStore.list]); [url] is the page being viewed now. */
    fun pick(all: List<ConversationSummary>, url: String, now: Long): ConversationSummary? {
        val page = pageKey(url)
        val host = WebUrlPolicy.host(url)
        val fromPages = all.filter { it.page != null }.sortedByDescending { it.updatedAt }
        return fromPages.firstOrNull { pageKey(it.page!!.url) == page }
            ?: fromPages.firstOrNull { host != null && it.page!!.host == host && now - it.updatedAt in 0..SAME_SITE_MS }
    }

    /** Record this page as the origin of the conversation: URL, host name, title; null if it is not a web address. */
    fun origin(url: String, title: String): PageOrigin? {
        val host = WebUrlPolicy.host(url)?.takeIf { url.startsWith("http", ignoreCase = true) } ?: return null
        return PageOrigin(url, host, title.trim())
    }

    /** The URL used to recognise "the same page": with the part after `#` and the trailing slash removed. */
    fun pageKey(url: String): String = url.substringBefore('#').trimEnd('/')
}
