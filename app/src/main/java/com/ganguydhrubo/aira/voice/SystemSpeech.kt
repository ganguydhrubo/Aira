package com.ganguydhrubo.aira.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.ganguydhrubo.aira.i18n.AppLanguage
import kotlinx.coroutines.flow.Flow
import java.util.Locale

/** A recognition service registered on the phone, see [SystemSpeech.services]. [component] is the short form of "package/class". */
data class RecognizerService(val component: String, val open: Boolean, val permission: String?)

/** The phone's built-in recognition: capability detection, how error codes are classified, and the recognition language. */
object SystemSpeech {
    /**
     * From Android 11 a query for RecognitionService must be declared in the manifest, otherwise this is always unavailable.
     * [silent] marks a service that was tried before and did not respond (see [SpeechSettings.systemSilent]): the system can only say whether a service exists, whether it answers is known only by trying.
     */
    fun capability(context: Context, silent: Boolean = false): SystemCapability {
        val onDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)
        val online = runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)
        return SystemCapability(available = online || onDevice, onDevice = onDevice, responsive = !silent)
    }

    /**
     * Which kind of failure a recognition service error code maps to; null means "nothing was heard in this segment" (no match, no speech): reopen while held, and on release finish with what was already heard.
     * Codes outside the list (server errors, unsupported language and so on) are treated as the service having a problem.
     */
    fun failureOf(code: Int): SpeechFailure? = when (code) {
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> null
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY, ERROR_TOO_MANY_REQUESTS -> SpeechFailure.Busy
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
        SpeechRecognizer.ERROR_SERVER, ERROR_SERVER_DISCONNECTED -> SpeechFailure.Network
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> SpeechFailure.NoPermission
        SpeechRecognizer.ERROR_AUDIO -> SpeechFailure.AudioError
        SpeechRecognizer.ERROR_CLIENT -> SpeechFailure.Unavailable(SpeechEngineSpec.Why.SystemFailed)
        else -> SpeechFailure.Unavailable(SpeechEngineSpec.Why.SystemGone)
    }

    /** What to do when an error code arrives: reopen, finish with what was heard, or report failure. */
    sealed interface Outcome {
        data object Retry : Outcome
        /** This entry cannot be used; try the next recognition service for this session. */
        data object NextService : Outcome
        data object Finish : Outcome
        data class Fail(val why: SpeechFailure) : Outcome
    }

    /**
     * [holding] means the button is still held, [heard] means words were already heard. Words already heard are not lost: after release, or on an error while held, the session finishes with what was heard.
     * After release some services report ERROR_CLIENT after stopListening; when nothing was heard, that means nothing was understood, not that the microphone is broken.
     */
    fun afterError(code: Int, holding: Boolean, heard: Boolean, canTryNext: Boolean = false): Outcome {
        val failure = failureOf(code)
        return when {
            failure == null && holding -> Outcome.Retry
            failure == null || heard -> Outcome.Finish
            !holding && code == SpeechRecognizer.ERROR_CLIENT -> Outcome.Finish
            code == SpeechRecognizer.ERROR_CLIENT && canTryNext -> Outcome.NextService
            else -> Outcome.Fail(failure)
        }
    }

    /**
     * What to do when the recognition service gives no callback at all within [SystemSpeechSession.NO_RESPONSE_MS] after listening starts.
     * [answered] means this recognizer replied before (the service works, this segment is just stuck): finish with what was heard, and if nothing was heard it is "not understood".
     * If it never replied, this phone's recognition service ignores third-party app requests and waiting longer will not bring words; report [SpeechEngineSpec.Why.SystemNoResponse].
     */
    fun afterSilence(answered: Boolean): Outcome =
        if (answered) Outcome.Finish else Outcome.Fail(SpeechFailure.Unavailable(SpeechEngineSpec.Why.SystemNoResponse))

    /**
     * What to do when there is still no final result [SystemSpeechSession.FINAL_WAIT_MS] after release.
     * Same as [afterSilence]: if it replied, finish with what was heard; if it never replied, it is not responding.
     * It must not do nothing just because it never replied, or the floating capsule would stay on "Converting to text...".
     */
    fun afterReleaseWait(answered: Boolean): Outcome = afterSilence(answered)

    /**
     * Recognition services registered on the phone (components that declare RecognitionService). [RecognizerService.open] is whether it is open to other apps (exported);
     * [RecognizerService.permission] is the permission needed to bind it. Used for diagnostics and [attempts].
     */
    fun services(context: Context): List<RecognizerService> = runCatching {
        context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0).map { r ->
            val s = r.serviceInfo
            RecognizerService(ComponentName(s.packageName, s.name).flattenToShortString(), s.exported, s.permission)
        }
    }.getOrDefault(emptyList())

    /**
     * The recognition services one session tries in turn; null is the system default (not named, the system picks).
     * A service tried by name before that replied ([remembered], still on the phone) goes first; when the default gives no callback at all, the others are tried by name, those open to other apps first.
     * In compatibility mode the named candidates are kept even if only one service is registered: a registered service does not mean the system has chosen a default.
     * Other devices keep the original candidate rules; at most [MAX_ATTEMPTS] are tried so the person holding does not wait forever.
     */
    fun attempts(services: List<RecognizerService>, remembered: String?, compatibility: Boolean = false): List<String?> {
        val known = remembered?.takeIf { r -> services.any { it.component == r } }
        val others = if (services.size < 2 && !compatibility) emptyList() else
            services.filter { it.component != known }.sortedBy { !it.open }.map { it.component }
        return (listOfNotNull(known) + listOf(null) + others).take(MAX_ATTEMPTS)
    }

    /**
     * The recognition-service compatibility path is enabled only for verified device families, not from a whitelist of single models.
     * It is recognised from the public manufacturer and incremental build number, and does not read or change the system's default recognition settings; other devices keep the original call path.
     */
    fun serviceCompatibility(
        manufacturer: String = Build.MANUFACTURER,
        incremental: String = Build.VERSION.INCREMENTAL,
        sdk: Int = Build.VERSION.SDK_INT,
    ): Boolean = sdk >= 34 && manufacturer.trim().lowercase(Locale.ROOT) in setOf("xiaomi", "redmi", "poco") &&
        Regex("""^OS[0-9]+\..*""").matches(incremental.trim())

    /** The most recognition services one session tries (including the default). */
    const val MAX_ATTEMPTS = 3

    /** On-device recognition says this language cannot be used (language pack not installed and so on): retry with online recognition. */
    internal fun languageMissing(code: Int) = code == ERROR_LANGUAGE_NOT_SUPPORTED || code == ERROR_LANGUAGE_UNAVAILABLE

    /** The recognition language (BCP-47) for the app language; when following the system, the system language. When the chosen language equals the system language, the system region is kept. */
    fun speechTag(language: AppLanguage, system: Locale = Locale.getDefault()): String = when {
        language == AppLanguage.System -> languageRegion(system)
        // When the system is also this language, use the system region (British English, Mexican Spanish...); otherwise use the most common region of this language.
        // After a language is picked in the app, the process default language is it, without a region (en): there is no region to keep, and recognition services do not accept a bare en
        AppLanguage.modernCode(system.language) == language.language && system.country.isNotEmpty() -> languageRegion(system)
        else -> language.speechTag!!
    }

    /**
     * Keeps only "language-region": the system language often carries a script subtag (sr-Latn-RS), and recognition services generally accept only forms like sr-RS;
     * an extra part may be treated as an unsupported language. Extensions and variants are dropped too.
     */
    private fun languageRegion(locale: Locale): String =
        Locale.Builder().setLanguage(locale.language).setRegion(locale.country).build().toLanguageTag()

    /**
     * Among the languages installed for on-device recognition ([installed], from checkRecognitionSupport), the spelling with the same language and region as [tag]; null if there is none.
     * Vendors register different spellings (some add a script subtag), and sending the plain form may be reported as "not installed".
     * The comparison ignores the script subtag; when [tag] has no region, any region of the same language counts. If [tag] itself is installed it is used.
     */
    fun installedTag(tag: String, installed: List<String>): String? {
        if (tag in installed) return tag
        val (language, region) = languageAndRegion(tag)
        return installed.firstOrNull { languageAndRegion(it) == language to region }
            ?: installed.firstOrNull { region.isEmpty() && languageAndRegion(it).first == language }
    }

    private fun languageAndRegion(tag: String): Pair<String, String> {
        val locale = Locale.forLanguageTag(tag)
        val language = AppLanguage.modernCode(locale.language)
        return language to locale.country
    }

    /** The ISO-639-1 language code the transcription API needs. */
    fun isoCode(tag: String): String = Locale.forLanguageTag(tag).language

    // Error code that exists only from Android 12; written as a number so lower versions that never receive it are unaffected
    private const val ERROR_TOO_MANY_REQUESTS = 10
    private const val ERROR_SERVER_DISCONNECTED = 11
    private const val ERROR_LANGUAGE_NOT_SUPPORTED = 12
    private const val ERROR_LANGUAGE_UNAVAILABLE = 13
}

/**
 * One session of the phone's built-in recognition. [SpeechRecognizer] can only be created and called on the main thread, so every operation on it is posted to the main thread here.
 * While held, when the recognition service ends a segment by itself (final result or "nothing heard") it reopens at once, and [Segments] joins the segments;
 * after release it calls stopListening and waits at most [FINAL_WAIT_MS] for the final result, falling back to the last partial result.
 * If the service gives no callback within [NO_RESPONSE_MS] after each startListening: while the button is held and [attempts] has untried services, switch to the next one;
 * once all were tried, finish per [SystemSpeech.afterSilence]. If it never replied, [onNoResponse] is called; if it replied, [onAnswered] is called once with the replying service
 * (null is the system default): settings use this to count consecutive non-responses and only record it after enough, and to remember the service that worked when named.
 * When on-device recognition says the language cannot be used, it first asks which languages are installed: if there is the same language in a different spelling (see [SystemSpeech.installedTag])
 * it switches to that spelling and keeps using on-device recognition, and only otherwise switches to online recognition.
 */
class SystemSpeechSession(
    context: Context,
    private val onDevice: Boolean,
    private val languageTag: String,
    private val onNoResponse: () -> Unit = {},
    private val onAnswered: (String?) -> Unit = {},
    /** The recognition services to try in turn, see [SystemSpeech.attempts]; null is the system default. */
    private val attempts: List<String?> = listOf(null),
    /** Off by default: turned on only by the entry point for devices confirmed to need compatibility. */
    private val compatibility: Boolean = false,
    /**
     * When the recognition service says permission is missing, ask: is it the service used this time that lacks the recording permission? What is passed is the package name of the service named this time (null if none was named),
     * and whether on-device recognition was used; it returns the service only when it is sure it lacks the permission (see [SpeechServiceMic.missing]), otherwise null.
     */
    private val serviceWithoutMic: (String?, Boolean) -> SpeechServiceTarget? = { _, _ -> null },
) : SpeechSession {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val out = SessionEvents()
    private val segments = Segments()
    override val events: Flow<SpeechEvent> = out.flow
    override val live = true

    // The following are read and written only on the main thread
    private var recognizer: SpeechRecognizer? = null
    private var serviceLease: SpeechServiceLease? = null
    private var bindingPending = false
    /** Invalidates the old connection callbacks when the recognizer is replaced or finished. */
    private var generation = 0L
    private var usingOnDevice = false
    /** The language sent to the recognition service this time; replaced by the other spelling when on-device recognition has one installed, see [retag]. */
    private var tag = languageTag
    /** Whether this session already asked on-device recognition which languages are installed; asked only once. */
    private var retagged = false
    /** Waiting for on-device recognition to answer which languages are installed. */
    private var asking = false
    /** Which of [attempts] is being tried. */
    private var attempt = 0
    private var holding = true
    private val restarts = Restarts()
    private var restartPending = false
    /** Whether the current recognizer has replied (decides how to finish); an error is not used to record it as the preferred service next time. */
    private var answered = false
    /** The current recognizer has already reported [onAnswered]; reported once per recognizer, recorded again only after switching, so settings are not written on every volume callback. */
    private var reported = false
    /** This session already recorded one non-response. The wait after release and the silence timer may fire one after the other and must not be recorded twice. */
    private var notedSilent = false
    // After release, wait another [FINAL_WAIT_MS]. If it replied, finish with what was heard; even with no callback at all it must end, and not stay on "Converting to text..."
    private val timeout = Runnable { concludeRelease() }
    private val silence = Runnable {
        if (done()) return@Runnable
        if (!answered && holding && attempt + 1 < attempts.size) {
            // This service gave no callback: the button is still held, so switch to the next service and keep listening
            attempt++
            open(preferOnDevice = false)
            return@Runnable
        }
        concludeSilence()
    }

    /** Extra binding also needs a wait limit; cancel or release must not leave a session waiting for a connection. */
    private val bindingTimeout = Runnable {
        if (!bindingPending || done()) return@Runnable
        bindingPending = false
        if (holding && attempt + 1 < attempts.size) {
            attempt++
            open(preferOnDevice = false)
        } else concludeSilence()
    }

    /** Silence timer fired and there is no next service to switch to: finish according to whether it ever replied. A non-response is recorded once per session. */
    private fun concludeSilence() {
        if (done()) return
        when (val o = SystemSpeech.afterSilence(answered)) {
            is SystemSpeech.Outcome.Fail -> {
                noteSilent()
                finish(SpeechEvent.Failed(o.why))
            }
            else -> finish(SpeechEvent.Final(segments.full()))
        }
    }
    // Asked on-device recognition which languages are installed and no answer by the deadline: stop waiting and switch to online recognition
    private val askTimeout = Runnable {
        if (!asking || done()) return@Runnable
        asking = false
        toOnline()
    }
    private val restart = Runnable {
        restartPending = false
        if (done()) return@Runnable
        if (holding) listen() else concludeRelease()
    }

    /** The wait after release ran out, or on reopening the finger was found to be gone: this session must end. */
    private fun concludeRelease() {
        if (done()) return
        when (val o = SystemSpeech.afterReleaseWait(answered)) {
            is SystemSpeech.Outcome.Fail -> {
                noteSilent()
                finish(SpeechEvent.Failed(o.why))
            }
            else -> finish(SpeechEvent.Final(segments.full()))
        }
    }

    private fun noteSilent() {
        if (notedSilent) return
        notedSilent = true
        onNoResponse()
    }

    override fun release() = onMain {
        if (!holding || done()) return@onMain
        holding = false
        if (bindingPending) {
            // Not connected yet, so not listening yet: after release, the recording must not suddenly open
            finish(SpeechEvent.Final(segments.full()))
            return@onMain
        }
        if (restartPending) {
            // The previous segment ended and has not reopened: nothing is listening, finish with what was heard
            finish(SpeechEvent.Final(segments.full()))
            return@onMain
        }
        try {
            // While asking on-device recognition which languages are installed nothing is listening; listen again once answered, then stop, see [afterSwitch]
            if (!asking) recognizer?.stopListening()
        } catch (_: RuntimeException) {
            handleError(SpeechRecognizer.ERROR_CLIENT)
        } finally {
            // A synchronous callback inside stopListening may already have ended the session, or torn down the wait; if not ended, schedule it again
            if (!done()) main.postDelayed(timeout, FINAL_WAIT_MS)
        }
    }

    override fun cancel() {
        // Close the event output first (effective immediately on any thread), then clean up the recognizer on the main thread
        if (!out.cancel()) return
        onMain {
            try { recognizer?.cancel() } catch (_: RuntimeException) {
                // A failed cancel must still release the extra binding.
            } finally { teardown() }
        }
    }

    private fun done() = out.finished || out.cancelled

    private fun open(preferOnDevice: Boolean) {
        if (done()) return
        teardown()
        answered = false
        reported = false
        val thisGeneration = generation
        val local = if (preferOnDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull()
        } else null
        usingOnDevice = local != null
        if (local != null) {
            startRecognizer(local)
            return
        }
        val named = attempts.getOrNull(attempt)?.let(ComponentName::unflattenFromString)
        fun begin() {
            if (done() || generation != thisGeneration) return
            val rec = runCatching { SpeechRecognizer.createSpeechRecognizer(context, named) }.getOrNull()
            if (rec == null) handleError(SpeechRecognizer.ERROR_CLIENT) else startRecognizer(rec)
        }
        // The default entry is bound by the system as before. The compatibility path adds the named public service's foreground abilities already held by the caller for the duration of this voice session;
        // listening starts only after the connection is made; it does not change the default service or grant permissions for the user, and teardown unbinds it at the end.
        val lease = if (compatibility && named != null) SpeechServiceLease.forService(context, named,
            onReady = {
                if (generation == thisGeneration && !done() && bindingPending) {
                    bindingPending = false
                    main.removeCallbacks(bindingTimeout)
                    begin()
                }
            },
            onUnavailable = {
                if (generation == thisGeneration && !done()) {
                    bindingPending = false
                    main.removeCallbacks(bindingTimeout)
                    handleError(SpeechRecognizer.ERROR_CLIENT)
                }
            },
        ) else null
        if (lease != null) {
            serviceLease = lease
            bindingPending = true
            main.postDelayed(bindingTimeout, NO_RESPONSE_MS)
            if (lease.start() || done() || generation != thisGeneration) return
            serviceLease = null
            bindingPending = false
            main.removeCallbacks(bindingTimeout)
            lease.close()
        }
        begin()
    }

    private fun startRecognizer(rec: SpeechRecognizer) {
        recognizer = rec
        try {
            rec.setRecognitionListener(listenerFor(rec))
            listen()
        } catch (_: RuntimeException) {
            handleError(SpeechRecognizer.ERROR_CLIENT)
        }
    }

    /** If initialisation fails, another entry can be tried in compatibility mode; words already heard and the finish after release come first, and it never records again. */
    private fun handleError(error: Int) {
        if (done()) return
        if (usingOnDevice && SystemSpeech.languageMissing(error) && segments.full().isEmpty()) {
            heard(remember = false)
            if (!retag()) toOnline()
            return
        }
        val outcome = SystemSpeech.afterError(error, holding, heard = segments.full().isNotEmpty(),
            canTryNext = compatibility && attempt + 1 < attempts.size)
        if (outcome == SystemSpeech.Outcome.NextService) {
            attempt++
            open(preferOnDevice = false)
            return
        }
        // An error callback alone does not prove the service works, so the component must not be recorded as the preferred service next time.
        heard(remember = SystemSpeech.failureOf(error) == null)
        when (outcome) {
            SystemSpeech.Outcome.Retry -> emptySegment()
            SystemSpeech.Outcome.Finish -> finish(SpeechEvent.Final(segments.full()))
            is SystemSpeech.Outcome.Fail -> finish(SpeechEvent.Failed(explained(outcome.why)))
            SystemSpeech.Outcome.NextService -> Unit
        }
    }

    /**
     * The recognition service says permission is missing: Aira's recording permission was checked before the session opened, so it is most likely the recognition service's own that is not granted. If this can be determined, say plainly that it is the service,
     * otherwise keep the original wording. It must ask before the recognizer is cleaned up: only then is it known which entry was used this time.
     */
    private fun explained(why: SpeechFailure): SpeechFailure {
        if (why != SpeechFailure.NoPermission) return why
        val named = attempts.getOrNull(attempt)?.let(ComponentName::unflattenFromString)?.packageName
        return serviceWithoutMic(named, usingOnDevice)?.let { SpeechFailure.ServiceNoPermission(it) } ?: why
    }

    private fun request(): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            // For online recognition: if the phone has on-device recognition ability, ask the service to recognise offline where possible
            if (!usingOnDevice && onDevice) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }

    private fun listen() {
        val intent = request()
        main.removeCallbacks(silence)
        main.postDelayed(silence, NO_RESPONSE_MS)
        try {
            recognizer?.startListening(intent)
        } catch (_: RuntimeException) {
            handleError(SpeechRecognizer.ERROR_CLIENT)
        }
    }

    /**
     * On-device recognition says this language cannot be used: ask which languages are installed (from Android 13), and if there is the same language in another spelling, switch to that spelling and listen again.
     * Returning false means it cannot be asked (system too old, already asked this session, call failed), and the caller switches to online recognition.
     */
    private fun retag(): Boolean {
        val rec = recognizer ?: return false
        if (retagged || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        retagged = true
        val callback = object : RecognitionSupportCallback {
            override fun onSupportResult(support: RecognitionSupport) = answer(support.installedOnDeviceLanguages)
            override fun onError(error: Int) = answer(emptyList())

            private fun answer(installed: List<String>) {
                if (!asking || recognizer !== rec || done()) return
                asking = false
                main.removeCallbacks(askTimeout)
                val other = SystemSpeech.installedTag(tag, installed)
                if (other == null || other == tag) {
                    toOnline()
                    return
                }
                tag = other
                listen()
                afterSwitch()
            }
        }
        asking = runCatching { rec.checkRecognitionSupport(request(), context.mainExecutor, callback) }.isSuccess
        if (asking) main.postDelayed(askTimeout, NO_RESPONSE_MS)
        return asking
    }

    /** On-device recognition cannot use this language: switch to online recognition, sending the language in its original spelling. */
    private fun toOnline() {
        tag = languageTag
        open(preferOnDevice = false)
        afterSwitch()
    }

    /** After switching recognizer or language spelling and listening again: if already released, just finish, and the wait limit is counted again. */
    private fun afterSwitch() {
        if (holding || done()) return
        recognizer?.stopListening()
        main.removeCallbacks(timeout)
        main.postDelayed(timeout, FINAL_WAIT_MS)
    }

    private fun finish(e: SpeechEvent) {
        main.removeCallbacks(timeout)
        out.finish(e)
        teardown()
    }

    /** While held this segment was empty: [Restarts] decides how long to wait before reopening, or to stop reopening and finish with what was heard. A reopen is always posted to the main thread to run later, not started directly in the callback. */
    private fun emptySegment() {
        when (val d = restarts.onEmpty(android.os.SystemClock.elapsedRealtime())) {
            Restarts.Decision.GiveUp -> finish(SpeechEvent.Final(segments.full()))
            is Restarts.Decision.Restart -> {
                restartPending = true
                main.postDelayed(restart, d.delayMs)
            }
        }
    }

    /** The service replied: this segment does not count as a non-response. */
    private fun heard(remember: Boolean = true) {
        answered = true
        main.removeCallbacks(silence)
        if (remember && !reported) {
            reported = true
            onAnswered(if (usingOnDevice) null else attempts.getOrNull(attempt))
        }
    }

    private fun teardown() {
        generation++
        bindingPending = false
        main.removeCallbacks(bindingTimeout)
        main.removeCallbacks(timeout)
        main.removeCallbacks(silence)
        main.removeCallbacks(restart)
        main.removeCallbacks(askTimeout)
        asking = false
        restartPending = false
        val rec = recognizer
        recognizer = null
        // Detach first and then destroy: destroy may call onError synchronously, and the engine must not be switched again then, or a reopen would nest inside failure handling
        usingOnDevice = false
        rec?.let { runCatching { it.destroy() } }
        val lease = serviceLease
        serviceLease = null
        lease?.close()
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private fun firstText(results: Bundle?): String =
        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

    private fun listenerFor(rec: SpeechRecognizer) = object : RecognitionListener {
        // A default entry may report two client errors in a row; an old callback after a switch must not end or pollute the new recognizer.
        private fun current() = recognizer === rec && !done()
        override fun onReadyForSpeech(params: Bundle?) { if (current()) heard() }
        override fun onBeginningOfSpeech() { if (current()) heard() }
        override fun onBufferReceived(buffer: ByteArray?) { if (current()) heard() }
        override fun onEndOfSpeech() { if (current()) heard() }
        override fun onEvent(eventType: Int, params: Bundle?) { if (current()) heard() }

        override fun onRmsChanged(rmsdB: Float) {
            if (!current()) return
            heard()
            // What the recognition service gives is roughly -2..10 dB; compress to 0..1 to draw the waveform
            out.send(SpeechEvent.Level(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)))
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (!current()) return
            heard()
            val text = firstText(partialResults)
            if (text.isBlank()) return
            restarts.onSpeech()
            out.send(Segments.split(segments.partial(text)))
        }

        override fun onResults(results: Bundle?) {
            if (!current()) return
            heard()
            val text = firstText(results)
            segments.segmentDone(text)
            if (holding) {
                // The recognition service thinks a sentence is finished but the button is still held: keep listening for the next segment
                if (text.isBlank()) {
                    emptySegment()
                } else {
                    restarts.onSpeech()
                    out.send(Segments.split(segments.full()))
                    restartPending = true
                    main.post(restart)
                }
            } else {
                finish(SpeechEvent.Final(segments.full()))
            }
        }

        override fun onError(error: Int) {
            if (!current()) return
            handleError(error)
        }
    }

    // Placed after all properties: onMain runs immediately on the main thread, and the timers that open uses are all initialised by now
    init {
        onMain { open(onDevice && attempts.firstOrNull() == null) }
    }

    companion object {
        /** The limit for waiting for the final result after release. */
        const val FINAL_WAIT_MS = 2_000L

        /**
         * The limit for waiting for the recognition service's first callback after listening starts (usually within a few hundred milliseconds, normally).
         * Leaves time for the recognition service process to start cold; beyond it, this segment is treated as unresponsive.
         */
        const val NO_RESPONSE_MS = 3_000L
    }
}
