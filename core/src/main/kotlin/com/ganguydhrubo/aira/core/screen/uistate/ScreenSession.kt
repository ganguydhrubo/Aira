package com.ganguydhrubo.aira.core.screen.uistate

import com.ganguydhrubo.aira.core.tool.ToolDispatcher
import com.ganguydhrubo.aira.core.screen.visual.FrameDiff
import com.ganguydhrubo.aira.core.screen.visual.FrameGrid
import com.ganguydhrubo.aira.core.screen.visual.Recall
import com.ganguydhrubo.aira.core.screen.visual.Shots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToInt
import com.ganguydhrubo.aira.core.screen.vision.LocateRegistry
import com.ganguydhrubo.aira.core.screen.vision.Locator
import com.ganguydhrubo.aira.core.screen.vision.VisionService
import com.ganguydhrubo.aira.core.screen.observation.InputHints
import com.ganguydhrubo.aira.core.screen.observation.Look
import com.ganguydhrubo.aira.core.screen.observation.ObsKind
import com.ganguydhrubo.aira.core.screen.observation.Observation
import com.ganguydhrubo.aira.core.screen.observation.Place
import com.ganguydhrubo.aira.core.screen.observation.Trust
import com.ganguydhrubo.aira.core.prompt.Feedback
import com.ganguydhrubo.aira.core.tool.HINT_PROTECTED
import com.ganguydhrubo.aira.core.tool.HINT_DISPLAY_CAPTURE
import com.ganguydhrubo.aira.core.tool.MAX_READ_CHARS
import com.ganguydhrubo.aira.core.tool.NOTE_CHANGED_DURING_READ
import com.ganguydhrubo.aira.core.tool.ToolExecution
import com.ganguydhrubo.aira.core.tool.Verb
import com.ganguydhrubo.aira.core.tool.okObj
import com.ganguydhrubo.aira.core.net.UrlHost

internal const val MAX_ELEMENTS = 200
/** Maximum number of diffs after one full screen. */
private const val MAX_CHAIN_DIFFS = 5
/** Upper limit of waiting for the UI to settle after a write, before reading the screen. */
private const val INLINE_SETTLE_MS = 1500L
/** OCR supplements screen reading; it must not block the next model call indefinitely. */
private const val OCR_WAIT_MS = 2000L
/** When the tree is not enough, on-screen text is the main material: wait a bit longer (the port first waits for the picture to settle before recognising). */
private const val OCR_WAIT_POOR_MS = 5000L
/** Irreversible checks must find elements by the read that the ref belongs to, so keep the last few reads. */
private const val RECENT_SNAPSHOTS = 8
/** How many issued snapshotIds to remember. */
private const val ISSUED_MEMORY = 256
/** The "limit reached" sentence in a result is kept at most this long. */
private const val LIMIT_TEXT_MAX = 120
/** When the first read gives an empty tree, wait this long and read once more: the window just switched, is redrawing, or accessibility has not emitted nodes yet, any of which can make this screen temporarily empty. */
private const val BLANK_RETRY_MS = 300L

/** A point found by find_visually: what was searched for, the original text given, the text the vision model saw; irreversible checks must look at all of these. [unverified]: seen only in the image, with no corroboration. */
internal class Located(val target: String, val text: String?, val seen: String?, val unverified: Boolean = false)

/**
 * Reading state of one screen: stable refs, the screen and diff chain the model last received, the last few reads, and points found by looking at the image. One per screen,
 * and that screen's tools use only their own; screenshot ids and look-back are shared by several screens ([shots]).
 */
internal class ScreenSession(
    val surface: Surface,
    stableRefs: Boolean,
    private val visionEnabled: Boolean,
    private val recordFrames: Boolean,
    /** The latest UI text read (shared by several screens); what is read after an action is not recorded again if it is the same. */
    private val lastRead: () -> String?,
    val shots: Shots,
    vision: VisionService? = null,
    private val adaptiveVision: Boolean = false,
) {
    /** Phone model results are not truncated by element count; web pages still use their own output budget. */
    private val modelElementsLimit get() = if (surface.id == "phone") Int.MAX_VALUE else MAX_ELEMENTS
    val screen: ScreenPort get() = surface.screen
    private var textOnlyDepth = 0

    /** Compound phone commands keep only text and status internally; images are requested by the model when needed. */
    suspend fun <T> textOnly(block: suspend () -> T): T {
        textOnlyDepth++
        try { return block() } finally { textOnlyDepth-- }
    }

    val stabilizer = if (stableRefs) RefStabilizer(surface.family.snapshotPrefix) else null
    /** The screen the model received most recently (observe or the screen in a write result), the base of diffs. */
    private var shown: ModelSnapshot? = null
    /** snapshotIds of the latest full screen and the diffs after it: a diff only makes sense with this whole chain, and if one is missing a full screen is sent. */
    private val chain = mutableListOf<String>()
    /** The read snapshotIds the model can still see; null means the loop has not told us yet (all visible). */
    var visible: Set<String>? = null
    var lastSnapshot: ScreenSnapshot? = null
    val recentSnapshots = ArrayDeque<ScreenSnapshot>()
    val readAt = mutableMapOf<String, Long>()
    /** snapshotIds issued by this screen (longer than [RECENT_SNAPSHOTS]: the model may use a much older id). */
    private val issued = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > ISSUED_MEMORY
    }

    /** Points (@vN) found on this screen by find_visually; cleared after any write on this screen. */
    val located = LocateRegistry()
    val locatedInfo = mutableMapOf<String, Located>()
    /** describe was looked at after the last write: in the meantime coordinate taps are treated as points obtained by looking at the image. */
    var described = false
    val locator = vision?.let { Locator(screen, it, located, surface.family) }

    fun clearLocated() { located.clear(); locatedInfo.clear(); described = false }

    private var accessRevision = screen.appAccess.current().revision

    suspend fun checkAppAccess(current: Boolean = true) {
        val state = screen.appAccess.current()
        if (state.revision != accessRevision) {
            clearLocated()
            clearPrimed()
            lastSnapshot = null
            recentSnapshots.clear()
            readAt.clear()
            shown = null
            chain.clear()
            stale = true
            accessRevision = state.revision
        }
        if (current) screen.checkAppAccess()
    }

    /** This snapshotId (of a read, or of a point found by looking at the image) was issued by this screen. */
    fun owns(snapshotId: String): Boolean = snapshotId in issued || located.has(snapshotId)

    /** How many times this screen has been read (reads that register refs); used to know whether a read happened after the action when judging effects. */
    var reads = 0
        private set

    /**
     * The screen the model holds is out of date: the UI changed after the action, and the result did not bring back the post-action screen. Stays true until the next read.
     */
    var stale = false
        private set

    /** Aira itself moved this screen (a few gentle scrolls while dwelling): the position of the screen the model holds is no longer accurate, so mark it stale. */
    fun movedByAira() { stale = true }

    /**
     * Read one screen and register refs. [internal]: not for the model to see (when finding a target by description); whether the model's screen is stale stays as is.
     * The port's raw screen is kept as the "before action" for the following action ([probe] uses it instead of reading again).
     * If the first read gives an empty tree, it waits [BLANK_RETRY_MS] and reads again and uses the read that has content: a momentary failure to read must not be taken as the screen really being empty.
     */
    suspend fun snapshot(internal: Boolean = false): ScreenSnapshot = screen.snapshot().let { first ->
        // First read gave an empty tree: wait a moment and read again, and only if both are empty hand it to the judgement. A momentary failure to read must not make the whole screen judged unusable and send the model to OCR the whole page.
        val second = if (blankTree(first)) {
            delay(BLANK_RETRY_MS)
            screenAttempt { screen.snapshot() }
        } else null
        (if (second != null && !blankTree(second)) second else first).let { p ->
            (stabilizer?.next(p)?.screen ?: p).also { primed = if (internal) it.snapshotId to p else null }
        }
    }.also {
        reads++
        if (!internal) stale = false
        lastSnapshot = it
        recentSnapshots.addLast(it)
        readAt[it.snapshotId] = System.currentTimeMillis()
        issued[it.snapshotId] = Unit
        while (recentSnapshots.size > RECENT_SNAPSHOTS) recentSnapshots.removeFirst().snapshotId.let { id -> readAt.remove(id) }
    }

    /** The tree of this screen has not a single named element: probably just switched away, redrawing, or nodes not emitted yet, worth reading again. */
    private fun blankTree(s: ScreenSnapshot): Boolean {
        if (s.protected) return false
        // Do not retry when the window is unreadable (unreadableApp): that is a lasting state at the accessibility-service or permission level, not nodes not yet emitted, and re-reading would not read it either;
        // treating it as transient would waste one re-read on every read of this app.
        if (s.unreadableApp != null) return false
        if (!s.hasWindow) return false
        val named = s.elements.count { it.name.isNotBlank() }
        return s.elements.isEmpty() || (named == 0 && s.elements.size <= 1)
    }

    /** Re-read one screen now, without registering refs or changing the model's read; null when it cannot be read. */
    suspend fun peek(): ScreenSnapshot? = screenAttempt { screen.peek() }

    suspend fun observe(withImage: Boolean, adaptiveImage: Boolean = false, recordFrame: Boolean = true): ToolExecution {
        val s = snapshot()
        val (tree, ocr, ocrStatus) = readTree(s)
        val imageReason = if (adaptiveImage && tree.poor) tree.reason else null
        val sendImage = withImage || imageReason != null
        stabilizer?.latest?.let { shown = it; chain.clear(); chain += it.snapshotId }
        val seen = interfaceRead(s, ocr.orEmpty())
        val (elements, hidden) = ScreenJson.elements(s, modelElementsLimit)
        val shotId = shots.next()
        val content = okObj {
            val w = s.web
            if (w == null) put("currentApp", s.packageName ?: s.unreadableApp)
            else { put("currentSite", UrlHost.of(w.url)); put("url", w.url); put("title", w.title); put("tabId", w.tabId) }
            w?.dialog?.let { put("dialog", dialogJson(it)) }
            put("snapshotId", s.snapshotId)
            put("screenshotId", shotId)
            imageReason?.let { put("imageReason", it) }
            quality(tree)?.let { put("treeQuality", it) }
            ocrStatus?.let { put("ocr", it) }
            put("screenChangedDuringRead", s.changedDuringRead)
            if (s.changedDuringRead) put("note", NOTE_CHANGED_DURING_READ)
            s.opened?.let { put("opened", openedJson(it)) }
            if (s.captureError != null) {
                put("captureError", s.captureError)
                put("hint", HINT_DISPLAY_CAPTURE)
            }
            else if (s.protected) { put("protected", true); put("hint", HINT_PROTECTED) }
            else if (unreadable(s) != null && ocr.isNullOrEmpty()) {
                put("readable", false)
                // An unreadable window does not mean the picture is unusable: when a screenshot and visual locating are available, it must not be covered up as "only Back or hand to the user".
                put("hint", unreadableHint(s, tree, ocrStatus))
            }
            else if (s.packageName == null && s.elements.isEmpty() && !s.hasWindow) put("hint", Feedback[surface.family.emptyHint])
            else treeHint(tree, ocrStatus)?.let { put("hint", it) }
            put("viewport", buildJsonObject { put("width", s.width); put("height", s.height) })
            put("elements", elements)
            if (surface.id == "phone" && s.windows.isNotEmpty()) put("tree", UiTreeJson.windows(s))
            ocr?.let { put("visibleText", VisibleText.json(it)) }
            if (surface.id == "phone") ScreenMap.json(s, ocr.orEmpty())?.let { put("screenMap", it) }
            val omitted = s.web?.omitted ?: 0
            put("truncated", hidden > 0 || omitted > 0)
            if (omitted > 0) put("omitted", hidden + omitted)
        }
        // Neither protected nor persistently black frames go to the vision model; for the latter, readable controls are kept for degraded operation.
        val png = if ((sendImage && textOnlyDepth == 0 || (recordFrames && recordFrame && textOnlyDepth == 0)) &&
            !s.protected && s.captureError == null) screen.screenshotPng() else null
        // The picture is kept only when the main model can see images; payment pages and ordinary pages follow the same rule.
        val kept = png?.takeIf { visionEnabled }
        shots.remember(Recall(shotId, shots.step, s.packageName, kept, observationText(s, ocr.orEmpty())))
        val image = png.takeIf { sendImage }
        return ToolExecution(content, image = image, frame = png, imageIds = listOfNotNull(image?.let { shotId }), observations = listOf(seen))
    }

    /**
     * One frame (original image) of the screen right now when the main model can see images, and its screenshotId, registered into look-back. Same rules as reading the screen:
     * protected pages are not captured; null when there is no app on the screen yet or capture is impossible.
     */
    /** Local playback frame: does not depend on the vision model, does not register a model screenshot id, and does not update the read state. */
    suspend fun playbackFrame(): ByteArray? = kotlinx.coroutines.withTimeoutOrNull(1_000L) {
        if (!recordFrames || textOnlyDepth != 0) return@withTimeoutOrNull null
        screenAttempt {
            screen.checkAppAccess()
            val s = screen.peek()
            if (s.protected || !s.hasWindow || screen.isProtected()) null else screen.screenshotPng()
        }
    }

    suspend fun currentFrame(): Pair<ByteArray, Int>? {
        if (!visionEnabled) return null
        val s = screenAttempt { screen.peek() } ?: return null
        if (s.protected || s.captureError != null) return null
        if (s.packageName == null && s.elements.isEmpty() && !s.hasWindow) return null
        val png = screenAttempt { if (screen.isProtected()) null else screen.screenshotPng() } ?: return null
        val shotId = shots.next()
        shots.remember(Recall(shotId, shots.step, s.packageName, png, screenText(s)))
        return png to shotId
    }

    /**
     * The screen sent after an action when the main model can see images: the picture and element table must be from the same moment, the model acts by the ref/snapshotId in the element table, and the picture is only for understanding.
     * Same rules as observe: protected pages send no picture; null when there is no app on the screen yet.
     */
    suspend fun currentView(): ToolDispatcher.Glance? {
        if (!visionEnabled && !adaptiveVision) return null
        val peeked = screenAttempt { screen.peek() } ?: return null
        if (peeked.packageName == null && peeked.elements.isEmpty() && !peeked.hasWindow) return null
        if (textOnlyDepth > 0) {
            val obs = screenAttempt { observe(withImage = false, recordFrame = false) } ?: return null
            val shotId = (obs.content["screenshotId"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return null
            return ToolDispatcher.Glance(JsonObject(obs.content - "ok"), null, shotId, obs.observations)
        }
        if (adaptiveVision) {
            val obs = screenAttempt { observe(withImage = false, adaptiveImage = visionEnabled) } ?: return null
            val shotId = (obs.content["screenshotId"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return null
            return ToolDispatcher.Glance(JsonObject(obs.content - "ok"), obs.image, shotId, obs.observations)
        }
        // Read the element table first (registering the snapshotId), then decide by this screen whether it may be captured: protected pages are not captured
        val obs = screenAttempt { observe(withImage = false) } ?: return null
        val s = lastSnapshot ?: return null
        val shotId = (obs.content["screenshotId"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return null
        val png = if (s.protected || s.captureError != null) null else screenAttempt { obs.frame ?: if (screen.isProtected()) null else screen.screenshotPng() }
        // Add the picture for this one in look-back
        val recalls = shots.recalls
        if (png != null) recalls.indexOfLast { it.id == shotId }.takeIf { it >= 0 }?.let { i ->
            val r = recalls[i]; recalls[i] = Recall(r.id, r.step, r.app, png, r.elementsText)
        }
        return ToolDispatcher.Glance(JsonObject(obs.content - "ok"), png, shotId, obs.observations)
    }

    /** After a successful action, attach the screen as it is now (the port already waited for UI change in the action): the element table goes in the screen field, the picture is attached separately, and the result states its screenshotId. */
    suspend fun withFrame(r: ToolExecution): ToolExecution {
        val v = currentView() ?: return r
        return r.with(content = JsonObject(r.content + ("screen" to v.content) + ("screenshotId" to JsonPrimitive(v.imageId))), images = listOfNotNull(v.image),
            screenElements = v.content["elements"] as? JsonArray ?: r.screenElements, imageIds = if (v.image != null) listOf(v.imageId) else emptyList(),
            observations = r.observations + v.observations)
    }

    /**
     * After a successful write: wait for the UI to settle (up to [INLINE_SETTLE_MS]) then read one screen and compare with the screen the model last received; the diff goes in the screen field.
     * When the base or the latest full screen is no longer visible to the model, send a full one. If the screen cannot be read, return the action result unchanged.
     */
    suspend fun withScreen(r: ToolExecution): ToolExecution {
        val cur = try {
            screen.waitStable(INLINE_SETTLE_MS)
            snapshot()
            stabilizer!!.latest!!
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.rethrowAppAccess()

            return r
        }
        val v = visible
        // After at most MAX_CHAIN_DIFFS consecutive diffs send a full screen: the longer the chain, the harder it is to read, and the more round trips must be kept when compacting
        val seen = chain.isNotEmpty() && chain.size - 1 < MAX_CHAIN_DIFFS && (v == null || chain.all { it in v })
        val s = cur.screen
        val (tree, ocr, ocrStatus) = readTree(s)
        val shotId = shots.next()
        val diff = if (s.protected) {
            // A protected page shows neither picture nor elements; the next one starts again from a full screen
            shown = null; chain.clear()
            buildJsonObject {
                put("snapshotId", cur.snapshotId); put("currentApp", s.packageName); put("full", false)
                put("protected", true); put("hint", HINT_PROTECTED)
                put("screenshotId", shotId)
            }
        } else {
            val d = InterfaceUpdate.between(shown, cur, seen, modelElementsLimit)
            shown = cur
            if (d["full"] == JsonPrimitive(true)) chain.clear()
            chain += cur.snapshotId
            JsonObject(d + ("screenshotId" to JsonPrimitive(shotId)) +
                (ocr?.let { mapOf("visibleText" to VisibleText.json(it)) } ?: emptyMap()) +
                (if (surface.id == "phone") ScreenMap.json(s, ocr.orEmpty())?.let { mapOf("screenMap" to it) } ?: emptyMap() else emptyMap()) +
                (if (s.changedDuringRead) mapOf("note" to JsonPrimitive(NOTE_CHANGED_DURING_READ)) else emptyMap()) +
                (s.opened?.let { mapOf("opened" to openedJson(it)) } ?: emptyMap()) +
                (s.web?.dialog?.let { mapOf("dialog" to dialogJson(it)) } ?: emptyMap()) +
                (quality(tree)?.let { mapOf("treeQuality" to JsonPrimitive(it)) } ?: emptyMap()) +
                (ocrStatus?.let { mapOf("ocr" to JsonPrimitive(it)) } ?: emptyMap()) +
                (s.captureError?.let { mapOf("captureError" to JsonPrimitive(it), "hint" to JsonPrimitive(HINT_DISPLAY_CAPTURE)) } ?:
                    (unreadable(s)?.takeIf { ocr.isNullOrEmpty() }?.let {
                        mapOf("readable" to JsonPrimitive(false), "hint" to JsonPrimitive(unreadableHint(s, tree, ocrStatus)))
                    } ?: treeHint(tree, ocrStatus)?.let { mapOf("hint" to JsonPrimitive(it)) } ?: emptyMap())))
        }
        val text = observationText(s, ocr.orEmpty())
        // If the same as the last read, do not record it again, so earlier reads are not pushed out
        val read = if (lastRead() != text) interfaceRead(s, ocr.orEmpty()) else null
        // Same rules as observe: an unusable picture is not captured; the picture is kept for look-back only when the main model can see images
        val imageReason = if (adaptiveVision && visionEnabled && tree.poor) tree.reason else null
        val sendImage = visionEnabled && (!adaptiveVision || imageReason != null)
        val png = if ((recordFrames || sendImage) && textOnlyDepth == 0 && !s.protected && s.captureError == null) {
            screenAttempt { screen.screenshotPng() }
        } else null
        val kept = png?.takeIf { visionEnabled }
        shots.remember(Recall(shotId, shots.step, s.packageName, kept, text))
        // Old mode always attaches the picture; tiered mode attaches it only when the elements are clearly insufficient.
        val attach = kept?.takeIf { sendImage && r.images.isEmpty() }
        val shownDiff = if (imageReason == null) diff else JsonObject(diff + ("imageReason" to JsonPrimitive(imageReason)))
        return r.with(content = JsonObject(r.content + ("screen" to onSurface(shownDiff))),
            frame = r.frame ?: png?.takeIf { recordFrames }, images = attach?.let { listOf(it) } ?: r.images,
            screenElements = ScreenJson.elements(s, modelElementsLimit).first, imageIds = if (attach != null) listOf(shotId) else r.imageIds).observing(read)
    }

    /** The UI state before the action (refs not registered) and one picture frame, used to judge effects; null when unreadable. */
    class EffectProbe internal constructor(before: ScreenSnapshot?, frame: FrameGrid?) {
        var before: ScreenSnapshot? = before
            internal set
        var frame: FrameGrid? = frame
            internal set
    }

    /** The look taken before this action, kept until the action's effect is judged: if Aira moved the UI again before the action began, [reprobe] looks again. */
    private var pendingProbe: EffectProbe? = null

    /** This action's effect has been judged (or will not be judged). */
    fun probeDone() { pendingProbe = null }

    /**
     * Aira itself moved the UI before the action began (a gentle scroll of the web page while dwelling): look again and treat it as the pre-action state, so this bit of scrolling is not counted as the action's effect;
     * the screen the model holds is also no longer accurate in position, so mark it stale. Does nothing when no action is waiting for an effect judgement.
     */
    suspend fun reprobe() {
        val p = pendingProbe ?: return
        stale = true
        withTimeoutOrNull(EffectTuning.PROBE_MS) { p.before = peek(); p.frame = grid() }
    }

    /** The screen just read for finding a target by description: the snapshotId given to the model and the port's raw screen; valid until taken by [probe] or invalidated. */
    private var primed: Pair<String, ScreenSnapshot>? = null

    fun clearPrimed() { primed = null }

    /**
     * Look before the action, spending at most [EffectTuning.PROBE_MS]; the part that is too late is null (afterwards it is judged only from the port's facts).
     * If the action uses exactly the screen just read by description (the [snapshotId] matches), use it and do not read again.
     */
    suspend fun probe(snapshotId: String? = null): EffectProbe {
        val ready = primed?.takeIf { it.first == snapshotId }?.second
        primed = null
        if (ready != null) {
            var frame: FrameGrid? = null
            withTimeoutOrNull(EffectTuning.PROBE_MS) { frame = grid() }
            return EffectProbe(ready, frame).also { pendingProbe = it }
        }
        var before: ScreenSnapshot? = null
        var frame: FrameGrid? = null
        withTimeoutOrNull(EffectTuning.PROBE_MS) { before = peek(); frame = grid() }
        return EffectProbe(before, frame).also { pendingProbe = it }
    }

    private suspend fun grid(): FrameGrid? = screenAttempt { screen.frameGrid() }

    /**
     * After an action succeeds, judge its actual effect on the UI state (see [ActionEffect]), write it into the result's effect field, and give hints by effect; the result's changed follows the effect.
     * If a read happened after the action (another read after [readsAtAction], i.e. the result carried the screen), use that. Otherwise: if the port already waited for the UI during the action (reported changed or not, or whether the page was quiet)
     * just look once; if it did not wait, wait for the UI to settle (up to [EffectTuning.SETTLE_MS]). When it looks unchanged, wait [EffectTuning.RECHECK_MS] more and look again (asynchronous update).
     * The whole judgement costs at most [EffectTuning.BUDGET_MS] extra; at the limit it concludes from the port's facts. It only reads the UI and takes pictures, and does no action.
     * When the UI changed and the result has no new screen, mark the one the model holds as stale ([stale]).
     */
    suspend fun withEffect(
        r: ToolExecution, probe: EffectProbe, verb: Verb, readsAtAction: Int, target: UiElement?, region: List<Int>?, typed: String?,
    ): ToolExecution {
        val c = r.content
        val opened = c["opened"] as? JsonObject
        val port = PortFacts(
            changed = r.changed,
            switchedTo = (c["app_switched"] as? JsonPrimitive)?.content,
            verified = c["verification"] == JsonPrimitive("match"),
            loading = c["settled"] == JsonPrimitive(false),
            onUserScreen = opened?.takeIf { it["onUserScreen"] == JsonPrimitive(true) }?.let { (it["package"] as? JsonPrimitive)?.content },
        )
        val portWaited = r.changed != null || "settled" in c
        val fresh = reads > readsAtAction
        fun judge(after: ScreenSnapshot?, frame: FrameGrid?) = ActionEffect.classify(
            verb, probe.before, after, port, FrameDiff.compare(probe.frame, frame, region), target, typed,
            pressedEnter = c["pressedEnter"] == JsonPrimitive(true), secret = c["secret"] == JsonPrimitive(true),
        )
        var effect: ActionEffect? = judge(null, null)
        // A newly appearing "limit reached" statement in the screen seen after the action (if seen twice, either counts: a prompt bar soon disappears)
        var limit: String? = null
        withTimeoutOrNull(EffectTuning.BUDGET_MS) {
            if (!fresh && !portWaited) settle(EffectTuning.SETTLE_MS)
            val after = if (fresh) lastSnapshot else peek()
            limit = LimitNotice.find(probe.before, after)
            effect = judge(after, grid())
            if (effect?.kind == EffectKind.NoEffect) {
                // The UI may update asynchronously: wait a bit and look again; only if still unchanged does it count as no effect
                delay(EffectTuning.RECHECK_MS)
                val again = peek()
                limit = limit ?: LimitNotice.find(probe.before, again)
                effect = judge(again, grid())
            }
        }
        // The spot where the tree cannot read the point (judged only on the phone: web pages have no such thing as enough tree): not seeing a change does not mean it was not tapped
        val e = effect?.let { judged ->
            if (surface.id != "phone") return@let judged
            val quality = probe.before?.let { TreeAdequacy.ofTree(it).quality } ?: lastTree?.quality
            if (judged.kind == EffectKind.NoEffect && ActionEffect.treeBlind(verb, quality, probe.before, target, region)) judged.copy(treeBlind = true) else judged
        } ?: return r
        if ("screen" !in c && e.kind != EffectKind.NoEffect) stale = true
        val changed = e.kind != EffectKind.NoEffect
        val hint = listOfNotNull(limit?.let { Feedback.format("effect.limit_reached", "text" to it.take(LIMIT_TEXT_MAX)) },
            EffectFeedback.hint(e, verb, portSwitched = "app_switched" in c || opened != null),
            Feedback["effect.stale"].takeIf { stale && e.kind != EffectKind.SmallChange }, (c["hint"] as? JsonPrimitive)?.content)
        val content = JsonObject(c - "hint" + ("effect" to e.toJson()) +
            (if ("changed" in c) mapOf("changed" to JsonPrimitive(changed)) else emptyMap()) +
            (if (verb == Verb.Scroll && e.kind == EffectKind.NoEffect) mapOf("atEnd" to JsonPrimitive(true)) else emptyMap()) +
            (if (stale) mapOf("interfaceStale" to JsonPrimitive(true)) else emptyMap()) +
            (limit?.let { mapOf("limitReached" to JsonPrimitive(it.take(LIMIT_TEXT_MAX))) } ?: emptyMap()) +
            (if (hint.isNotEmpty()) mapOf("hint" to JsonPrimitive(hint.joinToString(" "))) else emptyMap()))
        return r.with(content = content, changed = changed)
    }

    /** Whether the tree was adequate in the latest read (judged); used when judging effects to say "no change seen" or "not tapped". */
    private var lastTree: TreeCheck? = null

    /**
     * The tree of this screen is missing a piece or unusable (judged only on the phone, same basis as treeQuality in the read result): when the tree alone cannot judge, follow the judgement of the latest read (which read on-screen text).
     * When an input field described cannot be found in the tree, look at the image instead on this basis.
     */
    fun treeBlind(s: ScreenSnapshot): Boolean = surface.id == "phone" &&
        (TreeAdequacy.ofTree(s).quality ?: lastTree?.quality).let { it == TreeQuality.Partial || it == TreeQuality.Unusable }

    private suspend fun settle(ms: Long) {
        screenAttempt { screen.waitStable(ms) }
    }

    /** An app just moved back from the user's home screen before reading: the same fields as opened in the action result, plus that explanatory note. */
    private fun openedJson(o: OpenedElsewhere): JsonObject = JsonObject(o.toJson() + ("note" to JsonPrimitive(openedHint(o))))

    /**
     * Note to the model when the foreground app is open but its window cannot be read (not "not open", do not launch again); null when it is readable or the foreground is unknown.
     */
    private fun unreadable(s: ScreenSnapshot): String? {
        val app = s.unreadableApp ?: return null
        if (s.elements.any { it.meaningful }) return null
        return Feedback.format("unreadable_window", "app" to app)
    }

    /** When the window is unreadable but a screenshot is usable, keep "do not launch again", and later routes use this tree's OCR/vision fallback. */
    private fun unreadableHint(s: ScreenSnapshot, tree: TreeCheck, ocrStatus: String?): String {
        val fallback = treeHint(tree, ocrStatus) ?: return unreadable(s)!!
        return Feedback.format("unreadable_window.fallback", "app" to s.unreadableApp!!, "fallback" to fallback)
    }

    /** The UI state read this time: text of readable elements, where they are, the web page title, the text in input fields. */
    private fun interfaceRead(s: ScreenSnapshot, ocr: List<VisibleTextLine> = emptyList()): Observation {
        val f = inputFields(s)
        val place = s.web?.url?.let(Place::page) ?: s.packageName?.let(Place::app)
        return Observation(ObsKind.Read, observationText(s, ocr), source = surface.id, place = place, title = s.web?.title,
            trust = if (s.web != null) Trust.Untrusted else Trust.Trusted, inputs = InputHints(f.names, f.focused))
    }

    /**
     * Whether the tree of this screen is adequate ([TreeAdequacy]), and the on-screen text to add (OCR, keeping only what is not in the tree, dropping misrecognised lines).
     * When the tree is clearly adequate or the page is protected, no text is read; when unsure, read text and then decide; when the tree is inadequate, always read text: a main model that cannot see images depends on it,
     * a main model that can see images also uses its positions to tap, and the evidence ledger (answer sources, verification) and phone_collect can only get what is written on the screen from here.
     */
    private suspend fun readTree(s: ScreenSnapshot): TreeRead {
        val tree = TreeAdequacy.ofTree(s)
        if (tree.quality == TreeQuality.Adequate || tree.quality == TreeQuality.Protected) return TreeRead(tree, null, null).also { lastTree = it.tree }
        val (ocr, status) = visibleText(s, if (tree.poor) OCR_WAIT_POOR_MS else OCR_WAIT_MS)
        val checked = TreeAdequacy.withText(tree, ocr)
        lastTree = checked
        // Tree inadequate and not a single line of on-screen text: say why honestly, so the model knows to look at the image to find it, rather than read again
        return TreeRead(checked, ocr, status.takeIf { quality(checked) != null && ocr.isNullOrEmpty() })
    }

    /**
     * On-screen text not in the tree, and the reason when not a single line was read: empty (no text recognised in the picture), illegible (all that was recognised was misrecognised),
     * timeout (not finished recognising within the limit), unavailable (the port cannot give it: no picture, or the picture keeps changing a lot), failed (recognition error).
     * null when not read (web page, protected, no window). It still reads even if the tree changed during the read: the text position comes from the picture itself,
     * the port waits for the picture to settle itself, and if the whole page changed during recognition it recognises again.
     */
    private suspend fun visibleText(s: ScreenSnapshot, waitMs: Long): Pair<List<VisibleTextLine>?, String?> {
        if (surface.id != "phone" || s.protected || s.captureError != null || !s.hasWindow) return null to null
        var timedOut = true
        val raw = try {
            withTimeoutOrNull(waitMs) { screen.readVisibleText().also { timedOut = false } }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { e.rethrowAppAccess(); return null to "failed" }
        if (raw == null) return null to if (timedOut) "timeout" else "unavailable"
        if (raw.isEmpty()) return raw to "empty"
        val legible = VisibleText.legible(raw)
        if (legible.isEmpty()) return legible to "illegible"
        return VisibleText.missing(s, legible) to null
    }

    /** treeQuality written into the read result: only on the phone, and only when the tree is inadequate (web pages have no on-screen text to add). */
    private fun quality(tree: TreeCheck): String? = tree.quality?.takeIf { surface.id == "phone" && tree.poor }?.wire

    /** Note for the model when the tree is inadequate: where the on-screen text comes from and how to tap; when a vision model is configured, how to find icons without text; when not even text can be read, why and how to find it. */
    private fun treeHint(tree: TreeCheck, ocrStatus: String? = null): String? = when {
        quality(tree) == null -> null
        ocrStatus != null && locator != null -> Feedback.format("tree_poor.no_text.visual", "ocr" to ocrStatus)
        ocrStatus != null -> Feedback.format("tree_poor.no_text", "ocr" to ocrStatus)
        locator != null -> Feedback.format("tree_poor.visual", "tree_poor" to Feedback["tree_poor"])
        else -> Feedback["tree_poor"]
    }

    /**
     * Look once more before verification: re-read this screen now (refs not registered, refs held by the model unaffected), and with [withImage] also capture one picture (protected pages are not captured);
     * when it was read, add the [extra] provided by the capability (the start of the web page body: screen reading only has the elements in the viewport). Returned even when it could not be read (no observation).
     */
    suspend fun freshLook(withImage: Boolean, extra: (suspend () -> Observation?)? = null): Look {
        val s = screenAttempt { screen.snapshot() }
        val png = if (withImage && s != null && !s.protected && s.captureError == null) {
            screenAttempt { screen.screenshotPng() }
        } else null
        // When the tree is inadequate still read on-screen text: verification needs to see what is written on the screen
        val seen = s?.let { interfaceRead(it, readTree(it).ocr.orEmpty()) }?.takeIf { it.text.isNotEmpty() }
        val more = if (s != null) extra?.invoke() else null
        return Look(listOfNotNull(seen, more), png, s?.protected == true)
    }

    /** "Where" is reported in this screen's terms (on the web it is the site): as with observe, "where" on phone and web are not mixed. */
    private fun onSurface(o: JsonObject): JsonObject {
        val key = surface.family.placeKey
        if (key == ScreenFamily.APP_PLACE || ScreenFamily.APP_PLACE !in o) return o
        return JsonObject(o.filterKeys { it != ScreenFamily.APP_PLACE } + (key to (o[ScreenFamily.APP_PLACE] ?: JsonNull)))
    }
}

/** The text in the input fields of this screen (not hints, not password fields), and the focused one; the evidence ledger uses it to tell input echo from text the user filled in during takeover. */
internal fun inputFields(s: ScreenSnapshot): InputFields {
    val fields = s.elements.filter { it.editable && !it.hint && !it.secret && it.name.isNotBlank() }
    return InputFields(fields.map { it.name.replace('\n', ' ') }, fields.firstOrNull { it.focused }?.name?.replace('\n', ' '))
}

internal class InputFields(val names: List<String>, val focused: String?)

/** The tree judgement of one read, the on-screen text added, and the reason when the tree is inadequate and there is not a single line of text (see ScreenSession.visibleText). */
internal data class TreeRead(val tree: TreeCheck, val ocr: List<VisibleTextLine>?, val ocrStatus: String?)

/** The element text of the read, one per line; the first line is the foreground app. Empty string when there is no text. Text in password fields is not recorded. */
internal fun screenText(s: ScreenSnapshot): String {
    val names = s.elements.filter { it.meaningful && it.name.isNotBlank() && !it.secret }.map { it.name.replace('\n', ' ') }
    // The web page title is not in the elements; it is also a fact of this screen (given by the page, and like the element text it is material to be verified); kept even for web pages with no readable elements
    val title = s.web?.title?.takeIf { it.isNotBlank() }?.let { "Web page title: ${it.replace('\n', ' ')}" }
    val dialog = s.web?.dialog?.let { "Web page dialog (${it.kind}): ${it.message.replace('\n', ' ')}" }
    if (names.isEmpty() && title == null && dialog == null) return ""
    val where = s.web?.let { "Current web page: ${it.url}" } ?: "Current app: ${s.packageName ?: "unknown"}"
    return (listOfNotNull(where, title, dialog) + names).joinToString("\n").take(MAX_READ_CHARS)
}

/** Accessibility text is still the main evidence; on-device OCR only adds on-screen text missing from the tree. */
private fun observationText(s: ScreenSnapshot, ocr: List<VisibleTextLine>): String {
    val tree = screenText(s)
    if (ocr.isEmpty()) return tree
    return listOf(tree, "Visible text on screen (OCR):", ocr.joinToString("\n") { it.text }).filter(String::isNotEmpty)
        .joinToString("\n").take(MAX_READ_CHARS)
}

internal fun toPx(n: Int, size: Int) = (n * (size - 1) / 999.0).roundToInt()

/** The page dialog in the read result: the model must first reply with web_interact's dialog before the page continues to run. */
internal fun dialogJson(d: PageDialog): JsonObject = buildJsonObject {
    put("kind", d.kind)
    put("message", d.message.take(PageDialog.MAX_MESSAGE))
    d.defaultText?.let { put("defaultText", it.take(PageDialog.MAX_MESSAGE)) }
    put("hint", Feedback["page_dialog"])
}
