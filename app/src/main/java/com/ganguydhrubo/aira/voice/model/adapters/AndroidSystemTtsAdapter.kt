package com.ganguydhrubo.aira.voice.model.adapters

import android.content.Context
import com.ganguydhrubo.aira.core.model.TtsCapabilities
import com.ganguydhrubo.aira.core.model.TtsModel
import com.ganguydhrubo.aira.i18n.AppLanguage
import com.ganguydhrubo.aira.voice.AndroidSystemTtsEngine
import com.ganguydhrubo.aira.voice.SystemTtsEngine
import com.ganguydhrubo.aira.voice.SystemTtsModel
import com.ganguydhrubo.aira.voice.model.ResolvedVoiceModel
import com.ganguydhrubo.aira.voice.model.TtsProtocol
import com.ganguydhrubo.aira.voice.model.VoiceCapability
import com.ganguydhrubo.aira.voice.model.VoiceModelError
import java.io.File

/**
 * The built-in Android system TTS: one synthesis produces one complete WAV, non-streaming, and the capability declaration is not handed to the cloud or a second playback path.
 * Which engine is used is seen in the binding's [com.ganguydhrubo.aira.voice.model.TtsBinding.engine] (empty = the phone's default engine).
 */
class AndroidSystemTtsAdapter(
    private val engineFactory: (context: Context, enginePackage: String?) -> SystemTtsEngine =
        { context, enginePackage -> AndroidSystemTtsEngine(context, enginePackage) },
) : TtsAdapter {
    override val protocol = TtsProtocol.AndroidSystem

    override fun create(context: Context, model: ResolvedVoiceModel, capabilities: TtsCapabilities): TtsModel {
        val binding = model.model.tts ?: throw VoiceModelError.Unsupported(VoiceCapability.TTS)
        if (binding.protocol != protocol) throw VoiceModelError.Unsupported(VoiceCapability.TTS, binding.protocol.name)
        val app = context.applicationContext
        val engine = binding.engine.trim().ifEmpty { null }
        return SystemTtsModel(
            context = app,
            engineFactory = { engineFactory(it, engine) },
            resolvedLanguage = { AppLanguage.resolved(app) },
            outputDir = { File(app.cacheDir, "voice") },
            maxChars = capabilities.maxChars,
        )
    }
}
