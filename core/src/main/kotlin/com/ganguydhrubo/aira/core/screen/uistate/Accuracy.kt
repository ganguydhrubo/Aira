package com.ganguydhrubo.aira.core.screen.uistate

import kotlin.math.hypot

/**
 * Features used to recognise "the same element" in a new UI. [context] is the nearest named element before it in traversal order,
 * to prevent a same-named button from elsewhere moving up after scrolling being mistaken for it. [hint]: the name is the input field's hint/preset text (it rotates);
 * [inList]: the element is in a list container (list items are reused, and the same position may become another entry).
 */
data class ElementLocator(
    val role: String,
    val name: String,
    val resourceId: String?,
    val centerX: Int,
    val centerY: Int,
    val context: String?,
    val hint: Boolean = false,
    val inList: Boolean = false,
)

sealed interface Relocation {
    /** [index] is the index in the new list. */
    data class Found(val index: Int) : Relocation
    /** Still there, but the context changed or it moved too far. */
    data object Moved : Relocation
    /** Has no name or resource ID, or there are several identical ones. */
    data object Ambiguous : Relocation
    /** No longer in the new UI. */
    data object Gone : Relocation
}

/** Largest center shift allowed when relocating: this fraction of the screen's short side. */
const val RELOCATE_MAX_SHIFT = 0.15

/** Upper limit of the shift for "still in place": this fraction of the screen's short side. */
const val SAME_SPOT_SHIFT = 0.02

/**
 * After a ref expires, find the unique counterpart of [previous] in [after]. It counts as found only if all hold: same type, name and resource ID,
 * and it is the only one in both the old list [before] and the new list; same context; center moved no more than [RELOCATE_MAX_SHIFT] of the short side.
 *
 * When the page as a whole did not move (see [stationary]), two things are relaxed, for carousels, countdowns and pages where only parts change:
 * - the context changed but the element is still in place and not in a list container (list items are reused): it still counts as found;
 * - the name changed, but both old and new have the same resource ID, same type, still in place and the only one in that place, and the names differ only in digits and whitespace
 *   ("Skip 3" -> "Skip 2"), or the old name was the field's rotating preset hint: also counts as found.
 *   Ones whose meaning changed, like "Follow" -> "Following", "Next" -> "Confirm payment", do not count.
 */
fun relocate(previous: ElementLocator, before: List<ElementLocator>, after: List<ElementLocator>, shortSide: Int): Relocation {
    if (previous.name.isBlank() && previous.resourceId.isNullOrBlank()) return Relocation.Ambiguous
    val spot = shortSide * SAME_SPOT_SHIFT
    val still by lazy { stationary(before, after, spot) }
    fun same(e: ElementLocator) = e.role == previous.role && e.name == previous.name && e.resourceId == previous.resourceId
    val candidates = after.withIndex().filter { same(it.value) }
    if (candidates.isEmpty()) {
        if (previous.resourceId.isNullOrBlank() || !still) return Relocation.Gone
        val inPlace = after.withIndex().filter { (_, e) ->
            e.role == previous.role && e.resourceId == previous.resourceId && shift(e, previous) <= spot
        }
        val found = inPlace.singleOrNull() ?: return Relocation.Gone
        val renamedAlike = previous.hint || stripDigits(found.value.name) == stripDigits(previous.name)
        return if (renamedAlike) Relocation.Found(found.index) else Relocation.Gone
    }
    if (candidates.size > 1 || before.count(::same) > 1) return Relocation.Ambiguous
    val (index, found) = candidates.single()
    val moved = shift(found, previous)
    if (moved > shortSide * RELOCATE_MAX_SHIFT) return Relocation.Moved
    if (found.context != previous.context && !(still && moved <= spot && !previous.inList)) return Relocation.Moved
    return Relocation.Found(index)
}

private fun stripDigits(s: String) = s.filterNot { it.isDigit() || it.isWhitespace() }

private fun shift(a: ElementLocator, b: ElementLocator) =
    hypot((a.centerX - b.centerX).toDouble(), (a.centerY - b.centerY).toDouble())

/**
 * The page as a whole did not move: at least 2 named elements appear uniquely both before and after (pages like a splash screen have few elements), and over 80% of them are still in place.
 * When a list scrolls or the page changes, most elements moved or are gone, so this does not hold.
 */
internal fun stationary(before: List<ElementLocator>, after: List<ElementLocator>, spot: Double): Boolean {
    fun key(e: ElementLocator) = Triple(e.role, e.name, e.resourceId)
    val afterByKey = after.filter { it.name.isNotBlank() }.groupBy(::key)
    var shared = 0
    var inPlace = 0
    for ((k, list) in before.filter { it.name.isNotBlank() }.groupBy(::key)) {
        val a = afterByKey[k]?.singleOrNull() ?: continue
        if (list.size != 1) continue
        shared++
        if (shift(list[0], a) <= spot) inPlace++
    }
    return shared >= 2 && inPlace >= shared * 0.8
}

/** Input field read and write. [read] returns the actual text visible to the user (empty string when a hint is shown), null when it cannot be read (password field, node gone). */
interface TextField {
    fun read(): String?
    fun write(text: String): Boolean
    /** Retry through a different channel when the read-back after the first write does not match; a field with no other channel defaults to writing the same way again. */
    fun retry(text: String): Boolean = write(text)
}

/** Remove all whitespace before comparing: input fields may add spaces to group numbers. */
private fun normText(s: String) = s.filterNot { it.isWhitespace() }

/**
 * Whether the read-back is the ambiguous form "original hint + whitespace + target text".
 * It may be the control joining the label and the body, or the user's body text may begin with the label; the prefix must not be removed nor judged a match, and the caller should stop retrying and report UNKNOWN.
 */
fun ambiguousFieldReadback(shown: String, placeholder: String?, typing: String?): Boolean {
    val label = placeholder?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val wanted = typing?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val value = shown.trim()
    if (!value.startsWith(label) || !value.endsWith(wanted)) return false
    val separatorLength = value.length - label.length - wanted.length
    if (separatorLength <= 0) return false
    return value.substring(label.length, label.length + separatorLength).all { it.isWhitespace() }
}

/**
 * Write [text] and read back to verify, retry if it does not match, up to [attempts] times; [settle] waits for the input field to update after each write.
 * Only accepts "the text read after writing is exactly the target"; when it was already the target before writing, clear first, and if it cannot be cleared it is impossible to tell whether the write went in, so return UNKNOWN.
 * An empty string means clear, and an empty read-back is MATCH.
 * Some input fields keep reporting the same text to accessibility (such as the hint), so the read-back never matches: when every read-back is the same as before writing,
 * at least one write succeeded, and [reacted] says new text containing the typed text appeared in the UI after typing (suggestions etc.),
 * the app actually received the input, so return UNKNOWN instead of MISMATCH.
 * [secret] (password field) is written only once, not retried and not read back: a password field does not give back the original text, and retrying would only write the same text into the field again.
 */
suspend fun typeAndVerify(
    field: TextField,
    text: String,
    attempts: Int = 2,
    settle: suspend () -> Unit = {},
    reacted: () -> Boolean = { false },
    secret: Boolean = false,
): Verification {
    if (secret) {
        return if (field.write(text)) Verification.UNKNOWN else Verification.MISMATCH
    }
    val want = normText(text)
    var baseline = field.read() ?: run {
        // If it cannot be read, still write once but it cannot be verified; the write itself being refused must not be called unknown
        return if (field.write(text)) Verification.UNKNOWN else Verification.MISMATCH
    }
    if (want.isNotEmpty() && normText(baseline) == want) {
        val cleared = field.write("")
        settle()
        baseline = field.read() ?: return if (cleared) Verification.UNKNOWN else Verification.MISMATCH
        if (normText(baseline) == want) {
            return if (field.write(text)) Verification.UNKNOWN else Verification.MISMATCH
        }
    }
    var stuck = true
    var wrote = false
    repeat(attempts) { attempt ->
        val accepted = if (attempt == 0) field.write(text) else field.retry(text)
        if (!accepted) return@repeat
        wrote = true
        settle()
        val actual = field.read() ?: return Verification.UNKNOWN
        if (normText(actual) == want) return Verification.MATCH
        if (actual != baseline) stuck = false
    }
    return if (wrote && stuck && reacted()) Verification.UNKNOWN else Verification.MISMATCH
}
