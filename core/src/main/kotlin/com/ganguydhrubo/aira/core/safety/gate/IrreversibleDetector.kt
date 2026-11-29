package com.ganguydhrubo.aira.core.safety.gate

import com.ganguydhrubo.aira.core.screen.uistate.CdpKeys
import com.ganguydhrubo.aira.core.screen.uistate.KeyCombo
import com.ganguydhrubo.aira.core.screen.uistate.KeyModifier
import com.ganguydhrubo.aira.core.screen.uistate.ScreenDiagnosis
import com.ganguydhrubo.aira.core.screen.uistate.ElementContext
import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import com.ganguydhrubo.aira.core.screen.uistate.UiElement
import com.ganguydhrubo.aira.core.safety.gate.GateTarget
import com.ganguydhrubo.aira.core.safety.gate.IrrevAction
import com.ganguydhrubo.aira.core.screen.uistate.PressKeys
import com.ganguydhrubo.aira.core.tool.LOCATED_REF
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** [matched]: the text that matched (button name, resource ID, target argument, input field, or swipe start). */
data class Irreversible(val action: IrrevAction, val matched: String)

/**
 * Word-list safety net before a write action runs. It only looks at button names, Enter/confirm keys and horizontal
 * swipes on list rows, with no semantic understanding.
 * When unsure it prefers to block (the model can call request_confirmation and continue); only submit is exact-match on purpose.
 *
 * Screen reads: the snapshot given to [classify] is the read the ref belongs to (the latest read when there is no ref);
 * fresh is a new read taken now. Coordinates, Enter and swipes are judged on fresh (falling back to snapshot only when
 * fresh is missing); a ref is judged on both, and a hit on either counts.
 */
object IrreversibleDetector {
    /**
     * Whole-word phrases that count when they appear anywhere in a short name. A phrase does not count when the word
     * before it is a status word ([STATUS_PREFIXES]) or the word after it is one of [STATUS_SUFFIXES]
     * (pending payment, purchase history, transfer successful): those are order states or entrances.
     */
    val STRONG: Map<String, IrrevAction> = linkedMapOf(
        "pay" to IrrevAction.pay, "make payment" to IrrevAction.pay, "make a payment" to IrrevAction.pay,
        "confirm payment" to IrrevAction.pay, "complete payment" to IrrevAction.pay, "submit payment" to IrrevAction.pay,
        "authorize payment" to IrrevAction.pay, "pay bill" to IrrevAction.pay, "pay bills" to IrrevAction.pay,
        "bill payment" to IrrevAction.pay, "send money" to IrrevAction.pay, "transfer money" to IrrevAction.pay,
        "transfer funds" to IrrevAction.pay, "transfer to" to IrrevAction.pay, "bank transfer" to IrrevAction.pay,
        "wire transfer" to IrrevAction.pay, "make a transfer" to IrrevAction.pay, "top up" to IrrevAction.pay,
        "top-up" to IrrevAction.pay, "topup" to IrrevAction.pay, "add funds" to IrrevAction.pay, "add money" to IrrevAction.pay,
        "withdraw cash" to IrrevAction.pay, "withdraw funds" to IrrevAction.pay, "withdraw money" to IrrevAction.pay,
        "cash out" to IrrevAction.pay, "donate" to IrrevAction.pay, "make a donation" to IrrevAction.pay,
        "buy" to IrrevAction.order, "purchase" to IrrevAction.order, "checkout" to IrrevAction.order,
        "check out" to IrrevAction.order, "place order" to IrrevAction.order, "place your order" to IrrevAction.order,
        "submit order" to IrrevAction.order, "confirm order" to IrrevAction.order, "complete order" to IrrevAction.order,
        "complete purchase" to IrrevAction.order, "cancel order" to IrrevAction.order, "confirm delivery" to IrrevAction.order,
        "confirm receipt" to IrrevAction.order, "refund" to IrrevAction.order, "request refund" to IrrevAction.order,
    )

    /** Whole-word phrases that count anywhere in a short name, with no status exemptions (a delete is always a delete). */
    val STRONG_ALWAYS: Map<String, IrrevAction> = linkedMapOf(
        "delete" to IrrevAction.delete, "recall" to IrrevAction.delete, "unsend" to IrrevAction.delete,
        "unsubscribe" to IrrevAction.delete,
        "forward" to IrrevAction.send,
    )
    private const val STRONG_MAX_LEN = 40
    /** A dialog message may be a whole sentence: look for the phrases anywhere in it up to this length. */
    private const val DIALOG_MAX_LEN = 300
    /** English sentences on a dialog or sheet are longer than a button name: the same-screen context looks at names up to this length. */
    private const val CONTEXT_MAX_LEN = 100
    val STATUS_PREFIXES = listOf("pending", "awaiting", "already", "recent", "recently", "past", "previous", "completed", "failed", "no")
    val STATUS_SUFFIXES = listOf(
        "history", "record", "records", "successful", "successfully", "complete", "completed", "status", "summary",
        "receipt", "receipts", "details", "detail", "method", "methods", "option", "options", "setting", "settings",
        "list", "center", "centre", "info", "information", "policy", "policies", "limit", "limits", "code", "help",
        "faq", "guide", "tab",
    )
    private val WS = Regex("\\s+")

    /** These payment words only count when they are the whole button, or with a prefix/suffix such as "confirm" or "now". Entrances like "top up history" do not count. */
    val EXACT_PAY = listOf("cashier", "transfer", "transfer out", "withdraw", "tip", "send tip", "send a tip", "leave a tip", "add tip", "donation")
    private val EXACT_PAY_PREFIXES = listOf("", "confirm ", "go to ", "proceed to ")
    private val EXACT_PAY_SUFFIXES = listOf("", " now")
    private val EXACT_PAY_FORMS: Set<String> =
        EXACT_PAY.flatMap { w -> EXACT_PAY_PREFIXES.flatMap { p -> EXACT_PAY_SUFFIXES.map { s -> p + w + s } } }.toSet()

    /** The word, or the word followed only by punctuation or counts ("Comment (23)" and "Reply 3" are entrances with counts, not actions). */
    val PUNCT_WORDS: Map<IrrevAction, List<String>> = linkedMapOf(IrrevAction.send to listOf("comment", "reply"))

    /** Booking words: the whole name, or with the prefix "confirm" or the suffix "now". */
    val BOOKING_WORDS = listOf(
        "book", "reserve", "register", "rsvp", "book appointment", "book a table", "book a room", "book a seat",
        "book tickets", "book a ticket", "reserve a table", "confirm booking", "confirm reservation",
        "complete booking", "complete reservation",
    )
    private val BOOKING_PREFIXES = listOf("", "confirm ")
    private val BOOKING_SUFFIXES = listOf("", " now")
    private val BOOKING_FORMS: Set<String> =
        BOOKING_WORDS.flatMap { w -> BOOKING_PREFIXES.flatMap { p -> BOOKING_SUFFIXES.map { s -> p + w + s } } }.toSet()

    /** Exact match only, with whitespace removed and lower-cased: "submit search" and the like are not blocked. */
    val SUBMIT_WORDS = listOf("submit", "confirmsubmit", "confirmsubmission", "submitnow", "submitform", "sendout")

    /**
     * Buttons that contact someone or submit an application on the user's behalf in one tap (the site sends the greeting or
     * resume to the other side). They count as submit. The whole name must equal one of these (case-insensitive, whitespace
     * collapsed, trailing punctuation dropped). A bare Apply (the apply button of a filter panel), Contact, Message, "Chat
     * history", "Contact us" and "Contact support" do not count: they are existing conversations, records or support pages,
     * or only open the place where a message is written (the real send is the later Send).
     */
    val CONTACT_ENGLISH = listOf(
        "say hi", "say hello", "send greeting", "apply now", "easy apply", "quick apply", "one-click apply", "1-click apply",
        "apply for this job", "apply to this job", "apply for job", "apply for this position", "apply to this position",
        "apply for this role", "apply to this role", "apply today", "submit application", "submit your application",
        "send application", "send resume", "submit resume", "send cv", "submit cv", "send your resume",
        "contact now", "contact recruiter", "contact employer", "contact seller", "contact host", "contact owner",
        "contact landlord", "contact agent", "contact them", "contact him", "contact her", "start chat", "start a chat",
        "chat now", "start conversation", "start a conversation", "chat with recruiter", "chat with employer",
    )

    /** The name starts with this word (case-insensitive, on a word boundary), any length, e.g. "Send message", "Delete conversation". */
    val ENGLISH: Map<String, IrrevAction> = linkedMapOf(
        "send" to IrrevAction.send, "post" to IrrevAction.send, "reply" to IrrevAction.send, "publish" to IrrevAction.send,
        "pay" to IrrevAction.pay, "donate" to IrrevAction.pay,
        "delete" to IrrevAction.delete, "remove" to IrrevAction.delete, "clear" to IrrevAction.delete, "clear all" to IrrevAction.delete,
        "clear cart" to IrrevAction.delete, "clear history" to IrrevAction.delete, "clear chat" to IrrevAction.delete,
        "clear data" to IrrevAction.delete, "empty" to IrrevAction.delete, "unsubscribe" to IrrevAction.delete,
        "unsend" to IrrevAction.delete, "deactivate" to IrrevAction.delete, "deregister" to IrrevAction.delete,
        "log out" to IrrevAction.delete, "sign out" to IrrevAction.delete, "leave group" to IrrevAction.delete,
        "leave chat" to IrrevAction.delete, "leave conversation" to IrrevAction.delete,
        "place order" to IrrevAction.order, "buy now" to IrrevAction.order, "checkout" to IrrevAction.order,
        "submit order" to IrrevAction.order, "place your order" to IrrevAction.order,
    )

    /** Generic confirmations on dialogs and bottom sheets: they only count when the same screen has a strong word or an amount. */
    val GENERIC = listOf("confirm", "ok", "okay", "yes", "done")
    private val AMOUNT = Regex("[¥￥$€£₹]\\s*\\d|\\d+(\\.\\d+)?\\s*(?:USD|EUR|GBP|INR|CNY|dollars?|euros?|rupees?)\\b", RegexOption.IGNORE_CASE)
    /** A name with one of these labels is a total: it counts as context whether or not it is inside a scrollable area ("Subtotal" does not count). */
    val TOTAL_LABEL = Regex(
        "(?<![\\p{L}])(?:grand\\s+total|order\\s+total|total\\s+due|total|amount\\s+due|amount\\s+payable|amount\\s+paid|balance\\s+due|payable)(?![\\p{L}])",
        RegexOption.IGNORE_CASE,
    )
    /** With an amount on the screen, these words mean a payment sheet (payment method, cashier, card). */
    val PAY_SHEET_WORDS = Regex(
        "(?<![\\p{L}\\p{N}])(?:payment\\s+methods?|pay(?:ing)?\\s+with|credit\\s+card|debit\\s+card|bank\\s+card|card\\s+ending|cashier|paypal|apple\\s+pay|google\\s+pay|upi|passwordless|one-?click\\s+pay)(?![\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )
    /** These words are also common on normal pages (account balance, login password): they only count in the lower half of the screen, when the same area has a confirm/pay button. */
    val WEAK_PAY_SHEET_WORDS = Regex(
        "(?<![\\p{L}\\p{N}])(?:balance|password|pin|fingerprint|wallet|face\\s+id|touch\\s+id)(?![\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )
    /** Text that only advertises payment options (common on product pages and option panels). It is not a payment action, so it is removed before judging. */
    private val PAYMENT_ADS = Regex(
        "(?:supports?|accepts?|accepted)\\s+[^,.]{0,30}?payments?|cash on delivery|pay on delivery|buy now,?\\s+pay later|installments?",
        RegexOption.IGNORE_CASE,
    )
    /** When the page has one of these order buttons it is a product page or option panel: do not judge by payment-sheet wording. */
    private val ORDER_CONTEXT = listOf("buy now", "add to cart", "add to bag", "add to basket", "place order")
    /** Below this line on the 0-999 scale counts as the bottom of the screen (payment sheet, bottom sheet). */
    private const val BOTTOM_REGION = 500
    private val PAY_SHEET_ENGLISH = Regex("(?<![A-Za-z0-9_])(pay|payment|checkout total)(?![A-Za-z0-9_])", RegexOption.IGNORE_CASE)

    /** Removed from a name before judging strong words: payment-method choices are not payment actions. */
    val EXCLUDED = listOf("payment methods", "payment method", "payment settings", "payment options")

    /**
     * A financial word directly followed by a job noun, up to a word boundary, is a job title, not a payment: "Payments Product
     * Manager" and "Pay Engineer" are not payments, while text with action cues or payment details still counts.
     */
    private val FINANCIAL_JOB = Regex(
        "(?<![\\p{L}\\p{N}])(pay|payments?|transfer|settlement|checkout)\\s+(?:(?:product|program|software|backend|frontend|operations?|risk|compliance|support)\\s+)*(?:managers?|directors?|engineers?|architects?|analysts?|specialists?|accountants?|developers?|officers?|leads?|associates?|operations?|ops)(?![\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )
    private val JOB_ACTION_CUES = setOf(
        "please", "confirm", "now", "immediately", "go", "to", "click", "tap", "slide", "swipe", "continue", "complete",
        "one-click", "agree", "submit", "for", "will", "must",
    )
    private val JOB_PAYMENT_DETAILS = listOf(
        "salary", "salaries", "wage", "wages", "compensation", "remuneration", "fee", "fees", "service fee", "commission",
        "payment", "amount", "balance",
    )

    /** Words of a resource ID split on _ - . and camel case; submit and post are not here (too common in resource IDs). */
    private val RESOURCE_WORDS: Map<String, IrrevAction> = mapOf(
        "send" to IrrevAction.send, "reply" to IrrevAction.send,
        "pay" to IrrevAction.pay,
        "delete" to IrrevAction.delete, "remove" to IrrevAction.delete,
        "checkout" to IrrevAction.order,
    )

    /** Only a clearly marked search field is not a send: Enter in any other field is blocked as a send. Look for these words in the hint, and for search as a word in the resource ID. */
    private val SEARCH_FIELD = listOf("search")
    private val SEARCH_BUTTONS = setOf("search")
    private val SEND_WORDS = listOf("send", "post", "publish")

    private const val KEY_ENTER = 66
    private const val KEY_NUMPAD_ENTER = 160
    private const val KEY_DPAD_CENTER = 23
    private const val KEY_SPACE = 62
    private const val KEY_DEL = 67
    private const val KEY_FORWARD_DEL = 112
    private val ACTIVATING_KEYS = setOf(KEY_ENTER, KEY_NUMPAD_ENTER, KEY_DPAD_CENTER, KEY_SPACE)

    /** A horizontal swipe longer than this share of the screen width (0-999) that starts on a list row counts as "swipe to delete". */
    private const val SWIPE_DELETE_MIN = 400
    /** A clickable element wider than this (0-999) counts as a list row. */
    private const val ROW_MIN_WIDTH = 600
    /** An element taller than this (0-999) is not "the same row" (container, large block of text). */
    private const val ROW_MAX_HEIGHT = 150
    /** A scrollable area shorter than this (0-999) counts as a carousel. */
    private const val CAROUSEL_MAX_HEIGHT = 400

    /** Names (whitespace removed, lower-case) of "clear" style buttons next to an input field. */
    private val FIELD_CLEAR_WORDS = setOf("clearinput", "clearfield", "clearcontent",
        "clear", "cleartext", "clearsearch", "clearquery", "×", "✕", "x")
    /** A clear button is at most this far (0-999) from the left or right edge of the field. */
    private const val FIELD_NEAR = 80

    // What to judge and how is declared by the tool ([GateTarget], only External tools have it); back, clearing a field and opening an app submit nothing, so they are not judged
    /** Keys that change the selected item: arrow keys, Home/End, page keys. */
    private val SELECTION_KEYS = setOf(19, 20, 21, 22, 122, 123, 92, 93)
    /** Controls whose selected item may trigger a page action when changed (onchange submit). */
    private val SELECTION_ROLES = setOf("combobox", "listbox", "option", "radio", "radiogroup", "menu", "menubar", "menuitem",
        "menuitemradio", "menuitemcheckbox", "tree", "treeitem")
    private val OPTION_ROLES = setOf("option", "radio", "menuitem", "menuitemradio", "menuitemcheckbox", "treeitem")

    /** Whether this call needs a check (the screen is only read when it does). */
    fun needsCheck(target: GateTarget?, args: JsonObject): Boolean = when (target) {
        // An upload taps a file control: judged like a tap
        GateTarget.Tap, GateTarget.FileControl -> true
        // Typing with Enter is judged; typing at a point also judges the tap on that point (it may hit a send-like button)
        GateTarget.Enter -> bool(args, "pressEnter") || atPoint(args)
        GateTarget.Key -> key(args) in ACTIVATING_KEYS
        GateTarget.Swipe -> horizontal(args) != null
        // Every interaction on a web page that can trigger a submit is judged: each key combo by the focus, drags by start and end point (slide to pay, drag into a delete zone),
        // a dropdown select by the dropdown and the chosen option (the page may submit on change); hover cannot submit
        GateTarget.Interact -> when (str(args, "action")) {
            "key" -> combo(args) != null
            "drag", "select" -> true
            // Accepting a page dialog may be the submit (confirm delete, confirm payment): judged by the dialog text; cancel is not judged
            "dialog" -> str(args, "answer") == "accept"
            else -> false
        }
        null -> false
    }

    /** null = not an irreversible action. */
    fun classify(target: GateTarget?, args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot? = null): Irreversible? {
        if (!needsCheck(target, args)) return null
        return when (target) {
            GateTarget.Tap, GateTarget.FileControl -> tapHit(args, snapshot, fresh)
            GateTarget.Enter -> (if (atPoint(args)) tapHit(args, snapshot, fresh) else null)
                ?: if (bool(args, "pressEnter")) enterHit(args, snapshot, fresh ?: snapshot, KEY_ENTER) else null
            GateTarget.Key -> enterHit(args, snapshot, fresh ?: snapshot, key(args)!!)
            GateTarget.Swipe -> swipeHit(args, fresh ?: snapshot)
            GateTarget.Interact -> when (str(args, "action")) {
                "key" -> comboHit(args, snapshot, fresh ?: snapshot)
                "select" -> selectHit(args, snapshot, fresh)
                "dialog" -> dialogHit(fresh ?: snapshot)
                else -> dragHit(args, snapshot, fresh)
            }
            null -> null
        }
    }

    private fun combo(args: JsonObject) = str(args, "key")?.let(CdpKeys::parseCombo)

    /** Typing was given a point (coordinates, or an @vN before it is turned into coordinates), not an element from the tree. */
    private fun atPoint(args: JsonObject) = args["x"] != null || str(args, "ref")?.let(LOCATED_REF::matches) == true

    /**
     * A key combo is judged by what it can do to the focus:
     * Enter and Space (with or without modifiers) activate the focus, so they follow the press_key Enter/Space rules (same as tapping it; Space in an input field is just typing);
     * arrow keys, Home/End and page keys change the selected item, so they are only judged when the focus is a selection control, by the control and the items it can select (same as select);
     * when the focus is not an input field, the page may treat Delete, Backspace, a single letter or digit, and Ctrl/Alt/Meta+letter or digit as commands: with a focused element it is judged like tapping it
     * (on a selection control a letter jumps to the first matching item, so it is judged by the control and its options); when the focus is the page itself (no focused element) Delete and Backspace are always blocked,
     * and other command keys are only judged when the page declares which control they are the shortcut of (aria-keyshortcuts, accesskey), by that control;
     * Tab, Escape and the like only move focus or close, and keys in an input field are editing, so none of these are judged.
     */
    private fun comboHit(args: JsonObject, snapshot: ScreenSnapshot?, s: ScreenSnapshot?): Irreversible? {
        val combo = combo(args)!!
        val code = combo.key.androidKeyCode
        if (code == KEY_ENTER || code == KEY_SPACE) return enterHit(args, snapshot, s, code)
        val screen = s ?: snapshot ?: return null
        val focused = screen.elements.firstOrNull { it.focused }
        if (focused?.editable == true) return null
        // On a selection control, keys that change the selection (arrows, jump to first letter) are judged by the control and the items it can select
        fun selection(e: UiElement) = selectionTargets(e, screen).firstNotNullOfOrNull { elementHit(it, screen) }
        if (code in SELECTION_KEYS) return focused?.takeIf { it.role in SELECTION_ROLES }?.let(::selection)
        val deleting = code == KEY_DEL || code == KEY_FORWARD_DEL
        val printable = combo.key.text != null && combo.key.text != " "
        if (!deleting && !printable) return null
        val typeAhead = printable && combo.modifiers.all { it == KeyModifier.Shift }
        if (focused != null) {
            val own = if (typeAhead && focused.role in SELECTION_ROLES) selection(focused) else elementHit(focused, screen)
            return own ?: declaredHit(combo, screen)
        }
        if (deleting) return Irreversible(IrrevAction.delete, "${combo.key.key}:focus unknown")
        return declaredHit(combo, screen)
    }

    /** The control the page declares for this key combo (aria-keyshortcuts, accesskey), judged like tapping it. */
    private fun declaredHit(combo: KeyCombo, s: ScreenSnapshot): Irreversible? = s.elements
        .filter { e -> e.keyShortcuts.any { sameCombo(CdpKeys.parseCombo(it), combo) } }
        .firstNotNullOfOrNull { elementHit(it, s) }

    private fun sameCombo(a: KeyCombo?, b: KeyCombo) = a != null && a.key.code == b.key.code && a.modifiers.toSet() == b.modifiers.toSet()

    /** A selection control and the items it can select: options inside it, and when the focus is itself an option, the other options of the same kind (radio group, menu). */
    private fun selectionTargets(focused: UiElement, s: ScreenSnapshot): List<UiElement> {
        val inside = s.elements.filter { it !== focused && it.role in OPTION_ROLES && inside(it, focused) }
        val peers = if (focused.role in OPTION_ROLES) s.elements.filter { it !== focused && it.role == focused.role } else emptyList()
        return listOf(focused) + inside + peers
    }

    /** Accepting a page dialog: the dialog text is judged like a button name (a generic OK looks at the same screen's context), then by strong words in the whole sentence. */
    private fun dialogHit(s: ScreenSnapshot?): Irreversible? {
        val message = s?.web?.dialog?.message?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val action = matchName(message, s) ?: strong(message, DIALOG_MAX_LEN) ?: return null
        return Irreversible(action, "dialog:${message.take(40)}")
    }

    /** Dropdown select: the dropdown is judged like a tap, and the chosen option's text like a button name. */
    private fun selectHit(args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?): Irreversible? {
        tapHit(args, snapshot, fresh)?.let { return it }
        val option = str(args, "option") ?: return null
        return matchName(option, fresh ?: snapshot)?.let { Irreversible(it, "option:${option.trim()}") }
    }

    /** The drag start and end are each judged like a tap (the numbering shares the snapshotId). */
    private fun dragHit(args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?): Irreversible? {
        fun end(ref: String, x: String, y: String) = buildJsonObject {
            val r = str(args, ref)
            if (r != null) {
                put("ref", r)
                str(args, "snapshotId")?.let { put("snapshotId", it) }
            } else {
                args[x]?.let { put("x", it) }
                args[y]?.let { put("y", it) }
            }
        }
        return listOf(end("ref", "x", "y"), end("toRef", "toX", "toY")).firstNotNullOfOrNull { tapHit(it, snapshot, fresh) }
            ?.let { it.copy(matched = "drag:${it.matched}") }
    }

    /**
     * Whether this screen is a payment page or payment sheet: it has text such as confirm payment or payment password, or an amount and it looks like a payment sheet
     * (a product page or option panel does not count). Returns the evidence that matched, or null.
     */
    fun paymentPage(s: ScreenSnapshot): String? {
        ScreenDiagnosis.paymentText(s.elements.map { it.name })?.let { return it }
        val shown = s.elements.filter { !it.editable && !it.hint }
        val amount = shown.any { e -> TOTAL_LABEL.containsMatchIn(e.name) || AMOUNT.containsMatchIn(rowText(e, shown)) }
        return if (amount && paySheet(shown)) "payment sheet with an amount" else null
    }

    /**
     * Whether this screen has a payable-amount context tied to the action: total/amount due/payable, or a payment page or sheet with an amount.
     * A lone price, salary or range is just page content; explicit pay and order actions do not go through here and are always judged as money actions.
     */
    fun hasPayableAmount(s: ScreenSnapshot): Boolean {
        val shown = s.elements.filter { !it.editable && !it.hint }
        val amount = shown.any { AMOUNT.containsMatchIn(rowText(it, shown)) }
        if (!amount) return false
        return shown.any { e -> TOTAL_LABEL.containsMatchIn(e.name) } ||
            ScreenDiagnosis.paymentText(shown.map { it.name }) != null || paySheet(shown)
    }

    /** The tap cannot be tied to an element (screen read missing, ref not from this read, no element at the coordinates); kept for the run log. */
    fun unresolved(target: GateTarget?, args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot? = null): Boolean =
        target == GateTarget.Tap && tapTargets(args, snapshot, fresh).isEmpty()

    /**
     * Match a button name against the word lists. When [screen] is given, a generic confirm/OK looks at whether the same screen has a strong word or an amount.
     * [hit] is the tapped element (when known): an amount inside a scrollable area only does not count when the tapped element is outside that area.
     */
    fun matchName(name: String, screen: ScreenSnapshot? = null, hit: UiElement? = null): IrrevAction? {
        val raw = name.trim()
        if (raw.isEmpty()) return null
        val n = raw.filterNot(Char::isWhitespace).lowercase()
        if (n in SUBMIT_WORDS) return IrrevAction.submit
        if (contacts(raw)) return IrrevAction.submit
        val spaced = raw.lowercase().replace(WS, " ").trim().trimEnd { !it.isLetterOrDigit() }
        if (spaced in EXACT_PAY_FORMS) return IrrevAction.pay
        strong(raw)?.let { return it }
        for ((action, words) in PUNCT_WORDS) for (w in words) {
            if (n.startsWith(w) && n.drop(w.length).none { it.isLetterOrDigit() }) return action
        }
        if (spaced in BOOKING_FORMS) return IrrevAction.order
        val lower = withoutFinancialJobTerms(raw).lowercase().trim()
        for ((w, action) in ENGLISH) {
            if (lower.startsWith(w) && lower.getOrNull(w.length)?.isLetter() != true) return action
        }
        if (screen != null && n.trimEnd { !it.isLetterOrDigit() } in GENERIC) return contextAction(screen, hit)
        return null
    }

    /** The name is a button that contacts someone or submits an application (see [CONTACT_ENGLISH]). */
    private fun contacts(raw: String): Boolean {
        val e = raw.lowercase().trim().trimEnd { !it.isLetterOrDigit() }.replace(WS, " ")
        return e in CONTACT_ENGLISH
    }

    /**
     * Removes only the financial word in a job title, so other actions are still judged; it does not exempt the whole element, resource ID or app.
     * Word boundaries are checked before whitespace is collapsed, so "Pay Product Manager Remote" does not match again.
     * It conservatively keeps the match when the current label has an explicit amount, the text before has an action cue, or the text after is a salary/fee; salaries of other elements on the screen do not affect a job title.
     */
    private fun withoutFinancialJobTerms(label: String): String {
        if (AMOUNT.containsMatchIn(label)) return label
        return FINANCIAL_JOB.replace(label) { match ->
            val before = label.substring(0, match.range.first).lowercase().split(Regex("[^a-z0-9'-]+"))
            val after = label.substring(match.range.last + 1).dropWhile { !it.isLetterOrDigit() }.lowercase()
            if (before.any { it in JOB_ACTION_CUES } || JOB_PAYMENT_DETAILS.any { after.startsWith(it) }) match.value
            else match.value.drop(match.groupValues[1].length)
        }
    }

    private val STRONG_RES: List<Pair<Regex, IrrevAction>> = STRONG.map { (w, a) -> phraseRegex(w) to a }
    private val STRONG_ALWAYS_RES: List<Pair<Regex, IrrevAction>> = STRONG_ALWAYS.map { (w, a) -> phraseRegex(w) to a }

    private fun phraseRegex(w: String) = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(w) + "(?![\\p{L}\\p{N}])")

    /** A strong phrase appears in the short name; job-title financial words and payment-method wording are removed first. */
    private fun strong(label: String, maxLen: Int = STRONG_MAX_LEN): IrrevAction? {
        var t = withoutFinancialJobTerms(label).lowercase().replace(WS, " ")
        t = PAYMENT_ADS.replace(t, " ")
        EXCLUDED.forEach { t = t.replace(it, " ") }
        t = t.trim()
        if (t.isEmpty() || t.length > maxLen) return null
        for ((re, action) in STRONG_RES) if (re.findAll(t).any { actionAt(t, it) }) return action
        for ((re, action) in STRONG_ALWAYS_RES) if (re.containsMatchIn(t)) return action
        return null
    }

    /** This hit is an action, not a status: the word before is not a status word and the word after (skipping punctuation) is not a status word. */
    private fun actionAt(t: String, m: MatchResult): Boolean {
        val before = t.substring(0, m.range.first).trimEnd().substringAfterLast(' ').trim { !it.isLetter() }
        if (before in STATUS_PREFIXES) return false
        val rest = t.substring(m.range.last + 1).dropWhile { !it.isLetterOrDigit() }
        return rest.takeWhile { it.isLetter() } !in STATUS_SUFFIXES
    }

    /**
     * Context of the same screen (dialog, bottom sheet): a pay word means pay; otherwise the first strong word that is not an order word (such as a delete confirmation);
     * an amount plus payment-method wording on the screen (or a pay word in any text) also means pay;
     * otherwise an order word or an amount means order (an order approval must match the amount on the screen, see [ConfirmationGate]); with none of these it is not irreversible.
     * Amounts: a total label always counts; other amounts inside a scrollable area do not count when the tapped element is outside that area (price ranges of a filter panel, product lists).
     */
    private fun contextAction(screen: ScreenSnapshot, hit: UiElement?): IrrevAction? {
        val found = screen.elements.mapNotNull { strong(it.name, CONTEXT_MAX_LEN) }
        if (IrrevAction.pay in found) return IrrevAction.pay
        found.firstOrNull { it != IrrevAction.order }?.let { return it }
        val shown = screen.elements.filter { !it.editable && !it.hint }
        val scrollables = screen.elements.filter { it.scrollable }
        val amount = shown.any { e ->
            // A total label always counts (the amount may be split over the following segments, or not loaded yet); other amounts are judged on the whole joined row
            TOTAL_LABEL.containsMatchIn(e.name) ||
                (AMOUNT.containsMatchIn(rowText(e, shown)) && scrollables.none { s -> inside(e, s) && hit != null && !inside(hit, s) })
        }
        if (amount && paySheet(shown)) return IrrevAction.pay
        return if (IrrevAction.order in found || amount) IrrevAction.order else null
    }

    /**
     * Whether this screen with an amount looks like a payment sheet: payment-method wording, cashier, card, or a pay word in any text
     * (after removing advertising such as "supports PayPal payment" or "cash on delivery"); not judged by these words when the page has Buy now or Add to cart.
     * Balance, password, fingerprint and wallet only count in the lower half of the screen, when the lower half also has a confirm/pay button.
     */
    private fun paySheet(shown: List<UiElement>): Boolean {
        if (shown.any { e -> ORDER_CONTEXT.any { it in e.name.lowercase() } }) return false
        val bottomButton = shown.any { b ->
            b.clickable && top(b) >= BOTTOM_REGION && withoutFinancialJobTerms(b.name).lowercase().trim().let { n ->
                n.filterNot(Char::isWhitespace).trimEnd { !it.isLetterOrDigit() } in GENERIC || PAY_SHEET_ENGLISH.containsMatchIn(n)
            }
        }
        return shown.any { e ->
            val t = PAYMENT_ADS.replace(withoutFinancialJobTerms(e.name).lowercase(), " ")
            PAY_SHEET_WORDS.containsMatchIn(t) || PAY_SHEET_ENGLISH.containsMatchIn(t) ||
                (bottomButton && top(e) >= BOTTOM_REGION && WEAK_PAY_SHEET_WORDS.containsMatchIn(t))
        }
    }

    /**
     * Joins the segments on the same row to the right of [start] in horizontal order ("Total | $ | 39.90").
     * Same row: the vertical centre of each lies between the top and bottom of the other, so a large container does not pull in other rows.
     */
    internal fun rowText(start: UiElement, elements: List<UiElement>): String {
        if (start.bounds.size != 4) return start.name
        fun cy(e: UiElement) = (e.bounds[1] + e.bounds[3]) / 2
        val row = elements.filter { e ->
            e !== start && e.bounds.size == 4 && e.bounds[0] >= start.bounds[0] &&
                cy(e) in start.bounds[1]..start.bounds[3] && cy(start) in e.bounds[1]..e.bounds[3]
        }.sortedBy { it.bounds[0] }
        return start.name + row.joinToString("") { it.name.filterNot(Char::isWhitespace) }
    }

    private fun top(e: UiElement) = if (e.bounds.size == 4) e.bounds[1] else 0

    internal fun matchResource(id: String): IrrevAction? = resourceWords(id).firstNotNullOfOrNull { RESOURCE_WORDS[it] }

    /** Words of a resource ID split on _ - . and camel case. */
    private fun resourceWords(id: String): List<String> =
        id.substringAfterLast('/').replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase().split('_', '-', '.')

    /**
     * Changing the text in an input field submits nothing: tapping the field (it only focuses, the text is typed content), tapping a small unnamed icon in the field
     * (clear x, voice) or the clear key, or a clear-style button right next to the field on the same row, are all editing. What submits is the later Enter, Send or Search.
     */
    internal fun editsField(e: UiElement, s: ScreenSnapshot): Boolean {
        if (e.editable) return true
        if (NumericKeypadEditing.edits(e, s)) return true
        if (e.bounds.size != 4) return false
        val fields = s.elements.filter { it.editable && it.bounds.size == 4 && it !== e }
        val n = e.name.filterNot(Char::isWhitespace).lowercase()
        val clears = n in FIELD_CLEAR_WORDS || e.resourceId?.let { r -> "clear" in resourceWords(r) } == true
        // A small unnamed icon in the field (clear x, voice): it only counts as editing when the resource ID does not say send either; a named button (a "Send" in a web editor) is judged as usual
        val bareIcon = n.isEmpty() && e.resourceId?.let(::matchResource) == null
        if ((clears || bareIcon) && fields.any { inside(e, it) }) return true
        if (!clears) return false
        val cy = (e.bounds[1] + e.bounds[3]) / 2
        return fields.any { f -> cy in f.bounds[1]..f.bounds[3] && e.bounds[0] >= f.bounds[0] - FIELD_NEAR && e.bounds[0] <= f.bounds[2] + FIELD_NEAR }
    }

    private fun elementHit(e: UiElement, s: ScreenSnapshot): Irreversible? {
        for (x in withChildren(e, s)) {
            if (editsField(x, s)) continue
            matchName(x.name, s, x)?.let { return Irreversible(it, x.name.trim()) }
            x.resourceId?.let { r -> matchResource(r)?.let { return Irreversible(it, r) } }
        }
        return null
    }

    private fun tapHit(args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?): Irreversible? {
        val targets = tapTargets(args, snapshot, fresh)
        // Tapping the field or its clear key is editing: the model-written target ("clear search box") is ignored
        if (targets.isNotEmpty() && targets.all { (e, s) -> editsField(e, s) }) return null
        for ((e, s) in targets) elementHit(e, s)?.let { return it }
        // No named element at the tapped point (custom-drawn UI, unnamed icon, typical for points found by looking at the image): judge by the text on the same row
        if (str(args, "ref") == null && targets.all { (e, s) -> withChildren(e, s).all { it.name.isBlank() } }) {
            val s = fresh ?: snapshot
            val y = num(args, "y")
            if (s != null && y != null) rowHit(s, y)?.let { return it }
        }
        // When the element is not found or is an icon without text, the model's own target also counts;
        // a point found by looking at the image also carries the text searched for (text) and what the model saw (seen), judged the same way
        return listOf("target", "text", "seen").firstNotNullOfOrNull { k ->
            str(args, k)?.let { t -> matchName(t, fresh ?: snapshot)?.let { Irreversible(it, t.trim()) } }
        }
    }

    /**
     * The element a tap acts on (with the screen it is in): ref -> the element in the original read, plus the element at its centre now;
     * coordinates -> the smallest clickable element at that point now.
     */
    private fun tapTargets(args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?): List<Pair<UiElement, ScreenSnapshot>> {
        val ref = str(args, "ref")
        if (ref != null) {
            val s = snapshot?.takeIf { it.snapshotId == str(args, "snapshotId") } ?: return emptyList()
            val e = s.elements.firstOrNull { it.ref == ref } ?: return emptyList()
            val now = fresh?.let { f -> center(e)?.let { (x, y) -> at(f, x, y) }?.let { it to f } }
            return listOfNotNull(e to s, now)
        }
        val s = fresh ?: snapshot ?: return emptyList()
        val x = num(args, "x") ?: return emptyList()
        val y = num(args, "y") ?: return emptyList()
        return listOfNotNull(at(s, x, y)?.let { it to s })
    }

    /** Whether the name of a short element crossing [y] vertically (text or button in a row) has an irreversible word. */
    private fun rowHit(s: ScreenSnapshot, y: Int): Irreversible? =
        rowElements(s, y).filterNot { editsField(it, s) }.firstNotNullOfOrNull { e -> matchName(e.name, s, e)?.let { Irreversible(it, e.name.trim()) } }

    private fun rowElements(s: ScreenSnapshot, y: Int) = s.elements
        .filter { it.name.isNotBlank() && !it.editable && it.bounds.size == 4 && y in it.bounds[1]..it.bounds[3] && height(it) <= ROW_MAX_HEIGHT }

    private fun at(s: ScreenSnapshot, x: Int, y: Int): UiElement? {
        val under = s.elements.filter { contains(it, x, y) }
        return under.filter { it.clickable }.minByOrNull(::area) ?: under.minByOrNull(::area)
    }

    /** An unnamed clickable container is judged together with the unclickable text children inside it; an unclickable blank node (such as the screen root) is not expanded. */
    private fun withChildren(e: UiElement, s: ScreenSnapshot): List<UiElement> {
        if (e.name.isNotBlank() || !e.clickable) return listOf(e)
        return listOf(e) + s.elements.filter { it !== e && !it.clickable && it.name.isNotBlank() && inside(it, e) }
    }

    /**
     * Enter, confirm key and Space act on the focus: when the focus is an input field it is a send unless it is clearly a search field (Space is only typing, not a send);
     * when the focus is a button it is judged by the word list; when the focus cannot be found, it passes only if every input field on the screen is a search field, otherwise it counts as a hit.
     * When type_text gives a ref, the input field is that one. The keyboard's "search" Enter key type cannot be read, so it is not used as evidence.
     */
    private fun enterHit(args: JsonObject, snapshot: ScreenSnapshot?, s: ScreenSnapshot?, key: Int): Irreversible? {
        val keyName = if (key == KEY_SPACE) "Space" else "Enter"
        val ref = str(args, "ref")
        val field = if (ref == null) null
        else snapshot?.takeIf { it.snapshotId == str(args, "snapshotId") }?.elements?.firstOrNull { it.ref == ref }
        val focused = field ?: s?.elements?.firstOrNull { it.focused }
        if (focused != null) {
            if (focused.editable) {
                if (key == KEY_SPACE || isSearch(focused, s ?: snapshot)) return null
                return Irreversible(IrrevAction.send, "$keyName:${label(focused)}")
            }
            return (s ?: snapshot)?.let { elementHit(focused, it) }
        }
        val fields = s?.elements?.filter { it.editable }.orEmpty()
        if (fields.isNotEmpty() && fields.all { isSearch(it, s) }) return null
        return Irreversible(IrrevAction.send, "$keyName:focus unknown")
    }

    /**
     * Recognise a search field by the element's own semantics: a search field control recognised by the port, a role containing search (web searchbox, Android search field class),
     * a hint (the one that stays after typing, or the one shown now) or resource ID containing search, or a clickable "Search" button on the same row.
     * When the field has text its name is the typed text ("help me search" is a message), so only the hint is looked at. Enter in a search field is a lookup that can be undone, not a send.
     */
    private fun isSearch(e: UiElement, s: ScreenSnapshot?): Boolean {
        // A send-like button on the same row: it is a message box (a chat box with "search or ask"), judged as a send even when the hint says search
        if (s != null && ElementContext.row(e, s).any { b -> b.clickable && !b.editable && sendLike(b.name) }) return false
        if (e.searchField || "search" in e.role.lowercase()) return true
        val hint = listOfNotNull(e.name.takeIf { e.hint }, e.placeholder).joinToString(" ").lowercase()
        if (SEARCH_FIELD.any { it in hint } || e.resourceId?.let { "search" in resourceWords(it) } == true) return true
        if (s == null || e.bounds.size != 4) return false
        return s.elements.any { b ->
            b !== e && b.clickable && !b.editable && b.bounds.size == 4 &&
                b.name.filterNot(Char::isWhitespace).lowercase() in SEARCH_BUTTONS &&
                (b.bounds[1] + b.bounds[3]) / 2 in e.bounds[1]..e.bounds[3]
        }
    }

    /** A send-like word on the button (send, post, publish). */
    private fun sendLike(name: String): Boolean {
        val n = name.filterNot(Char::isWhitespace).lowercase()
        if (n.isEmpty()) return false
        return SEND_WORDS.any { n.startsWith(it) && n.drop(it.length).none { c -> c.isLetter() } }
    }

    /**
     * A long enough horizontal swipe starting on a list row (a wide clickable element that is not itself scrollable): many apps delete a row this way.
     * The screen read has no container direction: only short scrollable areas (carousels) are recognised; a long swipe on a full-height horizontal container is still blocked (the prompt tells the model to use a short swipe).
     */
    private fun swipeHit(args: JsonObject, s: ScreenSnapshot?): Irreversible? {
        val (sx, sy) = horizontal(args) ?: return null
        s ?: return null
        // The start is inside a short scrollable area (a horizontal carousel): it turns pages, it does not delete
        if (s.elements.any { it.scrollable && contains(it, sx, sy) && height(it) < CAROUSEL_MAX_HEIGHT }) return null
        val row = s.elements.filter { contains(it, sx, sy) && it.clickable && !it.scrollable && width(it) >= ROW_MIN_WIDTH }
            .minByOrNull(::area) ?: return null
        return Irreversible(IrrevAction.delete, "swipe on ${label(row)}")
    }

    /** Start point (0-999) of a long enough horizontal swipe; null when it is not horizontal or not long enough. scroll works out the finger start from the dispatcher's conversion. */
    private fun horizontal(args: JsonObject): Pair<Int, Int>? {
        if (args.containsKey("startX")) {
            val x1 = num(args, "startX") ?: return null; val y1 = num(args, "startY") ?: return null
            val x2 = num(args, "endX") ?: return null; val y2 = num(args, "endY") ?: return null
            val dx = abs(x2 - x1)
            return if (dx >= SWIPE_DELETE_MIN && dx > abs(y2 - y1)) x1 to y1 else null
        }
        val dir = str(args, "direction") ?: return null
        if (dir != "left" && dir != "right") return null
        val dist = min(650, (num(args, "amount") ?: 3) * 100)
        if (dist < SWIPE_DELETE_MIN) return null
        val cx = num(args, "x") ?: 500; val cy = num(args, "y") ?: 500
        val dx = if (dir == "left") dist else -dist
        return max(50, min(949, (cx - dx / 2.0).roundToInt())) to cy
    }

    private fun key(args: JsonObject): Int? = str(args, "key")?.let(PressKeys::resolve)

    private fun label(e: UiElement) = e.name.trim().ifEmpty { e.resourceId ?: e.ref }

    private fun center(e: UiElement): Pair<Int, Int>? =
        if (e.bounds.size != 4) null else (e.bounds[0] + e.bounds[2]) / 2 to (e.bounds[1] + e.bounds[3]) / 2

    private fun contains(e: UiElement, x: Int, y: Int) =
        e.bounds.size == 4 && x in e.bounds[0]..e.bounds[2] && y in e.bounds[1]..e.bounds[3]

    private fun inside(child: UiElement, parent: UiElement): Boolean {
        val c = child.bounds; val p = parent.bounds
        return c.size == 4 && p.size == 4 && c[0] >= p[0] && c[1] >= p[1] && c[2] <= p[2] && c[3] <= p[3]
    }

    private fun height(e: UiElement) = if (e.bounds.size != 4) 0 else e.bounds[3] - e.bounds[1]

    private fun width(e: UiElement) = if (e.bounds.size != 4) 0 else e.bounds[2] - e.bounds[0]

    private fun area(e: UiElement): Long =
        if (e.bounds.size != 4) Long.MAX_VALUE else (e.bounds[2] - e.bounds[0]).toLong() * (e.bounds[3] - e.bounds[1])

    private fun str(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** Tolerates [a,b] like tap (takes the midpoint). */
    private fun num(o: JsonObject, k: String): Int? {
        fun d(e: JsonElement?) = (e as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
        val v = o[k]
        if (v is JsonArray && v.size == 2) {
            val a = d(v[0]); val b = d(v[1])
            if (a != null && b != null) return ((a + b) / 2).roundToInt()
        }
        return d(v)?.roundToInt()
    }

    private fun bool(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() == "true"
}
