package com.ganguydhrubo.aira.core.cap.audio

import com.ganguydhrubo.aira.core.tool.AgentTool

/** The audio group: synthesise a piece of speech into a file, save workspace audio into the music library, and let Aira say a sentence on its own. Saving/speaking is provided only when the user allows it. */
internal object AudioGroup {
    val tools: List<AgentTool> = listOf(AudioGenerate, AudioSave(ask = true), Speak)

    fun forTask(saveEnabled: Boolean, askBeforeSave: Boolean, speakTool: Boolean): List<AgentTool> = buildList {
        add(AudioGenerate)
        if (speakTool) add(Speak)
        if (saveEnabled) add(AudioSave(askBeforeSave))
    }
}
