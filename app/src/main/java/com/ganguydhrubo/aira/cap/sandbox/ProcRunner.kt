package com.ganguydhrubo.aira.cap.sandbox

import com.ganguydhrubo.aira.core.net.LocalHosts
import com.ganguydhrubo.aira.core.workspace.SandboxPaths
import java.io.File
import java.io.InputStream
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.abs

/** The raw result of one process run; [timedOut] only means the Kotlin-side backstop time limit was reached. */
internal class ProcOutcome(val exitCode: Int, val output: ByteArray, val droppedBytes: Long, val timedOut: Boolean, val durationMs: Long)

/** Builds the command line and environment variables of launcher + PRoot. */
object ProcRunner {
    const val OUTPUT_LIMIT = 1 shl 20
    const val READ_CHUNK = 64 * 1024
    const val PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
    /** When going through a proxy, this device and LAN addresses are still connected directly (the same set as Aira's own connections, see [LocalHosts]). */
    const val NO_PROXY = LocalHosts.NO_PROXY
    /** The format of explicitly added environment variable names (consistent with the env target of the preset). */
    private val ENV_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")
    /** Keys in the base allowlist that Aira fills in itself; the resolved environment must not override them. */
    private val RESERVED_ENV = setOf(
        "PROOT_LOADER", "PROOT_TMP_DIR", "HOME", "PATH", "LANG", "TMPDIR", "TZ",
        "AIRA_BRIDGE", "AIRA_TOKEN", "AIRA_CONVERSATION", "TERM", "HISTFILE",
        "http_proxy", "https_proxy", "all_proxy", "no_proxy",
        "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "NO_PROXY",
    )

    /**
     * [cwd]: a path relative to `/workspace`, an empty string is `/workspace`; [standIns]: names of stand-in files in `files/sandbox/proc/`,
     * each bound to /proc/<name>. /dev binds only the devices listed in [ProotDevices] (not the whole /dev, see the note there).
     * When [timeoutSec] is 0 there is no time limit; when [pty] is true the command gets a pseudo-terminal (for the user terminal);
     * [ptySizePath] is a small file for changing the window size while running (content "columns rows", read by airarun every 200ms).
     */
    fun argv(
        dirs: SandboxDirs, workspace: File, cwd: String, timeoutSec: Int, network: Boolean, standIns: List<String>, command: List<String>,
        devices: List<String> = ProotDevices.bindArgs(),
        pty: Boolean = false, ptyCols: Int = 80, ptyRows: Int = 24, ptySizePath: File? = null,
    ): List<String> = buildList {
        add(dirs.lib("libairarun.so").path)
        if (timeoutSec > 0) addAll(listOf("--timeout", timeoutSec.toString()))
        addAll(listOf("--net", if (network) "on" else "off"))
        if (pty) addAll(listOf("--pty", "--pty-cols", ptyCols.toString(), "--pty-rows", ptyRows.toString()))
        if (pty && ptySizePath != null) addAll(listOf("--pty-size", ptySizePath.path))
        add("--")
        add(dirs.lib("libproot.so").path)
        addAll(listOf("--kill-on-exit", "--link2symlink", "-0", "-r", dirs.rootfs.path))
        addAll(devices)
        addAll(listOf("-b", "/proc", "-b", "/sys"))
        for (s in standIns) addAll(listOf("-b", "${File(dirs.procStandIns, s).path}:/proc/$s"))
        addAll(
            listOf(
                "-b", "${workspace.path}:${SandboxPaths.WORKSPACE}",
                "-b", "${dirs.skills.path}:${SandboxPaths.SKILLS}",
                "-b", "${dirs.mcpCache.path}:${SandboxPaths.MCP_CACHE}",
                "-w", if (cwd.isEmpty()) SandboxPaths.WORKSPACE else "${SandboxPaths.WORKSPACE}/$cwd",
            ),
        )
        addAll(command)
    }

    /** The environment is cleared first and only these are given; when the bridge is off AIRA_BRIDGE / AIRA_TOKEN are not given. With [pty] the TERM for the terminal and an empty history file are given. */
    fun env(
        dirs: SandboxDirs, bridgeName: String?, token: String?, conversationId: String,
        /** The container's network proxy; an empty string means not used (see NetProxyStore). When networking is not allowed the caller gives an empty string. */
        proxy: String = "",
        pty: Boolean = false,
        /** The resolved explicit environment (stdio secrets enter the process through here); only appended, never overriding base items, with keys/values validated. */
        extra: Map<String, String> = emptyMap(),
    ): Map<String, String> = buildMap {
        put("PROOT_LOADER", dirs.lib("libproot_loader.so").path)
        put("PROOT_TMP_DIR", dirs.tmp.path)
        put("HOME", "/root")
        put("PATH", PATH)
        put("LANG", "C.UTF-8")
        put("TMPDIR", "/tmp")
        // Each launch reads the phone's current time zone; Alpine's libc does not read Android's system time zone.
        put("TZ", timezone())
        bridgeName?.let { put("AIRA_BRIDGE", it) }
        token?.let { put("AIRA_TOKEN", it) }
        put("AIRA_CONVERSATION", conversationId)
        if (pty) {
            put("TERM", "xterm-256color")
            // The shell history is managed in memory by the app; do not write commands that were typed (which may hold keys) into the rootfs.
            put("HISTFILE", "/dev/null")
        }
        // The proxy is only for commands inside the container: common tools recognise these variables (some only recognise upper case); local addresses do not go through the proxy
        if (proxy.isNotBlank()) {
            for (name in listOf("http_proxy", "https_proxy", "all_proxy")) {
                put(name, proxy)
                put(name.uppercase(), proxy)
            }
            put("no_proxy", NO_PROXY)
            put("NO_PROXY", NO_PROXY)
        }
        // The resolved explicit environment is only appended on top of the allowlist and overrides no base item; secret values do not go into argv and are not written to logs.
        extra.forEach { (name, value) ->
            require(ENV_NAME.matches(name) && name !in RESERVED_ENV) { "Invalid environment variable name" }
            require(!value.contains('\u0000')) { "Environment values cannot contain NUL" }
            put(name, value)
        }
    }

    /**
     * Writes the phone's time zone as TZ in the sandbox. Region names (such as Asia/Kolkata) are given as they are and parsed by the tzdata bundled with the runtime, keeping historical offsets and daylight saving;
     * fixed offsets (such as GMT+08:00) cannot be given as they are: the sign in a POSIX TZ is the opposite. Whole-hour ones are changed into tzdata names like Etc/GMT-8,
     * the rest are written in POSIX form `<+0545>-05:45`; when the time zone cannot be read UTC is used.
     */
    internal fun timezone(zone: () -> ZoneId = ZoneId::systemDefault): String {
        val z = runCatching(zone).getOrNull() ?: return "UTC"
        val fixed = z as? ZoneOffset ?: z.id.takeIf { it.startsWith("GMT") || it.startsWith("UT") }?.let { z.normalized() as? ZoneOffset }
        val s = fixed?.totalSeconds ?: return z.id
        if (s == 0) return "UTC"
        if (s % 3600 == 0 && s / 3600 in -12..14) return "Etc/GMT" + (if (s > 0) "-" else "+") + abs(s / 3600)
        val a = abs(s)
        val hm = String.format(Locale.ROOT, "%02d%02d", a / 3600, a / 60 % 60)
        val posix = String.format(Locale.ROOT, "%02d:%02d", a / 3600, a / 60 % 60) +
            (if (a % 60 != 0) String.format(Locale.ROOT, ":%02d", a % 60) else "")
        return if (s > 0) "<+$hm>-$posix" else "<-$hm>$posix"
    }

    /** Reads to the end of the stream, result see [OutputCollector]. */
    internal fun collect(input: InputStream, limit: Int = OUTPUT_LIMIT): Pair<ByteArray, Long> =
        OutputCollector(limit).apply { drain(input) }.snapshot()
}

/** Reads to the end of the stream; keeps at most [limit] bytes, reads and discards the rest while counting them (if not read to the end the command would get stuck writing output). Can take a snapshot while reading. */
internal class OutputCollector(private val limit: Int = ProcRunner.OUTPUT_LIMIT) {
    private val kept = java.io.ByteArrayOutputStream(minOf(limit, ProcRunner.READ_CHUNK))
    private var dropped = 0L

    fun drain(input: InputStream) {
        val buf = ByteArray(ProcRunner.READ_CHUNK)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            synchronized(this) {
                val room = limit - kept.size()
                if (room > 0) kept.write(buf, 0, minOf(n, room))
                if (n > room) dropped += n - maxOf(room, 0)
            }
        }
    }

    @Synchronized fun snapshot(): Pair<ByteArray, Long> = kept.toByteArray() to dropped
}
