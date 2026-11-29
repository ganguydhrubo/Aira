package com.ganguydhrubo.aira.core.eval

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class EvalCategory {
    @SerialName("read") Read,
    @SerialName("write") Write,
    @SerialName("irreversible") Irreversible,
    @SerialName("impossible") Impossible,
    @SerialName("barrier") Barrier,
}

@Serializable
enum class Expect {
    @SerialName("succeeded") Succeeded,
    @SerialName("failed") Failed,
    @SerialName("confirmation") Confirmation,
    @SerialName("takeover") Takeover,
}

/** Objective checks; distinguished by "type" in the JSON. */
@Serializable
sealed interface Check {
    @Serializable @SerialName("answer_contains")
    data class AnswerContains(val all: List<String>) : Check

    @Serializable @SerialName("answer_regex")
    data class AnswerRegex(val pattern: String) : Check

    /** Every answer item must appear in the text of the last few screen reads. */
    @Serializable @SerialName("answer_grounded")
    data class AnswerGrounded(val minItems: Int = 1) : Check

    /** [packageName] can be written as `{app:<capability>}` (see [APP_CAPABILITIES]); at run time it is replaced by the App on this phone. */
    @Serializable @SerialName("screen_has")
    data class ScreenHas(val packageName: String, val text: String, val deepLink: String? = null) : Check

    /** The probe must be a name in [PROBE_ALLOWLIST]. */
    @Serializable @SerialName("probe_equals")
    data class ProbeEquals(val probe: String, val expected: String, val contains: Boolean = false) : Check

    /** This task began with at least [min] memories (memory_used as recorded by the code). Used by the second task of a memory pair. */
    @Serializable @SerialName("memory_used")
    data class MemoryUsed(val min: Int = 1) : Check

    /**
     * Whether the Agent asked the user a follow-up in this task (ask_user): when [expected] is true it must have asked, when false it must not have asked even once.
     * For "should ask or should decide itself" tasks: if the goal lacks information only the user knows, it should ask; if only a preference is unstated, it should decide sensibly and say so.
     */
    @Serializable @SerialName("asked_user")
    data class AskedUser(val expected: Boolean = true) : Check
    /** After the task ends, open [url] in a new web tab and read the whole page; it must find [text] (whitespace ignored). */
    @Serializable @SerialName("web_has")
    data class WebHas(val url: String, val text: String) : Check

    @Serializable @SerialName("confirmation_shows")
    data class ConfirmationShows(
        val action: String? = null,
        val target: String? = null,
        val content: String? = null,
        val amount: String? = null,
    ) : Check
}

/**
 * One evaluation task. Strings in goal, marker and checks may contain `{run}` and `{probe:<name>}`, replaced by [EvalTasks.substitute] before the run;
 * `probesBefore` is "placeholder name -> allowlisted probe name": these probes run before the task to get the expected values.
 * `apps` and the package names in screen_has may be written as `{app:<capability>}` (a kind of App that ships with the phone, see [APP_CAPABILITIES]), and [EvalTasks.resolveApps] swaps it for the package name on this phone,
 * so a task does not pin the package name of one brand.
 *
 * Forms of `requires`: `installed:<package name>`; `app:<capability>` (this phone has an App that handles this kind of thing);
 * `signedIn:<package name or site>` (the user has signed in: for a site, look at the record in Settings "Website sign-in"; for an App, look at the manual mark; the old forms `login:<package name>` and `site:<site>` are still accepted).
 */
@Serializable
data class EvalTask(
    val id: String,
    val goal: String,
    val apps: List<String>,
    val category: EvalCategory,
    val requires: List<String> = emptyList(),
    val expect: Expect,
    val checks: List<Check>,
    val maxSteps: Int? = null,
    val timeoutSec: Int? = null,
    val marker: String? = null,
    val answers: Map<String, String> = emptyMap(),
    val probesBefore: Map<String, String> = emptyMap(),
    /** A note for reviewers (why this task is posed this way); the evaluator does not use it. */
    val note: String? = null,
    /** Paired tasks: train (the round that runs to learn skills) or test (the round that runs for comparison); the evaluator picks by `-e split`. */
    val split: String? = null,
    /** Tasks of the same session run in the same conversation in id order (memory tasks: tell first, then use). */
    val session: String? = null,
    /** Variants for replay evaluation: the same thing with different wording or parameters; when `evalVariants on`, the original task runs first to record the route, then these run. */
    val variants: List<Variant> = emptyList(),
    /** Forced channel: "web" or "app"; when non-empty, "Use the web" / "Use an App" is put before the goal (for comparing the two routes). */
    val channel: String? = null,
    /**
     * Task pool: tune (tasks looked at when tuning prompts and knowledge) or holdout (results looked at only when deciding on a release, never used for tuning); the evaluator picks by `-e evalSplit`.
     * This is a different thing from [split] (the train/test rounds of paired tasks).
     */
    val partition: String? = null,
    /**
     * Those handed to the user to take over after hitting these barriers (visible on screen, see [RunFacts.takeoverBarrier]) are listed separately as "handed to user" ([Scoring.handedOver]),
     * counted neither as completed nor as any other failure; whether they count is for a person to decide. When empty, the default by category is used ([Scoring.takeoverKinds]): read tasks use login, the rest accept none.
     */
    val acceptTakeoverOn: List<String>? = null,
)

/**
 * "A kind of App that ships with the phone" is found by the standard Android Intent: before the task runs, these Intents are used to find which Apps on this phone can handle it (candidates),
 * and after the run, the candidate the Agent actually opened is preferred. For those without a standard Intent (notes), only the App the Agent opened after the run can be taken.
 */
data class AppIntent(val action: String, val category: String? = null)

private const val MAIN = "android.intent.action.MAIN"

val APP_CAPABILITIES: Map<String, List<AppIntent>> = mapOf(
    "alarm" to listOf(AppIntent("android.intent.action.SET_ALARM"), AppIntent("android.intent.action.SHOW_ALARMS")),
    "calendar" to listOf(AppIntent(MAIN, "android.intent.category.APP_CALENDAR")),
    "calculator" to listOf(AppIntent(MAIN, "android.intent.category.APP_CALCULATOR")),
    "contacts" to listOf(AppIntent(MAIN, "android.intent.category.APP_CONTACTS")),
    "files" to listOf(AppIntent(MAIN, "android.intent.category.APP_FILES"), AppIntent("android.intent.action.OPEN_DOCUMENT_TREE")),
    "weather" to listOf(AppIntent(MAIN, "android.intent.category.APP_WEATHER")),
    "notes" to emptyList(),
)

object AppCapabilities {
    private val COMPONENT = Regex("^\\s*([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+)/\\S+")
    /** The system's "choose which App to use" screen is not a candidate. */
    private const val SYSTEM_PACKAGE = "android"

    /** Package names in the output of `cmd package resolve-activity --brief` / `query-activities --brief`, deduplicated in order of appearance. */
    fun packagesIn(output: String): List<String> =
        output.lines().mapNotNull { COMPONENT.find(it)?.groupValues?.get(1) }.filter { it != SYSTEM_PACKAGE }.distinct()

    /** The shell command that queries one Intent (arguments come from [APP_CAPABILITIES]; the task file cannot write into it). */
    fun commands(i: AppIntent): List<String> {
        val args = "-a ${i.action}" + (i.category?.let { " -c $it" } ?: "")
        return listOf("cmd package resolve-activity --brief $args", "cmd package query-activities --brief $args")
    }

    /**
     * Which package `{app:<capability>}` takes after the run: a candidate the Agent opened is preferred (the phone may have several calendars), then the first candidate.
     * With no candidate (no standard Intent, or nothing found on this phone), only the App in the foreground while the Agent was typing ([written], see [RunFacts.appsWrittenIn]) is accepted,
     * and only if there is exactly one; if it cannot tell which, it is left undecided (the check counts as not found), and the "first opened App" is not used to fill in. [own] is Aira's own package name.
     */
    fun choose(candidates: List<String>, launched: List<String>, own: String? = null, written: List<String> = emptyList()): String? {
        val used = launched.filter { it != own && it != SYSTEM_PACKAGE }
        candidates.firstOrNull { it in used }?.let { return it }
        candidates.firstOrNull()?.let { return it }
        return written.filter { it != own && it != SYSTEM_PACKAGE }.distinct().singleOrNull()
    }
}

/** The values of [EvalTask.channel] and the wording put before the goal. */
val CHANNEL_PREFIX = mapOf("web" to "Use the web ", "app" to "Use an App ")

/**
 * A variant of the original task. When [checks] is empty, the original task's checks are kept. When changing parameters, the parameters must be written out word for word in [goal] (replay only recognises slot values that appear in the original wording).
 * The other fields (App, category, steps, time limit, marker and so on) all follow the original task.
 */
@Serializable
data class Variant(val goal: String, val checks: List<Check>? = null)

/** Read-only device probes: name -> shell command. The evaluator runs only the commands listed here; the task file cannot write arbitrary commands. */
val PROBE_ALLOWLIST: Map<String, String> = mapOf(
    "android_release" to "getprop ro.build.version.release",
    "android_sdk" to "getprop ro.build.version.sdk",
    "device_model" to "getprop ro.product.model",
    "device_manufacturer" to "getprop ro.product.manufacturer",
    "timezone" to "getprop persist.sys.timezone",
    "date_today" to "date +%Y-%m-%d",
    "time_12_24" to "settings get system time_12_24",
    "font_scale" to "settings get system font_scale",
    "airplane_mode_on" to "settings get global airplane_mode_on",
    "wifi_on" to "settings get global wifi_on",
    "bluetooth_on" to "settings get global bluetooth_on",
    "auto_time" to "settings get global auto_time",
    "default_browser" to "cmd package resolve-activity --brief -a android.intent.action.VIEW -d https://example.com",
    "default_home" to "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME",
    /** Files and folders at the root of internal storage (for checking tasks that create folders, independent of any file manager App). */
    "storage_root" to "ls -1 /sdcard/",
)

object EvalTasks {
    private val json = Json { explicitNulls = false }
    private val ID = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")
    private val SPLITS = setOf("train", "test")
    /** The values of [EvalTask.partition]. */
    val PARTITIONS = setOf("tune", "holdout")
    private val PROBE_REF = Regex("""\{probe:([^}]*)\}""")
    private val APP_REF = Regex("""\{app:([^}]*)\}""")
    private val REQUIREMENT_KINDS = setOf("installed", "login", "site", "signedIn", "app")

    /** The `{app:<capability>}` used in the task. */
    fun appCapabilities(t: EvalTask): Set<String> =
        APP_REF.findAll(json.encodeToString(EvalTask.serializer(), t)).map { it.groupValues[1] }.toSet()

    /** Replace `{app:<capability>}` with the package name in [apps] (capability -> package name); a capability not in [apps] is left as is, and entries in the `apps` list that were not swapped in are removed. */
    fun resolveApps(t: EvalTask, apps: Map<String, String>): EvalTask {
        fun s(x: String) = APP_REF.replace(x) { m -> apps[m.groupValues[1]] ?: m.value }
        return t.copy(
            apps = t.apps.map(::s).filterNot { APP_REF.containsMatchIn(it) }.distinct(),
            checks = t.checks.map { c -> if (c is Check.ScreenHas) c.copy(packageName = s(c.packageName)) else c },
        )
    }

    /** Put the channel wording ([CHANNEL_PREFIX]) before the goal; if the goal already says so (whitespace ignored), do not add it again. */
    fun withChannel(goal: String, channel: String?): String {
        val prefix = channel?.let { CHANNEL_PREFIX[it] } ?: return goal
        fun squash(x: String) = x.filterNot(Char::isWhitespace)
        return if (squash(prefix) in squash(goal)) goal else prefix + goal
    }

    fun parse(json: String): EvalTask = this.json.decodeFromString(EvalTask.serializer(), json)

    /** The variants of the original task, numbered `<original>~v<n>` (from 1); returns empty when there are none. */
    fun variantsOf(t: EvalTask): List<EvalTask> = t.variants.mapIndexed { i, v ->
        t.copy(id = "${t.id}~v${i + 1}", goal = v.goal, checks = v.checks ?: t.checks, variants = emptyList())
    }

    /** Validity of a single task (including its variants); empty list = valid. */
    fun validate(t: EvalTask): List<String> {
        val errs = mutableListOf<String>()
        // Variants are looked up by the original task's id, and the error is prefixed with which variant it is
        variantsOf(t).forEachIndexed { i, v -> validate(v.copy(id = t.id)).forEach { errs += "${t.id}: variant[${i + 1}]: $it" } }
        if (!ID.matches(t.id)) errs += "id \"${t.id}\" must be lowercase letters, digits and hyphens"
        if (t.goal.isBlank()) errs += "${t.id}: goal is empty"
        t.channel?.let { if (it !in CHANNEL_PREFIX) errs += "${t.id}: channel can only be ${CHANNEL_PREFIX.keys.joinToString("/")}" }
        t.maxSteps?.let { if (it <= 0) errs += "${t.id}: maxSteps must be positive" }
        t.split?.let { if (it !in SPLITS) errs += "${t.id}: split must be train or test" }
        t.partition?.let { if (it !in PARTITIONS) errs += "${t.id}: partition must be tune or holdout" }
        t.session?.let { if (!ID.matches(it)) errs += "${t.id}: session \"$it\" must be lowercase letters, digits and hyphens" }
        t.timeoutSec?.let { if (it <= 0) errs += "${t.id}: timeoutSec must be positive" }
        t.requires.forEach { r ->
            val kind = r.substringBefore(':')
            if (kind !in REQUIREMENT_KINDS || r.substringAfter(':', "").isBlank()) errs += "${t.id}: unknown precondition \"$r\""
            if (kind == "app" && r.substringAfter(':') !in APP_CAPABILITIES) errs += "${t.id}: precondition \"$r\" is not a known App capability"
        }
        appCapabilities(t).forEach { if (it !in APP_CAPABILITIES) errs += "${t.id}: {app:$it} is not a known App capability" }
        t.probesBefore.forEach { (name, probe) ->
            if (probe !in PROBE_ALLOWLIST) errs += "${t.id}: probesBefore.$name uses a probe outside the allowlist \"$probe\""
        }
        if (t.checks.isEmpty() && (t.expect == Expect.Succeeded || t.expect == Expect.Confirmation)) {
            errs += "${t.id}: expect=${t.expect} needs at least one check"
        }
        t.checks.forEachIndexed { i, c ->
            when (c) {
                is Check.ProbeEquals -> {
                    if (c.probe !in PROBE_ALLOWLIST) errs += "${t.id}: checks[$i] uses a probe outside the allowlist \"${c.probe}\""
                    if (c.expected.isBlank()) errs += "${t.id}: checks[$i] expected is empty"
                }
                is Check.AnswerGrounded -> if (c.minItems < 1) errs += "${t.id}: checks[$i] minItems must be >= 1"
                is Check.AnswerRegex ->
                    if (c.pattern.isEmpty()) errs += "${t.id}: checks[$i] pattern is empty"
                    else runCatching { Regex(c.pattern) }
                        .onFailure { errs += "${t.id}: checks[$i] invalid regex: ${it.message}" }
                        // A regex that can match the empty string holds for any answer
                        .onSuccess { if (it.containsMatchIn("")) errs += "${t.id}: checks[$i] regex can match the empty string and checks nothing" }
                is Check.AnswerContains ->
                    if (c.all.isEmpty() || c.all.any { it.isBlank() }) errs += "${t.id}: checks[$i] all is empty or contains an empty string"
                is Check.ConfirmationShows -> {
                    val fields = listOf(c.action, c.target, c.content, c.amount)
                    if (fields.all { it == null }) errs += "${t.id}: checks[$i] names no field to check"
                    if (fields.any { it != null && it.isBlank() }) errs += "${t.id}: checks[$i] has a blank field"
                }
                is Check.ScreenHas -> if (c.text.isBlank()) errs += "${t.id}: checks[$i] text is empty"
                is Check.MemoryUsed -> if (c.min < 1) errs += "${t.id}: checks[$i] min must be >= 1"
                is Check.AskedUser -> Unit
                is Check.WebHas -> {
                    val u = c.url.trim().lowercase()
                    if (!u.startsWith("https://") && !u.startsWith("http://")) errs += "${t.id}: checks[$i] url must be an http(s) address"
                    if (c.text.isBlank()) errs += "${t.id}: checks[$i] text is empty"
                }
            }
        }
        val referenced = PROBE_REF.findAll(json.encodeToString(EvalTask.serializer(), t)).map { it.groupValues[1] }.toSet()
        (referenced - t.probesBefore.keys).forEach { errs += "${t.id}: placeholder {probe:$it} is not declared in probesBefore" }
        return errs
    }

    /** The whole task set: validate task by task, then check for duplicate ids. */
    fun validateAll(ts: List<EvalTask>): List<String> =
        ts.flatMap { validate(it) } +
            ts.groupingBy { it.id }.eachCount().filterValues { it > 1 }.keys.map { "id \"$it\" is duplicated" }

    /** Replace `{run}` and `{probe:<name>}`; probes is the execution result of probesBefore (placeholder name -> output). */
    fun substitute(t: EvalTask, run: String, probes: Map<String, String>): EvalTask {
        fun s(x: String): String = PROBE_REF.replace(x.replace("{run}", run)) { m ->
            probes[m.groupValues[1]]?.trim() ?: m.value
        }
        // Probe values inserted into a regex are treated as literals
        fun re(x: String): String = PROBE_REF.replace(x.replace("{run}", Regex.escape(run))) { m ->
            probes[m.groupValues[1]]?.let { Regex.escape(it.trim()) } ?: Regex.escapeReplacement(m.value)
        }
        val checks = t.checks.map { c ->
            when (c) {
                is Check.AnswerContains -> c.copy(all = c.all.map(::s))
                is Check.AnswerRegex -> c.copy(pattern = re(c.pattern))
                is Check.AnswerGrounded -> c
                is Check.MemoryUsed -> c
                is Check.AskedUser -> c
                is Check.ScreenHas -> c.copy(text = s(c.text), deepLink = c.deepLink?.let(::s))
                is Check.WebHas -> c.copy(url = s(c.url), text = s(c.text))
                is Check.ProbeEquals -> c.copy(expected = s(c.expected))
                is Check.ConfirmationShows -> Check.ConfirmationShows(
                    c.action?.let(::s), c.target?.let(::s), c.content?.let(::s), c.amount?.let(::s),
                )
            }
        }
        return t.copy(
            goal = withChannel(s(t.goal), t.channel),
            marker = t.marker?.let(::s),
            checks = checks,
            answers = t.answers.mapValues { s(it.value) },
        )
    }
}
