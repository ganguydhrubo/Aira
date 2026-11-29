package com.ganguydhrubo.aira.core.device.shell

/**
 * su's answer on a rooted phone. [Granted]: agreed, and ran the command as the wanted identity; [Denied]: refused (or su exited without running the command);
 * [NoAnswer]: no reply by the time limit (nobody tapped the authorisation dialog, or the root manager is stuck); [WrongUid]: agreed, but cannot switch to the wanted identity (this su does not support specifying a user).
 */
enum class SuAnswer { Granted, Denied, NoAnswer, WrongUid }

/** Finds su and reads its answer: judged only by capability (whether the file exists, what uid the run gives), without caring which vendor's root it is. */
object SuProbe {
    /** Common locations of su: several in the system PATH, and several where root solutions usually put it. Others in PATH are also looked up. */
    val DIRS = listOf("/system/bin", "/system/xbin", "/sbin", "/su/bin", "/system/sbin", "/vendor/bin", "/odm/bin", "/debug_ramdisk")

    /** The full path of the first su that exists; null if none. [path] is the PATH environment variable, and [exists] checks whether the file is there (replaced in tests). */
    fun find(path: String?, exists: (String) -> Boolean): String? =
        (path.orEmpty().split(':').map { it.trim().trimEnd('/') }.filter { it.startsWith("/") } + DIRS)
            .distinct().map { "$it/su" }.firstOrNull(exists)

    private val UID = Regex("""uid=(\d+)""")

    /** The uid in the output of `id` or `id -u`; null if it cannot be read. su may print a few lines of prompt first, so look line by line. */
    fun uid(output: String): Int? =
        UID.find(output)?.groupValues?.get(1)?.toIntOrNull()
            ?: output.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && it.all(Char::isDigit) }?.toIntOrNull()

    /**
     * The answer after running a command like `su ... -c id`. [output] is the output su gave (empty string if it exited with no output);
     * [timedOut]: no reply by the time limit; [expectUid]: the wanted identity. A wrong uid read counts as [SuAnswer.WrongUid], and an unreadable uid counts as refused.
     */
    fun answer(output: String, timedOut: Boolean, expectUid: Int): SuAnswer {
        val uid = uid(output)
        return when {
            uid == expectUid -> SuAnswer.Granted
            uid != null -> SuAnswer.WrongUid
            timedOut -> SuAnswer.NoAnswer
            else -> SuAnswer.Denied
        }
    }

    /** The arguments to run a command as root: `su -c <command>` (every su knows this form, and the command goes as one argument to sh unchanged). */
    fun rootArgs(su: String, command: String): List<String> = listOf(su, "-c", command)

    /**
     * The arguments to run a command as the shell user (uid 2000): `su 2000 -c <command>`. su's user argument goes before the options,
     * and some su treat every argument after -c as the command. An su that cannot switch is seen from the uid it runs with (see [answer]).
     */
    fun shellArgs(su: String, command: String): List<String> = listOf(su, HelperHandoff.SHELL_UID.toString(), "-c", command)
}

/**
 * Whether "start the phone helper with root automatically" can be used right now. [Off]: the user never requested it, or there is no explicit authorisation result yet;
 * [Ready]: the user requested it, su exists, and su has confirmed it can switch to the shell user; the others are unusable after authorisation, each with one line for the user.
 * [Gone] su is no longer on the phone; [Denied] su refused; [NoAnswer] su did not answer; [NoShellUid] su cannot switch to the shell user.
 * The last three need the user to tap retry before su is asked again (the authorisation dialog is not shown over and over).
 */
enum class RootStart {
    Off, Ready, Gone, Denied, NoAnswer, NoShellUid;

    /** The failure reported in the state when turned on but unusable; null for [Off] and [Ready]. */    val failure: BuiltinShellFailure?
        get() = when (this) {
            Off, Ready -> null
            Gone -> BuiltinShellFailure.RootUnavailable
            Denied -> BuiltinShellFailure.RootDenied
            NoAnswer -> BuiltinShellFailure.RootNoAnswer
            NoShellUid -> BuiltinShellFailure.RootNoShellUid
        }

    companion object {
        /** [enabled]: whether the user requested automatic start; [suPresent]: su can be found; [last]: the answer su explicitly gave. */
        fun of(enabled: Boolean, suPresent: Boolean, last: SuAnswer?): RootStart = when {
            !enabled || last == null -> Off
            !suPresent -> Gone
            last == SuAnswer.Denied -> Denied
            last == SuAnswer.NoAnswer -> NoAnswer
            last == SuAnswer.WrongUid -> NoShellUid
            else -> Ready
        }
    }
}

/**
 * How the root item in settings looks right now (a pure state machine): with no su the whole item is not shown; while su is being asked it is [Pending],
 * after the answer it becomes [Granted] / [Denied] / [NoAnswer] / [NoShellUid]; never asked is [Unknown].
 */
enum class RootGrant {
    Unknown, Pending, Granted, Denied, NoAnswer, NoShellUid;

    companion object {
        fun of(answer: SuAnswer?): RootGrant = when (answer) {
            null -> Unknown
            SuAnswer.Granted -> Granted
            SuAnswer.Denied -> Denied
            SuAnswer.NoAnswer -> NoAnswer
            SuAnswer.WrongUid -> NoShellUid
        }
    }
}
