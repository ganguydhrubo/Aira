package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.safety.guard.DIAGNOSTIC_VERBS
import com.ganguydhrubo.aira.core.screen.observation.Place
import com.ganguydhrubo.aira.core.screen.observation.PlaceKind
import com.ganguydhrubo.aira.core.prompt.Feedback
import com.ganguydhrubo.aira.core.tool.Verb

/** The reference material to look up after a tool result. */
internal sealed interface KnowledgeLookup {
    /** Material for the foreground App. */
    data class App(val pkg: String) : KnowledgeLookup
    /** Material for a website; [host] is lowercased with www. removed, and each site is looked up only the first time it is entered. */
    data class Site(val host: String) : KnowledgeLookup
}

/**
 * What follows a tool result: which note goes with an attached picture, and which reference material to look up for the place reached. Pure functions.
 */
internal object NoticePolicy {
    /** Looking at the UI on the web, reading a page, opening a web page: the site was reached. */
    private val SITE_RESULT_VERBS = setOf(Verb.Observe, Verb.ListElements, Verb.Navigate, Verb.ReadPage)

    /** The note that goes with the picture attached to a result; [offScreen] true means it is an image file read by a tool that does not touch the screen, not a screen picture. */
    fun imageNote(verb: Verb?, offScreen: Boolean): String = when {
        // A picture resent by a look-back is, for clipping, a new picture
        verb == Verb.ViewPastScreens -> Feedback["recalled_note"]
        offScreen -> Feedback["file_image_note"]
        verb in DIAGNOSTIC_VERBS -> Feedback["screenshot_note"]
        // The picture attached automatically after a successful action; only it is the latest, and earlier pictures are replaced with look-back placeholders
        else -> Feedback["action_frame_note"]
    }

    /**
     * The reference material to look up after reaching [place]: after looking at an App's UI, look up that App's; after looking at the UI on the web, reading a page or opening a web page, look up this site's by domain.
     * Whether the same site was already looked up is recorded by the caller. [ok] is whether this call succeeded.
     */
    fun knowledgeAfter(verb: Verb?, place: Place?, ok: Boolean): List<KnowledgeLookup> = when {
        place == null -> emptyList()
        // Looking at the UI, listing elements, or opening an App: on reaching that App look up its material. One not in the opening top 3 when opened is added here (the same piece is not injected twice).
        place.kind == PlaceKind.App && (verb == Verb.Observe || verb == Verb.ListElements || verb == Verb.LaunchApp) -> listOf(KnowledgeLookup.App(place.name))
        place.kind == PlaceKind.Site && verb in SITE_RESULT_VERBS && ok -> listOf(KnowledgeLookup.Site(place.name.lowercase().removePrefix("www.")))
        else -> emptyList()
    }
}
