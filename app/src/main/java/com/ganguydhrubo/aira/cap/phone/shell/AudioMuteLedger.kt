package com.ganguydhrubo.aira.cap.phone.shell

import java.io.File

/**
 * App muted by Aira -> its PLAY_AUDIO mode before muting, also written to a file: if the built-in helper process is killed while muting, or the phone restarts,
 * the next start uses this record to give the sound back. Recorded on muting, deleted after a successful restore; when file reads and writes fail it falls back to recording in memory only.
 * Only packages in the record are restored, and values set by others are never touched. For the record keys see [AppAudioKey]: the copy in another user is its own item.
 */
class AudioMuteLedger(private val file: File?) {
    private val modes = LinkedHashMap<String, String>()

    init {
        val text = runCatching { file?.takeIf { it.isFile }?.readText() }.getOrNull().orEmpty()
        modes.putAll(parse(text))
    }

    fun contains(packageName: String): Boolean = packageName in modes
    operator fun get(packageName: String): String? = modes[packageName]
    fun packages(): List<String> = modes.keys.toList()

    fun put(packageName: String, mode: String) {
        modes[packageName] = mode
        save()
    }

    fun remove(packageName: String) {
        if (modes.remove(packageName) != null) save()
    }

    /** Restores every package in the record to [restoreMode]; the record is deleted only when [write] returns true, and failed ones stay for the next try. Returns whether all were restored. */
    fun restoreAll(write: (packageName: String, mode: String) -> Boolean): Boolean {
        packages().forEach { pkg -> if (write(pkg, restoreMode(modes.getValue(pkg)))) remove(pkg) }
        return modes.isEmpty()
    }

    private fun save() {
        val f = file ?: return
        runCatching {
            if (modes.isEmpty()) {
                f.delete()
            } else {
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeText(format(modes))
                if (!tmp.renameTo(f)) error("rename failed")
            }
        }
    }

    companion object {
        private val LINE = Regex("""([A-Za-z0-9_.]+(?:@[0-9]+)?) ([a-z_]+)""")

        /**
         * The mode written back on restore. One that was explicitly allow/ignore/deny and the like is written back as it was; one that was never set (parsed as default) is written as allow:
         * in Android the audio system lets sound through only when PLAY_AUDIO is allow, and an explicit default would leave the app with no sound all the time,
         * while when never set the system's default value is allow anyway, and after writing allow `appops get` also goes back to "not set".
         * default appears in the record from only two sources: never set before muting, or written badly by an old version and then recorded; changing both to allow does no harm.
         */
        fun restoreMode(prior: String?): String = if (prior.isNullOrEmpty() || prior == "default") "allow" else prior

        /** The output of `appops get <pkg> PLAY_AUDIO`: "PLAY_AUDIO: ignore; time=..." -> "ignore"; "No operations." -> null (never set). */
        fun parseSetMode(output: String): String? = Regex("""PLAY_AUDIO:\s*([a-z_]+)""").find(output)?.groupValues?.get(1)

        /** On reading back, tells unset (default allow) apart from an explicit default. */
        internal fun readMode(output: String): String? = parseSetMode(output)
            ?: Regex("""(?m)^Default mode: ([a-z_]+)$""").find(output)?.groupValues?.get(1)
            ?: "allow".takeIf { output.trim() == "No operations." }

        internal fun format(modes: Map<String, String>): String = modes.entries.joinToString("") { "${it.key} ${it.value}\n" }

        internal fun parse(text: String): Map<String, String> =
            text.lineSequence().mapNotNull { LINE.matchEntire(it.trim())?.destructured }
                .associate { (pkg, mode) -> pkg to mode }
    }
}

/**
 * The key of a mute. PLAY_AUDIO is set separately by "package + user": the original copy (in Aira's user) is just the package name,
 * and the copy installed in another user (clone, work profile) is "package name@user id", each recording its own original value and each restored separately.
 */
object AppAudioKey {
    private val KEY = Regex("""([A-Za-z0-9_.]+)(?:@([0-9]+))?""")

    /** An empty [user] is the original copy. */
    fun of(packageName: String, user: Int?): String = if (user == null) packageName else "$packageName@$user"

    /** Splits back into (package name, user); the original copy's user is empty. Null if the format is wrong. */
    fun parse(key: String): Pair<String, Int?>? =
        KEY.matchEntire(key)?.destructured?.let { (pkg, user) -> pkg to user.takeIf { it.isNotEmpty() }?.toIntOrNull() }
}
