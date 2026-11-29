package com.ganguydhrubo.aira.core.screen.uistate


/**
 * A set of same-named verb tools for one kind of screen (phone, web, ...): names are `<id>_<verb>`, the parameter structure is the same, and the descriptions and allowed values are given by each.
 * Every capability with a screen gives one; when no port is attached the tools are still registered (found by name), just not offered.
 */
class ScreenFamily(
    /** The capability id, also the prefix of this set's tool names. */
    val id: String,
    /** The prefix of this screen's read refs; used to decide which screen a ref belongs to when it cannot be recognised. */
    val snapshotPrefix: String,
    /** The field in the read result that reports "where". */
    val placeKey: String = APP_PLACE,
    /** The keys press_key can press; null means no limit. */
    val keys: Set<Int>? = null,
    /** The note for the model when [keys] does not allow a key. */
    val keysHint: String? = null,
    /** The experience route records its actions and replays them. */
    val routable: Boolean = false,
    /** The tools in this set whose result is text, callable by `aira phone` in the sandbox. */
    val sandboxCallable: Boolean = false,
    /** The descriptions of these verbs use this screen's own copy (prompts/tools/<id>_<verb>.md), and the rest use the shared template. */
    val ownPrompts: Set<String> = emptySet(),
    /** The note for the model when nothing has been opened on this screen yet (the feedback key). */
    val emptyHint: String = "empty_screen",
) {
    /** The name of the tool that does the [base] action in this set. */
    fun tool(base: String) = "${id}_$base"

    companion object {
        const val APP_PLACE = "currentApp"
        const val SITE_PLACE = "currentSite"
    }
}

/** A screen with a port attached, provided by a capability that has a screen. */
class Surface(
    val family: ScreenFamily,
    /** The reads and actions of this screen go through it. */
    val screen: ScreenPort,
    /** How the app field of a confirmation declaration should be written on this screen: if wrong, throw ArgError; if right, return the canonical form. */
    val declaredTarget: (String) -> String,
    /** What the app field of a confirmation declaration is written as on this screen (used in the tool parameter description). */
    val targetNote: String,
    /** The version of this screen written in the run state right now (such as mobile or desktop version of a web page); null if none. */
    val mode: (suspend () -> String?)? = null,
) {
    val id: String get() = family.id
}

/**
 * Which screen is being operated: during a call it is the one the call acts on ([enter] to [leave]); when no call is in progress it is the one last operated successfully, and at the start of a task the first one.
 * Used only where the screen is not named, to get a default (confirmation, takeover, verification evidence, waiting for the UI to settle); it forwards no call. Calls can nest (an action inside a page script).
 */
class SurfaceFocus(val surfaces: List<Surface>) {
    init {
        require(surfaces.isNotEmpty()) { "need at least one surface" }
    }

    /** The screen last operated successfully. */
    @Volatile private var settled: Surface = surfaces.first()
    private val acting = ArrayDeque<Surface>()

    val current: Surface get() = synchronized(acting) { acting.lastOrNull() } ?: settled

    operator fun get(id: String): Surface? = surfaces.firstOrNull { it.id == id }

    /** A call starts, acting on the screen [id]; if it is not a screen or none is given, the current one stays. */
    fun enter(id: String?) {
        val s = id?.let(::get) ?: current
        synchronized(acting) { acting.addLast(s) }
    }

    /** That call ends; when [succeeded] its screen becomes the most recently operated one, and a failed one does not count. */
    fun leave(succeeded: Boolean) {
        val s = synchronized(acting) { acting.removeLastOrNull() } ?: return
        if (succeeded) settled = s
    }
}
