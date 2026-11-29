package com.ganguydhrubo.aira.core.tool

import com.ganguydhrubo.aira.core.safety.gate.ConfirmationRequest
import com.ganguydhrubo.aira.core.screen.observation.Observation
import com.ganguydhrubo.aira.core.screen.observation.Place
import com.ganguydhrubo.aira.core.safety.gate.IrrevAction
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** A signal from terminating/interrupting tools to the Agent loop. A normal finish does not go through a tool: a reply without calls is the answer to the user. */
sealed interface Outcome {
    data class Failure(val message: String, val subtype: String = "interaction_failed", val recoverable: Boolean = false) : Outcome
    /** For a payment, [item]/[amount]/[address] are listed separately on the takeover card, and the card is the confirmation of the payment. */
    data class Takeover(
        val reason: String, val message: String,
        val item: String? = null, val amount: String? = null, val address: String? = null,
    ) : Outcome
    data class Input(val prompt: String, val options: List<String>? = null) : Outcome
    /** The model declares an irreversible operation; [foregroundApp] is the foreground package name read at declaration, null if it could not be read. */
    data class Confirm(val request: ConfirmationRequest, val foregroundApp: String?) : Outcome
}

/**
 * [changed]: whether the UI before and after the action was verified to have changed by the port; null when not verified.
 * [frame]: a screen-read picture given only to the run record (not sent to the model); when [image] is not empty it is used.
 * [images]: the images sent to the model with the result (there can be several when looking back at historical screenshots); [image] is the first of them.
 * [record]: fields that go only into the run record and are not sent to the model (for example the port id that a stable id corresponds to).
 * [screenElements]: the full element list now of the screen (only a diff was sent) carried by the result of a write action; the stuck guard compares screens by it.
 * [imageIds]: the screen picture ids matching [images] one by one (only UI pictures have them; a read image file is null, and missing ones count as null).
 * [observations]: what this call read (given by the capability, see [Observation]); the dispatcher records them into the evidence ledger and then replaces them with those entries from the ledger (with ids).
 * [place]: where the task is after this call (given by the capability from the result); null if not said (keep the earlier one).
 * [waitMs]: time the capability deliberately stopped for pacing in this call (the extra dwell added when a web page is switched before being viewed enough); the run record counts it as waiting.
 * [followUpTools]: actions made useful by this result; expose their tools for the next model turn.
 */
class ToolExecution(
    val content: JsonObject,
    image: ByteArray? = null,
    val changed: Boolean? = null,
    val outcome: Outcome? = null,
    val frame: ByteArray? = null,
    val images: List<ByteArray> = listOfNotNull(image),
    val record: JsonObject = JsonObject(emptyMap()),
    val screenElements: JsonArray? = null,
    val imageIds: List<Int?> = emptyList(),
    val observations: List<Observation> = emptyList(),
    val place: Place? = null,
    val waitMs: Long = 0,
    val followUpTools: List<Verb> = emptyList(),
    val playback: com.ganguydhrubo.aira.core.run.record.PlaybackCapture? = null,
) {
    val image: ByteArray? get() = images.firstOrNull()

    /** Replace some of them, the others (including the observations read) stay as they were. */
    fun with(
        content: JsonObject = this.content, changed: Boolean? = this.changed, frame: ByteArray? = this.frame, images: List<ByteArray> = this.images,
        record: JsonObject = this.record, screenElements: JsonArray? = this.screenElements, imageIds: List<Int?> = this.imageIds,
        observations: List<Observation> = this.observations, place: Place? = this.place, waitMs: Long = this.waitMs,
        followUpTools: List<Verb> = this.followUpTools,
        playback: com.ganguydhrubo.aira.core.run.record.PlaybackCapture? = this.playback,
    ) = ToolExecution(content, changed = changed, outcome = outcome, frame = frame, images = images, record = record,
        screenElements = screenElements, imageIds = imageIds, observations = observations, place = place, waitMs = waitMs, followUpTools = followUpTools, playback = playback)

    /** Also read [more]. */
    fun observing(vararg more: Observation?): ToolExecution = more.filterNotNull().let { if (it.isEmpty()) this else with(observations = observations + it) }
}

/** Android package name: segments separated by dots, the first starting with a letter. Shared by launch_app, confirmation declarations and links that jump to an App. */
val PACKAGE_NAME_RE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

/** Look-back keeps the latest few screen reads; at most this many can be looked back at once. */
internal const val RECALL_KEEP = 20
internal const val RECALL_MAX_IDS = 5

val FAILURE_SUBTYPES = listOf("blocked", "login_incomplete", "captcha_incomplete", "route_failed", "device_unavailable", "interaction_failed")
/** The target/content of request_confirmation are shortened to this length (written by the model, and the UI shows them as they are). */
const val CONFIRM_FIELD_MAX = 200
/** The actions request_confirmation accepts; payments go through hand_to_user. */
val CONFIRM_ACTIONS = IrrevAction.entries.filter { it != IrrevAction.pay }.map { it.name }
val BARRIER_KINDS = listOf("popup", "login", "captcha", "access_blocked", "payment")
val TAKEOVER_REASONS = listOf("captcha", "login", "access_blocked", "payment", "decision", "other")
/** Common ways skill documents word takeover reasons, and reasons from before renaming, are replaced with the reasons above here, so imported documents and saved skills need no change. */
val TAKEOVER_REASON_ALIASES = mapOf("password_required" to "login", "2fa" to "login", "manual_review" to "other", "risk_control" to "access_blocked")

/** The outcome of a takeover. aborted means the user cancelled the whole task. */
enum class HandBackOutcome { complete, skipped, timeout, aborted }

/**
 * The result of a takeover, handed to the model as the tool result of hand_to_user.
 * [userFinished]: the user said they did it themselves; [durationMs] time in the user's hands; [inputCount] the number of the user's operations in that App;
 * [stoppedAt] the page of that App when handed back. null if unknown.
 */
data class HandBack(
    val outcome: HandBackOutcome, val userFinished: Boolean = false,
    val durationMs: Long? = null, val inputCount: Int? = null, val stoppedAt: String? = null,
    /** For a web takeover, the address where the user last stopped when handing back; null for an App takeover. */
    val url: String? = null,
    /** A note the user wrote when handing back (the user's own words, usable as the source of a memory). */
    val note: String? = null,
    /** The reason given to the model when the user handed back control but restoring the target App failed. */
    val appReturnFailure: String? = null,
)


