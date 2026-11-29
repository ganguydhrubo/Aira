package com.ganguydhrubo.aira.cap.root

import android.os.SystemClock
import android.util.Base64
import com.ganguydhrubo.aira.core.cap.root.RootCommandClass
import com.ganguydhrubo.aira.core.cap.root.RootPort
import com.ganguydhrubo.aira.core.cap.root.RootRun
import com.ganguydhrubo.aira.core.device.shell.RootCommandSession
import com.ganguydhrubo.aira.core.device.shell.SuAnswer
import com.ganguydhrubo.aira.core.device.shell.SuProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * The agent's root command: run as root through `su -c`, with standard output and standard error collected separately (at most 1 MB each), ending at the time limit.
 * The command is first encoded as base64 and then decoded inside root's sh and handed to `sh -c`: the outer line is always valid sh, quotes and newlines in the command arrive as they are,
 * a badly written command gets its error from the inner sh, which can be told apart from "su refused" (the outer one prints a marker line first, and without the marker su did not run).
 * The root side supervises the command process group on its own. When the app hits the time limit or is cancelled it closes standard input, which tells the root side to end the process group.
 * [allowed] is checked again before every run: if the user turns it off in settings while a task holds the port, later calls cannot start su either.
 * [su] gives su's full path (null if not found); when su did not run the command it is reported through [refused] (null means su is gone), and the settings side records it and turns this item off.
 */
class RootCommands(
    private val su: () -> String?,
    private val allowed: () -> Boolean,
    private val refused: (SuAnswer?) -> Unit,
) : RootPort {
    override suspend fun run(command: String, timeoutMs: Long): RootRun = runInterruptible(Dispatchers.IO) {
        // The setting can also change while a task runs; the port is only an assembly result, not a long-lived authorisation credential
        if (!allowed()) return@runInterruptible RootRun.Denied
        val su = su() ?: return@runInterruptible RootRun.Unavailable.also { refused(null) }
        val started = SystemClock.elapsedRealtime()
        val p = runCatching { ProcessBuilder(SuProbe.rootArgs(su, script(command))).start() }
            .getOrElse { return@runInterruptible RootRun.Denied.also { refused(SuAnswer.Denied) } }
        val out = onThread { drain(p.inputStream) }
        val err = onThread { drain(p.errorStream) }
        val exited = try {
            p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        } finally {
            stop(p)
        }
        val duration = SystemClock.elapsedRealtime() - started
        val (stdout, outDropped) = awaitOutput(out)
        val (stderr, errDropped) = awaitOutput(err)
        if (!stdout.startsWith(MARK)) {
            // Not even the marker was printed: su did not run this command
            val a = if (!exited) SuAnswer.NoAnswer else SuAnswer.Denied
            refused(a)
            return@runInterruptible if (a == SuAnswer.NoAnswer) RootRun.NoAnswer else RootRun.Denied
        }
        val exit = if (exited) p.exitValue() else -1
        RootRun.Done(exit, !exited, stdout.removePrefix(MARK).removePrefix("\n"), stderr, outDropped + errDropped, duration)
    }

    private fun stop(p: Process) {
        // Even if su is a client of a daemon, closing the pipe notifies the root side that really runs the command.
        runCatching { p.outputStream.close() }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(STOP_GRACE_MS)
        var interrupted = false
        try {
            while (p.isAlive) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) {
                    p.destroyForcibly()
                    return
                }
                try {
                    if (p.waitFor(remaining, TimeUnit.NANOSECONDS)) return
                } catch (_: InterruptedException) {
                    // Give the supervising script time to handle EOF, to avoid killing su first before it has started listening.
                    interrupted = true
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    private fun script(command: String): String {
        val b64 = Base64.encodeToString(command.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val path = if (RootCommandClass.classify(command) == RootCommandClass.Kind.ReadOnly) {
            "export PATH=${RootCommandClass.SYSTEM_COMMAND_PATH}; "
        } else ""
        return path + "echo $MARK; c=\"\$(echo $b64 | base64 -d)\"; " +
            RootCommandSession.androidScript
    }

    private fun awaitOutput(output: CompletableFuture<Pair<String, Long>>): Pair<String, Long> = try {
        output.get(2, TimeUnit.SECONDS)
    } catch (e: InterruptedException) {
        throw e
    } catch (_: Exception) {
        "" to 0L
    }

    /** Reads on a separate thread (not using the shared thread pool). */
    private fun <T> onThread(block: () -> T): CompletableFuture<T> = CompletableFuture<T>().also { f ->
        Thread({ runCatching(block).fold({ f.complete(it) }, { f.completeExceptionally(it) }) }, "aira-root").apply { isDaemon = true }.start()
    }

    /** Reads one stream to the end, keeping at most [MAX_BYTES] and discarding the rest while counting. */
    private fun drain(stream: InputStream): Pair<String, Long> {
        val buf = ByteArrayOutputStream()
        var dropped = 0L
        val chunk = ByteArray(8192)
        runCatching {
            while (true) {
                val n = stream.read(chunk)
                if (n < 0) break
                val keep = minOf(n, MAX_BYTES - buf.size())
                if (keep > 0) buf.write(chunk, 0, keep)
                dropped += n - keep
            }
        }
        return buf.toString(Charsets.UTF_8.name()) to dropped
    }

    private companion object {
        const val MARK = "__aira_root_ok__"
        const val MAX_BYTES = 1 shl 20
        const val STOP_GRACE_MS = 2_000L
    }
}
