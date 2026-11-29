package com.ganguydhrubo.aira.core.cap.phone

/**
 * When a system command does what a dedicated tool does (tap, swipe, type, key press, open an app), the result reminds it to switch back to that tool: dedicated tools work on Aira's display
 * and verify the effect afterwards, while input sent by shell is not verified. The first time it only reminds and still runs; after this task has reminded, commands doing these kinds of things are not run,
 * and only that reminder is returned ([refuses]). Sharing text through shell is never run, pointing to the text-sharing tool. Commands that check status or read settings are not affected.
 *
 * Typing ([Purpose.Type]) is an exception: for hidden input fields in self-drawn UIs such as Flutter/WebView, accessibility node actions cannot write into them, and only shell `input text`
 * can; typing itself is also the safest and can be read back and checked, so it is allowed to run many times and is not refused because of [steered] (#371).
 */
internal object CommandSteer {
    enum class Purpose(val feedbackKey: String) {
        Gesture("system_command.use_tap"), Type("system_command.use_type"), Key("system_command.use_key"), Launch("system_command.use_launch"),
        Share("system_command.use_share"),
    }

    /** The command of [purpose] is not run this time: sharing is never run; the rest are not run once this task has already reminded ([steered]) - typing ([Type]) is the exception, allowed many times. */
    fun refuses(purpose: Purpose?, steered: Boolean): Boolean =
        purpose == Purpose.Share || (purpose != null && purpose != Purpose.Type && steered)

    /** The sub-command of each `input ...` segment in the command (preceded optionally by an input source and a -d display id). */
    private val INPUT = Regex("""(?:^|[;&|(\s])input\s+(?:(?:touchscreen|touchpad|keyboard|mouse|stylus|trackball|dpad|gamepad|joystick|rotaryencoder|touchnavigation)\s+)?(?:-d\s+\S+\s+)?([a-z]+)""")
    private val LAUNCH = Regex("""(?:^|[;&|(\s])(?:am\s+(?:start|start-activity)\b|cmd\s+activity\s+start(?:-activity)?\b|monkey\s+(?:.*\s)?-p\s)""")
    private val GESTURES = setOf("tap", "swipe", "draganddrop", "motionevent", "press", "roll")
    /** The launch is a share: the action written in full (android.intent.action.SEND) or only -a SEND. */
    private val SHARE = Regex("""(?:android\.intent\.action\.SEND|-a\s+["']?SEND)(?![A-Za-z_])""")
    /** What is shared is a file (carrying STREAM): the text-sharing tool cannot do it, so it counts as an ordinary launch. */
    private const val STREAM = "android.intent.extra.STREAM"

    /**
     * Which kind of dedicated tool the command imitates; null if none. When typing and tapping are in the same command it counts as typing (what is to be said is what typing should use);
     * sharing text comes first: it is never run.
     */
    fun purpose(command: String): Purpose? {
        val subs = INPUT.findAll(command).map { it.groupValues[1] }.toSet()
        val launches = LAUNCH.containsMatchIn(command)
        return when {
            launches && SHARE.containsMatchIn(command) && STREAM !in command -> Purpose.Share
            "text" in subs -> Purpose.Type
            subs.any { it in GESTURES } -> Purpose.Gesture
            subs.any { it == "keyevent" || it == "keycombination" } -> Purpose.Key
            launches -> Purpose.Launch
            else -> null
        }
    }
}
