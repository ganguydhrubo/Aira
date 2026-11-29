package com.ganguydhrubo.aira.core.tool

import com.ganguydhrubo.aira.core.screen.observation.ObsForm
import com.ganguydhrubo.aira.core.screen.observation.ObsKind
import com.ganguydhrubo.aira.core.screen.observation.Observation
import com.ganguydhrubo.aira.core.safety.verify.EvidenceLedger
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal const val RECENT_READS = 3
internal const val MAX_READ_CHARS = EvidenceLedger.READ_CHARS
private const val MAX_ACTION_LOG = 30
/** Facts given by the user: the latest few, each shortened at head and tail. */
private const val USER_FACTS = 6
private const val USER_FACT_CHARS = EvidenceLedger.OUTPUT_CHARS

/**
 * The material handed to the checker before finishing. Everything read is an observation ([Observation]: screens and web pages read, sandbox output and files read,
 * facts in tool results), given by capabilities in tool results; the dispatcher records them into the evidence ledger [ledger] through [observe], with which step and when;
 * what the user said ([ObsKind.UserSaid]: memory search results, answers to questions) is recorded separately in [userFacts]. There is also the action list and the outcome of each takeover.
 * Each tool decides what it has read ([AgentTool.observations]) and what the action list says ([AgentTool.logTarget]).
 */
internal class EvidenceLog(private val clock: () -> Long = System::currentTimeMillis) {
    val ledger = EvidenceLedger()
    /** Which step it is now (set by the scheduler before each tool execution), recorded into the ledger as the origin. */
    var step: Int = 0
    /** The text of the UI state read in the last few times (used to de-duplicate UI reads). */
    val recentReads = ArrayDeque<String>()
    val actionLog = ArrayDeque<String>()
    /** Facts given by the user: memory search results, and answers to ask_user in this task. */
    val userFacts = ArrayDeque<String>()
    /** App names that list_apps gave, carried in the facts of launch_app. */
    val appLabels = mutableMapOf<String, String>()
    /** The outcome of each takeover; no limit on the count, and they do not scroll out like the action list. */
    val takeovers = mutableListOf<String>()
    /** Files the assistant wrote with write_file: what read_file later reads back was written by the assistant itself, and does not vouch for the answer. */
    val writtenPaths = mutableSetOf<String>()

    /**
     * Record one observation: what the user said goes into [userFacts] (shortened at head and tail), the rest into the ledger (redacted, shortened, echo removed, see [EvidenceLedger.add]).
     * Returns the entry recorded in the ledger; null if it did not go into the ledger (what the user said, or empty after shortening).
     */
    fun observe(o: Observation): Observation? {
        if (o.kind == ObsKind.UserSaid) {
            noteUserFact(o.text)
            return null
        }
        if (o.form == ObsForm.Interface) {
            recentReads.addLast(o.text)
            while (recentReads.size > RECENT_READS) recentReads.removeFirst()
        }
        return ledger.add(o, step, clock())
    }

    /** Text the assistant typed into an input field (not a password field): the echo in the input field cannot vouch for the answer. */
    fun noteTyped(text: String) = ledger.noteTyped(text)

    private fun noteUserFact(text: String) {
        userFacts.addLast(if (text.length <= USER_FACT_CHARS) text else text.take(USER_FACT_CHARS * 3 / 4) + "\n...(middle omitted)...\n" + text.takeLast(USER_FACT_CHARS / 4))
        while (userFacts.size > USER_FACTS) userFacts.removeFirst()
    }

    fun noteTakeover(line: String) {
        ledger.noteTakeover()
        takeovers += line
        actionLog.addLast(line)
        while (actionLog.size > MAX_ACTION_LOG) actionLog.removeFirst()
    }

    /**
     * One line of the action list: [label] is "step N", [target] is the object of the action, [typed] is the text typed (both given by the tool),
     * and with [wide] the target is kept a little longer (URLs, commands, paths).
     */
    fun logAction(label: String, name: String, target: String?, typed: String?, r: ToolExecution, wide: Boolean) {
        val effect = when {
            r.content["ok"] != JsonPrimitive(true) -> (r.content["error"] as? JsonPrimitive)?.content
                ?: (r.content["exitCode"] as? JsonPrimitive)?.let { "exit code ${it.content}" } ?: "failed"
            r.changed == false -> "screen unchanged"
            else -> "took effect"
        }
        val what = listOfNotNull(target?.take(if (wide) 120 else 40), typed).joinToString(" ")
        actionLog.addLast("$label $name($what) $effect")
        while (actionLog.size > MAX_ACTION_LOG) actionLog.removeFirst()
    }
}

internal fun JsonObject.argStr(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
