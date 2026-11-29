package com.ganguydhrubo.aira.cap.phone.setup

import com.ganguydhrubo.aira.core.device.shell.SuAnswer
import com.ganguydhrubo.aira.core.device.shell.SuProbe
import java.io.File
import java.io.InputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * su on the phone: finding it, asking it, running processes through it. Judged only by capability (an su file can be found, the uid it runs as), and no particular root implementation is recognised.
 * All methods block (su may be showing an authorisation dialog waiting for the user), and are called only on an IO thread.
 */
object RootShell {
    /** su's full path; null if not found. */
    fun su(): String? = SuProbe.find(System.getenv("PATH")) { runCatching { File(it).exists() }.getOrDefault(false) }

    /**
     * Asks su once: runs `id` as [uid] (0 is root, 2000 is shell), waiting at most [timeoutMs] (the first time an authorisation dialog pops up, so the user must be given time).
     * Null if su is not found.
     */
    fun ask(uid: Int, timeoutMs: Long): SuAnswer? {
        val su = su() ?: return null
        val args = if (uid == 0) SuProbe.rootArgs(su, "id") else SuProbe.shellArgs(su, "id")
        val p = runCatching { start(args) }.getOrElse { return SuAnswer.Denied }
        val out = collect(p.inputStream)
        val exited = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!exited) p.destroyForcibly()
        val text = runCatching { out.get(1, TimeUnit.SECONDS) }.getOrDefault("")
        return SuProbe.answer(text, timedOut = !exited, expectUid = uid)
    }

    /** Starts an su process; standard error is merged into standard output (su's explanation on refusal is there). */
    fun start(args: List<String>): Process = ProcessBuilder(args).redirectErrorStream(true).start()

    /**
     * Reads the process output until a line with the uid is read (returned), the stream ends (null: su exited without running the command) or [timeoutMs] is reached (throws java.util.concurrent.TimeoutException).
     * On timeout the caller ends the process.
     */
    fun readUid(p: Process, timeoutMs: Long): Int? {
        val f = onThread {
            val r = p.inputStream.bufferedReader()
            generateSequence { runCatching { r.readLine() }.getOrNull() }.firstNotNullOfOrNull(SuProbe::uid)
        }
        return f.get(timeoutMs, TimeUnit.MILLISECONDS)
    }

    /** Does a blocking read on a separate thread (not using the shared thread pool). */
    fun <T> onThread(block: () -> T): CompletableFuture<T> = CompletableFuture<T>().also { f ->
        Thread({ runCatching(block).fold({ f.complete(it) }, { f.completeExceptionally(it) }) }, "aira-su").apply { isDaemon = true }.start()
    }

    /** Reads [stream] to the end on another thread (at most [max] bytes, the rest dropped). */
    fun collect(stream: InputStream, max: Int = 16 * 1024): CompletableFuture<String> = onThread {
        val buf = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(4096)
        runCatching {
            while (true) {
                val n = stream.read(chunk)
                if (n < 0) break
                if (buf.size() < max) buf.write(chunk, 0, minOf(n, max - buf.size()))
            }
        }
        buf.toString(Charsets.UTF_8.name())
    }
}
