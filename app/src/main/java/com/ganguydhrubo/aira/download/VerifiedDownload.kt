package com.ganguydhrubo.aira.download

import com.ganguydhrubo.aira.about.DownloadPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import kotlin.coroutines.coroutineContext

/**
 * One file in a task: downloaded to [target] in the order of [sources]; after each source finishes downloading it first passes [verify] (size, digest and so on),
 * and if it does not pass, that source counts as failed. [size] is the number of bytes known beforehand (written in the manifest), used to compute the progress of the whole task; -1 if unknown.
 */
data class DownloadFile(
    val target: File,
    val sources: List<String>,
    val verify: (File) -> Unit,
    val size: Long = -1,
)

/** The progress of one task. [totalBytes] is -1 when unknown; [error] is the last failure reason when [DownloadPhase.Failed]. */
data class DownloadProgress(
    val phase: DownloadPhase,
    val doneBytes: Long,
    val totalBytes: Long,
    val error: Throwable? = null,
)

/**
 * A general downloader with verification, shared by App updates (`about/`) and offline voice packs (`voice/`), so it is its own top-level package.
 *
 * - One task downloads a group of files in order; each file tries its sources in order, and the whole group is not required to come from the same source.
 * - Each file is first written to `<target>.part`, and only when fully downloaded is it renamed to the target, and **then** it passes verification; a file whose target already exists and passes verification at the start is skipped directly.
 * - A target file existing under its final name does **not** mean it has been verified: it may be so while verification is in progress, when a failed verification has not yet been deleted, or after the last interruption.
 *   The caller (for example the voice pack installation) may use these files only in the `onComplete` of [start], or after verifying them again itself.
 * - If all sources of some file fail (or `onComplete` fails), the whole task fails and none of this task's target files are left,
 *   including those skipped at the start because they had already passed verification. Cancelling clears only the file being downloaded; verified ones stay and are skipped on retry.
 * - Tasks are told apart by key: only one task per key at a time, and different keys do not cancel each other.
 * - A task not finished when the process is killed counts as failed, and the user just retries. A download starts only when the caller (a user tap) asks for it.
 */
class VerifiedDownload(
    private val http: OkHttpClient,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private class Run(val files: List<DownloadFile>) {
        lateinit var job: Job
        @Volatile var call: Call? = null
        @Volatile var current: File? = null
        /** The reason the task failed; when empty and the task did not end normally it was cancelled. */
        @Volatile var failure: Throwable? = null
        /** The bytes downloaded and the total bytes of each file; the total first takes [DownloadFile.size], and is updated when the response length is obtained during download and the actual length when it finishes. */
        val done = LongArray(files.size)
        val sizes = LongArray(files.size) { files[it].size }
    }

    private val runs = mutableMapOf<String, Run>()
    /** The most recent task of each key; a new task of the same key starts only after it has completely ended (connection closed, half-written files cleared). */
    private val last = mutableMapOf<String, Job>()
    private val flows = mutableMapOf<String, MutableStateFlow<DownloadProgress>>()

    /**
     * Start downloading [files]; when [key] already has a task running, do nothing and return false.
     * When [client] is empty the [http] given at construction is used (going through the app proxy); after everything passes, [onComplete] runs first (for example moving the files to the install location),
     * and only if it succeeds too does it count as [DownloadPhase.Ready]; if it throws, that counts as failure.
     *
     * [prepare] runs inside the task before the first file is downloaded (for example creating the empty target directory on a background thread); if it throws, that counts as failure.
     * [onEnd] is called once after the task has completely ended, whether it succeeded, failed or was cancelled, and even if the scope was already cancelled before the task started to run;
     * it comes before the progress becomes its final state, and the caller cleans up its own things in it (give up staging, release locks). It should not throw, and if it does the exception is just swallowed.
     */
    @Synchronized
    fun start(
        key: String,
        files: List<DownloadFile>,
        client: OkHttpClient? = null,
        prepare: suspend () -> Unit = {},
        onEnd: () -> Unit = {},
        onComplete: suspend () -> Unit = {},
    ): Boolean {
        require(files.isNotEmpty()) { "nothing to download" }
        require(files.all { it.sources.isNotEmpty() }) { "no download source" }
        if (key in runs) return false
        val run = Run(files)
        val previous = last[key]
        runs[key] = run
        flow(key).value = progress(run, DownloadPhase.Downloading)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            try {
                prepare()
                download(key, run, client ?: http)
                onComplete()
            } catch (e: Throwable) {
                // A real cancellation (the task itself is no longer running) is handled as cancellation; everything else counts as failure, including Error,
                // and a CancellationException (for example a timeout) that comes out of verify/onComplete while the task is still running.
                if (e is CancellationException && !isActive) throw e
                run.failure = e
                files.forEach { it.target.delete() }
                // VM errors such as out of memory are still thrown after cleanup and not swallowed as an ordinary failure; other failures are only recorded in the progress.
                if (e is VirtualMachineError) throw e
            }
        }
        run.job = job
        last[key] = job
        // Wrap-up goes in the completion callback: when the scope is cancelled before the task starts to run, not one line of the task body executes, and the key must still be released.
        job.invokeOnCompletion { cause ->
            try {
                runCatching(onEnd)
            } finally {
                finish(key, run, cause)
            }
        }
        job.start()
        return true
    }

    @Synchronized
    private fun finish(key: String, run: Run, cause: Throwable?) {
        if (last[key] === run.job) last.remove(key)
        // When stopped by [cancel] it has already been removed and Idle has already been sent.
        if (runs[key] !== run) return
        runs.remove(key)
        val failure = run.failure
        flow(key).value = when {
            failure != null -> progress(run, DownloadPhase.Failed, failure)
            cause == null -> progress(run, DownloadPhase.Ready)
            else -> DownloadProgress(DownloadPhase.Idle, 0, -1)
        }
    }

    @Synchronized
    fun progress(key: String): StateFlow<DownloadProgress> = flow(key).asStateFlow()

    /**
     * Wait until the most recent task of [key] has completely ended (including, after [cancel], the connection closed, half-written files cleared and `onComplete` finished); returns at once if there is none.
     * Use it when the caller needs to clean up its own things after the task ends (such as the staging of a voice pack); looking at the progress alone is not enough: on cancel the progress returns to Idle at once, while the task may not have stopped yet.
     */
    suspend fun join(key: String) {
        val job = synchronized(this) { last[key] }
        job?.join()
    }

    /** Stop the task of [key]: also cut the connection without waiting for this chunk to finish reading; a half-written file being downloaded is deleted, and the progress returns to [DownloadPhase.Idle]. */
    @Synchronized
    fun cancel(key: String) {
        val run = runs.remove(key) ?: return
        run.job.cancel()
        run.call?.cancel()
        run.call = null
        run.current?.let { File(it.path + PART).delete() }
        flow(key).value = DownloadProgress(DownloadPhase.Idle, 0, -1)
    }

    private suspend fun download(key: String, run: Run, client: OkHttpClient) {
        for ((index, file) in run.files.withIndex()) {
            coroutineContext.ensureActive()
            if (alreadyVerified(file)) {
                update(key, run) { run.sizes[index] = file.target.length(); run.done[index] = run.sizes[index] }
                continue
            }
            run.current = file.target
            var failure: Exception? = null
            for (url in file.sources) {
                coroutineContext.ensureActive()
                // When the source changes this file counts from the beginning.
                update(key, run) { run.done[index] = 0; run.sizes[index] = file.size }
                try {
                    fetch(client, url, file.target, onCall = { next ->
                        synchronized(this) {
                            if (runs[key] === run && run.job.isActive) run.call = next else next.cancel()
                        }
                    }) { done, size ->
                        update(key, run) {
                            run.done[index] = done
                            if (file.size < 0) run.sizes[index] = size
                        }
                    }
                    coroutineContext.ensureActive()
                    file.verify(file.target)
                    coroutineContext.ensureActive()
                    failure = null
                    break
                } catch (e: CancellationException) {
                    file.target.delete()
                    throw e
                } catch (e: Exception) {
                    // A connection exception caused by cancellation must not trigger the next source.
                    file.target.delete()
                    coroutineContext.ensureActive()
                    failure = e
                }
            }
            failure?.let { throw it }
            update(key, run) { run.sizes[index] = file.target.length(); run.done[index] = run.sizes[index] }
        }
        run.current = null
    }

    private fun alreadyVerified(file: DownloadFile): Boolean {
        if (!file.target.isFile) return false
        return try {
            file.verify(file.target)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            file.target.delete()
            false
        }
    }

    /** Change only the progress of this task that is still running; a late callback after it was cancelled or replaced does not overwrite the new state. */
    private inline fun update(key: String, run: Run, change: () -> Unit) {
        synchronized(this) {
            if (runs[key] !== run) return
            change()
            flow(key).value = progress(run, DownloadPhase.Downloading)
        }
    }

    private fun progress(run: Run, phase: DownloadPhase, error: Throwable? = null) = DownloadProgress(
        phase,
        run.done.sum(),
        if (run.sizes.any { it < 0 }) -1 else run.sizes.sum(),
        error,
    )

    private fun flow(key: String) = flows.getOrPut(key) { MutableStateFlow(DownloadProgress(DownloadPhase.Idle, 0, -1)) }

    companion object {
        private const val PART = ".part"

        /** Download [url] to [file]: reporting progress as it goes (downloaded, total, -1 if the total is unknown); if it is not 2xx, or not fully downloaded, it throws and leaves no target file. */
        suspend fun fetch(http: OkHttpClient, url: String, file: File, onCall: (Call) -> Unit = {}, progress: (Long, Long) -> Unit) {
            val part = File(file.path + PART)
            try {
                val call = http.newCall(Request.Builder().url(url).build())
                onCall(call)
                coroutineContext.ensureActive()
                call.execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                    val body = resp.body ?: throw IOException("empty body")
                    val size = body.contentLength()
                    var done = 0L
                    progress(0, size)
                    body.byteStream().use { input ->
                        part.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                coroutineContext.ensureActive()
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                progress(done, size)
                            }
                        }
                    }
                    if (size >= 0 && done != size) throw IOException("incomplete download")
                }
                coroutineContext.ensureActive()
                if (!part.renameTo(file)) throw IOException("cannot move download")
            } finally {
                part.delete()
            }
        }
    }
}
