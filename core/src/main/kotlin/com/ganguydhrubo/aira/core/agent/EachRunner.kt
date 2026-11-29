package com.ganguydhrubo.aira.core.agent

import kotlinx.serialization.json.JsonObject

/**
 * Q3+Q4 prototype: the loop executor of `do_each` (unwired). It wraps the "locate / scroll / de-duplicate" of [ScrollCursor],
 * adding the failure semantics of "do one item" (stop/skip) and a compact summary. `read`/`scroll`/`doItem` are all callbacks -- in a real implementation
 * they are suspend and go through ActionExecutor; here pure callbacks pin the semantics down.
 *
 * Q3 finding: an in-place loop (without opening the item, changing state/removing in place) and "open -> do -> back" make **no difference** to the executor --
 * the executor cares only about "was this one done"; when removing in place the list shifts up but contentKey does not change, and the cursor de-duplicates as usual.
 *
 * Q4 finding: failure semantics = stop when it cannot be done (Stop, the safe default, leaving something retryable) or skip and carry on (Skip, common for delivery-type jobs,
 * a failure is also recorded as done so the next round does not hit the same item again).
 */
internal class EachRunner(
    private val role: String?,
    private val text: String?,
    private val onError: OnError,
) {
    enum class OnError { Stop, Skip }

    data class Outcome(val contentKey: String, val ok: Boolean)

    /** A compact summary of one loop -- exactly what is handed back to the model when N rounds are compressed into 1. */
    data class Summary(
        val done: Int,          // the number of items done
        val failed: Int,        // the number of items that failed
        val stoppedAt: String?, // where it stopped in Stop mode (contentKey); null if it ran to the end
        val perItem: List<Outcome>,
    )

    /** [doItem] returns true = done, false = failed. In Stop mode a failure stops (that item is not recorded as done), and in Skip mode a failure is also recorded as done and it carries on. */
    suspend fun run(
        read: suspend () -> List<JsonObject>,
        scroll: suspend () -> Unit,
        doItem: suspend (EachCursor.Item) -> Boolean,
        maxItems: Int = MAX_ITEMS,
    ): Summary {
        val cursor = ScrollCursor(role, text)
        val outcomes = mutableListOf<Outcome>()
        var justScrolled = false
        while (outcomes.size < maxItems) {
            val elements = read()
            when (val s = cursor.advance(elements, justScrolled)) {
                is ScrollCursor.Step.DoNext -> {
                    val ok = doItem(s.item)
                    outcomes += Outcome(s.item.contentKey, ok)
                    if (ok || onError == OnError.Skip) {
                        cursor.finish(s.item)
                        justScrolled = false
                    } else {
                        return Summary(outcomes.count { it.ok }, outcomes.count { !it.ok }, s.item.contentKey, outcomes)
                    }
                }
                ScrollCursor.Step.Scroll -> { scroll(); justScrolled = true }
                ScrollCursor.Step.End -> return Summary(outcomes.count { it.ok }, outcomes.count { !it.ok }, null, outcomes)
            }
        }
        // The limit counts only the items attempted; scrolling takes no quota, and when it cannot scroll any more the cursor's End finishes it.
        return Summary(outcomes.count { it.ok }, outcomes.count { !it.ok }, "__guard__", outcomes)
    }

    companion object {
        private const val MAX_ITEMS = 100_000
    }
}
