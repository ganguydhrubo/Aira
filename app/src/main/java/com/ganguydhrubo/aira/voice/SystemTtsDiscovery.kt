package com.ganguydhrubo.aira.voice

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.speech.tts.TextToSpeech
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/** A speech synthesis engine registered on the phone. */
data class SystemTtsEngineInfo(
    val packageName: String,
    val label: String,
    val isDefault: Boolean = false,
)

/** A voice the engine provides; [name] is [android.speech.tts.Voice.getName], and what is stored in settings is it. */
data class SystemTtsVoiceInfo(
    val name: String,
    val locale: Locale? = null,
    val displayName: String = name,
)

/**
 * Lists the speech synthesis engines on the phone and the voices of one engine, using only public interfaces: engines are looked up as services by [TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE]
 * (this action is registered in the manifest's `<queries>`), and voices use [TextToSpeech.getVoices]. No specific vendor's package name is recognised.
 */
object SystemTtsDiscovery {
    /** The upper limit for waiting for the engine to initialise; a cold-start engine has to bring up its process first. */
    const val VOICES_TIMEOUT_MS = 5_000L

    /** The installed engines, with the default engine first and the rest sorted by name. Empty when nothing can be found. */
    suspend fun engines(context: Context): List<SystemTtsEngineInfo> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
        val services = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentServices(intent, 0)
            }
        } catch (e: RuntimeException) {
            emptyList()
        }
        val defaultPackage = try {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.TTS_DEFAULT_SYNTH)
        } catch (e: RuntimeException) {
            null
        }
        val engines = services.mapNotNull { info ->
            val pkg = info.serviceInfo?.packageName ?: return@mapNotNull null
            val label = runCatching { info.loadLabel(pm).toString() }.getOrNull()?.takeIf { it.isNotBlank() } ?: pkg
            SystemTtsEngineInfo(pkg, label, isDefault = pkg == defaultPackage)
        }.distinctBy { it.packageName }
        sortEngines(engines)
    }

    internal fun sortEngines(engines: List<SystemTtsEngineInfo>): List<SystemTtsEngineInfo> =
        engines.sortedWith(compareByDescending<SystemTtsEngineInfo> { it.isDefault }.thenBy { it.label.lowercase() })

    /**
     * The voices of [enginePackage] (empty = the default engine); only those whose data is installed are listed, with the same language as [preferred] first.
     * An engine not installed, initialisation failure or timeout all return an empty list, and shutdown is always done after the query.
     */
    suspend fun voices(context: Context, enginePackage: String, preferred: Locale?): List<SystemTtsVoiceInfo> =
        withContext(Dispatchers.Main) {
            val ready = CompletableDeferred<Int>()
            val listener = TextToSpeech.OnInitListener { ready.complete(it) }
            val tts = try {
                if (enginePackage.isBlank()) TextToSpeech(context.applicationContext, listener)
                else TextToSpeech(context.applicationContext, listener, enginePackage)
            } catch (e: RuntimeException) {
                return@withContext emptyList()
            }
            try {
                val status = withTimeoutOrNull(VOICES_TIMEOUT_MS) { ready.await() }
                if (status != TextToSpeech.SUCCESS) return@withContext emptyList()
                val voices = try {
                    tts.voices.orEmpty().filterNot { it.notInstalled() }.map { v ->
                        val language = v.locale?.displayName?.takeIf { it.isNotBlank() }
                        SystemTtsVoiceInfo(v.name, v.locale, if (language != null) "$language · ${v.name}" else v.name)
                    }
                } catch (e: RuntimeException) {
                    emptyList()
                }
                sortVoices(voices, preferred)
            } finally {
                runCatching { tts.shutdown() }
            }
        }

    internal fun sortVoices(voices: List<SystemTtsVoiceInfo>, preferred: Locale?): List<SystemTtsVoiceInfo> =
        voices.sortedWith(
            compareByDescending<SystemTtsVoiceInfo> { preferred != null && it.locale?.language == preferred.language }
                .thenBy { it.displayName.lowercase() },
        )
}
