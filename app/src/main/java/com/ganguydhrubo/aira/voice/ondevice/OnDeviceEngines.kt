package com.ganguydhrubo.aira.voice.ondevice

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The loaded local recognition models are all kept here: each pack (id + version) is loaded only once and then stays resident;
 * when idle for [idleMs] or when system memory is tight ([release]) it is released, and loaded again on next use.
 *
 * Loading runs in [scope] and does not follow the caller: [prewarm] starts loading when the button is pressed to talk, and if the caller cancels or waits until timeout, the loading still finishes and is kept for use.
 * The recognition in progress at release is not torn down on its native object but waits until it finishes before closing; that one gets its text as usual, and only a later use of this handle reports [OnDeviceSttException].
 * The recognition itself also runs in [scope] (see [Held.transcribe]): native decoding cannot be cancelled, and the caller's timeout must be able to return at once.
 */
class OnDeviceEngines(
    private val backends: OnDeviceBackends,
    private val scope: CoroutineScope,
    private val idleMs: Long = IDLE_MS,
    private val options: EngineOptions = EngineOptions.default(),
    private val loadDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /** The loading of one pack: once [ready] completes it is a usable model. */
    private inner class Slot(val version: Int) {
        val ready = CompletableDeferred<Held>()
        @Volatile var held: Held? = null
        /** Someone waiting for this load waited until timeout; later ones no longer wait idly and report timeout directly, until it has really finished loading. */
        @Volatile var timedOut = false
    }

    private val lock = Any()
    private val slots = HashMap<String, Slot>()

    /** Loads in advance in the background (called when pressing to talk), without waiting for the result; an error is kept until [engine] reports it. */
    fun prewarm(pack: InstalledVoicePack) {
        if (usable(pack)) slot(pack)
    }

    /** The model this pack has loaded; if not loaded yet it is loaded, waiting at most [OnDeviceTimeout.LOAD_TIMEOUT_MS]. */
    suspend fun engine(pack: InstalledVoicePack): OnDeviceSttEngine {
        if (!usable(pack)) throw OnDeviceSttException(OnDeviceSttException.Kind.Unsupported, "no backend for ${pack.entry.backend}/${pack.entry.family} on this device")
        val slot = slot(pack)
        val timeout = { OnDeviceSttException(OnDeviceSttException.Kind.Timeout, "loading ${pack.entry.id} took over ${OnDeviceTimeout.LOAD_TIMEOUT_MS} ms") }
        // A stuck load has not finished: do not idly wait a whole limit every time; if it finishes later it is used as usual
        if (slot.timedOut && !slot.ready.isCompleted) throw timeout()
        val held = withTimeoutOrNull(OnDeviceTimeout.LOAD_TIMEOUT_MS) { slot.ready.await() }
            ?: run {
                slot.timedOut = true
                throw timeout()
            }
        held.touch()
        return held
    }

    /** Releases all models (called when system memory is tight). */
    fun release() {
        val all = synchronized(lock) { slots.values.toList().also { slots.clear() } }
        all.forEach { retire(it, OnDeviceSttException.Kind.OutOfMemory) }
    }

    /** Releases one pack (called on delete or version change). */
    fun release(packId: String) {
        synchronized(lock) { slots.remove(packId) }?.let { retire(it, OnDeviceSttException.Kind.Missing) }
    }

    private fun usable(pack: InstalledVoicePack): Boolean =
        backends.find(pack.entry.backend)?.let { it.supports(pack.entry.family) && it.abiSupported() } == true

    /** The load of the current version (in progress or done); if none, one is started. The old version is released first and does not take memory at the same time as the new one. */
    private fun slot(pack: InstalledVoicePack): Slot {
        var stale: Slot? = null
        var created = false
        val slot = synchronized(lock) {
            slots[pack.entry.id]?.takeIf { it.version == pack.entry.version }
                ?: Slot(pack.entry.version).also { stale = slots.put(pack.entry.id, it); created = true }
        }
        stale?.let { retire(it, OnDeviceSttException.Kind.Missing) }
        if (created) start(pack, slot)
        return slot
    }

    private fun start(pack: InstalledVoicePack, slot: Slot) {
        val backend = backends.find(pack.entry.backend)!!
        scope.launch(loadDispatcher) {
            val outcome = try {
                Result.success(backend.load(pack, options))
            } catch (e: CancellationException) {
                Result.failure(e)
            } catch (e: OnDeviceSttException) {
                Result.failure(e)
            } catch (e: OutOfMemoryError) {
                Result.failure(OnDeviceSttException(OnDeviceSttException.Kind.OutOfMemory, "out of memory loading ${pack.entry.id}", e))
            } catch (e: UnsatisfiedLinkError) {
                Result.failure(OnDeviceSttException(OnDeviceSttException.Kind.Unsupported, "native library unavailable", e))
            } catch (e: Throwable) {
                Result.failure(OnDeviceSttException(OnDeviceSttException.Kind.Corrupt, "failed to load ${pack.entry.id}: ${e.message}", e))
            }
            outcome.fold(
                onSuccess = { engine ->
                    val held = Held(pack.entry.id, slot, engine)
                    slot.held = held
                    // Released during loading: close it directly and do not keep it
                    if (slot.ready.complete(held)) held.touch() else engine.close()
                },
                onFailure = { error ->
                    // A failed load is not kept: it is tried again on next use
                    synchronized(lock) { if (slots[pack.entry.id] === slot) slots.remove(pack.entry.id) }
                    slot.ready.completeExceptionally(error)
                },
            )
        }
    }

    /** One still loading is closed once it finishes loading; one already loaded is closed after the recognition in progress ends. */
    private fun retire(slot: Slot, kind: OnDeviceSttException.Kind) {
        if (slot.ready.completeExceptionally(OnDeviceSttException(kind, "voice pack released"))) return
        slot.held?.retire(kind)
    }

    /** Idle timeout: if nothing is recognising it is released; one that is recognising restarts the timer after it ends. */
    private fun idle(held: Held) {
        synchronized(lock) {
            if (slots[held.packId] === held.slot && held.retireIfIdle()) slots.remove(held.packId)
        }
    }

    /** The handle given to the caller: it remembers the recognitions in progress and, on release, waits for them to end before closing the native model. */
    private inner class Held(val packId: String, val slot: Slot, private val inner: OnDeviceSttEngine) : OnDeviceSttEngine {
        private var inFlight = 0
        /** The number of times the caller no longer waits but the native decoding has not ended. */
        private var abandoned = 0
        private var retired: OnDeviceSttException.Kind? = null
        private var idleJob: Job? = null

        /**
         * Native decoding keeps holding a thread (a JNI call, which cannot be cancelled), so it runs separately in [scope] and the caller only waits for it:
         * when the caller times out or cancels it returns at once and the decoding finishes in the background. [inFlight] counts by when decoding really ends,
         * and release or idleness both wait for it to end before closing the native model. While an abandoned decoding has not ended, a new recognition simply reports timeout (switching to the next),
         * does not queue for the same lock, and does not take more and more threads one after another.
         */
        override suspend fun transcribe(pcm: ShortArray, language: String?): String {
            synchronized(this) {
                retired?.let { throw released(it) }
                if (abandoned > 0) {
                    throw OnDeviceSttException(OnDeviceSttException.Kind.Timeout, "an earlier recognition with $packId is still running")
                }
                inFlight++
                idleJob?.cancel()
            }
            val call = Call()
            val work = scope.async { decode(pcm, language) }
            work.invokeOnCompletion { finished(call) }
            val text = try {
                work.await()
            } catch (e: CancellationException) {
                synchronized(this) {
                    if (!work.isCompleted) {
                        call.gaveUp = true
                        abandoned++
                    }
                }
                throw e
            }.getOrThrow()
            // A release during decoding (delete, version change, memory pressure) still hands out the text as usual: the native object is closed only after this decoding ends,
            // the backend arranges decoding and closing together, so the text is valid; only a recognition that comes later reports released
            return text
        }

        /** One recognition: whether the caller has abandoned it; read and written only inside synchronized(Held). */
        private inner class Call {
            var gaveUp = false
        }

        /** The real decoding; errors are all put into the result and not allowed to be thrown out of [scope]. */
        private suspend fun decode(pcm: ShortArray, language: String?): Result<String> = try {
            Result.success(inner.transcribe(pcm, language))
        } catch (e: CancellationException) {
            Result.failure(e)
        } catch (e: OnDeviceSttException) {
            Result.failure(e)
        } catch (e: OutOfMemoryError) {
            Result.failure(OnDeviceSttException(OnDeviceSttException.Kind.OutOfMemory, "out of memory transcribing with $packId", e))
        } catch (e: Throwable) {
            // The model has loaded successfully, and an unexpected decode is not a corrupt file: report Failed, the UI only says "Please retry", and does not make the user download again
            Result.failure(OnDeviceSttException(OnDeviceSttException.Kind.Failed, "on-device model $packId failed to transcribe: ${e.message}", e))
        }

        /** One decoding really ends (whether or not the caller still waits): if already released and nothing else is running the native model is closed, otherwise the idle timer starts again. */
        private fun finished(call: Call) {
            val closeNow = synchronized(this) {
                inFlight--
                if (call.gaveUp) abandoned--
                if (retired == null) {
                    scheduleIdle()
                    false
                } else {
                    inFlight == 0
                }
            }
            if (closeNow) runCatching { inner.close() }
        }

        fun touch() = synchronized(this) { if (retired == null && inFlight == 0) scheduleIdle() }

        /** When no recognition is in progress it is released and closed, returning whether it was released; the check and the release are one step, and cannot collide with a recognition that just started. */
        fun retireIfIdle(): Boolean {
            synchronized(this) {
                if (retired != null || inFlight > 0) return false
                retired = OnDeviceSttException.Kind.OutOfMemory
                idleJob?.cancel()
            }
            // Called when the idle timer fires inside scope; an error from native close must not be thrown out
            runCatching { inner.close() }
            return true
        }

        fun retire(kind: OnDeviceSttException.Kind) {
            val closeNow = synchronized(this) {
                if (retired != null) return
                retired = kind
                idleJob?.cancel()
                inFlight == 0
            }
            // May be called on the main thread (onTrimMemory); an error from native close must not be thrown out
            if (closeNow) runCatching { inner.close() }
        }

        /**
         * Does nothing: this is a shared model, and the caller's `engine(pack).use {}` must not throw it away.
         * Release goes only through [OnDeviceEngines.release], `release(packId)` and the idle timer.
         */
        override fun close() = Unit

        private fun scheduleIdle() {
            idleJob?.cancel()
            idleJob = scope.launch {
                delay(idleMs)
                idle(this@Held)
            }
        }

        private fun released(kind: OnDeviceSttException.Kind) = OnDeviceSttException(kind, "on-device model $packId was released")
    }

    companion object {
        const val IDLE_MS = 5 * 60_000L

        /** The one shared copy in the app; `AiraApp.onTrimMemory` calls [release] when memory is tight. */
        val shared: OnDeviceEngines by lazy {
            OnDeviceEngines(OnDeviceBackends(), CoroutineScope(SupervisorJob() + Dispatchers.Default))
        }
    }
}
