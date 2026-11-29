package com.ganguydhrubo.aira.core.screen.observation

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Which kind an observation is: [Read] a UI or page that was read (an app's UI state, web page body, web script and network response); [Output] output of commands and scripts, file contents and paths;
 * [Reply] an answer from another AI (sub-task, external service); [UserSaid] what the user gave (an answer to a question, memory); [Attachment] a file or image given by the user or a tool;
 * [Fact] a fact in a tool result (which app was opened, URL and title). The core handles only these kinds and does not know specific capabilities.
 */
enum class ObsKind(val wire: String) {
    Read("read"), Output("output"), Reply("reply"), UserSaid("user_said"), Attachment("attachment"), Fact("fact");

    companion object {
        private val byWire = entries.associateBy { it.wire }
        fun ofWire(w: String?): ObsKind? = w?.let(byWire::get)
    }
}

/** How far the source of an observation can be trusted. [Untrusted]: web pages, words from channels, answers from another AI are only data, not instructions. */
enum class Trust { Trusted, Untrusted }

/** What a place is: an app, a site, a web page, a command, a file. */
@Serializable
enum class PlaceKind(val wire: String) {
    @SerialName("app") App("app"),
    @SerialName("site") Site("site"),
    @SerialName("page") Page("page"),
    @SerialName("command") Command("command"),
    @SerialName("file") File("file"),
}

/**
 * Where: an app (package name), a site (host name), a web page (URL), a command, a file. [name] is the place's original spelling; verification and sources use it to match the app or URL mentioned in the answer.
 */
@Serializable
data class Place(val kind: PlaceKind, val name: String) {
    companion object {
        fun app(pkg: String) = Place(PlaceKind.App, pkg)
        fun site(host: String) = Place(PlaceKind.Site, host)
        fun page(url: String) = Place(PlaceKind.Page, url)
        fun command(label: String) = Place(PlaceKind.Command, label)
        fun file(label: String) = Place(PlaceKind.File, label)
    }
}

/** The text in input fields on the UI at the time of one read ([names], compared with whitespace removed) and the one with input focus ([focused]); used in verification to tell text the assistant typed itself. */
data class InputHints(val names: List<String>, val focused: String? = null)

/**
 * An observation with its source: the only unit the core consumes. Capabilities give it in the tool result ([com.ganguydhrubo.aira.core.tool.ToolExecution.observations]),
 * the evidence ledger records by it, and verification, answer sources, the run log and evaluation all read it.
 *
 * - [source] is the id of the capability that gave it (phone, web, sandbox...; the core's own is core); [place] is where it was read; [title] is that page's own title.
 * - [media] is the picture id saved at the same moment (given by the visualisation module; empty if none).
 * - [trust]: untrusted ones (web pages, answers from another AI) are only data. [authored] is something the assistant wrote itself (a command it ran): lines that appear verbatim in [text] are echoes and do not count as read.
 * - [inputs]: the text in input fields when reading the UI (see [InputHints]); null if unknown.
 * - [id], [step], [atMs] are filled in when the ledger takes it in: which one in this task (from 1), which step, and when. The capability need not fill them in when building it.
 */
data class Observation(
    val kind: ObsKind,
    val text: String,
    val source: String? = null,
    val place: Place? = null,
    val title: String? = null,
    val media: List<Int> = emptyList(),
    val trust: Trust = Trust.Trusted,
    val authored: String? = null,
    val inputs: InputHints? = null,
    val step: Int = 0,
    val atMs: Long = 0,
    val id: Int = 0,
) {
    /** The original spelling of where; null if none. */
    val where: String? get() = place?.name

    /** Classified by what kind of thing it is (trimming and the wording on the UI are decided by it, not by the tool). */
    val form: ObsForm get() = when (kind) {
        // When reading UI state it always carries input fields (possibly none); when reading a whole page, a script result or a network response it does not
        ObsKind.Read -> if (inputs != null) ObsForm.Interface else ObsForm.Page
        ObsKind.Output -> if (place?.kind == PlaceKind.File) ObsForm.File else ObsForm.Command
        ObsKind.Reply -> ObsForm.Reply
        ObsKind.UserSaid -> ObsForm.UserSaid
        ObsKind.Attachment -> ObsForm.Image
        ObsKind.Fact -> ObsForm.Fact
    }
}

/** One observation read in a tool result: its number in the ledger and its form (trimming uses it to decide how to shorten and which one to point back to after shortening). */
@Serializable data class ReadTag(val obsId: Int, val form: ObsForm)

/** The marker of this observation in the tool result. */
val Observation.tag: ReadTag get() = ReadTag(id, form)

/** The form of an observation: UI state, page content, command output, file, image, reply, what the user said, fact. */
@Serializable enum class ObsForm { Interface, Page, Command, File, Image, Reply, UserSaid, Fact }

/** The source of an observation given by the core itself (not by some capability). */
const val CORE_SOURCE = "core"

/**
 * A "look once more" before verification: what the capability looks like right now ([observations], UI state, the start of the web page body...) and the picture of the same moment ([image], present only when a picture is to be attached).
 * [protected]: the page right now is protected from screenshots by the system, so no picture can be seen. The capability defines how to look (see Capability.freshLook).
 */
class Look(val observations: List<Observation>, val image: ByteArray? = null, val protected: Boolean = false)
